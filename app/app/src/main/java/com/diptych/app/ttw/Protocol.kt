package com.diptych.app.ttw

import androidx.compose.runtime.Immutable
import com.diptych.app.net.ServerMsg
import com.diptych.app.net.protocolJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Catalog id of Tale of Two Wastelands. */
const val TTW_ID = "ttw"

/** The xNVSE plugin's port (protocol/ttw/PROTOCOL.md). KH1's mod is on 7970. */
const val TTW_PORT = 7960
const val TTW_URL = "ws://127.0.0.1:$TTW_PORT"
const val TTW_TOPIC = "spike"
const val CMD_EQUIP = "spike.equipFirstWeapon"
const val CMD_DUMP_WORLD = "spike.dumpWorld"
const val CMD_INVENTORY = "spike.inventory"
const val CMD_EQUIP_ITEM = "spike.equipItem"
const val CMD_CHARACTER = "spike.character"
const val CMD_QUESTS = "spike.quests"
const val CMD_ACTION = "spike.action"

/** `args:{formId}` -> ok `data:{formId, name}`. Plugins without it answer `unknown command`. */
const val CMD_SET_QUEST = "spike.setActiveQuest"

/** Limb condition percentages (0..100). */
@Immutable
@Serializable
data class TtwLimbs(
    val head: Int = 100,
    val torso: Int = 100,
    val lArm: Int = 100,
    val rArm: Int = 100,
    val lLeg: Int = 100,
    val rLeg: Int = 100,
) {
    fun rows(): List<Pair<String, Int>> = listOf(
        "HEAD" to head,
        "TORSO" to torso,
        "L.ARM" to lArm,
        "R.ARM" to rArm,
        "L.LEG" to lLeg,
        "R.LEG" to rLeg,
    )
}

@Immutable
@Serializable
data class TtwInventoryItem(
    val formId: String,
    val name: String,
    val count: Int = 1,
    val equipped: Boolean = false,
    val dt: Double? = null,
    val condition: Double? = null,
    val hotkey: Int? = null,
)

@Immutable
@Serializable
data class TtwInventory(
    val weapons: List<TtwInventoryItem> = emptyList(),
    val armor: List<TtwInventoryItem> = emptyList(),
    val aid: List<TtwInventoryItem> = emptyList(),
    val ammo: List<TtwInventoryItem> = emptyList(),
    val misc: List<TtwInventoryItem> = emptyList(),
    val caps: Int? = null,
)

@Immutable
@Serializable
data class TtwStat(
    val name: String,
    @SerialName("val") val value: Int,
    val base: Int = value,
)

@Immutable
@Serializable
data class TtwPerk(
    val name: String,
    val rank: Int = 1,
    val trait: Boolean = false,
)

@Immutable
@Serializable
data class TtwReputation(
    val name: String,
    val famePct: Double = 0.0,
    val infamyPct: Double = 0.0,
    val standing: String = "Neutral",
)

@Immutable
@Serializable
data class TtwCharacter(
    val special: List<TtwStat> = emptyList(),
    val skills: List<TtwStat> = emptyList(),
    val perks: List<TtwPerk> = emptyList(),
    val reputations: List<TtwReputation> = emptyList(),
)

@Immutable
@Serializable
data class TtwObjective(
    val id: Int = 0,
    val text: String,
    val completed: Boolean = false,
)

@Immutable
@Serializable
data class TtwQuest(
    val formId: String,
    val name: String,
    val active: Boolean = false,
    val completed: Boolean = false,
    val stage: Int = 0,
    val objectives: List<TtwObjective> = emptyList(),
)

@Immutable
@Serializable
data class TtwQuestLog(
    val activeQuestId: String? = null,
    val quests: List<TtwQuest> = emptyList(),
)

@Immutable
@Serializable
data class TtwMapMarker(
    val name: String,
    val type: Int = 0,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val canTravel: Boolean = false,
)

@Immutable
@Serializable
data class TtwWorldDump(
    val worldspace: String? = null,
    val parentWorldspace: String? = null,
    val cell: String? = null,
    val interior: Boolean = false,
    val pos: List<Double> = emptyList(),
    val rotZ: Double? = null,
    val markers: List<TtwMapMarker> = emptyList(),
)

/** The game's HUD colours, each `[r,g,b]`. */
@Immutable
@Serializable
data class TtwColors(
    val hudMain: List<Int>,
    val hudAlt: List<Int>,
    val terminal: List<Int>,
    val pipboy: List<Int>,
    val menu: List<Int>,
) {
    fun named(): List<Pair<String, List<Int>>> =
        listOf("hudMain" to hudMain, "hudAlt" to hudAlt, "terminal" to terminal, "pipboy" to pipboy, "menu" to menu)
}

/** `state` topic `spike` data. Everything after [saveLoaded] is null with no save loaded or when its reader faulted. */
@Immutable
@Serializable
data class TtwState(
    val frame: Long,
    val ms: Long,
    val snapUs: Long? = null,
    val saveLoaded: Boolean,
    val hp: Double? = null,
    val hpMax: Double? = null,
    val ap: Double? = null,
    val apMax: Double? = null,
    val rads: Double? = null,
    val weight: Double? = null,
    val carryMax: Double? = null,
    val level: Int? = null,
    val hardcore: Boolean? = null,
    val h2o: Double? = null,
    val fod: Double? = null,
    val slp: Double? = null,
    val dt: Double? = null,
    val dr: Double? = null,
    val karma: Int? = null,
    val xp: Int? = null,
    val caps: Int? = null,
    val equippedWeapon: String? = null,
    val equippedWeaponCondition: Double? = null,
    val equippedWeaponAmmo: String? = null,
    val equippedWeaponAmmoCount: Int? = null,
    val equippedWeaponClip: Int? = null,
    val activeQuest: String? = null,
    val gameTime: String? = null,
    val limbs: TtwLimbs? = null,
    val bInDCWasteland: Int? = null,
    val bInNVWasteland: Int? = null,
    val worldspace: String? = null,
    val cell: String? = null,
    val interior: Boolean? = null,
    val pos: List<Double>? = null,
    val rotZ: Double? = null,
    val radioStation: String? = null,
    val radioPower: Int? = null,
    val colors: TtwColors? = null,
) {
    /** Clears per-frame telemetry fields (`frame`, `ms`, `snapUs`, `pos`, `rotZ`) so stationary snapshots compare equal. */
    fun steady(): TtwState = copy(frame = 0L, ms = 0L, snapUs = null, pos = null, rotZ = null)
}

/** Plugin -> app frames. The client -> plugin frames are the shared [com.diptych.app.net.ClientMsg]. */
sealed interface TtwMsg {
    @Serializable
    data class Welcome(
        val plugin: String,
        val protocol: Int,
        val game: String,
        val xnvse: String,
        val ttw: Boolean,
        val features: List<String> = emptyList(),
    ) : TtwMsg {
        fun toLink(): ServerMsg.Welcome =
            ServerMsg.Welcome(plugin, protocol, TTW_ID, "$game · xNVSE $xnvse", ttw, features)
    }

    @Serializable
    data class State(val topic: String, val data: TtwState) : TtwMsg

    @Serializable
    data class Result(
        val id: String = "",
        val ok: Boolean,
        val error: String? = null,
        val data: JsonObject? = null,
    ) : TtwMsg

    @Serializable
    data class Pong(val t: Long) : TtwMsg

    @Serializable
    data class Error(val message: String) : TtwMsg

    /** Unknown `type`, or a frame that is not a valid protocol object. */
    data class Unknown(val type: String?, val raw: String) : TtwMsg
}

/** Parse one plugin text frame. Never throws: anything unrecognised becomes [TtwMsg.Unknown]. */
fun parseTtw(text: String): TtwMsg {
    val obj = try {
        protocolJson.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        null
    } ?: return TtwMsg.Unknown(null, text)
    val type = try {
        obj["type"]?.jsonPrimitive?.contentOrNull
    } catch (e: IllegalArgumentException) {
        null
    }
    return try {
        when (type) {
            "welcome" -> protocolJson.decodeFromJsonElement(TtwMsg.Welcome.serializer(), obj)
            "state" -> protocolJson.decodeFromJsonElement(TtwMsg.State.serializer(), obj)
            "result" -> protocolJson.decodeFromJsonElement(TtwMsg.Result.serializer(), obj)
            "pong" -> protocolJson.decodeFromJsonElement(TtwMsg.Pong.serializer(), obj)
            "error" -> protocolJson.decodeFromJsonElement(TtwMsg.Error.serializer(), obj)
            else -> TtwMsg.Unknown(type, text)
        }
    } catch (e: SerializationException) {
        TtwMsg.Unknown(type, text)
    } catch (e: IllegalArgumentException) {
        TtwMsg.Unknown(type, text)
    }
}

/** Decodes `spike.inventory` result data, or returns null on mismatch. */
fun parseTtwInventory(data: JsonObject?): TtwInventory? = decodeTtwObj(TtwInventory.serializer(), data)

/** Decodes `spike.dumpWorld` result data, or returns null on mismatch. */
fun parseTtwWorldDump(data: JsonObject?): TtwWorldDump? = decodeTtwObj(TtwWorldDump.serializer(), data)

/** Decodes `spike.character` result data, or returns null on mismatch. */
fun parseTtwCharacter(data: JsonObject?): TtwCharacter? = decodeTtwObj(TtwCharacter.serializer(), data)

/** Decodes `spike.quests` result data, or returns null on mismatch. */
fun parseTtwQuestLog(data: JsonObject?): TtwQuestLog? = decodeTtwObj(TtwQuestLog.serializer(), data)

private fun <T> decodeTtwObj(serializer: kotlinx.serialization.KSerializer<T>, obj: JsonObject?): T? {
    if (obj == null) return null
    return try {
        protocolJson.decodeFromJsonElement(serializer, obj)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
