package com.diptych.app.service

import androidx.compose.runtime.Immutable
import com.diptych.app.SpikeUi
import com.diptych.app.kh1.CastOutcome
import com.diptych.app.kh1.Kh1Data
import com.diptych.app.kh1.Kh1Link
import com.diptych.app.kh1.Kh1Session
import com.diptych.app.kh1.MapView
import com.diptych.app.kh1.Region
import com.diptych.app.kh2.Kh2Data
import com.diptych.app.kh2.Kh2Link
import com.diptych.app.kh2.Kh2MapView
import com.diptych.app.kh2.Kh2Session
import com.diptych.app.kh2.Kh2Ui
import com.diptych.app.net.PressSequenceArgs
import com.diptych.app.net.ServerMsg
import com.diptych.app.shell.SeenRecord
import com.diptych.app.shell.SeenStore
import com.diptych.app.ttw.TTW_ID
import com.diptych.app.ttw.TtwUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Catalog id of Kingdom Hearts Final Mix, the game on port 7970. TTW's ([TTW_ID]) is on 7960. */
const val KH1_ID = "kh1"

/**
 * What the app knows about its game links right now. There is one link per supported game (KH1 on 7970, TTW on
 * 7960); each keeps trying its port, and whichever game is running answers.
 * - [ui]: the KH1 client's diagnostics, as the spike screen shows them. Its `welcome` is the last one ever seen.
 * - [view]: the last KH1 map the session built. It survives a disconnect, so the companion can keep showing it.
 * - [welcome]: the live handshake of the game that has the screen: set by a link's welcome, cleared when that socket
 *   closes. Use it, not `ui.welcome`, to decide whether a game is connected, and its `gameId` to tell which.
 * - [ttw]: the TTW client's handshake, last frame and link health.
 * - [live]: every link's live welcome by game id, in the order they went live. [welcome] is its first supported value,
 *   or its first value when none is supported.
 */
@Immutable
data class ConnectionSnapshot(
    val ui: SpikeUi = SpikeUi(),
    val view: MapView? = null,
    val welcome: ServerMsg.Welcome? = null,
    val ttw: TtwUi = TtwUi(),
    val kh2: Kh2Ui = Kh2Ui(),
    val kh2View: Kh2MapView? = null,
    val live: Map<String, ServerMsg.Welcome> = emptyMap(),
    val pendingSpellBit: Int? = null,
    val pendingItemId: Int? = null,
    val actionNote: String? = null,
)

/**
 * Applies one message from the events flow of [gameId]'s link, in arrival order, to the snapshot. Pure.
 * The first supported game to go live has the screen until its socket closes; then the next live one does (two games
 * can't really run at once, but both links may be live for a moment while one closes). An unsupported welcome has the
 * screen only while no supported one is live.
 * It never sets the view: only the KH1 session can build one (it needs the world data and the watch it sent),
 * so [ConnectionCore] copies the session's view in.
 */
fun reduceConnection(prev: ConnectionSnapshot, msg: ServerMsg, gameId: String = KH1_ID): ConnectionSnapshot = when (msg) {
    is ServerMsg.Welcome -> (prev.live + (gameId to msg)).let { prev.copy(live = it, welcome = screenHolder(it)) }
    ServerMsg.Disconnected -> (prev.live - gameId).let {
        prev.copy(
            live = it,
            welcome = screenHolder(it),
            pendingSpellBit = if (gameId == KH1_ID) null else prev.pendingSpellBit,
            pendingItemId = if (gameId == KH1_ID) null else prev.pendingItemId,
        ) // the view stays
    }
    else -> prev
}

/** The first supported live welcome, else the first live one: an unsupported link never keeps the screen from a supported one. */
private fun screenHolder(live: Map<String, ServerMsg.Welcome>): ServerMsg.Welcome? =
    live.values.firstOrNull { w -> w.supported } ?: live.values.firstOrNull()

/**
 * Review Focus 1: must the activity call `startForegroundService`? [running] means started and in the foreground in
 * this process ([ConnectionService.running]); [bound] means the activity holds a binding.
 */
fun shouldStartService(bound: Boolean, running: Boolean): Boolean = when {
    running -> false // binding reaches it and reads its current state; a second start would only re-run onStartCommand
    bound -> true // a service that is only bound dies with the activity and is never foreground
    else -> true // cold start, or Android killed the process and START_STICKY hasn't brought the service back yet
}

/** The activity asks for POST_NOTIFICATIONS once, on API 33+. Denied is fine: the service runs, its notification hidden. */
fun shouldAskNotifications(sdk: Int, asked: Boolean, granted: Boolean): Boolean = sdk >= 33 && !asked && !granted

/**
 * The slice of a game's client the core needs. [events] carries that game's welcomes in the shared shape (its
 * `gameId` is the game's catalog id) and [ServerMsg.Disconnected]; it has no replay.
 */
interface GameLink {
    val events: Flow<ServerMsg>
    fun log(line: String)
    fun start()
    fun stop()
}

/** KH1's link; implemented by SpikeClient. */
interface Kh1GameLink : GameLink, Kh1Link {
    override val events: Flow<ServerMsg>
    val ui: StateFlow<SpikeUi>
}

/** TTW's link; implemented by TtwClient. */
interface TtwGameLink : GameLink {
    val ui: StateFlow<TtwUi>
}

/** KH2's link; implemented by Kh2Client. */
interface Kh2GameLink : GameLink, Kh2Link {
    override val events: Flow<ServerMsg>
    val ui: StateFlow<Kh2Ui>
}

/**
 * The game links for one service lifetime: one client per game, one KH1 session, one snapshot. Plain JVM, so tests
 * drive it. [open] creates and starts the links on its first call and returns the same KH1 link on every later call,
 * so however often the service is started or bound there is only ever one socket per game.
 * [newTtw] is null where only KH1 is wanted (tests).
 */
const val ACTION_NOTE_TIMEOUT_MS = 3_000L

/** Turns raw mod/client error codes into plain companion text. */
internal fun friendlyCastError(error: String?): String = when (error) {
    "timeout" -> "Target picker didn't open"
    "not safe now" -> "Game became busy"
    "busy" -> "Wait for previous action"
    "disconnected" -> "Lost connection to game"
    "no result" -> "Mod didn't answer"
    "unsupported build" -> "Unsupported game build"
    null -> "Cast failed"
    else -> error
}

class ConnectionCore<L : Kh1GameLink>(
    private val newLink: () -> L,
    private val data: Kh1Data,
    private val scope: CoroutineScope,
    private val seen: SeenStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newTtw: (() -> TtwGameLink)? = null,
    private val newKh2: (() -> Kh2GameLink)? = null,
    private val kh2Data: Kh2Data? = null,
    private val noteDelay: suspend () -> Unit = { delay(ACTION_NOTE_TIMEOUT_MS) },
) {
    private val _state = MutableStateFlow(ConnectionSnapshot())
    val state: StateFlow<ConnectionSnapshot> = _state.asStateFlow()

    private var link: L? = null
    private var ttw: TtwGameLink? = null
    private var kh2: Kh2GameLink? = null
    private var session: Kh1Session? = null
    private var kh2Session: Kh2Session? = null
    private var casting = false
    private var noteSeq = 0L
    private var closed = false

    @Synchronized
    fun open(): L {
        check(!closed) { "connection core is closed" }
        link?.let { return it }
        val l = newLink()
        link = l
        // The events flow has no replay, so its reader is subscribed before start(): this collector starts undispatched,
        // so it holds its subscription by the time launch returns. It hands each message to the KH1 session (created
        // here, before start) through an unbounded channel that keeps them until the session's coroutine first runs.
        val forSession = Channel<ServerMsg>(Channel.UNLIMITED)
        val s = Kh1Session(RelayLink(l, forSession.receiveAsFlow()), data, scope, l::log)
        session = s
        follow(KH1_ID, l) { forSession.trySend(it) }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            l.ui.map { it.steady() }.distinctUntilChanged().collect { u -> _state.update { it.copy(ui = u) } }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            s.view.collect { v -> _state.update { it.copy(view = v) } }
        }
        newTtw?.invoke()?.let { t ->
            ttw = t
            follow(TTW_ID, t)
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                t.ui.map { it.steady() }.distinctUntilChanged().collect { u ->
                    _state.update { it.copy(ttw = u) }
                }
            }
            t.start()
        }
        newKh2?.invoke()?.let { k ->
            kh2 = k
            val forKh2Session = Channel<ServerMsg>(Channel.UNLIMITED)
            val ks = kh2Data?.let { kd ->
                Kh2Session(Kh2RelayLink(k, forKh2Session.receiveAsFlow()), k.ui, kd, scope, k::log)
            }
            kh2Session = ks
            follow(com.diptych.app.kh2.KH2_ID, k) { forKh2Session.trySend(it) }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                k.ui.map { it.steady() }.distinctUntilChanged().collect { u ->
                    _state.update { it.copy(kh2 = u) }
                }
            }
            if (ks != null) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    ks.view.collect { v -> _state.update { it.copy(kh2View = v) } }
                }
            }
            k.start()
        }
        l.start()
        return l
    }

    /**
     * Subscribes to [link]'s events before it starts (the collector starts undispatched): each message goes to
     * [also], then into the snapshot as [gameId]'s, and a welcome rewrites [gameId]'s SeenRecord.
     */
    private fun follow(gameId: String, link: GameLink, also: (ServerMsg) -> Unit = {}) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            link.events.collect { m ->
                also(m)
                _state.update { reduceConnection(it, m, gameId) }
                if (m is ServerMsg.Welcome) seen.put(gameId, SeenRecord(m.plugin, m.gameBuild, m.supported, clock()))
            }
        }
    }

    /** Triggers a shortcut cast on the live KH1 session; ignores concurrent actions while one is running. */
    fun castShortcut(spellBit: Int, targetIdx: Int?) {
        val name = _state.value.view?.sora?.spells?.firstOrNull { it.bit == spellBit }?.name ?: "Spell"
        runKh1Action(
            pendingUpdate = { it.copy(pendingSpellBit = spellBit, actionNote = "Casting $name…") },
            clearPending = { it.copy(pendingSpellBit = null) },
            verbDone = "$name cast",
            upgradeHint = "Update KH1 mod to cast",
            failLabel = "Cast failed",
        ) { s -> s.castShortcut(spellBit, targetIdx) }
    }

    /** Uses an equipped item via the KH1 Command Menu; ignores concurrent actions while one is running. */
    fun useItem(itemId: Int, targetIdx: Int?) {
        val name = _state.value.view?.sora?.items?.firstOrNull { it.id == itemId }?.name ?: "Item"
        runKh1Action(
            pendingUpdate = { it.copy(pendingItemId = itemId, actionNote = "Using $name…") },
            clearPending = { it.copy(pendingItemId = null) },
            verbDone = "Used $name",
            upgradeHint = "Update KH1 mod to use items",
            failLabel = "Item use failed",
        ) { s -> s.useItem(itemId, targetIdx) }
    }

    private fun runKh1Action(
        pendingUpdate: (ConnectionSnapshot) -> ConnectionSnapshot,
        clearPending: (ConnectionSnapshot) -> ConnectionSnapshot,
        verbDone: String,
        upgradeHint: String,
        failLabel: String,
        run: suspend (Kh1Session) -> CastOutcome,
    ) {
        val s = synchronized(this) {
            if (closed || casting) return
            val cur = session ?: return
            casting = true
            ++noteSeq
            cur
        }
        _state.update(pendingUpdate)
        scope.launch {
            val note = try {
                when (val outcome = run(s)) {
                    is CastOutcome.Refused -> outcome.reason
                    CastOutcome.NotSent -> {
                        val w = _state.value.live[KH1_ID]
                        if (w != null && "sequence" !in w.features) upgradeHint else "Not connected"
                    }
                    is CastOutcome.Sent -> {
                        val r = outcome.result
                        if (r.ok) verbDone else friendlyCastError(r.error)
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                failLabel
            } finally {
                synchronized(this@ConnectionCore) { casting = false }
                _state.update(clearPending)
            }
            val finalSeq = synchronized(this@ConnectionCore) { ++noteSeq }
            _state.update { clearPending(it).copy(actionNote = note) }
            noteDelay()
            synchronized(this@ConnectionCore) {
                if (noteSeq == finalSeq) {
                    _state.update { it.copy(actionNote = null) }
                }
            }
        }
    }

    /** Stops the links. The core never opens another one. */
    @Synchronized
    fun close() {
        closed = true
        link?.stop()
        ttw?.stop()
        kh2?.stop()
    }
}

/** The session's view of the link: the core's relayed events, the client's watch and presses. */
private class RelayLink(private val link: Kh1Link, override val events: Flow<ServerMsg>) : Kh1Link {
    override fun watch(regions: List<Region>): String? = link.watch(regions)
    override suspend fun pressSequence(args: PressSequenceArgs): ServerMsg.Result? = link.pressSequence(args)
}

private class Kh2RelayLink(private val link: Kh2Link, override val events: Flow<ServerMsg>) : Kh2Link {
    override fun watch(regions: List<Region>): String? = link.watch(regions)
}
