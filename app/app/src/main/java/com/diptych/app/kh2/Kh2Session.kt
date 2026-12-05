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
data class Kh2AllyView(
    val name: String,
    val hp: Int?,
    val maxHp: Int?,
    val mp: Int?,
    val maxMp: Int?,
)

@Immutable
data class Kh2SynthView(
    val id: String,
    val name: String,
    val family: String,
    val count: Int?,
)

@Immutable
data class Kh2EndgameView(
    val id: String,
    val name: String,
    val category: String,
    val defeated: Boolean?,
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
    val munny: Int?,
    val tornPages: Int?,
    val sora: Kh2SoraState?,
    val weaponName: String?,
    val allies: List<Kh2AllyState>,
    val allyViews: List<Kh2AllyView>,
    val forms: Kh2FormsState?,
    val magic: Kh2MagicState?,
    val summons: Kh2SummonsState?,
    val reportsMask: Int?,
    val proofs: Kh2ProofsState?,
    val rooms: List<Kh2RoomView>,
    val edges: List<Pair<Int, Int>>,
    val currentWorldChests: List<Kh2ChestView>,
    val worldChestGroups: List<Kh2WorldChestGroup>,
    val synthMaterials: List<Kh2SynthView>,
    val endgameChecks: List<Kh2EndgameView>,
)

/**
 * Pure builder turning [Kh2State] + chest-flag bytes into an immutable [Kh2MapView].
 */
fun buildKh2MapView(
    data: Kh2Data,
    state: Kh2State,
    saveBase: Long? = null,
): Kh2MapView {
    val chestBytes = resolveSpanBytes(state.regions, saveBase, data.chestWatchStart, data.chestWatchLength, fallbackToFirst = true)
    val synthBytes = resolveSpanBytes(state.regions, saveBase, Kh2Data.SYNTH_WATCH_START, Kh2Data.SYNTH_WATCH_LENGTH)
    val bossEarlyBytes = resolveSpanBytes(state.regions, saveBase, Kh2Data.BOSS_EARLY_WATCH_START, Kh2Data.BOSS_EARLY_WATCH_LENGTH)
    val bossLateBytes = resolveSpanBytes(state.regions, saveBase, Kh2Data.BOSS_LATE_WATCH_START, Kh2Data.BOSS_LATE_WATCH_LENGTH)
    val bossBonusBytes = resolveSpanBytes(state.regions, saveBase, Kh2Data.BOSS_BONUS_WATCH_START, Kh2Data.BOSS_BONUS_WATCH_LENGTH)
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

    val allyViews = state.allies.orEmpty().mapIndexedNotNull { idx, a ->
        val name = Kh2Data.allyName(a.charId, state.worldId, idx) ?: return@mapIndexedNotNull null
        Kh2AllyView(name = name, hp = a.hp, maxHp = a.maxHp, mp = a.mp, maxMp = a.maxMp)
    }

    val synthMaterials = Kh2Data.SYNTH_DEFS.map { s ->
        val idx = s.saveOffset - Kh2Data.SYNTH_WATCH_START
        val count = if (synthBytes != null && idx in synthBytes.indices) synthBytes[idx].toInt() and 0xFF else null
        Kh2SynthView(id = s.id, name = s.name, family = s.family, count = count)
    }

    val endgameChecks = Kh2Data.ENDGAME_DEFS.map { b ->
        val defeated = when {
            b.saveOffset in Kh2Data.BOSS_EARLY_WATCH_START until (Kh2Data.BOSS_EARLY_WATCH_START + Kh2Data.BOSS_EARLY_WATCH_LENGTH) ->
                readWatchBit(bossEarlyBytes, Kh2Data.BOSS_EARLY_WATCH_START, b.saveOffset, b.bit)
            b.saveOffset in Kh2Data.BOSS_LATE_WATCH_START until (Kh2Data.BOSS_LATE_WATCH_START + Kh2Data.BOSS_LATE_WATCH_LENGTH) ->
                readWatchBit(bossLateBytes, Kh2Data.BOSS_LATE_WATCH_START, b.saveOffset, b.bit)
            b.saveOffset in Kh2Data.BOSS_BONUS_WATCH_START until (Kh2Data.BOSS_BONUS_WATCH_START + Kh2Data.BOSS_BONUS_WATCH_LENGTH) ->
                readWatchBit(bossBonusBytes, Kh2Data.BOSS_BONUS_WATCH_START, b.saveOffset, b.bit)
            else -> null
        }
        Kh2EndgameView(id = b.id, name = b.name, category = b.category, defeated = defeated)
    }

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
        munny = state.munny,
        tornPages = state.tornPages,
        sora = state.sora,
        weaponName = Kh2Data.keybladeName(state.sora?.weaponId),
        allies = state.allies.orEmpty(),
        allyViews = allyViews,
        forms = state.forms,
        magic = state.magic,
        summons = state.summons,
        reportsMask = state.reportsMask,
        proofs = state.proofs,
        rooms = rooms,
        edges = edges,
        currentWorldChests = currentGroup?.chests.orEmpty(),
        worldChestGroups = worldGroups,
        synthMaterials = synthMaterials,
        endgameChecks = endgameChecks,
    )
}

private fun resolveSpanBytes(
    regions: List<RegionHex>?,
    saveBase: Long?,
    startOffset: Int,
    expectedLength: Int,
    fallbackToFirst: Boolean = false,
): ByteArray? {
    if (regions.isNullOrEmpty()) return null
    val expectedOffset = saveBase?.let { it + startOffset }
    val region = (if (expectedOffset != null) {
        regions.firstOrNull { it.offset == expectedOffset }
    } else if (fallbackToFirst) {
        regions.firstOrNull { (it.hex?.length ?: 0) >= expectedLength * 2 }
    } else {
        null
    }) ?: return null
    val hex = region.hex ?: return null
    return hexBytes(hex)
}

private fun readWatchBit(bytes: ByteArray?, baseOffset: Int, saveOffset: Int, bit: Int): Boolean? {
    if (bytes == null) return null
    val idx = saveOffset - baseOffset
    if (idx < 0 || idx >= bytes.size) return null
    val v = bytes[idx].toInt() and 0xFF
    return ((v ushr bit) and 1) != 0
}

private fun isChestOpened(data: Kh2Data, chestBytes: ByteArray?, chest: Kh2ChestDef): Boolean? =
    readWatchBit(chestBytes, data.chestWatchStart, chest.saveOffset, chest.bit)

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
                            val regions = listOf(
                                Region(sb + data.chestWatchStart, data.chestWatchLength),
                                Region(sb + Kh2Data.SYNTH_WATCH_START, Kh2Data.SYNTH_WATCH_LENGTH),
                                Region(sb + Kh2Data.BOSS_EARLY_WATCH_START, Kh2Data.BOSS_EARLY_WATCH_LENGTH),
                                Region(sb + Kh2Data.BOSS_LATE_WATCH_START, Kh2Data.BOSS_LATE_WATCH_LENGTH),
                                Region(sb + Kh2Data.BOSS_BONUS_WATCH_START, Kh2Data.BOSS_BONUS_WATCH_LENGTH),
                            )
                            link.watch(regions)
                            log("kh2 watch chests+synth+endgame at +0x${sb.toString(16)} (${regions.sumOf { it.length }}B)")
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
