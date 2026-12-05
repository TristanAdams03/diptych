package com.diptych.app.kh2

import androidx.compose.runtime.Immutable
import com.diptych.app.net.RegionHex
import com.diptych.app.net.ServerMsg
import com.diptych.app.net.protocolJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Catalog id of Kingdom Hearts II Final Mix. */
const val KH2_ID = "kh2"
const val KH2_PORT = 7971
const val KH2_URL = "ws://127.0.0.1:$KH2_PORT"
const val KH2_TOPIC = "kh2.spike"

const val CMD_KH2_PROBE = "kh2.probe"
const val CMD_KH2_WATCH = "kh2.watch"
const val CMD_KH2_LOG = "kh2.log"

@Immutable
@Serializable
data class Kh2SoraState(
    val hp: Int? = null,
    val maxHp: Int? = null,
    val mp: Int? = null,
    val maxMp: Int? = null,
    val driveCharge: Int? = null,
    val drive: Int? = null,
    val maxDrive: Int? = null,
    val level: Int? = null,
    val weaponId: Int? = null,
)

@Immutable
@Serializable
data class Kh2AllyState(
    val hp: Int? = null,
    val maxHp: Int? = null,
    val mp: Int? = null,
    val maxMp: Int? = null,
    val charId: Int? = null,
)

@Immutable
@Serializable
data class Kh2MagicState(
    val fire: Int? = null,
    val blizzard: Int? = null,
    val thunder: Int? = null,
    val cure: Int? = null,
    val magnet: Int? = null,
    val reflect: Int? = null,
)

@Immutable
@Serializable
data class Kh2SummonsState(
    val stitch: Boolean? = null,
    val chickenLittle: Boolean? = null,
    val genie: Boolean? = null,
    val peterPan: Boolean? = null,
)

@Immutable
@Serializable
data class Kh2FormState(
    val unlocked: Boolean? = null,
    val level: Int? = null,
)

@Immutable
@Serializable
data class Kh2FormsState(
    val valor: Kh2FormState = Kh2FormState(),
    val wisdom: Kh2FormState = Kh2FormState(),
    val limit: Kh2FormState = Kh2FormState(),
    val master: Kh2FormState = Kh2FormState(),
    val final: Kh2FormState = Kh2FormState(),
)

@Immutable
@Serializable
data class Kh2ProofsState(
    val connection: Int? = null,
    val nonexistence: Int? = null,
    val peace: Int? = null,
) {
    val count: Int
        get() = listOf(connection, nonexistence, peace).count { (it ?: 0) > 0 }
}

@Immutable
@Serializable
data class Kh2State(
    val seq: Long = 0L,
    val ms: Long = 0L,
    val worldId: Int? = null,
    val roomId: Int? = null,
    val doorId: Int? = null,
    val saveReady: Boolean? = null,
    val inCutscene: Boolean? = null,
    val battleType: Int? = null,
    val pauseMenu: Int? = null,
    val openMenu: Int? = null,
    val loading: Boolean? = null,
    val munny: Int? = null,
    val tornPages: Int? = null,
    val sora: Kh2SoraState? = null,
    val allies: List<Kh2AllyState>? = null,
    val forms: Kh2FormsState? = null,
    val magic: Kh2MagicState? = null,
    val summons: Kh2SummonsState? = null,
    val reportsMask: Int? = null,
    val proofs: Kh2ProofsState? = null,
    val regions: List<RegionHex>? = null,
) {
    /** Strips per-frame counters (`seq`, `ms`) so stationary 5 Hz frames compare equal. */
    fun steady(): Kh2State = copy(seq = 0L, ms = 0L)
}

sealed interface Kh2Msg {
    data class Welcome(val welcome: ServerMsg.Welcome) : Kh2Msg
    data class State(val topic: String, val data: Kh2State) : Kh2Msg
    data class Result(val result: ServerMsg.Result) : Kh2Msg
    data class Pong(val t: Long) : Kh2Msg
    data class Error(val message: String) : Kh2Msg
    data class Unknown(val type: String?, val raw: String) : Kh2Msg
}

@Serializable
private data class WireKh2State(val topic: String, val data: Kh2State)

fun parseKh2(text: String): Kh2Msg {
    val obj = try {
        protocolJson.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: return Kh2Msg.Unknown(null, text)
    val type = try {
        obj["type"]?.jsonPrimitive?.contentOrNull
    } catch (_: IllegalArgumentException) {
        null
    }
    return try {
        when (type) {
            "welcome" -> Kh2Msg.Welcome(protocolJson.decodeFromJsonElement(ServerMsg.Welcome.serializer(), obj))
            "state" -> {
                val st = protocolJson.decodeFromJsonElement(WireKh2State.serializer(), obj)
                Kh2Msg.State(st.topic, st.data)
            }
            "result" -> Kh2Msg.Result(protocolJson.decodeFromJsonElement(ServerMsg.Result.serializer(), obj))
            "pong" -> Kh2Msg.Pong(protocolJson.decodeFromJsonElement(ServerMsg.Pong.serializer(), obj).t)
            "error" -> Kh2Msg.Error(protocolJson.decodeFromJsonElement(ServerMsg.Error.serializer(), obj).message)
            else -> Kh2Msg.Unknown(type, text)
        }
    } catch (_: SerializationException) {
        Kh2Msg.Unknown(type, text)
    } catch (_: IllegalArgumentException) {
        Kh2Msg.Unknown(type, text)
    }
}
