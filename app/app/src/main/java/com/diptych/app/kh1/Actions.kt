package com.diptych.app.kh1

import com.diptych.app.net.MemCondition
import com.diptych.app.net.PressSequenceArgs
import com.diptych.app.net.SeqPad
import com.diptych.app.net.SeqStep
import com.diptych.app.net.SeqUntil
import com.diptych.app.net.ServerMsg

/** A shortcut cast, planned from one [MapView]: the sequence to send, or why there is none. */
sealed interface CastPlan {
    data class Ready(val args: PressSequenceArgs, val slot: Int) : CastPlan
    data class Refused(val reason: String) : CastPlan
}

/** What came of [Kh1Session.castShortcut]. */
sealed interface CastOutcome {
    /** Nothing was sent: [reason] says why (the same strings as [LearnedSpell.actionReason]). */
    data class Refused(val reason: String) : CastOutcome
    /** Not connected, or the mod has no `sequence` feature. */
    data object NotSent : CastOutcome
    /** The mod's result, sent when the sequence ended (`ok`, or `not safe now`, `timeout`, `busy`, ...). */
    data class Sent(val result: ServerMsg.Result) : CastOutcome
}

const val ACT_NOT_CONFIGURED = "Not available for this game build"
const val ACT_NOT_LEARNED = "Not learned yet"
const val ACT_SHORTCUTS_UNKNOWN = "Can't read the shortcuts"
const val ACT_NOT_ON_SHORTCUT = "Not on a shortcut"
const val ACT_SWAP_UNKNOWN = "Can't read the A/B setting"
const val ACT_MENU_UNKNOWN = "Can't read the command menu"
const val ACT_MENU_BUSY = "Command menu in use"
const val ACT_SORA_DOWN = "Sora is down"
const val ACT_HP_UNKNOWN = "Can't read Sora's HP"
const val ACT_PICK_TARGET = "Pick a target"
const val ACT_NO_TARGET = "No such party member"
const val ACT_ITEM_IN_MENU_ONLY = "Use at save point"
const val ACT_ITEM_NOT_EQUIPPED = "Not in item slots"
const val ACT_ITEM_EMPTY = "None left"
fun actNeedsMp(cost: Int) = "Needs $cost MP"

private const val CMD_CURSOR_ITEMS = 2

/** Press timings (ms). Live Thor test: 33 ms worked 5/5; hold >=66 ms leaves generous margin. */
internal const val PRESS_HOLD_MS = 100
internal const val SHORTCUT_OPEN_HOLD_MS = 33
internal const val SHORTCUT_OPEN_GAP_MS = 16
internal const val TAP_HOLD_MS = 66
internal const val STEP_GAP_MS = 50
/** How long the target picker may take to open after the shortcut press. */
internal const val PICKER_TIMEOUT_MS = 500
/** Without a known picker byte: a plain wait for the picker to open before moving in it. */
internal const val PICKER_BLIND_GAP_MS = 300

private data class ActionGate(
    val swapDef: SwapDef,
    val menuDef: CommandMenuDef,
    val buttons: ButtonsDef,
    val swap: Int,
    val confirmMask: Int,
    val menu: CommandMenuState,
)

private fun checkActionGate(config: PartyConfig, view: MapView): Pair<ActionGate?, String?> {
    val swapDef = config.swap ?: return null to ACT_NOT_CONFIGURED
    val menuDef = config.commandMenu ?: return null to ACT_NOT_CONFIGURED
    val buttons = config.buttons ?: return null to ACT_NOT_CONFIGURED
    view.busyReason?.let { return null to it }
    val actions = view.actions
    val swap = actions.swap ?: return null to ACT_SWAP_UNKNOWN
    val confirmMask = buttons.confirm[swap.toString()] ?: return null to ACT_NOT_CONFIGURED
    val menu = actions.menu ?: return null to ACT_MENU_UNKNOWN
    if (menu.type != 0) return null to ACT_MENU_BUSY
    val sora = view.party.firstOrNull()
    val hp = sora?.hp ?: return null to ACT_HP_UNKNOWN
    if (hp <= 0) return null to ACT_SORA_DOWN
    return ActionGate(swapDef, menuDef, buttons, swap, confirmMask, menu) to null
}

private fun buildTargetPickerSteps(
    buttons: ButtonsDef,
    menuDef: CommandMenuDef,
    confirmMask: Int,
    target: Int,
    firstStep: SeqStep,
    holdLb: Boolean,
): List<SeqStep> {
    val picker = menuDef.targetPickerType
    val pickerOpen = picker?.let { MemCondition(menuDef.typeOffset, it) }
    val first = if (picker != null) {
        firstStep.copy(
            gapMs = if (holdLb) SHORTCUT_OPEN_GAP_MS else STEP_GAP_MS,
            keepHeld = if (holdLb) true else null,
            until = SeqUntil(menuDef.typeOffset, picker, timeoutMs = PICKER_TIMEOUT_MS),
        )
    } else {
        firstStep.copy(gapMs = PICKER_BLIND_GAP_MS, keepHeld = if (holdLb) true else null)
    }
    // Live KH1 closes the shortcut target picker as soon as LB is released, so keep LB held across D-pad moves and Confirm.
    val moves = if (holdLb) {
        val lbPad = SeqPad(buttons.shortcutByte, buttons.shortcutOpenMask)
        List(target) {
            listOf(
                SeqStep(buttons.dpadByte, buttons.dpadDown, TAP_HOLD_MS, SHORTCUT_OPEN_GAP_MS, keepHeld = true, also = lbPad, onlyIf = pickerOpen),
                SeqStep(buttons.shortcutByte, buttons.shortcutOpenMask, SHORTCUT_OPEN_HOLD_MS, SHORTCUT_OPEN_GAP_MS, keepHeld = true, onlyIf = pickerOpen),
            )
        }.flatten()
    } else {
        List(target) { SeqStep(buttons.dpadByte, buttons.dpadDown, TAP_HOLD_MS, STEP_GAP_MS, onlyIf = pickerOpen) }
    }
    val confirm = if (holdLb) {
        if (buttons.faceByte == buttons.shortcutByte) {
            SeqStep(buttons.faceByte, confirmMask or buttons.shortcutOpenMask, TAP_HOLD_MS, STEP_GAP_MS, onlyIf = pickerOpen)
        } else {
            SeqStep(buttons.faceByte, confirmMask, TAP_HOLD_MS, STEP_GAP_MS, also = SeqPad(buttons.shortcutByte, buttons.shortcutOpenMask), onlyIf = pickerOpen)
        }
    } else {
        SeqStep(buttons.faceByte, confirmMask, TAP_HOLD_MS, STEP_GAP_MS, onlyIf = pickerOpen)
    }
    return listOf(first) + moves + confirm
}

/**
 * Plans casting the spell with [spellBit] from its shortcut: L1 + the slot's face button, then (for a spell that opens
 * the target picker) D-pad down [targetIdx] times and confirm. Pure.
 *
 * Refused (nothing to send) when the game is busy, the build has no action data, the spell isn't learned or isn't on
 * a shortcut, Sora is down, MP is short, or the bytes the plan relies on are unknown. A target spell needs a
 * [targetIdx] in `0 until partyCount`; other spells ignore it.
 *
 * The plan's `require` repeats what it relied on (the A/B swap, the slot's spell, the command menu at its top level),
 * so the mod refuses it (`not safe now`) if the game changed since [view]'s frame. With a known picker byte the first
 * press waits for the picker (`until`, else `timeout`) and the rest run only while it is open (`onlyIf`); without one
 * it waits [PICKER_BLIND_GAP_MS] instead.
 */
fun planShortcutCast(
    config: PartyConfig,
    spellBit: Int,
    targetIdx: Int?,
    partyCount: Int,
    view: MapView,
): CastPlan {
    fun no(reason: String) = CastPlan.Refused(reason)
    val shortcutsDef = config.shortcuts ?: return no(ACT_NOT_CONFIGURED)
    val swapDef = config.swap ?: return no(ACT_NOT_CONFIGURED)
    val menuDef = config.commandMenu ?: return no(ACT_NOT_CONFIGURED)
    val buttons = config.buttons ?: return no(ACT_NOT_CONFIGURED)
    val spellDef = config.magic?.spells?.firstOrNull { it.bit == spellBit } ?: return no(ACT_NOT_CONFIGURED)

    view.busyReason?.let { return no(it) }
    if (view.sora.known && view.sora.spells.none { it.bit == spellBit }) return no(ACT_NOT_LEARNED)
    val actions = view.actions
    val shortcuts = actions.shortcuts ?: return no(ACT_SHORTCUTS_UNKNOWN)
    val slot = shortcuts.indexOf(spellBit)
    if (slot < 0) return no(ACT_NOT_ON_SHORTCUT)
    val shortcutMask = buttons.shortcutMasks.getOrNull(slot) ?: return no(ACT_NOT_CONFIGURED)
    val (gate, gateErr) = checkActionGate(config, view)
    if (gate == null) return no(gateErr!!)
    val mp = view.party.firstOrNull()?.mp ?: return no(BUSY_NO_MP)
    if (mp < spellDef.mpCost) return no(actNeedsMp(spellDef.mpCost))

    val require = listOf(
        MemCondition(swapDef.offset, gate.swap),
        MemCondition(shortcutsDef.offset + slot, spellBit),
        MemCondition(menuDef.typeOffset, 0),
    )
    // Live KH1 needs LB held until the shortcut bar opens (`shortcutMenuType` == 5) before LB+face fires.
    val openShortcut = menuDef.shortcutMenuType?.let { openType ->
        SeqStep(
            buttons.shortcutByte,
            buttons.shortcutOpenMask,
            SHORTCUT_OPEN_HOLD_MS,
            SHORTCUT_OPEN_GAP_MS,
            keepHeld = true,
            until = SeqUntil(menuDef.typeOffset, openType, timeoutMs = PICKER_TIMEOUT_MS),
        )
    }
    val cast = SeqStep(buttons.shortcutByte, shortcutMask, PRESS_HOLD_MS, STEP_GAP_MS)
    if (!spellDef.needsTarget) {
        return CastPlan.Ready(PressSequenceArgs(require, listOfNotNull(openShortcut, cast)), slot)
    }

    val target = targetIdx ?: return no(ACT_PICK_TARGET)
    if (target !in 0 until partyCount) return no(ACT_NO_TARGET)
    val tail = buildTargetPickerSteps(buttons, menuDef, gate.confirmMask, target, cast, holdLb = menuDef.shortcutMenuType != null)
    return CastPlan.Ready(PressSequenceArgs(require, listOfNotNull(openShortcut) + tail), slot)
}

/**
 * Compact 0-based order of battle-usable stocked items as listed in KH1's command-menu Items screen (`type == 2`),
 * excluding [ItemDef.inMenuOnly] items (Tent / Camping Set / Cottage).
 */
internal fun itemMenuOrder(config: PartyConfig, view: MapView): List<Int> {
    val defs = config.inventory?.items?.associateBy { it.id }.orEmpty()
    val stockById = view.sora.items.associate { it.id to it.count }
    return view.sora.itemSlots.filterNotNull().filter { id ->
        val def = defs[id]
        def != null && !def.inMenuOnly && (stockById[id] ?: 0) > 0
    }
}

/**
 * Plans using [itemId] via the Battle Command Menu (`cursor == 2` -> `Items` submenu -> item row -> optional target
 * picker). Pure. Refused when busy, unsafe, empty/unequipped, save-point-only (`Tent`/`Camping Set`/`Cottage`),
 * or missing a valid [targetIdx] when `needsTarget` is true.
 */
fun planItemUse(
    config: PartyConfig,
    itemId: Int,
    targetIdx: Int?,
    partyCount: Int,
    view: MapView,
): CastPlan {
    fun no(reason: String) = CastPlan.Refused(reason)
    val statsDef = config.soraStats ?: return no(ACT_NOT_CONFIGURED)
    val invDef = config.inventory ?: return no(ACT_NOT_CONFIGURED)
    val itemDef = invDef.items.firstOrNull { it.id == itemId } ?: return no(ACT_NOT_CONFIGURED)
    if (itemDef.inMenuOnly) return no(ACT_ITEM_IN_MENU_ONLY)
    val (gate, gateErr) = checkActionGate(config, view)
    if (gate == null) return no(gateErr!!)
    if (!view.sora.known) return no(ACT_NOT_CONFIGURED)
    val stock = view.sora.items.firstOrNull { it.id == itemId } ?: return no(ACT_ITEM_NOT_EQUIPPED)
    if (stock.count <= 0) return no(ACT_ITEM_EMPTY)

    val rawSlot = view.sora.itemSlots.indexOf(itemId)
    if (rawSlot < 0) return no(ACT_ITEM_NOT_EQUIPPED)
    val menuSlot = itemMenuOrder(config, view).indexOf(itemId)
    if (menuSlot < 0) return no(ACT_ITEM_NOT_EQUIPPED)

    val cur = gate.menu.cursor ?: return no(ACT_MENU_UNKNOWN)
    val itemsType = gate.menuDef.itemsMenuType ?: 2
    val require = listOf(
        MemCondition(gate.swapDef.offset, gate.swap),
        MemCondition(gate.menuDef.typeOffset, 0),
        MemCondition(gate.menuDef.cursorOffset, cur),
        MemCondition(statsDef.offset + statsDef.itemsAt + rawSlot, itemId),
    )

    val delta = (CMD_CURSOR_ITEMS - cur + 4) % 4
    val cursorLock = SeqUntil(gate.menuDef.cursorOffset, CMD_CURSOR_ITEMS, timeoutMs = PICKER_TIMEOUT_MS)
    val navToItems = when (delta) {
        0 -> emptyList()
        1 -> listOf(SeqStep(gate.buttons.dpadByte, gate.buttons.dpadDown, TAP_HOLD_MS, STEP_GAP_MS, until = cursorLock))
        2 -> listOf(
            SeqStep(gate.buttons.dpadByte, gate.buttons.dpadDown, TAP_HOLD_MS, STEP_GAP_MS),
            SeqStep(gate.buttons.dpadByte, gate.buttons.dpadDown, TAP_HOLD_MS, STEP_GAP_MS, until = cursorLock),
        )
        else -> listOf(SeqStep(gate.buttons.dpadByte, gate.buttons.dpadUp, TAP_HOLD_MS, STEP_GAP_MS, until = cursorLock))
    }

    val itemsOpen = MemCondition(gate.menuDef.typeOffset, itemsType)
    val openItems = SeqStep(
        gate.buttons.faceByte,
        gate.confirmMask,
        TAP_HOLD_MS,
        STEP_GAP_MS,
        until = SeqUntil(gate.menuDef.typeOffset, itemsType, timeoutMs = PICKER_TIMEOUT_MS),
    )
    val scrollItems = List(menuSlot) {
        SeqStep(gate.buttons.dpadByte, gate.buttons.dpadDown, TAP_HOLD_MS, STEP_GAP_MS, onlyIf = itemsOpen)
    }
    val selectItem = SeqStep(gate.buttons.faceByte, gate.confirmMask, TAP_HOLD_MS, STEP_GAP_MS, onlyIf = itemsOpen)

    val tail = if (!itemDef.needsTarget) {
        listOf(selectItem)
    } else {
        val target = targetIdx ?: return no(ACT_PICK_TARGET)
        if (target !in 0 until partyCount) return no(ACT_NO_TARGET)
        buildTargetPickerSteps(gate.buttons, gate.menuDef, gate.confirmMask, target, selectItem, holdLb = false)
    }
    return CastPlan.Ready(PressSequenceArgs(require, navToItems + openItems + scrollItems + tail), menuSlot)
}

/**
 * Why [spell] can't be cast from the companion now, or null when it can. A target spell is judged as if a target
 * were picked: choosing one is the next tap, not a reason to grey the spell out.
 */
fun castReason(config: PartyConfig, spell: LearnedSpell, view: MapView): String? {
    val plan = planShortcutCast(config, spell.bit, if (spell.needsTarget) 0 else null, view.party.size, view)
    return (plan as? CastPlan.Refused)?.reason
}

/** Why [item] can't be used from the companion now, or null when it can ([planItemUse]). */
fun useItemReason(config: PartyConfig, item: StockItem, view: MapView): String? {
    val plan = planItemUse(config, item.id, if (item.needsTarget) 0 else null, view.party.size, view)
    return (plan as? CastPlan.Refused)?.reason
}

/** [view] with each learned spell's [LearnedSpell.shortcutSlot] and [LearnedSpell.actionReason] filled in. */
fun withSpellActions(config: PartyConfig, view: MapView): MapView {
    val shortcuts = view.actions.shortcuts
    val spells = view.sora.spells.map { sp ->
        sp.copy(
            shortcutSlot = shortcuts?.indexOf(sp.bit)?.takeIf { it >= 0 },
            actionReason = castReason(config, sp, view),
        )
    }
    return view.copy(sora = view.sora.copy(spells = spells))
}

/** [view] with each stocked item's [StockItem.slotIndex] and [StockItem.actionReason] filled in. */
fun withItemActions(config: PartyConfig, view: MapView): MapView {
    val order = itemMenuOrder(config, view)
    val items = view.sora.items.map { item ->
        item.copy(
            slotIndex = order.indexOf(item.id).takeIf { it >= 0 },
            actionReason = useItemReason(config, item, view),
        )
    }
    return view.copy(sora = view.sora.copy(items = items))
}
