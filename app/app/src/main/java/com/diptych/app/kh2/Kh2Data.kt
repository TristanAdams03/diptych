package com.diptych.app.kh2

import android.content.res.AssetManager
import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream

@Immutable
@Serializable
data class Kh2RoomDef(
    val id: Int,
    val code: String = "",
    val name: String,
    val col: Int = 0,
    val row: Int = 0,
    val primary: Boolean = true,
    val aliasOf: Int? = null,
)

@Immutable
@Serializable
data class Kh2ChestDef(
    val id: String,
    val room: Int,
    val name: String,
    val saveOffset: Int,
    val bit: Int,
)

@Immutable
@Serializable
data class Kh2WorldDef(
    val id: Int,
    val code: String,
    val name: String,
    val rooms: List<Kh2RoomDef> = emptyList(),
    val edges: List<List<Int>> = emptyList(),
    val chests: List<Kh2ChestDef> = emptyList(),
)

@Serializable
data class Kh2WorldsFile(
    val version: Int = 1,
    val chestWatchStart: Int = 0x23A0,
    val chestWatchLength: Int = 0x40,
    val worlds: List<Kh2WorldDef> = emptyList(),
)

/**
 * Static KH2 world/room/chest metadata with O(1) lookup tables.
 */
class Kh2Data(worldsFile: Kh2WorldsFile) {
    val chestWatchStart: Int = worldsFile.chestWatchStart
    val chestWatchLength: Int = worldsFile.chestWatchLength
    val worlds: List<Kh2WorldDef> = worldsFile.worlds
    val chestBearingWorlds: List<Kh2WorldDef> = worlds.filter { it.chests.isNotEmpty() }

    private val worldsById: Map<Int, Kh2WorldDef> = worlds.associateBy { it.id }
    private val roomsByWorld: Map<Int, Map<Int, Kh2RoomDef>> = worlds.associate { w ->
        w.id to w.rooms.associateBy { it.id }
    }
    private val primaryRoomsByWorld: Map<Int, List<Kh2RoomDef>> = worlds.associate { w ->
        w.id to w.rooms.filter { it.primary }
    }
    private val chestsByRoomByWorld: Map<Int, Map<Int, List<Kh2ChestDef>>> = worlds.associate { w ->
        w.id to w.chests.groupBy { it.room }
    }

    fun world(id: Int?): Kh2WorldDef? = if (id == null) null else worldsById[id]

    fun room(worldId: Int?, roomId: Int?): Kh2RoomDef? =
        if (worldId == null || roomId == null) null else roomsByWorld[worldId]?.get(roomId)

    /** Resolves cutscene/boss duplicate rooms back to their primary map cell id. */
    fun primaryRoomId(worldId: Int?, roomId: Int?): Int? {
        val r = room(worldId, roomId) ?: return null
        return if (r.primary) r.id else r.aliasOf
    }

    fun primaryRooms(worldId: Int): List<Kh2RoomDef> = primaryRoomsByWorld[worldId] ?: emptyList()

    fun chestsInRoom(worldId: Int, roomId: Int): List<Kh2ChestDef> =
        chestsByRoomByWorld[worldId]?.get(roomId) ?: emptyList()

    companion object {
        const val SYNTH_WATCH_START = 0x360F
        const val SYNTH_WATCH_LENGTH = 163 // 0x360F..0x36B1
        const val BOSS_EARLY_WATCH_START = 0x1CEB
        const val BOSS_EARLY_WATCH_LENGTH = 75 // 0x1CEB..0x1D35
        const val BOSS_LATE_WATCH_START = 0x1ED8
        const val BOSS_LATE_WATCH_LENGTH = 3 // 0x1ED8..0x1EDA
        const val BOSS_BONUS_WATCH_START = 0x3708
        const val BOSS_BONUS_WATCH_LENGTH = 5 // 0x3708..0x370C

        /** Save struct base offset per recognized PC 1.0.0.10 build, or null for unsupported. */
        fun saveBaseForBuild(gameBuild: String): Long? = when (gameBuild) {
            "steam-1.0.0.10" -> 0x09A98B0L
            "egs-1.0.0.10" -> 0x09A9330L
            else -> null
        }

        private val KEYBLADES: Map<Int, String> = mapOf(
            41 to "Kingdom Key",
            42 to "Oathkeeper",
            43 to "Oblivion",
            44 to "Detection Saber",
            45 to "Frontier of Ultima",
            71 to "Antiform Dummy",
            81 to "Kingdom Key W",
            384 to "Struggle Sword",
            480 to "Star Seeker",
            481 to "Hidden Dragon",
            484 to "Hero's Crest",
            485 to "Monochrome",
            486 to "Follow the Wind",
            487 to "Circle of Life",
            488 to "Photon Debugger",
            489 to "Gull Wing",
            490 to "Rumbling Rose",
            491 to "Guardian Soul",
            492 to "Wishing Lamp",
            493 to "Decisive Pumpkin",
            494 to "Sleeping Lion",
            495 to "Sweet Memories",
            496 to "Mysterious Abyss",
            497 to "Fatal Crest",
            498 to "Bond of Flame",
            499 to "Fenrir",
            500 to "Ultima Weapon",
            501 to "Struggle Wand",
            502 to "Struggle Hammer",
            543 to "Two Become One",
            544 to "Winner's Proof",
        )

        fun keybladeName(weaponId: Int?): String? = weaponId?.let { KEYBLADES[it] }

        fun allyName(charId: Int?, worldId: Int?, index: Int): String? = when (charId) {
            null -> "Ally ${index + 1}"
            0 -> "Sora"
            1 -> "Donald"
            2 -> "Goofy"
            3 -> when (worldId) {
                5 -> "Beast"
                6 -> "Auron"
                7 -> "Aladdin"
                8 -> "Mulan"
                10 -> "Simba"
                14 -> "Jack Skellington"
                16 -> "Jack Sparrow"
                17 -> "Tron"
                18 -> "Riku"
                else -> "Guest Ally"
            }
            10 -> "Mickey"
            18, 255 -> null
            else -> "Ally ${index + 1}"
        }

        val SYNTH_DEFS: List<Kh2SynthDef> = listOf(
            Kh2SynthDef("blazing_shard", "Blazing Shard", "Blazing", 0x360F),
            Kh2SynthDef("blazing_stone", "Blazing Stone", "Blazing", 0x3610),
            Kh2SynthDef("blazing_gem", "Blazing Gem", "Blazing", 0x3611),
            Kh2SynthDef("blazing_crystal", "Blazing Crystal", "Blazing", 0x3612),
            Kh2SynthDef("frost_shard", "Frost Shard", "Frost", 0x364C),
            Kh2SynthDef("frost_stone", "Frost Stone", "Frost", 0x364D),
            Kh2SynthDef("frost_gem", "Frost Gem", "Frost", 0x364E),
            Kh2SynthDef("frost_crystal", "Frost Crystal", "Frost", 0x364F),
            Kh2SynthDef("lightning_shard", "Lightning Shard", "Lightning", 0x3617),
            Kh2SynthDef("lightning_stone", "Lightning Stone", "Lightning", 0x3618),
            Kh2SynthDef("lightning_gem", "Lightning Gem", "Lightning", 0x3619),
            Kh2SynthDef("lightning_crystal", "Lightning Crystal", "Lightning", 0x361A),
            Kh2SynthDef("lucid_shard", "Lucid Shard", "Lucid", 0x361F),
            Kh2SynthDef("lucid_stone", "Lucid Stone", "Lucid", 0x3620),
            Kh2SynthDef("lucid_gem", "Lucid Gem", "Lucid", 0x3621),
            Kh2SynthDef("lucid_crystal", "Lucid Crystal", "Lucid", 0x3622),
            Kh2SynthDef("power_shard", "Power Shard", "Power", 0x361B),
            Kh2SynthDef("power_stone", "Power Stone", "Power", 0x361C),
            Kh2SynthDef("power_gem", "Power Gem", "Power", 0x361D),
            Kh2SynthDef("power_crystal", "Power Crystal", "Power", 0x361E),
            Kh2SynthDef("dark_shard", "Dark Shard", "Dark", 0x366A),
            Kh2SynthDef("dark_stone", "Dark Stone", "Dark", 0x366B),
            Kh2SynthDef("dark_gem", "Dark Gem", "Dark", 0x366C),
            Kh2SynthDef("dark_crystal", "Dark Crystal", "Dark", 0x366D),
            Kh2SynthDef("dense_shard", "Dense Shard", "Dense", 0x3623),
            Kh2SynthDef("dense_stone", "Dense Stone", "Dense", 0x3624),
            Kh2SynthDef("dense_gem", "Dense Gem", "Dense", 0x3625),
            Kh2SynthDef("dense_crystal", "Dense Crystal", "Dense", 0x3626),
            Kh2SynthDef("twilight_shard", "Twilight Shard", "Twilight", 0x3627),
            Kh2SynthDef("twilight_stone", "Twilight Stone", "Twilight", 0x3628),
            Kh2SynthDef("twilight_gem", "Twilight Gem", "Twilight", 0x3629),
            Kh2SynthDef("twilight_crystal", "Twilight Crystal", "Twilight", 0x362A),
            Kh2SynthDef("mythril_shard", "Mythril Shard", "Mythril", 0x362B),
            Kh2SynthDef("mythril_stone", "Mythril Stone", "Mythril", 0x362C),
            Kh2SynthDef("mythril_gem", "Mythril Gem", "Mythril", 0x362D),
            Kh2SynthDef("mythril_crystal", "Mythril Crystal", "Mythril", 0x362E),
            Kh2SynthDef("bright_shard", "Bright Shard", "Bright", 0x362F),
            Kh2SynthDef("bright_stone", "Bright Stone", "Bright", 0x3630),
            Kh2SynthDef("bright_gem", "Bright Gem", "Bright", 0x3631),
            Kh2SynthDef("bright_crystal", "Bright Crystal", "Bright", 0x3632),
            Kh2SynthDef("energy_shard", "Energy Shard", "Energy", 0x3633),
            Kh2SynthDef("energy_stone", "Energy Stone", "Energy", 0x3634),
            Kh2SynthDef("energy_gem", "Energy Gem", "Energy", 0x3635),
            Kh2SynthDef("energy_crystal", "Energy Crystal", "Energy", 0x3636),
            Kh2SynthDef("serenity_shard", "Serenity Shard", "Serenity", 0x3637),
            Kh2SynthDef("serenity_stone", "Serenity Stone", "Serenity", 0x3638),
            Kh2SynthDef("serenity_gem", "Serenity Gem", "Serenity", 0x3639),
            Kh2SynthDef("serenity_crystal", "Serenity Crystal", "Serenity", 0x363A),
            Kh2SynthDef("remembrance_shard", "Remembrance Shard", "Remembrance", 0x36A8),
            Kh2SynthDef("remembrance_stone", "Remembrance Stone", "Remembrance", 0x36A9),
            Kh2SynthDef("remembrance_gem", "Remembrance Gem", "Remembrance", 0x36AA),
            Kh2SynthDef("remembrance_crystal", "Remembrance Crystal", "Remembrance", 0x36AB),
            Kh2SynthDef("tranquility_shard", "Tranquility Shard", "Tranquility", 0x36AC),
            Kh2SynthDef("tranquility_stone", "Tranquility Stone", "Tranquility", 0x36AD),
            Kh2SynthDef("tranquility_gem", "Tranquility Gem", "Tranquility", 0x36AE),
            Kh2SynthDef("tranquility_crystal", "Tranquility Crystal", "Tranquility", 0x36AF),
            Kh2SynthDef("orichalcum", "Orichalcum", "Rare", 0x364B),
            Kh2SynthDef("orichalcum_plus", "Orichalcum+", "Rare", 0x363B),
            Kh2SynthDef("lost_illusion", "Lost Illusion", "Rare", 0x36B0),
            Kh2SynthDef("manifest_illusion", "Manifest Illusion", "Rare", 0x36B1),
        )

        val ENDGAME_DEFS: List<Kh2EndgameDef> = listOf(
            Kh2EndgameDef("sephiroth", "Sephiroth", "Superboss", 0x3708, 3),
            Kh2EndgameDef("lingering_will", "Lingering Will", "Superboss", 0x370C, 6),
            Kh2EndgameDef("final_xemnas", "Final Xemnas", "Superboss", 0x1ED8, 1),
            Kh2EndgameDef("mushroom_xiii", "Mushroom XIII", "Superboss", 0x1D27, 5),
            Kh2EndgameDef("data_xemnas", "Data Xemnas", "Data Org XIII", 0x1EDA, 2),
            Kh2EndgameDef("data_xigbar", "Data Xigbar", "Data Org XIII", 0x1ED9, 7),
            Kh2EndgameDef("data_xaldin", "Data Xaldin", "Data Org XIII", 0x1D34, 7),
            Kh2EndgameDef("data_saix", "Data Saix", "Data Org XIII", 0x1EDA, 0),
            Kh2EndgameDef("data_axel", "Data Axel", "Data Org XIII", 0x1CEB, 4),
            Kh2EndgameDef("data_demyx", "Data Demyx", "Data Org XIII", 0x1D26, 5),
            Kh2EndgameDef("data_luxord", "Data Luxord", "Data Org XIII", 0x1EDA, 1),
            Kh2EndgameDef("data_roxas", "Data Roxas", "Data Org XIII", 0x1ED9, 6),
            Kh2EndgameDef("as_vexen", "Vexen (AS / Data)", "Absent Silhouette", 0x370C, 0),
            Kh2EndgameDef("as_lexaeus", "Lexaeus (AS / Data)", "Absent Silhouette", 0x370C, 1),
            Kh2EndgameDef("as_zexion", "Zexion (AS / Data)", "Absent Silhouette", 0x370C, 2),
            Kh2EndgameDef("as_marluxia", "Marluxia (AS / Data)", "Absent Silhouette", 0x370C, 3),
            Kh2EndgameDef("as_larxene", "Larxene (AS / Data)", "Absent Silhouette", 0x370C, 4),
            Kh2EndgameDef("story_roxas", "Roxas (TWTNW)", "Story Boss", 0x370C, 5),
        )
    }
}

@Immutable
data class Kh2SynthDef(
    val id: String,
    val name: String,
    val family: String,
    val saveOffset: Int,
)

@Immutable
data class Kh2EndgameDef(
    val id: String,
    val name: String,
    val category: String,
    val saveOffset: Int,
    val bit: Int,
)

private val assetsJson = Json { ignoreUnknownKeys = true }

fun loadKh2Data(worldsStream: InputStream): Kh2Data = Kh2Data(
    worldsFile = assetsJson.decodeFromString(Kh2WorldsFile.serializer(), worldsStream.bufferedReader().readText()),
)

fun loadKh2Data(assets: AssetManager): Kh2Data = assets.open("kh2/worlds.json").use(::loadKh2Data)
