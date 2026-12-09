package com.diptych.app.ttw

import androidx.compose.runtime.Immutable
import com.diptych.app.FpsMeter
import com.diptych.app.LoopStatus
import com.diptych.app.StallDetector
import com.diptych.app.net.ClientMsg
import com.diptych.app.net.ServerMsg
import com.diptych.app.net.encodeClient
import com.diptych.app.service.TtwGameLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun friendlyTtwError(error: String?): String = when (error) {
    "in menu" -> "Close menu or dialogue to use items"
    "loading" -> "Blocked during loading screen"
    "no save loaded" -> "No save loaded"
    "no unequipped weapon" -> "No spare weapon in inventory"
    "item not in inventory" -> "Item not in inventory"
    null -> "Command failed"
    else -> error
}

/** [friendlyTtwError] worded for a quest switch ("in menu" is about quests here, not items). */
internal fun friendlyQuestSwitchError(error: String?): String = when (error) {
    "in menu" -> "Close menu or dialogue to switch quests"
    "unknown command" -> "Update ttw_dualscreen.dll to switch quests"
    "quest completed" -> "That quest is already completed"
    "quest not running" -> "That quest isn't running"
    "quest not found", "not a quest" -> "Quest not found in this game"
    else -> friendlyTtwError(error)
}

/** Everything the TTW screens show: the plugin's handshake, the last `spike` frame, and the link's health. */
@Immutable
data class TtwUi(
    val connected: Boolean = false,
    val welcome: TtwMsg.Welcome? = null,
    val state: TtwState? = null,
    val loop: LoopStatus = LoopStatus.SocketDead,
    /** Game frames per second, from `frame` deltas. */
    val fps: Double? = null,
    val rttMs: Long? = null,
    val lastResult: String? = null,
    val inventory: TtwInventory? = null,
    val character: TtwCharacter? = null,
    val quests: TtwQuestLog? = null,
    val worldDump: TtwWorldDump? = null,
    val actionNote: String? = null,
    val inventorySupported: Boolean = true,
    val characterSupported: Boolean = true,
    val questsSupported: Boolean = true,
    /** False once the plugin answered `spike.setActiveQuest` with `unknown command` (an older DLL); hides TRACK. */
    val questSwitchSupported: Boolean = true,
) {
    /** Strips per-frame telemetry (`frame`, `ms`, `snapUs`) so idle 5Hz frames don't trigger dashboard recompositions. */
    fun steady(): TtwUi = copy(state = state?.steady())
}

/**
 * WebSocket client for the TTW xNVSE plugin: hello -> subscribe{spike, 5}; ping every 1 s; reconnects forever with
 * backoff 0.5 s doubling to a 3 s cap. Plain JVM (no Android types) so it runs in JVM tests.
 *
 * The request carries only OkHttp's defaults: `Host: 127.0.0.1:7960` and no `Origin`
 * (the plugin rejects any Origin header, or a Host other than 127.0.0.1/localhost).
 *
 * Its [events] flow speaks the connection engine's language: each plugin `welcome` as a link welcome
 * ([TtwMsg.Welcome.toLink]) and [ServerMsg.Disconnected] when an opened socket goes away. State frames stay in [ui].
 */
class TtwClient(
    private val url: String = TTW_URL,
    private val clock: () -> Long = System::currentTimeMillis,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build(),
) : TtwGameLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stall = StallDetector()
    private val fps = FpsMeter()
    private val nextId = AtomicInteger(0)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    private val _ui = MutableStateFlow(TtwUi())
    override val ui: StateFlow<TtwUi> = _ui.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val _events = MutableSharedFlow<ServerMsg>(extraBufferCapacity = 64)
    override val events: Flow<ServerMsg> = _events

    @Volatile private var ws: WebSocket? = null
    /** Emits the active socket so ping/status loops suspend cleanly with zero wakeups when disconnected. */
    private val activeSocket = MutableStateFlow<WebSocket?>(null)
    /** The socket of the current attempt from newWebSocket until it closes, so [stop] can cancel a handshake. */
    @Volatile private var pending: WebSocket? = null
    @Volatile private var stopped = false
    private var job: Job? = null
    private val pendingCmds = ConcurrentHashMap<String, String>()
    @Volatile private var autoFetchedForSave = false
    @Volatile private var prevAutoState: TtwState? = null
    @Volatile private var lastAutoInvMs = 0L
    @Volatile private var lastAutoCharMs = 0L
    @Volatile private var lastAutoQuestMs = 0L
    @Volatile private var lastAutoWorldMs = 0L
    /**
     * The quest log is out of date (the tracked quest changed, or a switch landed) but the 2.5 s throttle held the
     * re-fetch back; the first state frame after the window clears sends it instead of the change being dropped.
     */
    @Volatile private var questRefreshPending = false
    @Volatile private var initialFetchJob: Job? = null
    /** Command id -> the FormID a pending `spike.setActiveQuest` asked for, to name the quest if the reply doesn't. */
    private val pendingQuestTargets = ConcurrentHashMap<String, String>()
    private val noteSeq = AtomicInteger(0)

    override fun log(line: String) {
        val stamped = "${synchronized(timeFmt) { timeFmt.format(Date(clock())) }} $line"
        _log.update { (it + stamped).takeLast(LOG_LINES) }
    }

    override fun start() {
        if (job != null) return
        job = scope.launch { connectLoop() }
        scope.launch { pingLoop() }
        scope.launch { statusLoop() }
    }

    /**
     * Closes the open socket, cancels a connect still in its handshake, and shuts down [http]'s dispatcher, so pass a
     * client of its own. Final: [start] does nothing afterwards.
     */
    override fun stop() {
        stopped = true
        activeSocket.value = null
        ws?.close(1000, "bye")
        ws = null
        pending?.cancel()
        pending = null
        scope.cancel()
        http.dispatcher.executorService.shutdown()
    }

    /** Sends a `command` (ids c1, c2, ...). Returns the id, or null when not connected. */
    fun command(name: String, args: JsonObject = JsonObject(emptyMap())): String? {
        val socket = ws ?: run { log("command $name: not connected"); return null }
        val id = "c${nextId.incrementAndGet()}"
        pendingCmds[id] = name
        socket.send(encodeClient(ClientMsg.Command(id, name, args)))
        log("-> $id $name")
        return id
    }

    /** Equips the first weapon in the inventory that isn't already equipped. The plugin refuses in menus and loads. */
    fun equipFirstWeapon(): String? = command(CMD_EQUIP)

    /** Asks for the player's worldspace, cell and position; the answer lands in [TtwUi.lastResult] and [TtwUi.worldDump]. */
    fun dumpWorld(): String? = command(CMD_DUMP_WORLD)

    /** Fetches carried weapons, apparel, aid, ammo, misc, and caps; lands in [TtwUi.inventory]. */
    fun fetchInventory(): String? = command(CMD_INVENTORY)

    /** Fetches S.P.E.C.I.A.L., skills, and perks; lands in [TtwUi.character]. */
    fun fetchCharacter(): String? = command(CMD_CHARACTER)

    /** Fetches live quests & displayed/completed objectives; lands in [TtwUi.quests]. */
    fun fetchQuests(): String? = command(CMD_QUESTS)

    /** Triggers a named quick action (`quicksave`). */
    fun runAction(action: String): String? =
        command(CMD_ACTION, buildJsonObject { put("action", action) })

    /** Triggers a quick save on the current character when gameplay is unblocked. */
    fun quickSave(): String? = runAction("quicksave")

    /** Equips/unequips a weapon or armor, or consumes an aid item by FormID (`XXXXXXXX`). */
    fun equipItem(formId: String): String? =
        command(CMD_EQUIP_ITEM, buildJsonObject { put("formId", formId) })

    /**
     * Makes the quest with [formId] (`XXXXXXXX`) the tracked one, as the Pip-Boy's quest list does. On ok the quest
     * log is re-fetched at once; the plugin refuses in menus and loads, and older plugins answer `unknown command`.
     */
    fun setActiveQuest(formId: String): String? =
        command(CMD_SET_QUEST, buildJsonObject { put("formId", formId) })?.also { pendingQuestTargets[it] = formId }

    /**
     * First snapshot of a loaded save: fetches inventory, character and quests [INITIAL_FETCH_GAP_MS] apart instead
     * of in one burst, so the plugin (which drains several queued commands per game frame) does not run all three
     * heavy readers in the frame right after the load. The change-detection throttles start at [now], as before.
     * Stops early if the save unloads or the socket drops.
     */
    private fun staggerInitialFetches(curUi: TtwUi, now: Long) {
        val steps = mutableListOf<() -> Unit>()
        if (curUi.inventorySupported) {
            lastAutoInvMs = now
            steps.add { fetchInventory() }
        }
        if (curUi.characterSupported) {
            lastAutoCharMs = now
            steps.add { fetchCharacter() }
        }
        if (curUi.questsSupported) {
            lastAutoQuestMs = now
            questRefreshPending = false // this fetch reads the log fresh
            steps.add { fetchQuests() }
        }
        initialFetchJob?.cancel()
        if (steps.isEmpty()) return
        initialFetchJob = scope.launch {
            steps.forEachIndexed { i, step ->
                if (i > 0) delay(INITIAL_FETCH_GAP_MS)
                if (!autoFetchedForSave || ws == null) return@launch
                step()
            }
        }
    }

    private suspend fun connectLoop() {
        var backoff = BACKOFF_START_MS
        var quiet = false
        while (scope.isActive) {
            val closed = CompletableDeferred<Unit>()
            var opened = false
            // Most of the time no New Vegas is running: say so once, not every three seconds, so the 50-line log
            // keeps what matters.
            if (!quiet) log("connecting $url")
            val request = Request.Builder().url(url).build()
            val socket = http.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (stopped) { // stop() raced the handshake: never adopt this socket
                        webSocket.cancel()
                        return
                    }
                    opened = true
                    val now = clock()
                    stall.reset(now)
                    fps.reset()
                    ws = webSocket
                    activeSocket.value = webSocket
                    webSocket.send(encodeClient(ClientMsg.Hello(CLIENT_NAME)))
                    webSocket.send(encodeClient(ClientMsg.Subscribe(listOf(TTW_TOPIC), RATE_HZ)))
                    log("connected")
                    updateUiWithLoop(stall.status(now)) { it.copy(connected = true) }
                }

                override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    log("closed $code $reason")
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (opened || !quiet) {
                        log("failure: ${t.javaClass.simpleName}: ${t.message}" +
                            (response?.let { " (HTTP ${it.code})" } ?: ""))
                    }
                    closed.complete(Unit)
                }
            })
            pending = socket
            if (stopped) socket.cancel() // stop() ran between the loop check and here
            closed.await()
            if (pending === socket) pending = null
            if (ws === socket) {
                ws = null
                activeSocket.value = null
            }
            updateUiWithLoop(LoopStatus.SocketDead) {
                it.copy(
                    connected = false,
                    fps = null,
                    inventorySupported = true,
                    characterSupported = true,
                    questsSupported = true,
                    questSwitchSupported = true,
                )
            }
            pendingCmds.clear()
            pendingQuestTargets.clear()
            autoFetchedForSave = false
            questRefreshPending = false
            if (opened) {
                // OkHttp's reader thread delivers frames and then the close (or a read failure), so this follows the
                // socket's last frame. emit, not tryEmit: a full buffer waits instead of dropping it.
                _events.emit(ServerMsg.Disconnected)
                backoff = BACKOFF_START_MS
                quiet = false
            } else {
                if (!quiet) log("no plugin on $url yet; retrying quietly")
                quiet = true
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(BACKOFF_CAP_MS)
        }
    }

    /**
     * Handles one plugin text frame. Internal for tests.
     * Any `welcome` (the reply to hello, or the unsolicited one at DeferredInit) replaces the shown one.
     */
    internal fun handle(text: String) {
        val now = clock()
        when (val m = parseTtw(text)) {
            is TtwMsg.Welcome -> {
                _ui.update { it.copy(welcome = m) }
                if (!_events.tryEmit(m.toLink())) log("events buffer full: welcome dropped")
                log("welcome plugin=${m.plugin} game=${m.game} xnvse=${m.xnvse} ttw=${m.ttw}")
            }
            is TtwMsg.State -> {
                if (m.topic != TTW_TOPIC) {
                    log("<- state for unexpected topic ${m.topic}")
                    return
                }
                stall.onState(now)
                val f = fps.onFrame(m.data.frame, now)?.let { kotlin.math.round(it * 10.0) / 10.0 }
                updateUiWithLoop(stall.status(now)) {
                    it.copy(
                        state = m.data,
                        fps = f ?: it.fps,
                        inventory = if (!m.data.saveLoaded) null else it.inventory,
                        character = if (!m.data.saveLoaded) null else it.character,
                        quests = if (!m.data.saveLoaded) null else it.quests,
                        worldDump = if (!m.data.saveLoaded) null else it.worldDump,
                    )
                }
                val prevState = prevAutoState
                if (!m.data.saveLoaded) {
                    autoFetchedForSave = false
                    prevAutoState = null
                    questRefreshPending = false
                    initialFetchJob?.cancel()
                } else if (ws != null) {
                    val curUi = _ui.value
                    if (!autoFetchedForSave) {
                        autoFetchedForSave = true
                        staggerInitialFetches(curUi, now)
                    } else if (prevState != null) {
                        val throttleMs = 2500L
                        val invChanged = prevState.weight != m.data.weight ||
                            prevState.carryMax != m.data.carryMax ||
                            prevState.caps != m.data.caps ||
                            prevState.equippedWeapon != m.data.equippedWeapon ||
                            prevState.equippedWeaponAmmo != m.data.equippedWeaponAmmo ||
                            prevState.equippedWeaponAmmoCount != m.data.equippedWeaponAmmoCount ||
                            prevState.equippedWeaponClip != m.data.equippedWeaponClip
                        if (invChanged && curUi.inventorySupported && now - lastAutoInvMs >= throttleMs) {
                            lastAutoInvMs = now
                            fetchInventory()
                        }
                        val charChanged = prevState.level != m.data.level ||
                            prevState.xp != m.data.xp ||
                            prevState.karma != m.data.karma ||
                            prevState.rads != m.data.rads
                        if (charChanged && curUi.characterSupported && now - lastAutoCharMs >= throttleMs) {
                            lastAutoCharMs = now
                            fetchCharacter()
                        }
                        // A change inside the throttle window is remembered, not dropped: prevAutoState moves on every
                        // frame, so this frame is the only one that would ever see it.
                        if (prevState.activeQuest != m.data.activeQuest) questRefreshPending = true
                        if (questRefreshPending && curUi.questsSupported && now - lastAutoQuestMs >= throttleMs) {
                            lastAutoQuestMs = now
                            questRefreshPending = false
                            fetchQuests()
                        }
                        if ((prevState.cell != m.data.cell || prevState.worldspace != m.data.worldspace) && now - lastAutoWorldMs >= throttleMs) {
                            lastAutoWorldMs = now
                            dumpWorld()
                        }
                    }
                    prevAutoState = m.data
                }
            }
            is TtwMsg.Pong -> {
                stall.onPong(now)
                val rtt = (now - m.t).takeIf { d -> d >= 0 }
                updateUiWithLoop(stall.status(now)) { it.copy(rttMs = rtt) }
            }
            is TtwMsg.Result -> {
                val id = m.id.ifEmpty { "(no id)" }
                val cmdName = pendingCmds.remove(m.id)
                val line = "$id " + if (m.ok) "ok ${m.data ?: ""}".trimEnd() else "FAIL ${m.error ?: "(no error string)"}"
                handleResult(cmdName, m, line)
                log("<- $line")
            }
            is TtwMsg.Error -> log("<- error: ${m.message}")
            is TtwMsg.Unknown -> log("<- unknown ${m.type}: ${m.raw.take(120)}")
        }
    }

    private val loopLock = Any()

    /** Publishes the loop status (optionally folded with [extra]), logging each transition once. Skips unchanged no-op ticks. */
    private fun updateUiWithLoop(status: LoopStatus, extra: ((TtwUi) -> TtwUi)? = null) {
        val prev = synchronized(loopLock) {
            val p = _ui.value.loop
            if (extra == null && p == status) return
            _ui.update { cur ->
                val base = extra?.invoke(cur) ?: cur
                base.copy(
                    loop = status,
                    fps = when (status) {
                        LoopStatus.Alive -> base.fps
                        LoopStatus.SocketDead -> null // no link, no rate: the screens show "-"
                        LoopStatus.Stalled -> 0.0
                    },
                )
            }
            p
        }
        if (prev != status) log("loop ${prev.label} -> ${status.label}")
    }

    private fun handleResult(cmdName: String?, m: TtwMsg.Result, line: String) {
        var refreshInv = false
        var refreshQuests = false
        var scheduleNoteClear = false
        val questTarget = pendingQuestTargets.remove(m.id)
        val isBgFetch = cmdName == CMD_INVENTORY || cmdName == CMD_CHARACTER || cmdName == CMD_QUESTS
        _ui.update { cur ->
            var next = if (isBgFetch) cur else cur.copy(lastResult = line)
            when (cmdName) {
                CMD_INVENTORY -> {
                    if (m.ok) {
                        parseTtwInventory(m.data)?.let { inv -> next = next.copy(inventory = inv, inventorySupported = true) }
                    } else if (m.error == "unknown command") {
                        next = next.copy(inventorySupported = false)
                    } else {
                        next = next.copy(actionNote = friendlyTtwError(m.error))
                        scheduleNoteClear = true
                    }
                }
                CMD_CHARACTER -> {
                    if (m.ok) {
                        parseTtwCharacter(m.data)?.let { ch -> next = next.copy(character = ch, characterSupported = true) }
                    } else if (m.error == "unknown command") {
                        next = next.copy(characterSupported = false)
                    } else {
                        next = next.copy(actionNote = friendlyTtwError(m.error))
                        scheduleNoteClear = true
                    }
                }
                CMD_QUESTS -> {
                    if (m.ok) {
                        parseTtwQuestLog(m.data)?.let { q -> next = next.copy(quests = q, questsSupported = true) }
                    } else if (m.error == "unknown command") {
                        next = next.copy(questsSupported = false)
                    } else {
                        next = next.copy(actionNote = friendlyTtwError(m.error))
                        scheduleNoteClear = true
                    }
                }
                CMD_SET_QUEST -> {
                    if (m.ok) {
                        val formId = m.data?.get("formId")?.jsonPrimitive?.contentOrNull ?: questTarget
                        val name = m.data?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                            ?: cur.quests?.quests?.firstOrNull { it.formId.equals(formId, ignoreCase = true) }?.name
                            ?: "quest"
                        next = next.copy(actionNote = "Tracking $name", questSwitchSupported = true)
                        refreshQuests = cur.questsSupported
                    } else {
                        if (m.error == "unknown command") next = next.copy(questSwitchSupported = false)
                        next = next.copy(actionNote = friendlyQuestSwitchError(m.error))
                    }
                    scheduleNoteClear = true
                }
                CMD_DUMP_WORLD -> {
                    if (m.ok) {
                        next = next.copy(worldDump = parseTtwWorldDump(m.data), actionNote = "Survey updated")
                    } else {
                        next = next.copy(actionNote = friendlyTtwError(m.error))
                    }
                    scheduleNoteClear = true
                }
                CMD_ACTION -> {
                    if (m.ok) {
                        val act = m.data?.get("action")?.jsonPrimitive?.contentOrNull
                        next = next.copy(actionNote = if (act == "quicksave") "Quick saved" else "Action done")
                    } else {
                        next = next.copy(actionNote = friendlyTtwError(m.error))
                    }
                    scheduleNoteClear = true
                }
                CMD_EQUIP, CMD_EQUIP_ITEM -> {
                    if (m.ok) {
                        val itemName = m.data?.get("name")?.jsonPrimitive?.contentOrNull ?: "item"
                        val kind = m.data?.get("kind")?.jsonPrimitive?.contentOrNull
                        val eqBool = m.data?.get("equipped")?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                        val verb = when {
                            kind == "aid" -> "Used"
                            eqBool == false -> "Unequipped"
                            else -> "Equipped"
                        }
                        next = next.copy(actionNote = "$verb $itemName")
                        refreshInv = cur.inventorySupported
                    } else {
                        next = next.copy(actionNote = friendlyTtwError(m.error))
                    }
                    scheduleNoteClear = true
                }
                else -> if (!m.ok && m.error != null) {
                    next = next.copy(actionNote = friendlyTtwError(m.error))
                    scheduleNoteClear = true
                }
            }
            next
        }
        if (scheduleNoteClear) {
            val seq = noteSeq.incrementAndGet()
            scope.launch {
                delay(ACTION_NOTE_MS)
                if (noteSeq.get() == seq) {
                    _ui.update { it.copy(actionNote = null) }
                }
            }
        }
        if (refreshInv && ws != null) fetchInventory()
        if (refreshQuests && ws != null) {
            // Straight away, outside the throttle. It restarts the window, so the state frame that then shows the new
            // tracked quest only queues one follow-up read 2.5 s later.
            lastAutoQuestMs = clock()
            questRefreshPending = false
            fetchQuests()
        }
    }

    private suspend fun pingLoop() {
        while (scope.isActive) {
            val socket = activeSocket.filterNotNull().first()
            if (ws === socket) socket.send(encodeClient(ClientMsg.Ping(clock())))
            delay(PING_MS)
        }
    }

    /** Status depends on elapsed time, so re-evaluate it while connected even when nothing arrives. */
    private suspend fun statusLoop() {
        while (scope.isActive) {
            val socket = activeSocket.filterNotNull().first()
            delay(STATUS_TICK_MS)
            if (ws !== socket) continue
            val status = stall.status(clock())
            updateUiWithLoop(status)
            if (status == LoopStatus.SocketDead) {
                log("no pong for ${stall.socketDeadMs} ms, reconnecting")
                ws = null
                activeSocket.value = null
                socket.cancel()
            }
        }
    }

    companion object {
        const val CLIENT_NAME = "diptych-app"
        const val RATE_HZ = 5
        const val PING_MS = 1000L
        const val STATUS_TICK_MS = 250L
        const val BACKOFF_START_MS = 500L
        const val BACKOFF_CAP_MS = 3000L
        const val LOG_LINES = 50
        const val ACTION_NOTE_MS = 4000L
        /** Gap between the inventory/character/quests fetches after a save loads (several game frames at 60 FPS). */
        const val INITIAL_FETCH_GAP_MS = 150L
    }
}
