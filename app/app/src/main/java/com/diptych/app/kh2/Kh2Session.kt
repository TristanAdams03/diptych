package com.diptych.app.kh2

import androidx.compose.runtime.Immutable
import com.diptych.app.kh1.Region
import com.diptych.app.kh1.hexBytes
import com.diptych.app.net.RegionHex
import com.diptych.app.net.ServerMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Immutable
data class Kh2ChestView(
    val id: String,
    val roomId: Int,
    val roomName: String,
    val name: String,
    val opened: Boolean?,
)

@Immutable
data class Kh2RoomView(
    val id: Int,
    val code: String,
    val name: String,
    val col: Int,
    val row: Int,
    val current: Boolean,
    val chestsTotal: Int,
    val chestsOpened: Int,
)

@Immutable
data class Kh2WorldChestGroup(
    val worldId: Int,
    val worldCode: String,
    val worldName: String,
    val total: Int,
    val opened: Int,
    val chests: List<Kh2ChestView>,
)

@Immutable
data class Kh2MapView(
    val worldId: Int?,
    val worldCode: String,
    val worldName: String,
    val roomId: Int?,
    val primaryRoomId: Int?,
    val roomName: String,
    val doorId: Int?,
    val saveReady: Boolean,
    val inCutscene: Boolean,
    val battleType: Int,
    val pauseMenu: Int,
    val openMenu: Int,
    val loading: Boolean,
    val sora: Kh2SoraState?,
    val allies: List<Kh2AllyState>,
    val forms: Kh2FormsState?,
    val proofs: Kh2ProofsState?,
    val rooms: List<Kh2RoomView>,
    val edges: List<Pair<Int, Int>>,
    val currentWorldChests: List<Kh2ChestView>,
    val worldChestGroups: List<Kh2WorldChestGroup>,
)

/**
 * Pure builder turning [Kh2State] + chest-flag bytes into an immutable [Kh2MapView].
 */
fun buildKh2MapView(
    data: Kh2Data,
    state: Kh2State,
    saveBase: Long? = null,
): Kh2MapView {
    val chestBytes = resolveChestBytes(data, state.regions, saveBase)
    val world = data.world(state.worldId)
    val rawRoom = data.room(state.worldId, state.roomId)
    val primaryRoomId = data.primaryRoomId(state.worldId, state.roomId)

    val worldGroups = data.chestBearingWorlds.map { w ->
        val roomNames = w.rooms.associate { it.id to it.name }
        var openedCount = 0
        val chestViews = w.chests.map { c ->
            val op = isChestOpened(data, chestBytes, c)
            if (op == true) openedCount++
            Kh2ChestView(
                id = c.id,
                roomId = c.room,
                roomName = roomNames[c.room] ?: "Room ${c.room}",
                name = c.name,
                opened = op,
            )
        }
        Kh2WorldChestGroup(
            worldId = w.id,
            worldCode = w.code,
            worldName = w.name,
            total = chestViews.size,
            opened = openedCount,
            chests = chestViews,
        )
    }

    val currentGroup = world?.let { w -> worldGroups.firstOrNull { it.worldId == w.id } }
    val chestsByRoom = currentGroup?.chests?.groupBy { it.roomId }.orEmpty()

    val rooms = if (world != null) {
        data.primaryRooms(world.id).map { r ->
            val rc = chestsByRoom[r.id].orEmpty()
            Kh2RoomView(
                id = r.id,
                code = r.code,
                name = r.name,
                col = r.col,
                row = r.row,
                current = r.id == primaryRoomId,
                chestsTotal = rc.size,
                chestsOpened = rc.count { it.opened == true },
            )
        }
    } else {
        emptyList()
    }

    val edges = world?.edges?.mapNotNull { e ->
        if (e.size >= 2) e[0] to e[1] else null
    }.orEmpty()

    return Kh2MapView(
        worldId = state.worldId,
        worldCode = world?.code ?: "",
        worldName = world?.name ?: (state.worldId?.let { "World $it" } ?: "Not in world"),
        roomId = state.roomId,
        primaryRoomId = primaryRoomId,
        roomName = rawRoom?.name ?: (state.roomId?.let { "Room $it" } ?: ""),
        doorId = state.doorId,
        saveReady = state.saveReady == true,
        inCutscene = state.inCutscene == true,
        battleType = state.battleType ?: 0,
        pauseMenu = state.pauseMenu ?: 0,
        openMenu = state.openMenu ?: 0xFF,
        loading = state.loading == true,
        sora = state.sora,
        allies = state.allies.orEmpty(),
        forms = state.forms,
        proofs = state.proofs,
        rooms = rooms,
        edges = edges,
        currentWorldChests = currentGroup?.chests.orEmpty(),
        worldChestGroups = worldGroups,
    )
}

private fun resolveChestBytes(data: Kh2Data, regions: List<RegionHex>?, saveBase: Long?): ByteArray? {
    if (regions.isNullOrEmpty()) return null
    val expectedOffset = saveBase?.let { it + data.chestWatchStart }
    val region = if (expectedOffset != null) {
        regions.firstOrNull { it.offset == expectedOffset }
    } else {
        regions.firstOrNull { (it.hex?.length ?: 0) >= data.chestWatchLength * 2 }
    } ?: return null
    val hex = region.hex ?: return null
    return hexBytes(hex)
}

private fun isChestOpened(data: Kh2Data, chestBytes: ByteArray?, chest: Kh2ChestDef): Boolean? {
    if (chestBytes == null) return null
    val idx = chest.saveOffset - data.chestWatchStart
    if (idx < 0 || idx >= chestBytes.size) return null
    val v = chestBytes[idx].toInt() and 0xFF
    return ((v ushr chest.bit) and 1) != 0
}

/**
 * Manages the KH2 chest `kh2.watch` region when connected to a supported build and builds [Kh2MapView]
 * only when steady fields or chest bytes actually change.
 */
class Kh2Session(
    private val link: Kh2Link,
    private val uiFlow: StateFlow<Kh2Ui>,
    private val data: Kh2Data,
    scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    private val _view = MutableStateFlow<Kh2MapView?>(null)
    val view: StateFlow<Kh2MapView?> = _view.asStateFlow()

    @Volatile private var activeSaveBase: Long? = null
    private val saveBaseFlow = MutableStateFlow<Long?>(null)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            link.events.collect { msg ->
                when (msg) {
                    is ServerMsg.Welcome -> {
                        val sb = if (msg.supported) Kh2Data.saveBaseForBuild(msg.gameBuild) else null
                        activeSaveBase = sb
                        saveBaseFlow.value = sb
                        if (sb != null) {
                            val regions = listOf(Region(sb + data.chestWatchStart, data.chestWatchLength))
                            link.watch(regions)
                            log("kh2 watch chests at +0x${(sb + data.chestWatchStart).toString(16)} (${data.chestWatchLength}B)")
                        } else {
                            link.watch(emptyList())
                        }
                    }
                    ServerMsg.Disconnected -> {
                        activeSaveBase = null
                        saveBaseFlow.value = null
                    }
                    else -> Unit
                }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            uiFlow
                .map { it.state?.steady() }
                .distinctUntilChanged()
                .combine(saveBaseFlow) { state, sb -> state to sb }
                .collect { (state, sb) ->
                    if (state != null) {
                        _view.value = buildKh2MapView(data, state, sb)
                    }
                }
        }
    }
}
