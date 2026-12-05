package com.diptych.app.kh1

import androidx.compose.runtime.Immutable
import com.diptych.app.net.RegionHex

@Immutable
data class PartyMember(val name: String, val hp: Int?, val maxHp: Int?, val mp: Int?, val maxMp: Int?)

private const val HEX_CACHE_SLOTS = 32

private class HexCache {
    val keys = arrayOfNulls<String>(HEX_CACHE_SLOTS)
    val vals = arrayOfNulls<ByteArray>(HEX_CACHE_SLOTS)
    var next = 0
}

private val hexCache = ThreadLocal.withInitial { HexCache() }

private fun hexVal(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}

fun hexBytes(hex: String): ByteArray? {
    if ((hex.length and 1) != 0) return null
    val cache = hexCache.get()!!
    for (i in 0 until HEX_CACHE_SLOTS) {
        val k = cache.keys[i] ?: continue
        if (k === hex || k == hex) return cache.vals[i]
    }
    val n = hex.length / 2
    val out = ByteArray(n)
    for (i in 0 until n) {
        val hi = hexVal(hex[2 * i])
        val lo = hexVal(hex[2 * i + 1])
        if (hi < 0 || lo < 0) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    val slot = cache.next
    cache.keys[slot] = hex
    cache.vals[slot] = out
    cache.next = (slot + 1) and (HEX_CACHE_SLOTS - 1)
    return out
}

private inline fun <T> withRegionSlice(regions: List<RegionHex>, offset: Long, n: Int, read: (ByteArray, Int) -> T): T? {
    for (r in regions) {
        val bytes = r.hex?.let(::hexBytes) ?: continue
        if (offset >= r.offset && offset + n <= r.offset + bytes.size) {
            return read(bytes, (offset - r.offset).toInt())
        }
    }
    return null
}

/** [n] bytes at [offset] from one region that fully covers them; null if uncovered or that region's hex is null. */
internal fun readBytes(regions: List<RegionHex>, offset: Long, n: Int): ByteArray? =
    withRegionSlice(regions, offset, n) { bytes, start -> bytes.copyOfRange(start, start + n) }

/** One byte (`0..255`) at [offset], or null when uncovered or unreadable; avoids copying a 1-byte slice. */
internal fun readU8(regions: List<RegionHex>, offset: Long): Int? =
    withRegionSlice(regions, offset, 1) { bytes, start -> bytes[start].toInt() and 0xFF }

private fun u32(b: ByteArray, at: Int, width: Int): Int? =
    if (width != 4 || at + 4 > b.size) null
    else ((b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
        ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24))
        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt() // unsigned on the wire; never negative

/**
 * Member 0 is always Sora; member 1 and 2 are named by slot byte 0 and 1. A slot byte equal to `empty` omits the member;
 * an id missing from `names` is "Guest". Unreadable slot bytes omit members 1 and 2 (unknown, not empty).
 */
fun decodeParty(party: PartyConfig, regions: List<RegionHex>): List<PartyMember> {
    val slotLen = party.slots.length
    val slotsOffset = party.slots.offset
    val f = party.battleBlock.fields
    val out = mutableListOf<PartyMember>()
    for (i in 0 until party.battleBlock.members) {
        val name = if (i == 0) party.names["0"] ?: "Sora" else {
            val id = if (i - 1 < slotLen) readU8(regions, slotsOffset + (i - 1)) else null
            if (id == null) continue
            if (id == party.slots.empty) continue
            party.names[id.toString()] ?: "Guest"
        }
        val member = withRegionSlice(regions, party.battleBlock.offset + i.toLong() * party.battleBlock.stride, party.memberSpan) { b, start ->
            PartyMember(
                name,
                u32(b, start + f.hp.at, f.hp.width), u32(b, start + f.maxHp.at, f.maxHp.width),
                u32(b, start + f.mp.at, f.mp.width), u32(b, start + f.maxMp.at, f.maxMp.width),
            )
        } ?: PartyMember(name, null, null, null, null)
        out += member
    }
    return out
}

/** Null when the chest's byte is not covered by a region with data. */
fun chestOpened(chest: Chest, regions: List<RegionHex>): Boolean? {
    val v = readU8(regions, chest.offset) ?: return null
    return when {
        chest.bit != null -> (v shr chest.bit) and 1 == 1
        chest.atLeast != null -> v >= chest.atLeast
        else -> null
    }
}

/** First [StoryStep] whose `below` exceeds the world's story progress byte, or null when absent/unreadable/completed. */
fun decodeStoryStep(story: StoryDef?, regions: List<RegionHex>): StoryStep? {
    if (story == null || story.steps.isEmpty()) return null
    val v = readU8(regions, story.offset) ?: return null
    return story.steps.firstOrNull { v < it.below }
}

@Immutable
data class LearnedSpell(
    val key: String,
    val name: String,
    val mpCost: Int,
    val needsTarget: Boolean,
    /** The spell's bit in the magic tables and its value in a shortcut slot; -1 when built without one. */
    val bit: Int = -1,
    /** The shortcut slot (0..2) that holds this spell, or null when none does or the shortcuts are unreadable. */
    val shortcutSlot: Int? = null,
    /** Why it can't be cast from the companion now, or null when it can ([planShortcutCast]). */
    val actionReason: String? = null,
)

@Immutable
data class StockItem(
    val id: Int,
    val name: String,
    val count: Int,
    val equipped: Boolean,
    val needsTarget: Boolean,
    /** 0-based row in the in-game Items command menu, or null when not usable there / unreadable. */
    val slotIndex: Int? = null,
    /** Why it can't be used from the companion now, or null when it can ([planItemUse]). */
    val actionReason: String? = null,
)

@Immutable
data class SoraStatus(
    val level: Int? = null,
    val ap: Int? = null,
    val strength: Int? = null,
    val defense: Int? = null,
    val weapon: String? = null,
    val spells: List<LearnedSpell> = emptyList(),
    val items: List<StockItem> = emptyList(),
    /** False when the stats block is not watched or unreadable: spells and items are unknown, not empty. */
    val known: Boolean = false,
    /** Sora's equipped item slots in game order: the item id, or null for an empty slot. Empty when unknown. */
    val itemSlots: List<Int?> = emptyList(),
    /** Equipped accessory names, in order. Empty when unknown or none equipped. */
    val accessories: List<String> = emptyList(),
)

/** Decodes Sora's stats, equipped weapon, accessories, unlocked magic tiers, and equipped item slots. */
fun decodeSoraStatus(party: PartyConfig, regions: List<RegionHex>): SoraStatus {
    val statsDef = party.soraStats ?: return SoraStatus()
    var level: Int? = null
    var ap: Int? = null
    var strength: Int? = null
    var defense: Int? = null
    var weapon: String? = null
    var unlockMask: Int? = null
    val equippedCounts = mutableMapOf<Int, Int>()
    val itemSlots = mutableListOf<Int?>()
    val accessories = mutableListOf<String>()
    val known = withRegionSlice(regions, statsDef.offset, statsDef.length) { stats, base ->
        fun statByte(at: Int): Int? = if (at in 0 until statsDef.length) stats[base + at].toInt() and 0xFF else null
        level = statByte(statsDef.levelAt)?.takeIf { it > 0 }
        ap = statByte(statsDef.apAt)
        strength = statByte(statsDef.strengthAt)
        defense = statByte(statsDef.defenseAt)
        weapon = statByte(statsDef.weaponAt)?.let { party.inventory?.weapons?.get(it.toString()) }
        unlockMask = statByte(statsDef.magicUnlockAt)
        val accCount = (statByte(statsDef.accessoryCountAt) ?: 0).coerceIn(0, statsDef.accessoriesMax)
        for (i in 0 until accCount) {
            val accId = statByte(statsDef.accessoriesAt + i)?.takeIf { it in 1..254 }
            if (accId != null) {
                accessories += party.inventory?.accessories?.get(accId.toString()) ?: "Accessory #$accId"
            }
        }
        val slotCount = (statByte(statsDef.itemCountAt) ?: 0).coerceIn(0, statsDef.itemsMax)
        for (i in 0 until slotCount) {
            val id = statByte(statsDef.itemsAt + i)?.takeIf { it in 1..254 }
            itemSlots += id
            if (id != null) equippedCounts[id] = (equippedCounts[id] ?: 0) + 1
        }
        true
    } == true

    val spells = party.magic?.let { magic ->
        val mask = unlockMask ?: return@let emptyList()
        val levelsSize = magic.spells.size
        withRegionSlice(regions, magic.levelsOffset, levelsSize) { levels, base ->
            magic.spells.mapNotNull { spell ->
                if (((mask shr spell.bit) and 1) == 0 || spell.tiers.isEmpty()) return@mapNotNull null
                val rawTier = if (spell.bit in 0 until levelsSize) levels[base + spell.bit].toInt() and 0xFF else 1
                val tierIdx = (rawTier - 1).coerceIn(0, spell.tiers.lastIndex)
                LearnedSpell(spell.key, spell.tiers[tierIdx], spell.mpCost, spell.needsTarget, bit = spell.bit)
            }
        } ?: magic.spells.mapNotNull { spell ->
            if (((mask shr spell.bit) and 1) == 0 || spell.tiers.isEmpty()) return@mapNotNull null
            LearnedSpell(spell.key, spell.tiers[0], spell.mpCost, spell.needsTarget, bit = spell.bit)
        }
    }.orEmpty()

    val items = party.inventory?.let { inv ->
        val itemsOut = withRegionSlice(regions, inv.offset, inv.length) { stock, base ->
            inv.items.mapNotNull { def ->
                val stockCount = if (def.id in 0 until inv.length) stock[base + def.id].toInt() and 0xFF else 0
                val eqCount = equippedCounts[def.id] ?: 0
                val total = maxOf(stockCount, eqCount)
                if (eqCount <= 0 || total <= 0) null
                else StockItem(def.id, def.name, total, eqCount > 0, def.needsTarget)
            }
        }
        itemsOut ?: inv.items.mapNotNull { def ->
            val eqCount = equippedCounts[def.id] ?: 0
            if (eqCount <= 0) null else StockItem(def.id, def.name, eqCount, true, def.needsTarget)
        }
    }.orEmpty()

    return SoraStatus(
        level = level,
        ap = ap,
        strength = strength,
        defense = defense,
        weapon = weapon,
        spells = spells,
        items = items,
        known = known,
        itemSlots = itemSlots,
        accessories = accessories,
    )
}

@Immutable
data class SharedAbilityStatus(val name: String, val equipped: Boolean, val count: Int = 1)

@Immutable
data class SynthesisStock(val name: String, val count: Int)

@Immutable
data class CollectiblesSummary(
    val puppiesFound: Int?,
    val puppiesTotal: Int = 99,
    val puppyTriosFound: List<Boolean> = emptyList(),
    val tornPages: Int?,
    val tornPagesTotal: Int = 5,
    val synthMaterials: List<SynthesisStock> = emptyList(),
)

/** Decodes shared traversal abilities (High Jump, Mermaid Kick, Glide, Superglide). */
fun decodeSharedAbilities(party: PartyConfig, regions: List<RegionHex>): List<SharedAbilityStatus> {
    val def = party.sharedAbilities ?: return emptyList()
    return withRegionSlice(regions, def.offset, def.length) { b, base ->
        val counts = linkedMapOf<Int, Int>()
        val eqMap = mutableMapOf<Int, Boolean>()
        for (i in 0 until def.length) {
            val raw = b[base + i].toInt() and 0xFF
            if (raw == 0) continue
            val id = raw and 0x7F
            if (id.toString() !in def.names) continue
            val eq = (raw and 0x80) != 0
            counts[id] = (counts[id] ?: 0) + 1
            eqMap[id] = (eqMap[id] ?: false) || eq
        }
        counts.map { (id, cnt) ->
            SharedAbilityStatus(
                name = def.names[id.toString()] ?: "Ability #$id",
                equipped = eqMap[id] == true,
                count = cnt,
            )
        }
    }.orEmpty()
}

/** Decodes Dalmatian puppy flags, Torn Pages (vanilla + rando), and Synthesis material stock. */
fun decodeCollectibles(party: PartyConfig, regions: List<RegionHex>): CollectiblesSummary {
    val pDef = party.puppies
    var puppiesFound: Int? = null
    var trios: List<Boolean> = emptyList()
    if (pDef != null) {
        withRegionSlice(regions, pDef.offset, pDef.length) { b, base ->
            var cnt = 0
            val foundBits = BooleanArray(pDef.total)
            for (n in 1..pDef.total) {
                val bi = (n - 1) / 8
                val mask = 0x80 ushr ((n - 1) % 8)
                val ok = bi < pDef.length && ((b[base + bi].toInt() and 0xFF) and mask) != 0
                if (ok) {
                    foundBits[n - 1] = true
                    cnt++
                }
            }
            puppiesFound = cnt
            val trioCount = pDef.total / 3
            trios = List(trioCount) { t -> foundBits[3 * t] && foundBits[3 * t + 1] && foundBits[3 * t + 2] }
        }
    }
    val invBase = party.inventory?.offset
    val randoTorn = party.tornPages?.let { readU8(regions, it.offset) }
    val invTornReadable = invBase != null && readU8(regions, invBase + 212) != null
    val tornPages = if (randoTorn != null || invTornReadable) {
        var vanillaFound = 0
        for (i in 0 until 5) {
            val inBag = invBase?.let { (readU8(regions, it + 212 + i) ?: 0) > 0 } == true
            val converted = party.tornPages?.let { (readU8(regions, it.offset + 0x0F + i) ?: 0) > 0 } == true
            if (inBag || converted) vanillaFound++
        }
        maxOf(randoTorn ?: 0, vanillaFound).coerceIn(0, party.tornPages?.total ?: 5)
    } else null
    val synthList = if (party.synth != null && invBase != null) {
        party.synth.materials.mapNotNull { m ->
            val cnt = readU8(regions, invBase + m.id) ?: return@mapNotNull null
            SynthesisStock(m.name, cnt)
        }
    } else emptyList()

    return CollectiblesSummary(
        puppiesFound = puppiesFound,
        puppiesTotal = pDef?.total ?: 99,
        puppyTriosFound = trios,
        tornPages = tornPages,
        tornPagesTotal = party.tornPages?.total ?: 5,
        synthMaterials = synthList,
    )
}

/** The command menu's bytes (inferred layout): [type] 0 is the top level. */
@Immutable
data class CommandMenuState(val type: Int, val cursor: Int?, val partyHover: Int?, val itemHover: Int?)

/** What actions are planned from. Each field is null when its bytes are not watched or unreadable (unknown). */
@Immutable
data class ActionState(
    /** One entry per shortcut slot: the spell bit (0..6), or null for an empty slot. Null when unreadable. */
    val shortcuts: List<Int?>? = null,
    /** The A/B swap setting: 0 = A confirms, 1 = B confirms. Null when unreadable or not 0/1. */
    val swap: Int? = null,
    val menu: CommandMenuState? = null,
)

/** Decodes the shortcuts, the A/B swap and the command menu. */
fun decodeActionState(party: PartyConfig, regions: List<RegionHex>): ActionState {
    val spellCount = party.magic?.spells?.size ?: 7
    val shortcuts = party.shortcuts?.let { def ->
        withRegionSlice(regions, def.offset, def.length) { b, start ->
            List(def.length) { i ->
                (b[start + i].toInt() and 0xFF).takeIf { it != def.empty && it in 0 until spellCount }
            }
        }
    }
    val swap = party.swap?.let { readU8(regions, it.offset) }?.takeIf { it == 0 || it == 1 }
    val menu = party.commandMenu?.let { m ->
        val type = readU8(regions, m.typeOffset) ?: return@let null
        CommandMenuState(type, readU8(regions, m.cursorOffset), readU8(regions, m.partyHoverOffset), readU8(regions, m.itemHoverOffset))
    }
    return ActionState(shortcuts, swap, menu)
}
