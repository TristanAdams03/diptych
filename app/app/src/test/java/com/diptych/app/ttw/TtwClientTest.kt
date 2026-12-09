package com.diptych.app.ttw

import com.diptych.app.FakeSocket
import com.diptych.app.FakeSocketFactory
import com.diptych.app.Fixtures
import com.diptych.app.LoopStatus
import com.diptych.app.net.ServerMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
        assertNull(c.setActiveQuest("0001F5A3"))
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

    /** A started client whose first socket has opened on a [FakeSocketFactory]; [now] is its clock. */
    private class Rig {
        var now = 10_000L
        private val net = FakeSocketFactory()
        val c = TtwClient(clock = { now }, http = net)
        val s: FakeSocket

        init {
            c.start()
            s = net.next()
            s.open()
        }

        fun commands(): List<JsonObject> = synchronized(s) { s.sent.toList() }
            .map { Json.parseToJsonElement(it).jsonObject }
            .filter { it["type"]?.jsonPrimitive?.content == "command" }

        fun count(name: String) = commands().count { it["name"]?.jsonPrimitive?.content == name }

        /** Moves the clock on with a pong, so the stall detector never calls the fake link dead. */
        fun advance(ms: Long) {
            now += ms
            c.handle("""{"type":"pong","t":$now}""")
        }

        /** The staggered after-load fetches run on the client's own coroutine with real delays. */
        fun awaitCount(name: String, n: Int) {
            val t0 = System.currentTimeMillis()
            while (count(name) < n && System.currentTimeMillis() - t0 < 3_000) Thread.sleep(20)
            assertEquals(n, count(name))
        }
    }

    @Test fun setActiveQuestSendsTheFormIdAndRefetchesQuestsOnOk() {
        val r = Rig()
        try {
            val id = r.c.setActiveQuest("0001F5A3")!!
            val cmd = r.commands().last()
            assertEquals(CMD_SET_QUEST, cmd["name"]!!.jsonPrimitive.content)
            assertEquals("0001F5A3", cmd["args"]!!.jsonObject["formId"]!!.jsonPrimitive.content)
            assertEquals(0, r.count(CMD_QUESTS))
            r.c.handle("""{"type":"result","id":"$id","ok":true,"error":null,"data":{"formId":"0001F5A3","name":"Wild Card"}}""")
            assertEquals("Tracking Wild Card", r.c.ui.value.actionNote)
            assertEquals(CMD_QUESTS, r.commands().last()["name"]!!.jsonPrimitive.content) // at once, not throttled
            assertEquals(1, r.count(CMD_QUESTS))
        } finally {
            r.c.stop()
        }
    }

    @Test fun aSwitchReplyWithoutANameTakesItFromTheQuestLog() {
        val r = Rig()
        try {
            val qId = r.c.fetchQuests()!!
            r.c.handle(
                """{"type":"result","id":"$qId","ok":true,"error":null,"data":{"activeQuestId":"00014EA3","quests":[""" +
                    """{"formId":"00014EA3","name":"Following in His Footsteps","active":true,"completed":false,"stage":10,"objectives":[]},""" +
                    """{"formId":"0001F5A3","name":"Wild Card","active":true,"completed":false,"stage":5,"objectives":[]}]}}""",
            )
            val id = r.c.setActiveQuest("0001f5a3")!!
            r.c.handle("""{"type":"result","id":"$id","ok":true,"error":null,"data":{}}""")
            assertEquals("Tracking Wild Card", r.c.ui.value.actionNote)
        } finally {
            r.c.stop()
        }
    }

    @Test fun anOlderPluginHidesTrackAndAsksForTheNewDll() {
        val r = Rig()
        try {
            val menu = r.c.setActiveQuest("0001F5A3")!!
            r.c.handle("""{"type":"result","id":"$menu","ok":false,"error":"in menu","data":null}""")
            assertEquals("Close menu or dialogue to switch quests", r.c.ui.value.actionNote)
            assertTrue(r.c.ui.value.questSwitchSupported)
            val old = r.c.setActiveQuest("0001F5A3")!!
            r.c.handle("""{"type":"result","id":"$old","ok":false,"error":"unknown command","data":null}""")
            assertEquals("Update ttw_dualscreen.dll to switch quests", r.c.ui.value.actionNote)
            assertFalse(r.c.ui.value.questSwitchSupported)
            assertEquals(0, r.count(CMD_QUESTS)) // a refused switch changes nothing to re-read
            assertEquals("That quest isn't running", friendlyQuestSwitchError("quest not running"))
            assertEquals("Blocked during loading screen", friendlyQuestSwitchError("loading"))
        } finally {
            r.c.stop()
        }
    }

    @Test fun aTrackedQuestChangeInsideTheThrottleIsFetchedOnceTheWindowClears() {
        val r = Rig()
        try {
            val atom = fx("state_spike.json")
            val wild = atom.replace("\"activeQuest\":\"The Power of the Atom\"", "\"activeQuest\":\"Wild Card\"")
            assertTrue(wild != atom)
            r.c.handle(atom) // save loaded: the staggered first fetches start the 2.5 s quest window now
            r.awaitCount(CMD_QUESTS, 1)
            r.advance(1_000)
            r.c.handle(wild) // tracked quest changed 1 s into the window: held back, not sent
            assertEquals(1, r.count(CMD_QUESTS))
            r.advance(1_000)
            r.c.handle(wild) // nothing new, window still open
            assertEquals(1, r.count(CMD_QUESTS))
            r.advance(600)
            r.c.handle(wild) // 2.6 s: the held-back change is fetched although this frame changed nothing
            assertEquals(2, r.count(CMD_QUESTS))
            r.advance(3_000)
            r.c.handle(wild)
            assertEquals(2, r.count(CMD_QUESTS)) // and only once
        } finally {
            r.c.stop()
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
