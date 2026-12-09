package com.diptych.app.kh1.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.diptych.app.kh1.ACT_ITEM_EMPTY
import com.diptych.app.kh1.ACT_ITEM_IN_MENU_ONLY
import com.diptych.app.kh1.ACT_NOT_ON_SHORTCUT
import com.diptych.app.kh1.CollectiblesSummary
import com.diptych.app.kh1.LearnedSpell
import com.diptych.app.kh1.MapView
import com.diptych.app.kh1.PartyMember
import com.diptych.app.kh1.RoomChest
import com.diptych.app.kh1.StockItem
import com.diptych.app.kh1.WorldDef
import com.diptych.app.kh1.actNeedsMp
import com.diptych.app.notes.FieldNote
import com.diptych.app.ui.KeepAliveTabSlot

enum class ConnectionLabel { Connected, Waiting, Unsupported }

enum class Kh1Tab { Map, MagicItems, Party, Journal }

/**
 * The KH1 companion screen (bottom display). Shows a centered banner while [connection] is not Connected, or before the
 * first [view] arrives. When [onCastShortcut] / [onUseItem] are supplied, shortcuts and items run via `kh1.pressSequence`.
 */
@Composable
fun MapScreen(
    view: MapView?,
    connection: ConnectionLabel,
    onReport: () -> Unit,
    initialTab: Kh1Tab = Kh1Tab.Map,
    initialJournalPane: JournalRightPane = JournalRightPane.Worlds,
    pendingSpellBit: Int? = null,
    pendingItemId: Int? = null,
    actionNote: String? = null,
    onCastShortcut: ((spellBit: Int, targetIdx: Int?) -> Unit)? = null,
    onUseItem: ((itemId: Int, targetIdx: Int?) -> Unit)? = null,
    initialTargetPickerSpell: LearnedSpell? = null,
    showSpoilers: Boolean? = null,
    onToggleSpoilers: (() -> Unit)? = null,
    notes: List<FieldNote> = emptyList(),
    onAddNote: (String, String?) -> Unit = { _, _ -> },
    onToggleNote: (Long) -> Unit = {},
    onDeleteNote: (Long) -> Unit = {},
    onClearDoneNotes: () -> Unit = {},
    worldGuide: ((Int) -> WorldDef?)? = null,
) {
    Box(Modifier.fillMaxSize().background(Kh1Colors.Ground)) {
        when {
            connection == ConnectionLabel.Unsupported -> Banner("This KH1 build isn't supported yet (needs Steam 1.0.0.2)")
            connection == ConnectionLabel.Waiting || view == null -> Banner("Waiting for Kingdom Hearts…")
            else -> MapLayout(
                view = view,
                onReport = onReport,
                initialTab = initialTab,
                initialJournalPane = initialJournalPane,
                pendingSpellBit = pendingSpellBit,
                pendingItemId = pendingItemId,
                actionNote = actionNote,
                onCastShortcut = onCastShortcut,
                onUseItem = onUseItem,
                initialTargetPickerSpell = initialTargetPickerSpell,
                controlledSpoilers = showSpoilers,
                onControlledToggleSpoilers = onToggleSpoilers,
                notes = notes,
                onAddNote = onAddNote,
                onToggleNote = onToggleNote,
                onDeleteNote = onDeleteNote,
                onClearDoneNotes = onClearDoneNotes,
                worldGuide = worldGuide,
            )
        }
    }
}

private sealed interface TargetPick {
    val label: String
    data class Spell(val spell: LearnedSpell) : TargetPick { override val label = spell.name }
    data class Item(val item: StockItem) : TargetPick { override val label = item.name }
}

@Composable
private fun MapLayout(
    view: MapView,
    onReport: () -> Unit,
    initialTab: Kh1Tab,
    initialJournalPane: JournalRightPane,
    pendingSpellBit: Int?,
    pendingItemId: Int?,
    actionNote: String?,
    onCastShortcut: ((spellBit: Int, targetIdx: Int?) -> Unit)?,
    onUseItem: ((itemId: Int, targetIdx: Int?) -> Unit)?,
    initialTargetPickerSpell: LearnedSpell?,
    controlledSpoilers: Boolean?,
    onControlledToggleSpoilers: (() -> Unit)?,
    notes: List<FieldNote>,
    onAddNote: (String, String?) -> Unit,
    onToggleNote: (Long) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearDoneNotes: () -> Unit,
    worldGuide: ((Int) -> WorldDef?)?,
) {
    var activeTab by remember { mutableStateOf(initialTab) }
    var visitedTabs by remember { mutableStateOf(setOf(initialTab)) }
    val selectTab: (Kh1Tab) -> Unit = { tab ->
        visitedTabs = visitedTabs + tab
        activeTab = tab
    }
    var localSpoilers by remember { mutableStateOf(true) }
    val showSpoilers = controlledSpoilers ?: localSpoilers
    val toggleSpoilers = onControlledToggleSpoilers ?: { localSpoilers = !localSpoilers }
    var pickingTarget by remember { mutableStateOf<TargetPick?>(initialTargetPickerSpell?.let { TargetPick.Spell(it) }) }
    var inspectedRoomId by remember(view.worldName) { mutableStateOf<Int?>(null) }
    val actionBusy = pendingSpellBit != null || pendingItemId != null

    LaunchedEffect(view.canAct, actionBusy) {
        if (!view.canAct || actionBusy) pickingTarget = null
    }

    val triggerSpell: (LearnedSpell) -> Unit = { spell ->
        if (onCastShortcut != null && spell.actionReason == null && !actionBusy) {
            if (spell.needsTarget) pickingTarget = TargetPick.Spell(spell) else onCastShortcut(spell.bit, null)
        }
    }
    val triggerItem: (StockItem) -> Unit = { item ->
        if (onUseItem != null && item.actionReason == null && !actionBusy) {
            if (item.needsTarget) pickingTarget = TargetPick.Item(item) else onUseItem(item.id, null)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Header(
                view = view,
                activeTab = activeTab,
                showSpoilers = showSpoilers,
                onToggleSpoilers = toggleSpoilers,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (Kh1Tab.Map in visitedTabs) {
                    KeepAliveTabSlot(activeTab == Kh1Tab.Map) {
                        MapTabContent(
                            view = view,
                            showSpoilers = showSpoilers,
                            pendingSpellBit = pendingSpellBit,
                            actionNote = actionNote,
                            pickingSpell = (pickingTarget as? TargetPick.Spell)?.spell,
                            inspectedRoomId = inspectedRoomId,
                            onSelectRoom = { inspectedRoomId = it },
                            onInspectInJournal = { rid ->
                                inspectedRoomId = rid
                                selectTab(Kh1Tab.Journal)
                            },
                            onCast = if (onCastShortcut != null && !actionBusy) triggerSpell else null,
                            onReport = onReport,
                        )
                    }
                }
                if (Kh1Tab.MagicItems in visitedTabs) {
                    KeepAliveTabSlot(activeTab == Kh1Tab.MagicItems) {
                        MagicItemsTabContent(
                            view = view,
                            pendingSpellBit = pendingSpellBit,
                            pendingItemId = pendingItemId,
                            actionNote = actionNote,
                            pickingTarget = pickingTarget,
                            onCast = if (onCastShortcut != null && !actionBusy) triggerSpell else null,
                            onUseItem = if (onUseItem != null && !actionBusy) triggerItem else null,
                        )
                    }
                }
                if (Kh1Tab.Party in visitedTabs) {
                    KeepAliveTabSlot(activeTab == Kh1Tab.Party) {
                        PartyTabContent(view = view, onReport = onReport)
                    }
                }
                if (Kh1Tab.Journal in visitedTabs) {
                    KeepAliveTabSlot(activeTab == Kh1Tab.Journal) {
                        JournalTabContent(
                            view = view,
                            initialRightPane = initialJournalPane,
                            showSpoilers = showSpoilers,
                            inspectedRoomId = inspectedRoomId,
                            onSelectRoom = { inspectedRoomId = it },
                            notes = notes,
                            onAddNote = onAddNote,
                            onToggleNote = onToggleNote,
                            onDeleteNote = onDeleteNote,
                            onClearDoneNotes = onClearDoneNotes,
                            worldGuide = worldGuide,
                        )
                    }
                }
            }
            Tabs(activeTab = activeTab, onSelect = selectTab)
        }
        when (val pick = pickingTarget) {
            is TargetPick.Spell -> if (onCastShortcut != null) {
                TargetPickerOverlay(
                    title = pick.label,
                    party = view.party,
                    onPick = { idx ->
                        pickingTarget = null
                        onCastShortcut(pick.spell.bit, idx)
                    },
                    onDismiss = { pickingTarget = null },
                )
            }
            is TargetPick.Item -> if (onUseItem != null) {
                TargetPickerOverlay(
                    title = pick.label,
                    party = view.party,
                    onPick = { idx ->
                        pickingTarget = null
                        onUseItem(pick.item.id, idx)
                    },
                    onDismiss = { pickingTarget = null },
                )
            }
            null -> Unit
        }
    }
}

@Composable
private fun MapTabContent(
    view: MapView,
    showSpoilers: Boolean,
    pendingSpellBit: Int?,
    actionNote: String?,
    pickingSpell: LearnedSpell?,
    inspectedRoomId: Int?,
    onSelectRoom: (Int?) -> Unit,
    onInspectInJournal: (Int) -> Unit,
    onCast: ((LearnedSpell) -> Unit)?,
    onReport: () -> Unit,
) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        RoomMap(
            view = view,
            modifier = Modifier.weight(1f).fillMaxSize(),
            showSpoilers = showSpoilers,
            inspectedRoomId = inspectedRoomId,
            onSelectRoom = onSelectRoom,
            onInspectInJournal = onInspectInJournal,
        )
        Column(Modifier.width(196.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PartyPanel(view.party, Modifier.fillMaxWidth())
            QuickMagicPanel(
                view = view,
                pendingSpellBit = pendingSpellBit,
                actionNote = actionNote,
                pickingSpell = pickingSpell,
                onCast = onCast,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            ReportButton(onReport)
        }
    }
}

@Composable
private fun Header(
    view: MapView,
    activeTab: Kh1Tab,
    showSpoilers: Boolean,
    onToggleSpoilers: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().kh1Panel().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                buildAnnotatedString {
                    if (view.isGummi && view.rooms.isEmpty()) {
                        withStyle(SpanStyle(color = Kh1Colors.Gold, fontWeight = FontWeight.W700)) {
                            append("GUMMI SHIP")
                        }
                        withStyle(SpanStyle(color = Kh1Colors.Muted, fontWeight = FontWeight.W600)) {
                            append(" · IN TRANSIT")
                        }
                    } else {
                        if (view.isGummi) {
                            withStyle(SpanStyle(color = Kh1Colors.Gold, fontWeight = FontWeight.W700)) {
                                append("GUMMI SHIP · ")
                            }
                        }
                        append(view.worldName.uppercase())
                        withStyle(SpanStyle(color = Kh1Colors.Muted, fontWeight = FontWeight.W600)) {
                            append(" · ${view.roomName.uppercase()}")
                        }
                    }
                },
                color = Kh1Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 17.sp,
                letterSpacing = 1.2.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val hint = view.nextHint
            if (activeTab == Kh1Tab.Map && showSpoilers && !hint.isNullOrBlank()) {
                Text(
                    "Next: $hint",
                    color = Kh1Colors.Gold, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            } else if (activeTab != Kh1Tab.Map && view.busyReason != null) {
                Text(
                    view.busyReason,
                    color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (activeTab == Kh1Tab.MagicItems) {
            val sora = view.party.firstOrNull()
            if (sora != null) {
                val hpFrac = barFraction(sora.hp, sora.maxHp)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        buildAnnotatedString {
                            append("${sora.name} ")
                            withStyle(SpanStyle(color = hpColor(hpFrac))) {
                                append("${sora.hp ?: "--"}/${sora.maxHp ?: "--"}")
                            }
                        },
                        color = Kh1Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 13.sp,
                    )
                    Text(
                        buildAnnotatedString {
                            append("MP ")
                            withStyle(SpanStyle(color = Kh1Colors.Mp)) {
                                append("${sora.mp ?: "--"}/${sora.maxMp ?: "--"}")
                            }
                        },
                        color = Kh1Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 13.sp,
                    )
                }
            }
        }
        if (activeTab == Kh1Tab.Map || activeTab == Kh1Tab.Journal) {
            SpoilerToggleButton(showSpoilers = showSpoilers, onToggle = onToggleSpoilers)
        }
    }
}

@Composable
private fun SpoilerToggleButton(showSpoilers: Boolean, onToggle: () -> Unit) {
    val label = if (showSpoilers) "Hide spoilers" else "Show spoilers"
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.size(44.dp)
            .clip(shape)
            .background(Kh1Colors.Ground, shape)
            .border(2.dp, if (showSpoilers) Kh1Colors.Rim else Kh1Colors.LockedRim, shape)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        val strokeColor = if (showSpoilers) Kh1Colors.Text else Kh1Colors.Dim
        Canvas(Modifier.size(22.dp)) {
            val w = size.width
            val h = size.height
            val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val eye = Path().apply {
                moveTo(w * 0.08f, h * 0.5f)
                cubicTo(w * 0.25f, h * 0.2f, w * 0.75f, h * 0.2f, w * 0.92f, h * 0.5f)
                cubicTo(w * 0.75f, h * 0.8f, w * 0.25f, h * 0.8f, w * 0.08f, h * 0.5f)
                close()
            }
            drawPath(eye, color = strokeColor, style = stroke)
            drawCircle(color = strokeColor, radius = w * 0.125f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
            if (!showSpoilers) {
                drawLine(
                    color = Kh1Colors.Gold,
                    start = Offset(w * 0.15f, h * 0.85f),
                    end = Offset(w * 0.85f, h * 0.15f),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

/** Sora's stats block is not watched in this world (watch budget) or could not be read. */
internal const val NOT_READ_HERE = "Not shown in this world yet"

/** Subtitle text inside an Items tile. */
internal fun itemSubtext(item: StockItem, picking: Boolean = false, pending: Boolean = false): String = when {
    pending -> "× ${item.count} · using…"
    picking -> "× ${item.count} · picking"
    item.actionReason == ACT_ITEM_IN_MENU_ONLY -> "save point only"
    item.count <= 0 || item.actionReason == ACT_ITEM_EMPTY -> "none left"
    else -> "× ${item.count}"
}

/** The status line under the quick panel: busy safety reason first, else transient action feedback, else "Game ready". */
internal fun statusLine(view: MapView, actionNote: String? = null): String? =
    view.busyReason ?: actionNote ?: if (view.canAct) "Game ready" else null

/** Whether [member] can be chosen safely in the target picker (HP is known and > 0 until PC check settles KO order). */
internal fun isTargetSelectable(member: PartyMember): Boolean = member.hp != null && member.hp > 0

/** Index of the lowest-HP living damaged party member (`0 < hp < maxHp`), or null if none qualifies. */
internal fun lowestHpTargetIndex(party: List<PartyMember>): Int? {
    val damaged = party.indices.mapNotNull { i ->
        if (!isTargetSelectable(party[i])) return@mapNotNull null
        val f = barFraction(party[i].hp, party[i].maxHp) ?: return@mapNotNull null
        if (f < 1f) i to f else null
    }
    return damaged.minByOrNull { it.second }?.first
}

/** Subtitle text inside a Magic tile, matching `Magic.dc.html`. */
internal fun spellSubtext(
    spell: LearnedSpell,
    mp: Int?,
    picking: Boolean = false,
    pending: Boolean = false,
): String = when {
    pending -> "${spell.mpCost} MP · casting…"
    picking -> "${spell.mpCost} MP · picking"
    spell.actionReason == actNeedsMp(spell.mpCost) || (mp != null && mp < spell.mpCost) -> "needs ${spell.mpCost} MP"
    spell.actionReason == ACT_NOT_ON_SHORTCUT -> "no shortcut"
    else -> "${spell.mpCost} MP"
}

/** The 3 shortcut slots mapped to learned spells (or null if empty/unlearned); null when shortcuts are unreadable. */
internal fun shortcutSpells(view: MapView): List<Pair<Int, LearnedSpell?>>? {
    val slots = view.actions.shortcuts ?: return null
    return slots.mapIndexed { idx, bit ->
        idx to bit?.let { b -> view.sora.spells.firstOrNull { it.bit == b } }
    }
}

@Composable
private fun QuickMagicPanel(
    view: MapView,
    pendingSpellBit: Int?,
    actionNote: String?,
    pickingSpell: LearnedSpell?,
    onCast: ((LearnedSpell) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val soraMp = view.party.firstOrNull()?.mp
    val shortcuts = shortcutSpells(view)
    Column(
        modifier.kh1Panel().padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "QUICK MAGIC",
            color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W500, fontSize = 12.sp,
            letterSpacing = 1.5.sp,
        )
        when {
            shortcuts == null -> DashedPanelNote("Can't read shortcuts", Modifier.weight(1f))
            shortcuts.all { it.second == null } -> DashedPanelNote("No shortcut spells set", Modifier.weight(1f))
            else -> Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for ((slot, spell) in shortcuts) {
                    if (spell == null) {
                        val shape = RoundedCornerShape(9.dp)
                        Row(
                            Modifier.weight(1f).fillMaxWidth()
                                .clip(shape)
                                .background(Kh1Colors.Room, shape)
                                .dashedBorder(1.dp, Kh1Colors.LockedRim, 9.dp)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Slot ${slot + 1} · Empty",
                                color = Kh1Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val isPicking = pickingSpell?.bit == spell.bit
                        val isPending = pendingSpellBit == spell.bit
                        val enabled = onCast != null && spell.actionReason == null && pendingSpellBit == null
                        val shape = RoundedCornerShape(9.dp)
                        val borderColor = when {
                            isPicking || isPending -> Kh1Colors.Gold
                            enabled -> Kh1Colors.ActionRim
                            else -> Kh1Colors.LockedRim
                        }
                        val fillColor = if (enabled || isPicking || isPending) Kh1Colors.ActionFill else Kh1Colors.Room
                        val rowMod = Modifier.weight(1f).fillMaxWidth()
                            .clip(shape)
                            .background(fillColor, shape)
                            .let { m ->
                                if (enabled || isPicking || isPending) {
                                    m.border(if (isPicking || isPending) 2.5.dp else 1.5.dp, borderColor, shape)
                                } else {
                                    m.dashedBorder(1.5.dp, borderColor, 9.dp)
                                }
                            }
                            .let { m -> if (enabled) m.clickable(role = Role.Button) { onCast?.invoke(spell) } else m }
                            .padding(horizontal = 8.dp)
                        Row(
                            rowMod,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val keyCap = listOf("Y", "X", "A").getOrNull(slot)
                            if (keyCap != null) {
                                Text(
                                    keyCap,
                                    Modifier.border(1.dp, if (enabled || isPicking || isPending) Kh1Colors.Gold else Kh1Colors.LockedRim, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                    color = if (enabled || isPicking || isPending) Kh1Colors.Gold else Kh1Colors.Dim,
                                    fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 10.sp, lineHeight = 12.sp,
                                )
                            }
                            Text(
                                spell.name,
                                color = if (enabled || isPicking || isPending) Color.White else Kh1Colors.Dim,
                                fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 12.sp, lineHeight = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                spellSubtext(spell, soraMp, isPicking, isPending),
                                color = when {
                                    isPicking || isPending -> Kh1Colors.YouCount
                                    enabled -> Kh1Colors.ActionSub
                                    else -> Kh1Colors.Dim
                                },
                                fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        statusLine(view, actionNote)?.let { line ->
            Text(
                line,
                color = if (view.busyReason == null && actionNote == null && view.canAct) Kh1Colors.Muted else Kh1Colors.Gold,
                fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp, lineHeight = 14.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DashedPanelNote(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth()
            .background(Kh1Colors.Room, RoundedCornerShape(10.dp))
            .dashedBorder(1.5.dp, Kh1Colors.LockedRim, 10.dp)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = Kh1Colors.Dim, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun MagicItemsTabContent(
    view: MapView,
    pendingSpellBit: Int?,
    pendingItemId: Int?,
    actionNote: String?,
    pickingTarget: TargetPick?,
    onCast: ((LearnedSpell) -> Unit)?,
    onUseItem: ((StockItem) -> Unit)?,
) {
    val soraMp = view.party.firstOrNull()?.mp
    val pickingSpell = (pickingTarget as? TargetPick.Spell)?.spell
    val pickingItem = (pickingTarget as? TargetPick.Item)?.item
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        InfoPanel("MAGIC · TAP TO CAST", Modifier.weight(1f)) {
            if (!view.sora.known) {
                EmptyNote(NOT_READ_HERE)
            } else if (view.sora.spells.isEmpty()) {
                EmptyNote("No spells learned yet")
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(view.sora.spells.chunked(2)) { rowSpells ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (spell in rowSpells) {
                                val isPicking = pickingSpell?.bit == spell.bit
                                val isPending = pendingSpellBit == spell.bit
                                val enabled = onCast != null && spell.actionReason == null
                                val keyCap = listOf("Y", "X", "A").getOrNull(spell.shortcutSlot ?: -1)
                                val sub = spellSubtext(spell, soraMp, isPicking, isPending)
                                ActionTile(
                                    title = spell.name,
                                    sub = if (keyCap != null) "$keyCap · $sub" else sub,
                                    enabled = enabled,
                                    highlighted = isPicking || isPending,
                                    onClick = { onCast?.invoke(spell) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowSpells.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            if (pendingItemId == null && actionNote != null) {
                Text(actionNote, color = Kh1Colors.Gold, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp)
            } else if (view.sora.known && view.sora.spells.isNotEmpty() && view.sora.spells.none { it.shortcutSlot != null }) {
                Text("Set shortcuts in Customize menu", color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp)
            }
        }
        InfoPanel("ITEMS · TAP TO USE", Modifier.weight(1f)) {
            if (!view.sora.known) {
                EmptyNote(NOT_READ_HERE)
            } else if (view.sora.items.isEmpty()) {
                EmptyNote("No items equipped")
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(view.sora.items.chunked(2)) { rowItems ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (item in rowItems) {
                                val isPicking = pickingItem?.id == item.id
                                val isPending = pendingItemId == item.id
                                val enabled = onUseItem != null && item.actionReason == null
                                ActionTile(
                                    title = item.name,
                                    sub = itemSubtext(item, isPicking, isPending),
                                    enabled = enabled,
                                    highlighted = isPicking || isPending,
                                    onClick = { onUseItem?.invoke(item) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            val rightStatus = if (pendingItemId != null) actionNote else view.busyReason
            rightStatus?.let {
                Text(it, color = Kh1Colors.Gold, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ActionTile(
    title: String,
    sub: String,
    enabled: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    val active = enabled || highlighted
    val mod = modifier.height(52.dp)
        .clip(shape)
        .background(if (active) Kh1Colors.ActionFill else Kh1Colors.Room, shape)
        .let { m ->
            if (highlighted) m.border(3.dp, Kh1Colors.Gold, shape)
            else if (enabled) m.border(2.dp, Kh1Colors.ActionRim, shape)
            else m.dashedBorder(2.dp, Kh1Colors.LockedRim, 12.dp)
        }
        .let { m -> if (enabled) m.clickable(role = Role.Button, onClick = onClick) else m }
    Column(
        mod,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            title,
            color = if (active) Color.White else Kh1Colors.Dim,
            fontFamily = Fredoka, fontWeight = if (highlighted) FontWeight.W700 else FontWeight.W600, fontSize = 15.sp,
            lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            sub,
            color = when {
                highlighted -> Kh1Colors.YouCount
                enabled -> Kh1Colors.ActionSub
                else -> Kh1Colors.Dim
            },
            fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
            lineHeight = 13.sp, maxLines = 1,
        )
    }
}

@Composable
private fun TargetPickerOverlay(
    title: String,
    party: List<PartyMember>,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val lowestIdx = lowestHpTargetIndex(party)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .background(Kh1Colors.Scrim)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        val sheetShape = RoundedCornerShape(18.dp)
        Column(
            Modifier.align(Alignment.BottomCenter)
                .padding(start = 48.dp, end = 48.dp, bottom = 72.dp)
                .fillMaxWidth()
                .clip(sheetShape)
                .background(Kh1Colors.Panel, sheetShape)
                .border(3.dp, Kh1Colors.Gold, sheetShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    "$title · who needs it?",
                    color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 19.sp,
                )
                Text(
                    "runs the game's picker on top",
                    color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((idx, member) in party.withIndex()) {
                    val selectable = isTargetSelectable(member)
                    val isLowest = selectable && idx == lowestIdx
                    val frac = barFraction(member.hp, member.maxHp)
                    val btnShape = RoundedCornerShape(14.dp)
                    val rimColor = when {
                        !selectable -> Kh1Colors.LockedRim
                        isLowest -> Kh1Colors.HpLow
                        else -> Kh1Colors.ActionRim
                    }
                    val colMod = Modifier.weight(1f).height(72.dp)
                        .clip(btnShape)
                        .background(if (selectable) Kh1Colors.ActionFill else Kh1Colors.Room, btnShape)
                        .let { m ->
                            if (selectable) m.border(if (isLowest) 3.dp else 2.dp, rimColor, btnShape)
                            else m.dashedBorder(2.dp, rimColor, 14.dp)
                        }
                        .let { m -> if (selectable) m.clickable(role = Role.Button) { onPick(idx) } else m }
                        .padding(horizontal = 10.dp)
                    Column(
                        colMod,
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            member.name,
                            color = if (selectable) Color.White else Kh1Colors.Dim,
                            fontFamily = Fredoka,
                            fontWeight = if (isLowest) FontWeight.W700 else FontWeight.W600, fontSize = 16.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val hpLine = when {
                            member.hp == null -> "HP unknown"
                            member.hp <= 0 -> "KO'd"
                            isLowest -> "${member.hp} / ${member.maxHp ?: "--"} · lowest"
                            else -> "${member.hp} / ${member.maxHp ?: "--"}"
                        }
                        Text(
                            hpLine,
                            color = when {
                                !selectable -> Kh1Colors.Dim
                                isLowest -> Kh1Colors.HpLow
                                else -> hpColor(frac)
                            },
                            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Kh1Colors.Ground)) {
                            if (frac != null && frac > 0f) {
                                Box(Modifier.fillMaxWidth(frac).height(4.dp).background(if (isLowest) Kh1Colors.HpLow else hpColor(frac)))
                            }
                        }
                    }
                }
            }
            val cancelShape = RoundedCornerShape(12.dp)
            Box(
                Modifier.align(Alignment.CenterHorizontally)
                    .height(44.dp)
                    .clip(cancelShape)
                    .background(Kh1Colors.Ground, cancelShape)
                    .border(2.dp, Kh1Colors.RoomRim, cancelShape)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .padding(horizontal = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Cancel",
                    color = Kh1Colors.TabText, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 14.sp,
                )
            }
        }
    }
}

@Composable
private fun InfoPanel(title: String, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxSize().kh1Panel().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W500, fontSize = 12.sp,
            letterSpacing = 1.5.sp,
        )
        content()
    }
}

@Composable
private fun EmptyNote(text: String) {
    Text(text, color = Kh1Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 13.sp)
}

@Composable
private fun PartyTabContent(view: MapView, onReport: () -> Unit) {
    val shortcutSummary = remember(view.actions.shortcuts, view.sora.spells) {
        val slotLabels = listOf("Y", "X", "A")
        shortcutSpells(view)?.mapIndexed { idx, (_, sp) ->
            "${slotLabels.getOrElse(idx) { "${idx + 1}" }}:${sp?.name ?: "-"}"
        }?.joinToString(" · ") ?: "--"
    }
    val itemBelts = if (view.sora.known) "${view.sora.itemSlots.count { it != null }} / ${view.sora.itemSlots.size.coerceAtLeast(view.sora.items.size)}" else "--"
    val accSummary = if (!view.sora.known) "--"
    else if (view.sora.accessories.isEmpty()) "None"
    else view.sora.accessories.joinToString(" · ")
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PartyPanel(view.party, Modifier.weight(1f).fillMaxWidth())
            if (view.sharedAbilities.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().kh1Panel().padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("SHARED", color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp)
                    for (ab in view.sharedAbilities) {
                        val lvl = if (ab.count > 1) " Lv${ab.count}" else ""
                        Text(
                            "${ab.name}$lvl",
                            Modifier.background(if (ab.equipped) Kh1Colors.You else Kh1Colors.Room, RoundedCornerShape(6.dp))
                                .border(1.dp, if (ab.equipped) Kh1Colors.Gold else Kh1Colors.KeyRim, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            color = if (ab.equipped) Kh1Colors.Gold else Kh1Colors.Muted,
                            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 10.sp,
                            maxLines = 1,
                        )
                    }
                }
            } else if (view.party.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().kh1Panel().padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (m in view.party) {
                        Text(
                            "${m.name.take(3).uppercase()} MP ${m.mp ?: "--"}/${m.maxMp ?: "--"}",
                            color = Kh1Colors.Mp, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp,
                        )
                    }
                }
            }
            ReportButton(onReport)
        }
        Column(
            Modifier.weight(1f).fillMaxSize().kh1Panel().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "SORA · STATS, GEAR & SHORTCUTS",
                color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W500, fontSize = 12.sp,
                letterSpacing = 1.5.sp,
            )
            val sora = view.sora
            StatRow("Level", sora.level?.toString() ?: "--", Kh1Colors.Gold)
            StatRow("Keyblade", sora.weapon ?: "--", Kh1Colors.Text)
            StatRow("Accessories", accSummary, Kh1Colors.Text)
            StatRow("Str / Def", if (sora.known) "${sora.strength ?: "--"} / ${sora.defense ?: "--"}" else "--", Kh1Colors.Text)
            StatRow("AP / Spells", if (sora.known) "${sora.ap ?: "--"} AP · ${sora.spells.size}/7" else "--", Kh1Colors.Mp)
            StatRow("Shortcuts", shortcutSummary, Kh1Colors.ActionSub)
            StatRow("Item Belt", itemBelts, Kh1Colors.Text)
            if (!sora.known) {
                Text("Stats unavailable in this area", color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String, valueColor: Color) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().background(Kh1Colors.Room, shape).border(1.dp, Kh1Colors.KeyRim, shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp)
        Spacer(Modifier.width(8.dp))
        Text(value, color = valueColor, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private enum class RoomChestFilter(val label: String) { All("ALL"), Trinities("TRINITIES"), Unopened("OPEN") }

enum class JournalRightPane { Worlds, Collectibles, Notes, Guide }

@Composable
private fun JournalTabContent(
    view: MapView,
    initialRightPane: JournalRightPane = JournalRightPane.Worlds,
    showSpoilers: Boolean,
    inspectedRoomId: Int?,
    onSelectRoom: (Int?) -> Unit,
    notes: List<FieldNote>,
    onAddNote: (String, String?) -> Unit,
    onToggleNote: (Long) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearDoneNotes: () -> Unit,
    worldGuide: ((Int) -> WorldDef?)?,
) {
    var chestFilter by remember { mutableStateOf(RoomChestFilter.All) }
    var rightPane by remember { mutableStateOf(initialRightPane) }
    var browsingWorldId by remember { mutableStateOf<Int?>(null) }
    var noteDraft by remember { mutableStateOf("") }
    val guideState = rememberGuidePaneState()
    val totalAllChests = remember(view.worlds) { view.worlds.sumOf { it.chestsTotal } }
    val totalTrinities = remember(view.worlds) { view.worlds.sumOf { it.trinitiesTotal } }

    val chestRooms = remember(view.rooms, view.worldChests) {
        view.rooms.filter { it.here || !view.worldChests[it.id].isNullOrEmpty() }
    }
    val hereRoom = remember(view.rooms) { view.rooms.firstOrNull { it.here } }
    val inspectedRoom = remember(view.rooms, inspectedRoomId, hereRoom) {
        inspectedRoomId?.let { id -> view.rooms.firstOrNull { it.id == id } } ?: hereRoom
    }
    val activeRoomChests = remember(view.worldChests, view.roomChests, inspectedRoom) {
        if (inspectedRoom != null && view.worldChests.isNotEmpty()) {
            view.worldChests[inspectedRoom.id].orEmpty()
        } else {
            view.roomChests
        }
    }
    val activeRoomName = inspectedRoom?.label ?: view.roomName
    val viewingOtherRoom = inspectedRoom != null && hereRoom != null && inspectedRoom.id != hereRoom.id

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val openCount = activeRoomChests.count { it.opened == true }
        val filteredChests = remember(activeRoomChests, chestFilter) {
            when (chestFilter) {
                RoomChestFilter.All -> activeRoomChests
                RoomChestFilter.Trinities -> activeRoomChests.filter { it.isTrinity }
                RoomChestFilter.Unopened -> activeRoomChests.filter { it.opened != true }
            }
        }
        val curIdx = chestRooms.indexOfFirst { it.id == inspectedRoom?.id }.coerceAtLeast(0)
        val panelHeading = if (viewingOtherRoom && chestRooms.size > 1) {
            "${activeRoomName.uppercase()} · $openCount/${activeRoomChests.size} (${curIdx + 1}/${chestRooms.size})"
        } else if (viewingOtherRoom) {
            "${activeRoomName.uppercase()} · $openCount / ${activeRoomChests.size}"
        } else {
            "THIS ROOM · $openCount / ${activeRoomChests.size} CHESTS"
        }
        InfoPanel(panelHeading, Modifier.weight(1.0f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                for (f in RoomChestFilter.entries) {
                    val active = f == chestFilter
                    val shape = RoundedCornerShape(6.dp)
                    Box(
                        Modifier.background(if (active) Kh1Colors.You else Kh1Colors.Room, shape)
                            .border(1.dp, if (active) Color.White else Kh1Colors.KeyRim, shape)
                            .clickable(role = Role.Tab) { chestFilter = f }
                            .padding(horizontal = 5.dp, vertical = 3.dp),
                    ) {
                        Text(f.label, color = if (active) Color.White else Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 9.sp, maxLines = 1, softWrap = false)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (chestRooms.size > 1) {
                    val btnShape = RoundedCornerShape(6.dp)
                    if (viewingOtherRoom) {
                        Box(
                            Modifier.background(Kh1Colors.Room, btnShape).border(1.dp, Kh1Colors.Gold, btnShape)
                                .clickable(role = Role.Button) { onSelectRoom(null) }
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        ) { Text("YOU", color = Kh1Colors.Gold, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 9.sp, maxLines = 1, softWrap = false) }
                    }
                    Box(
                        Modifier.background(Kh1Colors.Room, btnShape).border(1.dp, Kh1Colors.KeyRim, btnShape)
                            .clickable(role = Role.Button) {
                                val prev = chestRooms[(curIdx - 1 + chestRooms.size) % chestRooms.size]
                                onSelectRoom(if (prev.id == hereRoom?.id) null else prev.id)
                            }
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) { Text("<", color = Kh1Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 10.sp) }
                    Box(
                        Modifier.background(Kh1Colors.Room, btnShape).border(1.dp, Kh1Colors.KeyRim, btnShape)
                            .clickable(role = Role.Button) {
                                val next = chestRooms[(curIdx + 1) % chestRooms.size]
                                onSelectRoom(if (next.id == hereRoom?.id) null else next.id)
                            }
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) { Text(">", color = Kh1Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 10.sp) }
                }
            }
            if (filteredChests.isEmpty()) {
                val emptyMsg = when (chestFilter) {
                    RoomChestFilter.All -> "No treasure chests tracked in $activeRoomName."
                    RoomChestFilter.Trinities -> "No Trinity chests tracked in $activeRoomName."
                    RoomChestFilter.Unopened -> "All chests opened in $activeRoomName."
                }
                EmptyNote(emptyMsg)
            } else {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filteredChests) { chest ->
                        RoomChestChip(
                            chest = chest,
                            worldName = view.worldName,
                            roomName = activeRoomName,
                            showSpoilers = showSpoilers,
                            notes = notes,
                            onPinNote = { line, tag -> onAddNote(line, tag) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        Column(Modifier.weight(1.35f).fillMaxSize().kh1Panel().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val col = view.collectibles
            val pupLabel = col.puppiesFound?.let { "PUPPIES $it/${col.puppiesTotal}" } ?: "COLLECTIBLES"
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for ((pane, lbl) in listOf(
                    JournalRightPane.Worlds to "WORLDS $totalAllChests·$totalTrinities★",
                    JournalRightPane.Collectibles to pupLabel,
                    JournalRightPane.Notes to "NOTES ${notes.size}",
                    JournalRightPane.Guide to "100% GUIDE",
                )) {
                    val active = rightPane == pane
                    val shape = RoundedCornerShape(7.dp)
                    // Four tabs share the ~270 dp pane on the Thor's 1240 px screen. Width follows label length, so
                    // every label fits at 9 sp; a label that still runs long ellipsizes instead of clipping.
                    Box(
                        Modifier.weight(lbl.length + 2f)
                            .background(if (active) Kh1Colors.You else Kh1Colors.Room, shape)
                            .border(1.dp, if (active) Color.White else Kh1Colors.KeyRim, shape)
                            .clickable(role = Role.Tab) {
                                rightPane = pane
                                if (pane != JournalRightPane.Worlds) browsingWorldId = null
                            }
                            .padding(horizontal = 3.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            lbl,
                            color = if (active) Color.White else Kh1Colors.Muted,
                            fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp,
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            when (rightPane) {
                JournalRightPane.Worlds -> {
                val browsedSummary = browsingWorldId?.let { bid -> view.worlds.firstOrNull { it.id == bid } }
                if (browsedSummary != null) {
                    WorldChecklistPane(
                        summary = browsedSummary,
                        view = view,
                        guideDef = worldGuide?.invoke(browsedSummary.id),
                        showSpoilers = showSpoilers,
                        notes = notes,
                        onBack = { browsingWorldId = null },
                        onPinNote = onAddNote,
                    )
                } else {
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(view.worlds.chunked(2)) { rowWorlds ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (w in rowWorlds) {
                                    val shape = RoundedCornerShape(9.dp)
                                    val isHere = w.current
                                    val canInspect = w.chestsTotal > 0 && (isHere || worldGuide != null)
                                    Column(
                                        Modifier.weight(1f)
                                            .clip(shape)
                                            .background(if (isHere) Kh1Colors.You else Kh1Colors.Room, shape)
                                            .border(if (isHere) 2.dp else 1.dp, if (isHere) Color.White else Kh1Colors.RoomRim, shape)
                                            .let { m -> if (canInspect) m.clickable(role = Role.Button) { browsingWorldId = w.id } else m }
                                            .padding(horizontal = 9.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            w.name,
                                            color = if (isHere) Color.White else Kh1Colors.Text,
                                            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 12.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        val trinityNote = if (w.trinitiesTotal > 0) " · ${w.trinitiesTotal}★" else ""
                                        val chestSummary = when {
                                            w.chestsTotal == 0 -> "${w.roomsTotal} rooms"
                                            isHere -> "${w.chestsOpened ?: "?"}/${w.chestsTotal} chests$trinityNote"
                                            else -> "${w.roomsTotal}rm · ${w.chestsTotal}ch$trinityNote"
                                        }
                                        Text(
                                            chestSummary,
                                            color = if (isHere) Kh1Colors.YouCount else Kh1Colors.Gold,
                                            fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (rowWorlds.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                }
                JournalRightPane.Collectibles -> {
                    CollectiblesPane(col)
                }
                JournalRightPane.Notes -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.weight(1f).height(30.dp).background(Kh1Colors.Ground, RoundedCornerShape(8.dp))
                            .border(1.dp, Kh1Colors.KeyRim, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (noteDraft.isEmpty()) {
                            Text("Make a note (Trinity, Dalmatians, chest…)", color = Kh1Colors.Dim, fontFamily = Nunito, fontSize = 11.sp)
                        }
                        BasicTextField(
                            value = noteDraft,
                            onValueChange = { noteDraft = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Kh1Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp),
                            cursorBrush = SolidColor(Kh1Colors.Gold),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Box(
                        Modifier.height(30.dp).background(Kh1Colors.ActionFill, RoundedCornerShape(8.dp))
                            .border(1.dp, Kh1Colors.ActionRim, RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) {
                                if (noteDraft.isNotBlank()) {
                                    onAddNote(noteDraft, null)
                                    noteDraft = ""
                                }
                            }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("ADD", color = Color.White, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 11.sp) }
                    Box(
                        Modifier.height(30.dp).background(Kh1Colors.Room, RoundedCornerShape(8.dp))
                            .border(1.dp, Kh1Colors.Gold, RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) { onAddNote("${view.worldName} · ${view.roomName}", "ROOM") }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("+ ROOM", color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp) }
                    if (notes.any { it.done }) {
                        Box(
                            Modifier.height(30.dp).background(Kh1Colors.Room, RoundedCornerShape(8.dp))
                                .border(1.dp, Kh1Colors.KeyRim, RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button, onClick = onClearDoneNotes)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text("CLEAR", color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp) }
                    }
                }
                if (notes.isEmpty()) {
                    EmptyNote("No notes yet. Jot reminders for Trinities or locked rooms.")
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(notes, key = { it.id }) { n ->
                            Row(
                                Modifier.fillMaxWidth().background(Kh1Colors.Room, RoundedCornerShape(8.dp))
                                    .border(1.dp, if (n.done) Kh1Colors.RoomRim else Kh1Colors.KeyRim, RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Checkbox) { onToggleNote(n.id) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(if (n.done) "✓" else "○", color = if (n.done) Kh1Colors.Dim else Kh1Colors.Gold, fontFamily = Fredoka, fontSize = 12.sp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    (n.tag?.let { "[$it] " } ?: "") + n.text,
                                    Modifier.weight(1f),
                                    color = if (n.done) Kh1Colors.Dim else Kh1Colors.Text,
                                    fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                                    textDecoration = if (n.done) TextDecoration.LineThrough else TextDecoration.None,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "×",
                                    Modifier.clickable(role = Role.Button) { onDeleteNote(n.id) }.padding(horizontal = 4.dp),
                                    color = Kh1Colors.Muted, fontFamily = Fredoka, fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }
            }
                JournalRightPane.Guide -> {
                    GuidePane(view = view, notes = notes, onPinNote = onAddNote, state = guideState)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.CollectiblesPane(col: CollectiblesSummary) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).background(Kh1Colors.Room, RoundedCornerShape(9.dp)).border(1.dp, Kh1Colors.KeyRim, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("DALMATIANS", color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp)
                Text("${col.puppiesFound ?: "--"} / ${col.puppiesTotal}", color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp)
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                val trios = if (col.puppyTriosFound.isNotEmpty()) col.puppyTriosFound else List(33) { false }
                for (found in trios) {
                    Box(Modifier.weight(1f).height(6.dp).background(if (found) Kh1Colors.Gold else Kh1Colors.Ground, RoundedCornerShape(2.dp)))
                }
            }
        }
        Column(Modifier.width(120.dp).background(Kh1Colors.Room, RoundedCornerShape(9.dp)).border(1.dp, Kh1Colors.KeyRim, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("PAGES", color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp)
                Text("${col.tornPages ?: "--"} / ${col.tornPagesTotal}", color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp)
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                val n = col.tornPages ?: 0
                for (i in 1..col.tornPagesTotal) {
                    Box(Modifier.weight(1f).height(6.dp).background(if (i <= n) Kh1Colors.Gold else Kh1Colors.Ground, RoundedCornerShape(2.dp)))
                }
            }
        }
    }
    val sortedSynth = remember(col.synthMaterials) { col.synthMaterials.sortedByDescending { it.count > 0 } }
    Text("SYNTHESIS MATERIALS (${col.synthMaterials.count { it.count > 0 }}/${col.synthMaterials.size})", color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp)
    if (sortedSynth.isEmpty()) {
        EmptyNote("Synthesis inventory unavailable.")
    } else {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(sortedSynth.chunked(2)) { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in pair) {
                        val has = m.count > 0
                        Row(
                            Modifier.weight(1f).background(Kh1Colors.Room, RoundedCornerShape(7.dp))
                                .border(1.dp, if (has) Kh1Colors.KeyRim else Kh1Colors.RoomRim, RoundedCornerShape(7.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(m.name, Modifier.weight(1f), color = if (has) Kh1Colors.Text else Kh1Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(4.dp))
                            Text("×${m.count}", color = if (has) Kh1Colors.Gold else Kh1Colors.Dim, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 11.sp)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** Drill-down checklist for a tapped world inside Journal -> WORLDS (live opened flags for current world, static guide elsewhere). */
@Composable
private fun ColumnScope.WorldChecklistPane(
    summary: com.diptych.app.kh1.WorldSummary,
    view: MapView,
    guideDef: WorldDef?,
    showSpoilers: Boolean,
    notes: List<FieldNote>,
    onBack: () -> Unit,
    onPinNote: (String, String?) -> Unit,
) {
    val roomGroups: List<Pair<String, List<RoomChest>>> = remember(summary, view, guideDef) {
        if (summary.current) {
            view.rooms.mapNotNull { r ->
                val list = view.worldChests[r.id].orEmpty()
                if (list.isEmpty()) null else r.label to list
            }
        } else if (guideDef != null) {
            val roomNames = guideDef.rooms.associate { it.id to it.name }
            guideDef.chests.groupBy { it.room }.entries.map { (rid, list) ->
                val rName = roomNames[rid] ?: "Room $rid"
                rName to list.map { c -> RoomChest(c.name, c.contents, null, c.requirements, c.isTrinity) }
            }
        } else {
            emptyList()
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "< WORLDS",
            Modifier.clip(RoundedCornerShape(6.dp))
                .background(Kh1Colors.Room)
                .border(1.dp, Kh1Colors.KeyRim, RoundedCornerShape(6.dp))
                .clickable(role = Role.Button, onClick = onBack)
                .padding(horizontal = 7.dp, vertical = 2.dp),
            color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
        )
        Text(
            if (summary.current) "${summary.name} · ${summary.chestsOpened ?: "?"}/${summary.chestsTotal}" else "${summary.name} · ${summary.chestsTotal} chests",
            Modifier.weight(1f),
            color = Kh1Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    if (roomGroups.isEmpty()) {
        EmptyNote("No treasure chests tracked in ${summary.name}.")
    } else {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((rName, chests) in roomGroups) {
                item(key = "hdr_${summary.id}_$rName") {
                    Text(
                        rName.uppercase(),
                        color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
                        letterSpacing = 1.sp, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                items(chests) { chest ->
                    RoomChestChip(
                        chest = chest,
                        worldName = summary.name,
                        roomName = rName,
                        showSpoilers = showSpoilers,
                        notes = notes,
                        onPinNote = onPinNote,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Read-only chest card showing live opened state, optional Trinity/ability requirements, and (when [showSpoilers] is on) reward contents. */
@Composable
private fun RoomChestChip(
    chest: RoomChest,
    worldName: String,
    roomName: String,
    showSpoilers: Boolean,
    notes: List<FieldNote> = emptyList(),
    onPinNote: ((String, String?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(9.dp)
    val done = chest.opened == true
    val cleanName = chest.name
        .removePrefix("$worldName ")
        .removePrefix("$roomName ")
        .trim()
        .ifEmpty { chest.name }
    val reqTag = chest.requirements.firstOrNull()
    val notePrefix = "$worldName · $roomName: $cleanName"
    val pinned = notes.any { it.text.startsWith(notePrefix) }
    Column(
        modifier.background(if (done) Kh1Colors.Room else Kh1Colors.You, shape)
            .border(1.dp, if (done) Kh1Colors.RoomRim else if (chest.isTrinity) Color.White else Kh1Colors.Gold, shape)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (done) "$cleanName ✓" else cleanName,
                Modifier.weight(1f),
                color = if (done) Kh1Colors.Dim else Color.White,
                fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (reqTag != null && !done) {
                Spacer(Modifier.width(4.dp))
                Text(
                    if (chest.isTrinity) "★ $reqTag" else reqTag,
                    color = Kh1Colors.Gold, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 9.sp,
                    maxLines = 1,
                )
            }
            if (!done && onPinNote != null) {
                Spacer(Modifier.width(4.dp))
                Text(
                    if (pinned) "PINNED ✓" else "+NOTE",
                    Modifier.clip(RoundedCornerShape(4.dp))
                        .background(Kh1Colors.Ground)
                        .border(1.dp, if (pinned) Kh1Colors.Gold else Kh1Colors.KeyRim, RoundedCornerShape(4.dp))
                        .let { m ->
                            if (pinned) m else m.clickable(role = Role.Button) {
                                val loot = if (showSpoilers && !chest.contents.isNullOrBlank()) " (${chest.contents})" else ""
                                onPinNote("$notePrefix$loot", if (chest.isTrinity) "TRINITY" else "CHEST")
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    color = if (pinned) Kh1Colors.YouCount else Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 8.sp,
                )
            }
        }
        val sub = when {
            done -> "Opened"
            showSpoilers && !chest.contents.isNullOrBlank() -> chest.contents
            else -> "Unopened"
        }
        Text(
            sub,
            color = if (done) Kh1Colors.Dim else Kh1Colors.YouCount,
            fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ReportButton(onReport: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onReport),
        contentAlignment = Alignment.Center,
    ) {
        Text("This looks wrong", color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp)
    }
}

@Composable
private fun Tabs(activeTab: Kh1Tab, onSelect: (Kh1Tab) -> Unit) {
    Row(Modifier.fillMaxWidth().kh1Panel().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Tab("MAP", active = activeTab == Kh1Tab.Map, Modifier.weight(1f)) { onSelect(Kh1Tab.Map) }
        Tab("MAGIC & ITEMS", active = activeTab == Kh1Tab.MagicItems, Modifier.weight(1.3f)) { onSelect(Kh1Tab.MagicItems) }
        Tab("PARTY", active = activeTab == Kh1Tab.Party, Modifier.weight(1f)) { onSelect(Kh1Tab.Party) }
        Tab("JOURNAL", active = activeTab == Kh1Tab.Journal, Modifier.weight(1f)) { onSelect(Kh1Tab.Journal) }
    }
}

@Composable
private fun Tab(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(44.dp).clip(RoundedCornerShape(10.dp))
            .background(if (active) Kh1Colors.You else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            label,
            color = if (active) Color.White else Kh1Colors.TabText,
            fontFamily = Fredoka,
            fontWeight = if (active) FontWeight.W700 else FontWeight.W600,
            fontSize = 14.sp,
            letterSpacing = 1.sp,
            lineHeight = 16.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun Banner(message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = 420.dp).kh1Panel().padding(horizontal = 28.dp, vertical = 22.dp)) {
            Text(
                message, color = Kh1Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 18.sp,
                letterSpacing = 0.5.sp, textAlign = TextAlign.Center,
            )
        }
    }
}
