package com.diptych.app.service

import com.diptych.app.SpikeUi
import com.diptych.app.kh1.Region
import com.diptych.app.kh1.TestData
import com.diptych.app.kh1.buildMapView
import com.diptych.app.net.PressSequenceArgs
import com.diptych.app.net.ServerMsg
import com.diptych.app.shell.FakePrefs
import com.diptych.app.ttw.TtwState
import com.diptych.app.ttw.TtwUi
import com.diptych.app.shell.SeenRecord
import com.diptych.app.shell.SeenStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

private val WELCOME = ServerMsg.Welcome("0.1.0", 0, "kh1", "steam-1.0.0.2", true, listOf("spike", "watch"))
private val WELCOME_EGS = ServerMsg.Welcome("0.1.0", 0, "kh1", "egs-1.0.0.10", false, listOf("spike"))

private val WELCOME_TTW = ServerMsg.Welcome("0.0.1-spike", 0, "ttw", "FalloutNV 1.4.0.525 · xNVSE 6.4.9", true, listOf("spike"))

private class FakeTtwLink : TtwGameLink {
    val bus = MutableSharedFlow<ServerMsg>(extraBufferCapacity = 64)
    override val events: Flow<ServerMsg> = bus
    override val ui = MutableStateFlow(TtwUi())
    var starts = 0
    var stops = 0
    override fun log(line: String) {}
    override fun start() { starts++ }
    override fun stop() { stops++ }
}

private fun frame(world: Int?, room: Int?, seq: Long = 1) =
    ServerMsg.State("kh1.spike", TestData.state(world, room, TestData.partyRegions(), seq))

/** Queues every dispatch until [runAll], so tests decide when coroutines get to run (like a busy device would). */
private class ManualDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
    fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
}

private class FakeGameLink(private val onStart: FakeGameLink.() -> Unit = {}) : Kh1GameLink {
    val bus = MutableSharedFlow<ServerMsg>(extraBufferCapacity = 64)
    override val events: Flow<ServerMsg> = bus
    override val ui = MutableStateFlow(SpikeUi())
    val sent = mutableListOf<List<Region>>()
    val sequences = mutableListOf<PressSequenceArgs>()
    var nextPress: CompletableDeferred<ServerMsg.Result?>? = null
    var starts = 0
    var stops = 0
    override fun watch(regions: List<Region>): String? { sent += regions; return "c${sent.size}" }
    override suspend fun pressSequence(args: PressSequenceArgs): ServerMsg.Result? {
        sequences += args
        return nextPress?.await()
    }
    override fun log(line: String) {}
    override fun start() { starts++; onStart() }
    override fun stop() { stops++ }
}

class ConnectionStateTest {
    // --- the pure reducer ---

    @Test fun welcomeSetsTheWelcome() {
        val s = reduceConnection(ConnectionSnapshot(), WELCOME)
        assertEquals(WELCOME, s.welcome)
    }

    @Test fun laterWelcomeReplacesTheEarlierOne() {
        // The mod pushes an unsolicited welcome when it re-classifies its build.
        val s = reduceConnection(reduceConnection(ConnectionSnapshot(), WELCOME), WELCOME_EGS)
        assertEquals(WELCOME_EGS, s.welcome)
    }

    @Test fun disconnectClearsTheWelcomeButKeepsTheLastView() {
        val view = buildMapView(TestData.data, TestData.state(13, 0, TestData.partyRegions()))
        val ui = SpikeUi(connected = true, welcome = WELCOME)
        val s = reduceConnection(ConnectionSnapshot(ui, view, WELCOME), ServerMsg.Disconnected)
        assertNull(s.welcome)
        assertSame(view, s.view)
        assertEquals(ui, s.ui) // ui belongs to the client; the reducer leaves it alone
    }

    @Test fun theFirstLiveGameHoldsTheScreenUntilItGoes() {
        // Two games can't really run at once, but two links can both be live for a moment.
        var s = reduceConnection(ConnectionSnapshot(), WELCOME, "kh1")
        s = reduceConnection(s, WELCOME_TTW, "ttw")
        assertEquals(WELCOME, s.welcome)
        assertEquals(mapOf("kh1" to WELCOME, "ttw" to WELCOME_TTW), s.live)
        s = reduceConnection(s, ServerMsg.Disconnected, "kh1")
        assertEquals(WELCOME_TTW, s.welcome)
        s = reduceConnection(s, ServerMsg.Disconnected, "ttw")
        assertNull(s.welcome)
        assertTrue(s.live.isEmpty())
    }

    @Test fun aSupportedGameTakesTheScreenFromAnUnsupportedLiveOne() {
        // New Vegas at the main menu (before DeferredInit) reports ttw:false; KH1 then goes live supported.
        val ttwNotLoaded = WELCOME_TTW.copy(supported = false)
        var s = reduceConnection(ConnectionSnapshot(), ttwNotLoaded, "ttw")
        assertEquals(ttwNotLoaded, s.welcome) // alone, the unsupported one still has the screen (the Shelf says why)
        s = reduceConnection(s, WELCOME, "kh1")
        assertEquals(WELCOME, s.welcome)
        assertEquals(mapOf("ttw" to ttwNotLoaded, "kh1" to WELCOME), s.live)
        s = reduceConnection(s, ServerMsg.Disconnected, "kh1")
        assertEquals(ttwNotLoaded, s.welcome)
    }

    @Test fun aDisconnectOfTheOtherGameLeavesTheLiveOneAlone() {
        val s = reduceConnection(reduceConnection(ConnectionSnapshot(), WELCOME_TTW, "ttw"), ServerMsg.Disconnected, "kh1")
        assertEquals(WELCOME_TTW, s.welcome)
    }

    @Test fun otherFramesLeaveTheSnapshotAlone() {
        val prev = ConnectionSnapshot(SpikeUi(), null, WELCOME)
        for (m in listOf(
            frame(13, 0), ServerMsg.Pong(1), ServerMsg.Result("c1", true, null, JsonObject(emptyMap())),
            ServerMsg.Error("bad"), ServerMsg.Unknown("x", "{}"),
        )) assertSame(m.toString(), prev, reduceConnection(prev, m))
    }

    // --- the core the service runs: real Kh1Session, fake socket ---

    private val dispatcher = ManualDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val prefs = FakePrefs()
    private var now = 1_000L
    private var created = 0
    private var link = FakeGameLink()
    private val ttw = FakeTtwLink()
    private var noteGate: CompletableDeferred<Unit>? = null
    private val core = ConnectionCore(
        newLink = { created++; link },
        newTtw = { ttw },
        data = TestData.data,
        scope = scope,
        seen = SeenStore(prefs),
        clock = { now },
        noteDelay = { noteGate?.await() },
    )

    @After fun tearDown() = scope.cancel()

    private fun emit(m: ServerMsg) { assertTrue(link.bus.tryEmit(m)); dispatcher.runAll() }

    @Test fun stateFrameUpdatesTheView() {
        core.open(); dispatcher.runAll()
        emit(WELCOME)
        assertNull(core.state.value.view)
        emit(frame(13, 0))
        val v = core.state.value.view
        assertNotNull(v)
        assertEquals("Neverland", v!!.worldName)
        emit(frame(15, 6, seq = 2))
        assertEquals("Hollow Bastion", core.state.value.view!!.worldName)
    }

    @Test fun disconnectKeepsTheLastViewAndClearsTheWelcome() {
        core.open(); dispatcher.runAll()
        emit(WELCOME)
        emit(frame(13, 0))
        val view = core.state.value.view
        assertNotNull(view)
        assertEquals(WELCOME, core.state.value.welcome)

        emit(ServerMsg.Disconnected)
        assertNull(core.state.value.welcome)
        assertEquals(view, core.state.value.view)

        emit(WELCOME_EGS) // reconnect: only the new connection's welcome is live
        assertEquals(WELCOME_EGS, core.state.value.welcome)
    }

    @Test fun snapshotCarriesTheClientUi() {
        core.open(); dispatcher.runAll()
        link.ui.value = SpikeUi(connected = true, rttMs = 3)
        dispatcher.runAll()
        assertEquals(SpikeUi(connected = true, rttMs = 3), core.state.value.ui)
    }

    @Test fun stationaryKh1TelemetryUpdatesDoNotReemitSnapshot() {
        core.open(); dispatcher.runAll()
        link.ui.value = SpikeUi(connected = true, rttMs = 3, state = TestData.state(15, 6, null).copy(seq = 1L, ms = 100L))
        dispatcher.runAll()
        val first = core.state.value
        // 5 Hz ticks advancing only seq and ms collapse via SpikeUi.steady().
        link.ui.value = SpikeUi(connected = true, rttMs = 3, state = TestData.state(15, 6, null).copy(seq = 2L, ms = 300L))
        dispatcher.runAll()
        assertSame(first, core.state.value)
        // A real state change (room transition) re-emits the snapshot.
        link.ui.value = SpikeUi(connected = true, rttMs = 3, state = TestData.state(15, 5, null).copy(seq = 3L, ms = 500L))
        dispatcher.runAll()
        assertEquals(5, core.state.value.ui.state?.room)
    }

    @Test fun everyWelcomeWritesASeenRecordForKh1() {
        core.open(); dispatcher.runAll()
        emit(WELCOME)
        assertEquals(SeenRecord("0.1.0", "steam-1.0.0.2", true, 1_000L), SeenStore(prefs).get("kh1"))
        now = 2_000L
        emit(WELCOME_EGS)
        assertEquals(SeenRecord("0.1.0", "egs-1.0.0.10", false, 2_000L), SeenStore(prefs).get("kh1"))
    }

    @Test fun sessionSeesAWelcomeThatArrivesDuringStart() {
        // The events flow has no replay. Even if the welcome lands before any coroutine has been dispatched,
        // the KH1 session must still get it and send its watch.
        link = FakeGameLink(onStart = { assertTrue(bus.tryEmit(WELCOME)) })
        core.open()
        dispatcher.runAll()
        assertEquals(1, link.sent.size)
        assertEquals(TestData.data.party.watch, link.sent[0])
        assertEquals(WELCOME, core.state.value.welcome)
    }

    @Test fun repeatedStartsAndBindsShareOneLink() {
        // onStartCommand runs on every startForegroundService and onBind on every bind: none may open a second socket.
        val first = core.open()
        repeat(3) { assertSame(first, core.open()) }
        assertEquals(1, created)
        assertEquals(1, link.starts)
    }

    // --- the second link: TTW on 7960 ---

    @Test fun bothLinksStartOnceAndStopTogether() {
        core.open(); core.open()
        assertEquals(1, ttw.starts)
        core.close()
        assertEquals(1, ttw.stops)
    }

    @Test fun aTtwWelcomeIsLiveAndWritesItsOwnSeenRecord() {
        core.open(); dispatcher.runAll()
        assertTrue(ttw.bus.tryEmit(WELCOME_TTW)); dispatcher.runAll()
        assertEquals(WELCOME_TTW, core.state.value.welcome)
        assertEquals(SeenRecord("0.0.1-spike", "FalloutNV 1.4.0.525 · xNVSE 6.4.9", true, 1_000L), SeenStore(prefs).get("ttw"))
        assertNull(SeenStore(prefs).get("kh1"))
        assertTrue(link.sent.isEmpty()) // the KH1 session never sees another game's welcome

        assertTrue(ttw.bus.tryEmit(ServerMsg.Disconnected)); dispatcher.runAll()
        assertNull(core.state.value.welcome)
    }

    @Test fun snapshotCarriesTheTtwUi() {
        core.open(); dispatcher.runAll()
        ttw.ui.value = TtwUi(connected = true, rttMs = 4)
        dispatcher.runAll()
        assertEquals(TtwUi(connected = true, rttMs = 4), core.state.value.ttw)
    }

    @Test fun stationaryTtwTelemetryUpdatesDoNotReemitSnapshot() {
        core.open(); dispatcher.runAll()
        val base = TtwState(frame = 100L, ms = 1_000L, snapUs = 70L, saveLoaded = true, hp = 200.0, hpMax = 200.0)
        ttw.ui.value = TtwUi(connected = true, state = base)
        dispatcher.runAll()
        val firstSnap = core.state.value

        ttw.ui.value = TtwUi(connected = true, state = base.copy(frame = 112L, ms = 1_200L, snapUs = 64L))
        dispatcher.runAll()
        assertSame(firstSnap, core.state.value)

        ttw.ui.value = TtwUi(connected = true, state = base.copy(frame = 124L, ms = 1_400L, snapUs = 62L, hp = 185.0))
        dispatcher.runAll()
        assertEquals(185.0, core.state.value.ttw.state?.hp)
    }

    @Test fun closeStopsTheLinkAndNeverReopens() {
        core.open()
        core.close()
        assertEquals(1, link.stops)
        assertEquals(1, created)
        assertTrue(runCatching { core.open() }.isFailure)
        assertEquals(1, created)
    }

    // --- Review Focus 1: when the activity must (re)start the service ---

    @Test fun startsWhenNothingIsRunning() = assertTrue(shouldStartService(bound = false, running = false))

    @Test fun bindsWithoutRestartingARunningService() = assertFalse(shouldStartService(bound = false, running = true))

    @Test fun boundAndRunningNeedsNothing() = assertFalse(shouldStartService(bound = true, running = true))

    @Test fun boundIsNotRunning() {
        // A service that is only bound dies with the activity and is never foreground.
        assertTrue(shouldStartService(bound = true, running = false))
    }

    // --- POST_NOTIFICATIONS is asked once, on API 33+ ---

    @Test fun asksForNotificationsOnceOnApi33() {
        assertTrue(shouldAskNotifications(sdk = 33, asked = false, granted = false))
        assertFalse(shouldAskNotifications(sdk = 33, asked = true, granted = false))
        assertFalse(shouldAskNotifications(sdk = 34, asked = false, granted = true))
        assertFalse(shouldAskNotifications(sdk = 32, asked = false, granted = false))
    }

    @Test fun kh1DisconnectClearsPendingSpellBit() {
        val prev = ConnectionSnapshot(live = mapOf(KH1_ID to WELCOME), welcome = WELCOME, pendingSpellBit = 3)
        val after = reduceConnection(prev, ServerMsg.Disconnected, KH1_ID)
        assertNull(after.pendingSpellBit)
    }

    @Test fun castShortcutRunsAndBlocksConcurrentTaps() {
        core.open(); dispatcher.runAll()
        emit(WELCOME)
        val regions = TestData.partyRegions() + TestData.soraStatusRegions() + TestData.actionRegions("0003ff", "00", 0)
        emit(
            ServerMsg.State(
                "kh1.spike",
                TestData.state(3, 2, regions).copy(inMenu = false, inCutscene = false, inGummi = false),
            ),
        )
        val pending = CompletableDeferred<ServerMsg.Result?>()
        val gate = CompletableDeferred<Unit>()
        link.nextPress = pending
        noteGate = gate

        core.castShortcut(0, null)
        assertEquals(0, core.state.value.pendingSpellBit)
        assertEquals("Casting Firaga…", core.state.value.actionNote)

        // Second tap while the sequence is still running is ignored.
        core.castShortcut(3, 1)
        dispatcher.runAll()
        assertEquals(1, link.sequences.size)

        pending.complete(ServerMsg.Result("c2", true, null, JsonObject(emptyMap())))
        dispatcher.runAll()
        assertNull(core.state.value.pendingSpellBit)
        assertEquals("Firaga cast", core.state.value.actionNote)

        // Transient note clears once its display delay ends.
        gate.complete(Unit)
        dispatcher.runAll()
        assertNull(core.state.value.actionNote)
    }

    @Test fun castShortcutMapsErrorsRefusalsNotSentAndExceptions() {
        core.open(); dispatcher.runAll()
        emit(WELCOME)
        val regions = TestData.partyRegions() + TestData.soraStatusRegions() + TestData.actionRegions("0003ff", "00", 0)
        emit(
            ServerMsg.State(
                "kh1.spike",
                TestData.state(3, 2, regions).copy(inMenu = false, inCutscene = false, inGummi = false),
            ),
        )
        val gate = CompletableDeferred<Unit>()
        noteGate = gate

        // Refused plan (Blizzard bit 1 is not on a shortcut)
        core.castShortcut(1, null)
        dispatcher.runAll()
        assertEquals("Not on a shortcut", core.state.value.actionNote)

        // Mod lacks "sequence" feature -> NotSent with upgrade message
        link.nextPress = CompletableDeferred<ServerMsg.Result?>().apply { complete(null) }
        core.castShortcut(0, null)
        dispatcher.runAll()
        assertEquals("Update KH1 mod to cast", core.state.value.actionNote)

        // Raw mod timeout -> plain message
        link.nextPress = CompletableDeferred(ServerMsg.Result("c3", false, "timeout", null))
        core.castShortcut(0, null)
        dispatcher.runAll()
        assertEquals("Target picker didn't open", core.state.value.actionNote)

        // Unexpected link exception is caught cleanly (never crashes scope) and unlocks casting
        val boom = CompletableDeferred<ServerMsg.Result?>().apply {
            completeExceptionally(IllegalStateException("socket closed mid-call"))
        }
        link.nextPress = boom
        core.castShortcut(0, null)
        dispatcher.runAll()
        assertNull(core.state.value.pendingSpellBit)
        assertEquals("Cast failed", core.state.value.actionNote)

        // Item use updates pendingItemId and reports "Used Potion" on success.
        link.nextPress = CompletableDeferred(ServerMsg.Result("c4", true, null, null))
        core.useItem(1, 0)
        assertEquals(1, core.state.value.pendingItemId)
        assertEquals("Using Potion…", core.state.value.actionNote)
        dispatcher.runAll()
        assertNull(core.state.value.pendingItemId)
        assertEquals("Used Potion", core.state.value.actionNote)

        gate.complete(Unit)
        dispatcher.runAll()
    }
}
