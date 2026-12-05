package com.diptych.app.kh2

import com.diptych.app.LoopStatus
import com.diptych.app.kh1.Region
import com.diptych.app.net.ServerMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Live smoke test against tools/mockserver/kh2_mock.py on :7971. Skipped unless -Pmock=kh2:
 *   tools/mockserver/.venv/bin/python tools/mockserver/kh2_mock.py --chests 01020304
 *   ./gradlew testDebugUnitTest -Pmock=kh2 --tests '*Kh2ClientSmokeTest'
 */
class Kh2ClientSmokeTest {
    @Test fun welcomeStateWatchProbeAndLogAgainstMock() {
        assumeTrue("set -Pmock=kh2 to run against the KH2 mock", System.getProperty("mock") == "kh2")
        val client = Kh2Client()
        val events = CopyOnWriteArrayList<ServerMsg>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { client.events.collect { events += it } }
        client.start()
        try {
            val t0 = System.currentTimeMillis()
            while (client.ui.value.loop != LoopStatus.Alive && System.currentTimeMillis() - t0 < 20_000) {
                Thread.sleep(50)
            }
            assertEquals(client.log.value.joinToString("\n"), LoopStatus.Alive, client.ui.value.loop)
            val w = events.first() as ServerMsg.Welcome
            assertEquals("kh2", w.gameId)
            assertTrue(w.supported)
            assertEquals(4, client.ui.value.state?.worldId)
            assertEquals(26, client.ui.value.state?.roomId)

            val wId = client.watch(listOf(Region(0x09ABC50L, 4)))
            Thread.sleep(500)
            assertTrue(client.ui.value.lastResult.toString(), client.ui.value.lastResult!!.startsWith("$wId ok"))
            assertEquals(1, client.ui.value.state?.regions?.size)

            val pId = client.probe(0x09A98B0L, 4)
            Thread.sleep(500)
            assertTrue(client.ui.value.lastResult.toString(), client.ui.value.lastResult!!.contains("4b48324a"))

            client.fetchModLog()
            Thread.sleep(500)
            assertTrue(client.ui.value.lastResult.toString(), client.ui.value.lastResult!!.startsWith("kh2.log ok"))
        } finally {
            client.stop()
            scope.cancel()
        }
    }
}
