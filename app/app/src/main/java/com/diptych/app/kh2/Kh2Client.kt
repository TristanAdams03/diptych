package com.diptych.app.kh2

import androidx.compose.runtime.Immutable
import com.diptych.app.LoopStatus
import com.diptych.app.StallDetector
import com.diptych.app.kh1.Region
import com.diptych.app.net.ClientMsg
import com.diptych.app.net.ServerMsg
import com.diptych.app.net.encodeClient
import com.diptych.app.service.Kh2GameLink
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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

@Immutable
data class Kh2Ui(
    val connected: Boolean = false,
    val welcome: ServerMsg.Welcome? = null,
    val state: Kh2State? = null,
    val loop: LoopStatus = LoopStatus.SocketDead,
    val rttMs: Long? = null,
    val lastResult: String? = null,
) {
    /** Strips per-frame counters (`seq`, `ms`) so idle 5 Hz state ticks don't recompose steady screens. */
    fun steady(): Kh2Ui = copy(state = state?.steady())
}

interface Kh2Link {
    val events: Flow<ServerMsg>
    fun watch(regions: List<Region>): String?
}

/**
 * WebSocket client for the Diptych KH2 mod runtime (127.0.0.1:7971).
 * Mirrors [com.diptych.app.ttw.TtwClient] lifecycle with zero idle wakeups when disconnected.
 */
class Kh2Client(
    private val url: String = KH2_URL,
    private val clock: () -> Long = System::currentTimeMillis,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build(),
) : Kh2GameLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stall = StallDetector()
    private val nextId = AtomicInteger(0)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    private val _ui = MutableStateFlow(Kh2Ui())
    override val ui: StateFlow<Kh2Ui> = _ui.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val _events = MutableSharedFlow<ServerMsg>(extraBufferCapacity = 64)
    override val events: Flow<ServerMsg> = _events

    @Volatile private var ws: WebSocket? = null
    private val activeSocket = MutableStateFlow<WebSocket?>(null)
    @Volatile private var pending: WebSocket? = null
    @Volatile private var stopped = false
    private var job: Job? = null
    private val pendingCmds = ConcurrentHashMap<String, String>()
    private val loopLock = Any()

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

    fun command(name: String, args: JsonObject = JsonObject(emptyMap())): String? {
        val socket = ws ?: run { log("command $name: not connected"); return null }
        val id = "c${nextId.incrementAndGet()}"
        pendingCmds[id] = name
        socket.send(encodeClient(ClientMsg.Command(id, name, args)))
        log("-> $id $name")
        return id
    }

    override fun watch(regions: List<Region>): String? {
        val arr = JsonArray(regions.map { r ->
            buildJsonObject {
                put("offset", r.offset)
                put("length", r.length)
            }
        })
        return command(CMD_KH2_WATCH, buildJsonObject { put("regions", arr) })
    }

    fun fetchModLog(): String? = command(CMD_KH2_LOG)

    fun probe(offset: Long, length: Int): String? =
        command(CMD_KH2_PROBE, buildJsonObject { put("offset", offset); put("length", length) })

    private suspend fun connectLoop() {
        var backoff = BACKOFF_START_MS
        var quiet = false
        while (scope.isActive) {
            val closed = CompletableDeferred<Unit>()
            var opened = false
            if (!quiet) log("connecting $url")
            val request = Request.Builder().url(url).build()
            val socket = http.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (stopped) {
                        webSocket.cancel()
                        return
                    }
                    opened = true
                    val now = clock()
                    stall.reset(now)
                    ws = webSocket
                    activeSocket.value = webSocket
                    webSocket.send(encodeClient(ClientMsg.Hello(CLIENT_NAME)))
                    webSocket.send(encodeClient(ClientMsg.Subscribe(listOf(KH2_TOPIC), RATE_HZ)))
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
                        log(
                            "failure: ${t.javaClass.simpleName}: ${t.message}" +
                                (response?.let { " (HTTP ${it.code})" } ?: ""),
                        )
                    }
                    closed.complete(Unit)
                }
            })
            pending = socket
            if (stopped) socket.cancel()
            closed.await()
            if (pending === socket) pending = null
            if (ws === socket) {
                ws = null
                activeSocket.value = null
            }
            updateUiWithLoop(LoopStatus.SocketDead) { it.copy(connected = false) }
            pendingCmds.clear()
            if (opened) {
                _events.emit(ServerMsg.Disconnected)
                backoff = BACKOFF_START_MS
                quiet = false
            } else {
                if (!quiet) log("no mod on $url yet; retrying quietly")
                quiet = true
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(BACKOFF_CAP_MS)
        }
    }

    internal fun handle(text: String) {
        val now = clock()
        when (val m = parseKh2(text)) {
            is Kh2Msg.Welcome -> {
                val w = m.welcome
                _ui.update { it.copy(welcome = w) }
                if (!_events.tryEmit(w)) log("events buffer full: welcome dropped")
                log("welcome plugin=${w.plugin} game=${w.gameId} build=${w.gameBuild} supported=${w.supported}")
            }
            is Kh2Msg.State -> {
                if (m.topic != KH2_TOPIC) {
                    log("<- state for unexpected topic ${m.topic}")
                    return
                }
                stall.onState(now)
                updateUiWithLoop(stall.status(now)) { it.copy(state = m.data) }
            }
            is Kh2Msg.Pong -> {
                stall.onPong(now)
                val rtt = (now - m.t).takeIf { d -> d >= 0 }
                updateUiWithLoop(stall.status(now)) { it.copy(rttMs = rtt) }
            }
            is Kh2Msg.Result -> {
                val r = m.result
                val id = r.id.ifEmpty { "(no id)" }
                val cmdName = pendingCmds.remove(r.id)
                val line = "$id " + if (r.ok) "ok ${r.data ?: ""}".trimEnd() else "FAIL ${r.error ?: "(no error string)"}"
                if (cmdName == CMD_KH2_LOG && r.ok) {
                    val lines = runCatching {
                        r.data?.get("lines")?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    }.getOrNull()
                    if (lines != null) {
                        log("<- $id kh2.log (${lines.size} lines):")
                        lines.forEach { log("  mod: $it") }
                    }
                    _ui.update { it.copy(lastResult = "kh2.log ok (${lines?.size ?: 0} lines)") }
                } else {
                    _ui.update { it.copy(lastResult = line) }
                    log("<- $line")
                }
            }
            is Kh2Msg.Error -> log("<- error: ${m.message}")
            is Kh2Msg.Unknown -> log("<- unknown ${m.type}: ${m.raw.take(120)}")
        }
    }

    private fun updateUiWithLoop(loop: LoopStatus, update: (Kh2Ui) -> Kh2Ui) {
        synchronized(loopLock) {
            _ui.update { cur ->
                val next = update(cur)
                val finalLoop = if (cur.loop == LoopStatus.SocketDead && loop != LoopStatus.SocketDead && !next.connected) {
                    cur.loop
                } else {
                    loop
                }
                next.copy(loop = finalLoop)
            }
        }
    }

    private suspend fun pingLoop() {
        while (scope.isActive) {
            val socket = activeSocket.filterNotNull().first()
            socket.send(encodeClient(ClientMsg.Ping(clock())))
            delay(PING_EVERY_MS)
        }
    }

    private suspend fun statusLoop() {
        while (scope.isActive) {
            activeSocket.filterNotNull().first()
            delay(STATUS_POLL_MS)
            if (ws != null) {
                val s = stall.status(clock())
                if (s != _ui.value.loop) updateUiWithLoop(s) { it }
            }
        }
    }

    private companion object {
        const val CLIENT_NAME = "diptych-android/0.7.0"
        const val RATE_HZ = 5
        const val PING_EVERY_MS = 1000L
        const val STATUS_POLL_MS = 500L
        const val BACKOFF_START_MS = 500L
        const val BACKOFF_CAP_MS = 3000L
        const val LOG_LINES = 50
    }
}
