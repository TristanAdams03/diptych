package com.diptych.app.kh1

import android.content.res.AssetManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import java.io.InputStream

@Serializable
data class Region(val offset: Long, val length: Int)

@Serializable
data class RoomDef(val id: Int, val name: String, val col: Int, val row: Int)

/** A chest is opened when `(byte >> bit) & 1` (bit) or `byte >= atLeast`; exactly one of the two is set. */
@Serializable
data class Chest(
    val name: String,
    val room: Int,
    val offset: Long,
    val bit: Int? = null,
    val atLeast: Int? = null,
    val contents: String? = null,
    val requirements: List<String> = emptyList(),
) {
    val isTrinity: Boolean
        get() = name.contains("Trinity", ignoreCase = true) || requirements.any { it.contains("Trinity", ignoreCase = true) }
}

@Serializable
data class StoryStep(
    val below: Int,
    val hint: String,
    val nextRoom: Int? = null,
    val lockedRooms: List<Int> = emptyList(),
)

@Serializable
data class StoryDef(
    val offset: Long,
    val steps: List<StoryStep> = emptyList(),
)

@Serializable
data class WorldDef(
    val id: Int,
    val name: String,
    val rooms: List<RoomDef> = emptyList(),
    val edges: List<List<Int>> = emptyList(),
    val chests: List<Chest> = emptyList(),
    val story: StoryDef? = null,
    val watch: List<Region> = emptyList(),
)

@Serializable
data class WorldsFile(val worlds: List<WorldDef>)

@Serializable
data class FieldDef(val at: Int, val width: Int)

@Serializable
data class PartyFields(val hp: FieldDef, val maxHp: FieldDef, val mp: FieldDef, val maxMp: FieldDef)

@Serializable
data class BattleBlock(val offset: Long, val stride: Int, val members: Int, val fields: PartyFields)

@Serializable
data class SlotsDef(val offset: Long, val length: Int, val empty: Int)

@Serializable
data class SoraStatsDef(
    val offset: Long,
    val length: Int,
    val levelAt: Int = 0,
    val apAt: Int = 5,
    val strengthAt: Int = 6,
    val defenseAt: Int = 7,
    val accessoryCountAt: Int = 24,
    val accessoriesAt: Int = 25,
    val accessoriesMax: Int = 8,
    val itemCountAt: Int = 33,
    val itemsAt: Int = 34,
    val itemsMax: Int = 8,
    val weaponAt: Int = 50,
    val magicUnlockAt: Int = 112,
)

@Serializable
data class SpellDef(
    val key: String,
    val bit: Int,
    val mpCost: Int,
    val needsTarget: Boolean = false,
    val tiers: List<String> = emptyList(),
)

@Serializable
data class MagicConfig(
    val levelsOffset: Long,
    val spells: List<SpellDef> = emptyList(),
)

@Serializable
data class ItemDef(
    val id: Int,
    val name: String,
    val needsTarget: Boolean = false,
    val inMenuOnly: Boolean = false,
)

@Serializable
data class InventoryConfig(
    val offset: Long,
    val length: Int,
    val items: List<ItemDef> = emptyList(),
    val weapons: Map<String, String> = emptyMap(),
    val accessories: Map<String, String> = emptyMap(),
)

@Serializable
data class SharedAbilitiesDef(
    val offset: Long,
    val length: Int = 9,
    val names: Map<String, String> = emptyMap(),
)

@Serializable
data class PuppiesDef(
    val offset: Long,
    val length: Int = 13,
    val total: Int = 99,
)

@Serializable
data class TornPagesDef(
    val offset: Long,
    val length: Int = 1,
    val total: Int = 5,
)

@Serializable
data class SynthMaterialDef(
    val id: Int,
    val name: String,
)

@Serializable
data class SynthConfig(
    val offset: Long,
    val length: Int,
    val materials: List<SynthMaterialDef> = emptyList(),
)

/** Sora's three magic shortcuts: one byte per slot, the spell's bit (0..6), or [empty]. */
@Serializable
data class ShortcutsDef(val offset: Long, val length: Int, val empty: Int = 0xFF)

/** The game's A/B swap setting: 0 = A confirms, 1 = B confirms. */
@Serializable
data class SwapDef(val offset: Long, val length: Int = 1)

/**
 * The battle command menu (`0x2852790`..`+0x28`). [typeOffset]'s byte is `0` at the top level, `1` in Magic,
 * `2` in Items, [targetPickerType] (`4`) in the target picker, and [shortcutMenuType] (`5`) while LB holds shortcuts.
 */
@Serializable
data class CommandMenuDef(
    val typeOffset: Long,
    val cursorOffset: Long,
    val partyHoverOffset: Long,
    val itemHoverOffset: Long,
    val length: Int,
    val itemsMenuType: Int? = null,
    val targetPickerType: Int? = null,
    val shortcutMenuType: Int? = null,
)

/** PS2-style masks (protocol/kh1/PROTOCOL.md pressInput table). [confirm]/[cancel] are keyed by the swap byte. */
@Serializable
data class ButtonsDef(
    val shortcutByte: Int = 1,
    val shortcutOpenMask: Int = 0x04,
    val shortcutMasks: List<Int>,
    val faceByte: Int = 1,
    val confirm: Map<String, Int>,
    val cancel: Map<String, Int>,
    val dpadByte: Int = 0,
    val dpadUp: Int = 0x10,
    val dpadDown: Int,
)

@Serializable
data class PartyConfig(
    val battleBlock: BattleBlock,
    val slots: SlotsDef,
    val names: Map<String, String>,
    val soraStats: SoraStatsDef? = null,
    val magic: MagicConfig? = null,
    val inventory: InventoryConfig? = null,
    val sharedAbilities: SharedAbilitiesDef? = null,
    val puppies: PuppiesDef? = null,
    val tornPages: TornPagesDef? = null,
    val synth: SynthConfig? = null,
    val shortcuts: ShortcutsDef? = null,
    val swap: SwapDef? = null,
    val commandMenu: CommandMenuDef? = null,
    val buttons: ButtonsDef? = null,
) {
    /** Bytes read per battle member: up to the end of the last field. */
    @Transient
    val memberSpan: Int = battleBlock.fields.let { listOf(it.hp, it.maxHp, it.mp, it.maxMp) }.maxOf { it.at + it.width }

    @Transient
    private val memberWatch: List<Region> = (0 until battleBlock.members).map {
        Region(battleBlock.offset + it.toLong() * battleBlock.stride, memberSpan)
    }

    /** The slots..inventory span, then the M3 action state: shortcuts, the A/B swap, the command menu. */
    @Transient
    private val tailWatch: List<Region> = run {
        val tailEnd = maxOf(
            slots.offset + slots.length,
            inventory?.let { it.offset + it.length } ?: 0L,
            magic?.let { it.levelsOffset + it.spells.size } ?: 0L,
        )
        listOfNotNull(
            Region(slots.offset, (tailEnd - slots.offset).toInt()),
            shortcuts?.let { Region(it.offset, it.length) },
            swap?.let { Region(it.offset, it.length) },
            commandMenu?.let { Region(it.typeOffset, it.length) },
        )
    }

    /**
     * Party regions that are never dropped: one span per battle member (HP/MP), the slots..inventory span, and the
     * shortcut, swap and command-menu bytes that actions are planned from.
     */
    @Transient
    val essentialWatch: List<Region> = memberWatch + tailWatch

    /** Info-only party regions, lowest priority first: dropped before any chest when the watch is over budget. */
    @Transient
    val extraWatch: List<Region> = run {
        val synthShared = when {
            synth != null && sharedAbilities != null -> {
                val start = minOf(synth.offset, sharedAbilities.offset)
                val end = maxOf(synth.offset + synth.length, sharedAbilities.offset + sharedAbilities.length)
                Region(start, (end - start).toInt())
            }
            synth != null -> Region(synth.offset, synth.length)
            sharedAbilities != null -> Region(sharedAbilities.offset, sharedAbilities.length)
            else -> null
        }
        listOfNotNull(
            soraStats?.let { Region(it.offset, it.length) },
            synthShared,
            tornPages?.let { Region(it.offset, it.length) },
            puppies?.let { Region(it.offset, it.length) },
        )
    }

    /** The essential watch with [kept] (some of [extraWatch]) between the battle members and the rest. */
    internal fun watchWith(kept: List<Region>): List<Region> = memberWatch + kept + tailWatch

    /** The full party watch: battle members, the Sora stats block (Magic & Items, Party stats), slots..inventory, M3 state. */
    @Transient
    val watch: List<Region> = watchWith(extraWatch)

    /** Returns an offset-adjusted copy for Epic Games Store `1.0.0.10` (`+0xA00` across save/battle blocks). */
    fun forBuild(gameBuild: String?): PartyConfig {
        if (gameBuild != EGS_BUILD) return this
        val d = EGS_DATA_DELTA
        return copy(
            battleBlock = battleBlock.copy(offset = battleBlock.offset + d),
            slots = slots.copy(offset = slots.offset + d),
            soraStats = soraStats?.copy(offset = soraStats.offset + d),
            magic = magic?.copy(levelsOffset = magic.levelsOffset + d),
            inventory = inventory?.copy(offset = inventory.offset + d),
            sharedAbilities = sharedAbilities?.copy(offset = sharedAbilities.offset + d),
            puppies = puppies?.copy(offset = puppies.offset + d),
            tornPages = tornPages?.copy(offset = tornPages.offset + d),
            synth = synth?.copy(offset = synth.offset + d),
            shortcuts = shortcuts?.copy(offset = shortcuts.offset + d),
            swap = swap?.copy(offset = EGS_SWAP_OFFSET),
            commandMenu = null,
        )
    }
}

private const val EGS_BUILD = "egs-1.0.0.10"
private const val EGS_DATA_DELTA = 0xA00L
private const val EGS_SWAP_OFFSET = 0x22DB02EL

fun WorldDef.forBuild(gameBuild: String?): WorldDef {
    if (gameBuild != EGS_BUILD) return this
    val d = EGS_DATA_DELTA
    return copy(
        chests = chests.map { it.copy(offset = it.offset + d) },
        story = story?.copy(offset = story.offset + d),
        watch = watch.map { it.copy(offset = it.offset + d) },
    )
}

data class Kh1Data(val worlds: List<WorldDef>, val party: PartyConfig) {
    private val worldsById = worlds.associateBy { it.id }
    fun world(id: Int?): WorldDef? = id?.let(worldsById::get)
}

private val dataJson = Json { ignoreUnknownKeys = true }

/** [open] maps "worlds.json" / "party.json" to a stream. */
fun loadKh1Data(open: (String) -> InputStream): Kh1Data {
    fun text(n: String) = open(n).bufferedReader().use { it.readText() }
    return Kh1Data(
        dataJson.decodeFromString(WorldsFile.serializer(), text("worlds.json")).worlds,
        dataJson.decodeFromString(PartyConfig.serializer(), text("party.json")),
    )
}

fun loadKh1Data(assets: AssetManager): Kh1Data = loadKh1Data { assets.open("kh1/$it") }

/** The mod's `kh1.watch` limits (mods/kh1/src/core/kh1_watch.h). */
const val MAX_WATCH_REGIONS = 16
const val MAX_WATCH_REGION_BYTES = 256
const val MAX_WATCH_TOTAL_BYTES = 2048

/** True when [regions] fit the mod's watch limits: at most 16 regions, each 1..256 bytes, 2048 bytes in total. */
fun withinWatchLimits(regions: List<Region>): Boolean =
    regions.size <= MAX_WATCH_REGIONS && regions.all { it.length in 1..MAX_WATCH_REGION_BYTES } &&
        regions.sumOf { it.length } <= MAX_WATCH_TOTAL_BYTES

/** Watch regions kept free. 0: the mod's 16-region limit already fits every world with the full party watch. */
const val WATCH_REGIONS_RESERVED = 0

/** Two regions at most this far apart may be merged into one span. */
const val WATCH_MERGE_GAP = 64

/** The regions to send, plus what was merged or dropped to fit (for the log). */
data class WatchPlan(val regions: List<Region>, val merged: Int = 0, val dropped: List<Region> = emptyList(), val chestsFit: Boolean = true)

/**
 * Merges the closest pair of regions (gap ≤ [WATCH_MERGE_GAP], merged span ≤ 256 bytes, total ≤ [MAX_WATCH_TOTAL_BYTES]) until at most
 * [target] remain or no pair can merge. Returns [regions] unchanged when already within [target], else sorted by
 * offset; and the number of merges.
 */
internal fun coalesce(regions: List<Region>, target: Int): Pair<List<Region>, Int> {
    if (regions.size <= target) return regions to 0
    val list = regions.sortedBy { it.offset }.toMutableList()
    var merges = 0
    while (list.size > target) {
        var best = -1
        var bestGap = Long.MAX_VALUE
        for (i in 0 until list.lastIndex) {
            val a = list[i]
            val b = list[i + 1]
            val gap = b.offset - (a.offset + a.length)
            val end = maxOf(a.offset + a.length, b.offset + b.length)
            val span = end - a.offset
            val total = list.sumOf { it.length.toLong() } - a.length - b.length + span
            if (gap <= WATCH_MERGE_GAP && span <= MAX_WATCH_REGION_BYTES && total <= MAX_WATCH_TOTAL_BYTES && gap < bestGap) {
                best = i
                bestGap = gap
            }
        }
        if (best < 0) break
        val a = list[best]
        val b = list.removeAt(best + 1)
        list[best] = Region(a.offset, (maxOf(a.offset + a.length, b.offset + b.length) - a.offset).toInt())
        merges++
    }
    return list to merges
}

/**
 * Party plus [world]'s watch in at most `[MAX_WATCH_REGIONS] - [reserve]` regions and [MAX_WATCH_TOTAL_BYTES] bytes. Chests and the story byte are never
 * dropped: first close regions are merged, then the party's info-only extras (Sora stats: magic and items) go, lowest
 * priority first. Only when the chests alone cannot fit (no shipped world) is the world left out, with chestsFit false.
 */
fun planWatch(party: PartyConfig, world: WorldDef?, reserve: Int = WATCH_REGIONS_RESERVED): WatchPlan {
    val target = MAX_WATCH_REGIONS - reserve
    val worldWatch = world?.watch.orEmpty()
    val extras = party.extraWatch
    for (dropCount in 0..extras.size) {
        val kept = extras.drop(dropCount)
        val all = party.watchWith(kept) + worldWatch
        val (regions, merges) = coalesce(all, target)
        if (regions.size <= target && withinWatchLimits(regions)) {
            return WatchPlan(regions, merges, extras.take(dropCount))
        }
    }
    if (world == null) return WatchPlan(coalesce(party.essentialWatch, target).first, dropped = extras)
    return planWatch(party, null, reserve).let { it.copy(dropped = it.dropped + worldWatch, chestsFit = false) }
}

/** The planned regions for [world] (see [planWatch]). */
fun combinedWatch(party: PartyConfig, world: WorldDef?): List<Region> = planWatch(party, world).regions
