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
        /** Save struct base offset per recognized PC 1.0.0.10 build, or null for unsupported. */
        fun saveBaseForBuild(gameBuild: String): Long? = when (gameBuild) {
            "steam-1.0.0.10" -> 0x09A98B0L
            "egs-1.0.0.10" -> 0x09A9330L
            else -> null
        }
    }
}

private val assetsJson = Json { ignoreUnknownKeys = true }

fun loadKh2Data(worldsStream: InputStream): Kh2Data = Kh2Data(
    worldsFile = assetsJson.decodeFromString(Kh2WorldsFile.serializer(), worldsStream.bufferedReader().readText()),
)

fun loadKh2Data(assets: AssetManager): Kh2Data = assets.open("kh2/worlds.json").use(::loadKh2Data)
