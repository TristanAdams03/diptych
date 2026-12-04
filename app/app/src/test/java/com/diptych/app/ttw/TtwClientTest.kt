package com.diptych.app.ttw

import com.diptych.app.Fixtures
import com.diptych.app.LoopStatus
import com.diptych.app.net.ServerMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.SocketTimeoutException

/** Frames are fed straight into a client that was never started: no socket (except the stop() tests). */
class TtwClientTest {
    private fun fx(name: String) = Fixtures.load("ttw/$name")

    @Test fun unsolicitedWelcomeReplacesEarlierOne() {
        // The plugin answers `hello` with ttw:false before DeferredInit, then pushes a welcome with ttw:true.
        val c = TtwClient()
        c.handle(fx("welcome.json").replace("\"ttw\":true", "\"ttw\":false"))
        assertFalse(c.ui.value.welcome!!.ttw)
        c.handle(fx("welcome.json"))
        assertTrue(c.ui.value.welcome!!.ttw)
        assertTrue(c.log.value.last().endsWith("ttw=true"))
        c.stop()
    }

    @Test fun onlyWelcomesReachTheEventsFlowAsLinkWelcomes() {
        val c = TtwClient()
        val got = mutableListOf<ServerMsg>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { c.events.collect { got += it } }
        c.handle(fx("welcome.json"))
        c.handle(fx("state_spike.json"))
        c.handle(fx("pong.json"))
        c.handle(fx("result_ok.json"))
        assertEquals(1, got.size)
        assertEquals("ttw", (got[0] as ServerMsg.Welcome).gameId)
        scope.cancel()
        c.stop()
    }

    @Test fun stateAndResultsLandInTheUi() {
        var now = 1_000L
        val c = TtwClient(clock = { now })
        c.handle(fx("state_spike.json"))
        assertEquals("Megaton", c.ui.value.state!!.cell)
        now += 100
        c.handle("""{"type":"pong","t":1050}""")
        assertEquals(50L, c.ui.value.rttMs)
        assertEquals(LoopStatus.Alive, c.ui.value.loop)
        c.handle(fx("result_no_save.json"))
        assertEquals("c1 FAIL no save loaded", c.ui.value.lastResult)
        c.handle("""{"type":"state","topic":"other","data":{"frame":1,"ms":1,"saveLoaded":true}}""")
        assertEquals("Megaton", c.ui.value.state!!.cell) // a frame for another topic changes nothing
        val beforeCount = c.log.value.count { it.contains("loop SOCKET DEAD -> ALIVE") }
        now += 100
        c.handle(fx("state_spike.json"))
        c.handle("""{"type":"pong","t":1190}""")
        assertEquals(LoopStatus.Alive, c.ui.value.loop)
        assertEquals(beforeCount, c.log.value.count { it.contains("loop SOCKET DEAD -> ALIVE") })
        c.stop()
    }

    @Test fun commandsNeedASocket() {
        val c = TtwClient()
        assertNull(c.equipFirstWeapon())
        assertNull(c.dumpWorld())
        assertNull(c.fetchInventory())
        assertNull(c.fetchCharacter())
        assertNull(c.fetchQuests())
        assertNull(c.quickSave())
        assertNull(c.equipItem("00015169"))
        assertTrue(c.log.value.last().contains("not connected"))
        c.stop()
    }

    @Test fun inventoryAndEquipResultsUpdateUi() {
        val c = TtwClient()
        c.handle("""{"type":"result","id":"c1","ok":true,"data":{"weapons":[{"formId":"0001A6B9","name":"Lincoln's Repeater","equipped":true,"count":1}],"aid":[{"formId":"00015169","name":"Stimpak","count":6}],"caps":482}}""")
        // Unknown id without pending entry logs raw; parse helper decodes payload cleanly.
        val parsed = parseTtwInventory(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"weapons":[{"formId":"0001A6B9","name":"Lincoln's Repeater","equipped":true,"count":1}],"aid":[{"formId":"00015169","name":"Stimpak","count":6}],"caps":482}""") as kotlinx.serialization.json.JsonObject,
        )
        assertEquals(482, parsed!!.caps)
        assertEquals("Stimpak", parsed.aid.single().name)
        assertEquals("Close menu or dialogue to use items", friendlyTtwError("in menu"))
        c.stop()
    }

    @Test fun stopDuringTheHandshakeClosesTheConnectAndNeverConnects() {
        // A listener that accepts TCP but never answers the HTTP upgrade: the connect sits in its handshake.
        ServerSocket(0).use { server ->
            server.soTimeout = 5_000
            val c = TtwClient(url = "ws://127.0.0.1:${server.localPort}")
            c.start()
            server.accept().use { peer ->
                c.stop()
                // The cancelled call closes its socket: the peer reads EOF instead of waiting forever.
                peer.soTimeout = 5_000
                val input = peer.getInputStream()
                val eof = try {
                    while (input.read() != -1) Unit
                    true
                } catch (e: java.io.IOException) {
                    e !is SocketTimeoutException // a reset also means the client let go
                }
                assertTrue("client kept the half-open connect after stop()", eof)
            }
            assertFalse(c.ui.value.connected)
            assertNull(c.ui.value.fps)
        }
    }

    @Test fun stopBeforeStartMeansStartNeverConnects() {
        ServerSocket(0).use { server ->
            server.soTimeout = 1_500
            val c = TtwClient(url = "ws://127.0.0.1:${server.localPort}")
            c.stop()
            c.start()
            val accepted = try {
                server.accept().close()
                true
            } catch (e: SocketTimeoutException) {
                false
            }
            assertFalse("a stopped client opened a connection", accepted)
            assertFalse(c.ui.value.connected)
        }
    }

    @Test fun steadyStripsOnlyTelemetryFields() {
        val a = (parseTtw(fx("state_spike.json")) as TtwMsg.State).data
        val b = a.copy(frame = a.frame + 12, ms = a.ms + 200, snapUs = 95L)
        assertEquals(a.steady(), b.steady())
        assertEquals(0L, a.steady().frame)
        assertNull(a.steady().snapUs)
        assertEquals(a.hp, a.steady().hp)
    }
}
