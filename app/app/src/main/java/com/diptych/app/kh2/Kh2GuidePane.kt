package com.diptych.app.kh2

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.diptych.app.kh1.ui.Fredoka
import com.diptych.app.kh1.ui.GuideItem
import com.diptych.app.kh1.ui.Nunito
import com.diptych.app.kh1.ui.guideWorldId
import com.diptych.app.kh1.ui.hasPin
import com.diptych.app.kh1.ui.pickedWorldFor
import com.diptych.app.kh1.ui.splitGuideEntry
import com.diptych.app.kh1.ui.stepGuideWorld
import com.diptych.app.notes.FieldNote

enum class Kh2GuideSubTab(val label: String) { World("THIS WORLD"), Synth("SYNTH"), Endgame("100%") }

/** Guide state. The Guide tab sits in a KeepAliveTabSlot, so this survives switching to NOTES and back. */
@Stable
private class Kh2GuideState {
    var subTab by mutableStateOf(Kh2GuideSubTab.World)

    /** A world picked with < / > or a chip; null follows the player's world. */
    var pickedWorldId by mutableStateOf<Int?>(null)

    /** The last guide world the player stood in, kept while on the World Map or in a story-only world. */
    var lastHereWorldId by mutableStateOf<Int?>(null)
    var craftableOnly by mutableStateOf(false)
    var expandedRecipes by mutableStateOf(emptySet<String>())
    var expandedEndgame by mutableStateOf(emptySet<String>())
    var collapsedSections by mutableStateOf(emptySet<String>())
}

/** Short label for a world chip (the game's internal codes like HE / EH mean little to players). */
internal fun kh2GuideChipLabel(worldName: String): String = when (worldName) {
    "Twilight Town" -> "Twilight"
    "Hollow Bastion" -> "Hollow B."
    "Beast's Castle" -> "Beast's C."
    "Olympus Coliseum" -> "Olympus"
    "The Land of Dragons" -> "Dragons"
    "100 Acre Wood" -> "100 Acre"
    "Pride Land" -> "Pride Land"
    "Disney Castle" -> "Disney C."
    "Timeless River" -> "Timeless R."
    "Halloween Town" -> "Halloween"
    "Space Paranoids" -> "Space P."
    "The World That Never Was" -> "TWTNW"
    else -> worldName
}

/** One recipe ingredient against live stock; an unread count (null) counts as 0. */
internal data class Kh2IngredientLine(val material: String, val have: Int, val need: Int, val farm: String?) {
    val short: Boolean get() = have < need
}

internal data class Kh2SynthRow(val recipe: Kh2SynthRecipe, val ready: Boolean, val lines: List<Kh2IngredientLine>)

internal fun kh2IngredientLines(recipe: Kh2SynthRecipe, status: Kh2RecipeStatus, stock: List<Kh2SynthView>): List<Kh2IngredientLine> {
    val byName = stock.associate { it.name.lowercase() to (it.count ?: 0).coerceAtLeast(0) }
    return recipe.ingredients.map { ing ->
        val have = status.ownedByMaterial[ing.material] ?: byName[ing.material.lowercase()] ?: 0
        Kh2IngredientLine(ing.material, have, ing.count, Kh2Guide.SYNTH_FARM_SPOTS[ing.material])
    }
}

internal fun kh2SynthRows(stock: List<Kh2SynthView>): List<Kh2SynthRow> = Kh2Guide.RECIPES.map { r ->
    val status = Kh2Guide.evaluateRecipe(r, stock)
    Kh2SynthRow(r, status.craftableNow, kh2IngredientLines(r, status, stock))
}

internal fun kh2SynthNoteBase(recipe: Kh2SynthRecipe): String = "Synth ${recipe.name}:"

/** "Synth Ultima Weapon: need 1× Orichalcum+ (farm spot)", or "Synth Ultima Weapon: ready to craft". */
internal fun kh2SynthNoteText(recipe: Kh2SynthRecipe, lines: List<Kh2IngredientLine>): String {
    val missing = lines.filter { it.short }
    if (missing.isEmpty()) return "${kh2SynthNoteBase(recipe)} ready to craft"
    return missing.joinToString(", ", prefix = "${kh2SynthNoteBase(recipe)} need ") { l ->
        "${l.need - l.have}× ${l.material}" + (l.farm?.let { " ($it)" } ?: "")
    }
}

internal fun kh2EndgameNoteBase(sectionTitle: String, item: GuideItem): String = "$sectionTitle: ${item.title}"

internal fun kh2EndgameNoteText(sectionTitle: String, item: GuideItem): String =
    kh2EndgameNoteBase(sectionTitle, item) + if (item.detail.isBlank()) "" else " — ${item.detail}"

/** The [FieldNote.tag] for a pin from a 100% section, reusing the Notes tab's tags where one fits. */
internal fun kh2EndgameNoteTag(sectionTitle: String): String {
    fun has(s: String) = sectionTitle.contains(s, ignoreCase = true)
    return when {
        has("Drive") || has("Form") || has("Summon") -> "FORM"
        has("Proof") || has("Crown") -> "PROOF"
        has("Weapon") -> "WEAPON"
        has("Cup") || has("Boss") || has("Data") -> "BOSS"
        else -> "100%"
    }
}

/**
 * Whether the save already settles a 100% line, judged from its title: a proof in hand, a whole boss group from
 * [Kh2MapView.endgameChecks] ("Data Organization XIII", "Absent Silhouettes"), a drive form at its top level, or one
 * defeated boss ("Data Roxas" beats the shorter story "Roxas"). Null when nothing live matches.
 */
internal fun kh2LiveDone(
    title: String,
    proofs: Kh2ProofsState?,
    checks: List<Kh2EndgameView>,
    forms: Kh2FormsState? = null,
): Boolean? {
    fun has(s: String) = title.contains(s, ignoreCase = true)
    when {
        has("Proof of Connection") -> return proofs?.connection?.let { it > 0 }
        has("Proof of Nonexistence") -> return proofs?.nonexistence?.let { it > 0 }
        has("Proof of Peace") -> return proofs?.peace?.let { it > 0 }
        // The full Data Organization includes the Data Absent Silhouettes; its proof settles it on its own.
        has("Data Organization") ->
            return if ((proofs?.nonexistence ?: 0) > 0) true else kh2AllDefeated(checks, KH2_DATA_ORG, KH2_ABSENT_SILHOUETTE)
        has("Absent Silhouette") -> return kh2AllDefeated(checks, KH2_ABSENT_SILHOUETTE)
    }
    kh2FormFor(title, forms)?.let { f -> return f.level?.let { it >= KH2_FORM_MAX_LEVEL } }
    fun key(c: Kh2EndgameView) = c.name.substringBefore(" (").trim()
    return checks.filter { key(it).isNotEmpty() && has(key(it)) }.maxByOrNull { key(it).length }?.defeated
}

internal const val KH2_DATA_ORG = "Data Org XIII"
internal const val KH2_ABSENT_SILHOUETTE = "Absent Silhouette"

/** True when every check in [categories] is defeated, false once one is known not to be, null while unread. */
internal fun kh2AllDefeated(checks: List<Kh2EndgameView>, vararg categories: String): Boolean? {
    val group = checks.filter { it.category in categories }
    return when {
        group.isEmpty() -> null
        group.all { it.defeated == true } -> true
        group.any { it.defeated == false } -> false
        else -> null
    }
}

/** A drive form's top level (the game caps every form at LV 7). */
internal const val KH2_FORM_MAX_LEVEL = 7

/**
 * The live drive form behind a "Drive Form & Summon Leveling" line, matched on the title's first word ("Valor",
 * "Limit (FM)", ...); null for other lines or before forms are read.
 */
internal fun kh2FormFor(title: String, forms: Kh2FormsState?): Kh2FormState? {
    if (forms == null) return null
    return when (title.trim().substringBefore(' ').substringBefore(':').lowercase()) {
        "valor" -> forms.valor
        "wisdom" -> forms.wisdom
        "limit" -> forms.limit
        "master" -> forms.master
        "final" -> forms.final
        else -> null
    }
}

/** "LV 5/7", "LOCKED", or null while the form is unread; the same wording as the FORMS panel. */
internal fun kh2FormTag(form: Kh2FormState?): String? = when {
    form == null -> null
    form.unlocked == false -> "LOCKED"
    form.level == null -> null
    else -> "LV ${form.level}/$KH2_FORM_MAX_LEVEL"
}

/** Short label for an endgame check category in the live boss tile. */
internal fun kh2CategoryShort(category: String): String = when (category) {
    "Superboss" -> "Super"
    "Data Org XIII" -> "Data"
    "Absent Silhouette" -> "AS"
    "Story Boss" -> "Story"
    else -> category
}

private fun Set<String>.toggled(key: String): Set<String> = if (key in this) this - key else this + key

/**
 * GUIDE tab. THIS WORLD walks the world's 1st and 2nd visits, puzzles/missables and bosses, following the player
 * unless they pick another world. SYNTH checks every recipe against live stock with farm spots. 100% shows live
 * proofs, reports and bosses above the endgame checklist. Pins go to the shared field notes via [onPinNote].
 */
@Composable
fun Kh2GuidePane(
    view: Kh2MapView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = remember { Kh2GuideState() }
    val playableIds = remember { Kh2Guide.WORLDS.map { it.worldId } }
    val liveHereId = view.worldId?.takeIf { it in playableIds }
    LaunchedEffect(liveHereId) {
        if (liveHereId != null) {
            state.lastHereWorldId = liveHereId
            // Reaching the picked world resumes following the player.
            if (state.pickedWorldId == liveHereId) state.pickedWorldId = null
        }
    }
    val hereId = liveHereId ?: state.lastHereWorldId
    val synthRows = remember(view.synthMaterials) { kh2SynthRows(view.synthMaterials) }

    Column(modifier.fillMaxSize().kh2Panel().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Kh2GuideSubTab.entries.forEach { st ->
                val on = state.subTab == st
                Text(
                    st.label,
                    Modifier.clip(RoundedCornerShape(7.dp))
                        .background(if (on) Kh2Colors.Gold else Kh2Colors.PanelAlt)
                        .border(1.dp, if (on) Kh2Colors.Gold else Kh2Colors.RoomRim, RoundedCornerShape(7.dp))
                        .clickable(role = Role.Tab) { state.subTab = st }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    color = if (on) Kh2Colors.Ground else Kh2Colors.Muted,
                    fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp, maxLines = 1, softWrap = false,
                )
            }
            Spacer(Modifier.weight(1f))
            val summary = when (state.subTab) {
                Kh2GuideSubTab.World -> if (state.pickedWorldId != null) "Browsing" else "Following you"
                Kh2GuideSubTab.Synth -> "${synthRows.count { it.ready }}/${synthRows.size} craftable"
                Kh2GuideSubTab.Endgame -> {
                    val reports = view.reportsMask?.let { Integer.bitCount(it and 0x1FFF) }
                    "Proofs ${view.proofs?.count ?: 0}/3 · Reports ${reports ?: "-"}/13"
                }
            }
            Text(
                summary,
                color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp,
                maxLines = 1, softWrap = false,
            )
        }
        when (state.subTab) {
            Kh2GuideSubTab.World -> Kh2WorldGuide(view = view, hereId = hereId, playableIds = playableIds, state = state)
            Kh2GuideSubTab.Synth -> Kh2SynthGuide(
                rows = synthRows,
                stockKnown = view.synthMaterials.any { it.count != null },
                notes = notes,
                onPinNote = onPinNote,
                state = state,
            )
            Kh2GuideSubTab.Endgame -> Kh2EndgameGuide(view = view, notes = notes, onPinNote = onPinNote, state = state)
        }
    }
}

@Composable
private fun ColumnScope.Kh2WorldGuide(view: Kh2MapView, hereId: Int?, playableIds: List<Int>, state: Kh2GuideState) {
    val shownId = guideWorldId(state.pickedWorldId, hereId, playableIds)
    val entry = remember(shownId) { Kh2Guide.worldGuide(shownId) }
    val group = view.worldChestGroups.firstOrNull { it.worldId == shownId }
    val pick: (Int?) -> Unit = { id -> state.pickedWorldId = pickedWorldFor(id, hereId) }
    val isHere = shownId != null && shownId == view.worldId

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Kh2GuideChip("<", active = false, onClick = { pick(stepGuideWorld(playableIds, shownId, -1)) }, fontSize = 12.sp, description = "Previous world")
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    entry.worldName.uppercase(),
                    Modifier.weight(1f, fill = false),
                    color = Kh2Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (isHere) {
                    Text(
                        "YOU ARE HERE",
                        Modifier.border(1.dp, Kh2Colors.Gold, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                        color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 9.sp,
                        maxLines = 1, softWrap = false,
                    )
                }
            }
            Text(
                group?.let { "Chests ${it.opened}/${it.total} · ${it.total - it.opened} left" } ?: "No tracked chests",
                color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (state.pickedWorldId != null && hereId != null) {
            Kh2GuideChip("HERE", active = false, accent = true, onClick = { state.pickedWorldId = null }, description = "Back to your current world")
        }
        Kh2GuideChip(">", active = false, onClick = { pick(stepGuideWorld(playableIds, shownId, 1)) }, fontSize = 12.sp, description = "Next world")
    }

    val chipState = rememberLazyListState()
    val shownIdx = playableIds.indexOf(shownId)
    LaunchedEffect(shownIdx) {
        if (shownIdx >= 0) chipState.animateScrollToItem((shownIdx - 1).coerceAtLeast(0))
    }
    LazyRow(state = chipState, modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        items(Kh2Guide.WORLDS) { w ->
            Kh2GuideChip(
                kh2GuideChipLabel(w.worldName),
                active = w.worldId == shownId,
                accent = w.worldId == hereId,
                onClick = { pick(w.worldId) },
                role = Role.Tab,
            )
        }
    }

    val hasLists = entry.visit1Steps.isNotEmpty() || entry.visit2Steps.isNotEmpty() ||
        entry.puzzleAndMissables.isNotEmpty() || entry.bossesAndUnlocks.isNotEmpty()
    if (!hasLists) {
        Kh2GuideNote(entry.summary.ifBlank { "No guide for this world yet." })
    } else {
        // Fresh scroll positions per world, so switching worlds starts at the top.
        val leftState = remember(shownId) { LazyListState() }
        val rightState = remember(shownId) { LazyListState() }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LazyColumn(Modifier.weight(1f).fillMaxSize(), state = leftState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (entry.summary.isNotBlank()) {
                    item {
                        Text(
                            entry.summary,
                            color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                            lineHeight = 14.sp,
                        )
                    }
                }
                if (entry.visit1Steps.isNotEmpty()) item { Kh2GuideListCard("1ST VISIT", entry.visit1Steps, numbered = true) }
                if (entry.visit2Steps.isNotEmpty()) item { Kh2GuideListCard("2ND VISIT", entry.visit2Steps, numbered = true) }
            }
            LazyColumn(Modifier.weight(1f).fillMaxSize(), state = rightState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (entry.puzzleAndMissables.isNotEmpty()) {
                    item { Kh2GuideListCard("PUZZLES & MISSABLES", entry.puzzleAndMissables, accent = Kh2Colors.HpLow) }
                }
                if (entry.bossesAndUnlocks.isNotEmpty()) {
                    item { Kh2GuideListCard("BOSSES & UNLOCKS", entry.bossesAndUnlocks, accent = Kh2Colors.Valor) }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Kh2SynthGuide(
    rows: List<Kh2SynthRow>,
    stockKnown: Boolean,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
    state: Kh2GuideState,
) {
    val readyCount = rows.count { it.ready }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("SYNTHESIS RECIPES", color = Kh2Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        Text(
            if (stockKnown) "LIVE STOCK" else "STOCK NOT READ",
            color = if (stockKnown) Kh2Colors.Dim else Kh2Colors.HpLow,
            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 9.sp, maxLines = 1, softWrap = false,
        )
        Kh2FilterChip("ALL ${rows.size}", on = !state.craftableOnly) { state.craftableOnly = false }
        Kh2FilterChip("CRAFTABLE $readyCount", on = state.craftableOnly) { state.craftableOnly = true }
    }
    val shown = if (state.craftableOnly) rows.filter { it.ready } else rows
    if (shown.isEmpty()) {
        Kh2GuideNote(
            if (!stockKnown) "Synthesis stock isn't readable yet."
            else if (rows.isEmpty()) "No recipes in the guide yet."
            else "Nothing craftable yet. Check ALL for where to farm.",
        )
    } else {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(shown) { row ->
                val name = row.recipe.name
                Kh2RecipeCard(
                    row = row,
                    expanded = name in state.expandedRecipes,
                    pinned = notes.hasPin(kh2SynthNoteBase(row.recipe)),
                    onToggle = { state.expandedRecipes = state.expandedRecipes.toggled(name) },
                    onPin = { onPinNote(kh2SynthNoteText(row.recipe, row.lines), "SYNTH") },
                )
            }
        }
    }
}

@Composable
private fun Kh2RecipeCard(
    row: Kh2SynthRow,
    expanded: Boolean,
    pinned: Boolean,
    onToggle: () -> Unit,
    onPin: () -> Unit,
) {
    val recipe = row.recipe
    val shape = RoundedCornerShape(8.dp)
    val shortCount = row.lines.count { it.short }
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(if (row.ready) Kh2Colors.Room else Kh2Colors.PanelAlt, shape)
            .border(1.dp, if (row.ready) Kh2Colors.Hp else Kh2Colors.RoomRim.copy(alpha = 0.6f), shape)
            .clickable(
                role = Role.Button,
                onClickLabel = if (expanded) "Hide farm details" else "Show farm details",
                onClick = onToggle,
            )
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                buildAnnotatedString {
                    append(recipe.name)
                    if (recipe.category.isNotBlank()) {
                        withStyle(SpanStyle(color = Kh2Colors.Muted, fontWeight = FontWeight.W700, fontSize = 10.sp)) {
                            append("  ${recipe.category}")
                        }
                    }
                },
                Modifier.weight(1f),
                color = Kh2Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (row.ready) "READY" else "NEED $shortCount",
                color = if (row.ready) Kh2Colors.Hp else Kh2Colors.HpLow,
                fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 10.sp, maxLines = 1, softWrap = false,
            )
            Kh2NoteButton(pinned = pinned, what = recipe.name, onPin = onPin)
        }
        for (l in row.lines) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(
                    "${l.have}/${l.need}",
                    Modifier.width(40.dp),
                    color = if (l.short) Kh2Colors.HpLow else Kh2Colors.Gold,
                    fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp, lineHeight = 14.sp,
                    textAlign = TextAlign.End, maxLines = 1, softWrap = false,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    l.material,
                    Modifier.width(140.dp),
                    color = if (l.short) Kh2Colors.Text else Kh2Colors.Muted,
                    fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp, lineHeight = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                // Farm spots show for what's short; tap the card to see them for every ingredient, unclipped.
                val farm = l.farm?.takeIf { l.short || expanded }.orEmpty()
                Text(
                    farm,
                    Modifier.weight(1f),
                    color = Kh2Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp,
                    lineHeight = 14.sp, maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (expanded && recipe.note.isNotBlank()) {
            Text(
                recipe.note,
                color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp, lineHeight = 13.sp,
            )
        }
    }
}

@Composable
private fun ColumnScope.Kh2EndgameGuide(
    view: Kh2MapView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
    state: Kh2GuideState,
) {
    Kh2LiveSummary(view)
    val sections = remember { Kh2Guide.ENDGAME_SECTIONS.map { it.title to it.entries.map(::splitGuideEntry) } }
    if (sections.isEmpty()) {
        Kh2GuideNote("No 100% checklist yet.")
    } else {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for ((title, entries) in sections) {
                val collapsed = title in state.collapsedSections
                item {
                    Kh2SectionHeader(
                        title = title,
                        count = entries.size,
                        pinnedCount = entries.count { notes.hasPin(kh2EndgameNoteBase(title, it)) },
                        collapsed = collapsed,
                        onToggle = { state.collapsedSections = state.collapsedSections.toggled(title) },
                    )
                }
                if (!collapsed) {
                    // Only the leveling section's lines name a form ("Valor: ...", "Final: ...").
                    val forms = view.forms.takeIf { title.contains("Drive", ignoreCase = true) }
                    items(entries) { entry ->
                        val base = kh2EndgameNoteBase(title, entry)
                        Kh2EndgameCard(
                            item = entry,
                            done = kh2LiveDone(entry.title, view.proofs, view.endgameChecks, forms) == true,
                            liveTag = kh2FormTag(kh2FormFor(entry.title, forms)),
                            expanded = base in state.expandedEndgame,
                            pinned = notes.hasPin(base),
                            onToggle = { state.expandedEndgame = state.expandedEndgame.toggled(base) },
                            onPin = { onPinNote(kh2EndgameNoteText(title, entry), kh2EndgameNoteTag(title)) },
                        )
                    }
                }
            }
        }
    }
}

/** Live proofs / Ansem reports / boss tiles read from the save. */
@Composable
private fun Kh2LiveSummary(view: Kh2MapView) {
    val proofs = view.proofs
    val mask = view.reportsMask
    val checks = view.endgameChecks
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Kh2SummaryTile("PROOFS ${proofs?.count ?: 0}/3", Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for ((label, have) in listOf(
                    "CONN" to proofs?.connection,
                    "NONEX" to proofs?.nonexistence,
                    "PEACE" to proofs?.peace,
                )) {
                    val got = (have ?: 0) > 0
                    Text(
                        if (got) "$label ✓" else label,
                        Modifier.weight(1f)
                            .background(Kh2Colors.PanelAlt, RoundedCornerShape(4.dp))
                            .border(1.dp, if (got) Kh2Colors.Hp else Kh2Colors.Dim.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                            .padding(vertical = 2.dp),
                        color = if (got) Kh2Colors.Hp else Kh2Colors.Dim,
                        fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 8.sp, textAlign = TextAlign.Center,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val reportCount = mask?.let { Integer.bitCount(it and 0x1FFF) }
        Kh2SummaryTile("REPORTS ${reportCount ?: "-"}/13", Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (i in 0 until 13) {
                    val found = mask != null && ((mask ushr i) and 1) != 0
                    Box(
                        Modifier.weight(1f).height(8.dp)
                            .background(if (found) Kh2Colors.Gold else Kh2Colors.PanelAlt, RoundedCornerShape(2.dp))
                            .border(1.dp, if (found) Kh2Colors.Gold else Kh2Colors.Dim.copy(alpha = 0.35f), RoundedCornerShape(2.dp)),
                    )
                }
            }
        }
        val defeated = checks.count { it.defeated == true }
        Kh2SummaryTile("BOSSES $defeated/${checks.size}", Modifier.weight(1f)) {
            val byCategory = remember(checks) {
                checks.groupBy { it.category }.entries.joinToString(" · ") { (cat, list) ->
                    "${kh2CategoryShort(cat)} ${list.count { it.defeated == true }}/${list.size}"
                }
            }
            Text(
                byCategory.ifEmpty { "Not read yet" },
                color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 9.sp, lineHeight = 11.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Kh2SummaryTile(title: String, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.background(Kh2Colors.Room, RoundedCornerShape(8.dp))
            .border(1.dp, Kh2Colors.RoomRim, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            title,
            color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
            maxLines = 1, softWrap = false,
        )
        content()
    }
}

@Composable
private fun Kh2SectionHeader(title: String, count: Int, pinnedCount: Int, collapsed: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClickLabel = if (collapsed) "Expand" else "Collapse", onClick = onToggle)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (collapsed) "▸" else "▾",
            Modifier.width(16.dp),
            color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp,
        )
        Text(
            title.uppercase(),
            Modifier.weight(1f),
            color = Kh2Colors.Rim, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
            letterSpacing = 0.8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            if (pinnedCount > 0) "$pinnedCount pinned · $count" else "$count",
            color = if (pinnedCount > 0) Kh2Colors.Gold else Kh2Colors.Dim,
            fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp, maxLines = 1, softWrap = false,
        )
    }
}

@Composable
private fun Kh2EndgameCard(
    item: GuideItem,
    done: Boolean,
    liveTag: String? = null,
    expanded: Boolean,
    pinned: Boolean,
    onToggle: () -> Unit,
    onPin: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(if (done) Kh2Colors.PanelAlt else Kh2Colors.Room, shape)
            .border(1.dp, if (done) Kh2Colors.Hp else if (pinned) Kh2Colors.Gold else Kh2Colors.RoomRim, shape)
            .clickable(role = Role.Button, onClickLabel = if (expanded) "Show less" else "Show more", onClick = onToggle)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (done) "${item.title} ✓" else item.title,
                color = if (done) Kh2Colors.Hp else Kh2Colors.Text,
                fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp, lineHeight = 14.sp,
                maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            )
            if (item.detail.isNotBlank()) {
                Text(
                    item.detail,
                    color = if (done) Kh2Colors.Dim else Kh2Colors.Muted,
                    fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp, lineHeight = 13.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (liveTag != null) {
            Text(
                liveTag,
                color = if (done) Kh2Colors.Hp else Kh2Colors.Text,
                fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp, maxLines = 1, softWrap = false,
            )
        }
        // Like the ENDGAME list: nothing left to pin once the save shows it done.
        if (!done) Kh2NoteButton(pinned = pinned, what = item.title, onPin = onPin)
    }
}

@Composable
private fun Kh2GuideListCard(title: String, lines: List<String>, numbered: Boolean = false, accent: Color = Kh2Colors.Rim) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier.fillMaxWidth()
            .background(Kh2Colors.Room, shape)
            .border(1.dp, Kh2Colors.RoomRim.copy(alpha = 0.6f), shape)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            title,
            color = accent, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp, letterSpacing = 0.8.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        lines.forEachIndexed { i, line ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(
                    if (numbered) "${i + 1}." else "•",
                    Modifier.width(20.dp),
                    color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 10.sp,
                    lineHeight = 14.sp,
                )
                Text(
                    line,
                    Modifier.weight(1f),
                    color = Kh2Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                    lineHeight = 14.sp,
                )
            }
        }
    }
}

/** World chip / nav button in the Chests-tab chip style: blue when [active], gold-rimmed when [accent]. */
@Composable
private fun Kh2GuideChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    accent: Boolean = false,
    role: Role = Role.Button,
    fontSize: TextUnit = 11.sp,
    description: String? = null,
) {
    val shape = RoundedCornerShape(7.dp)
    Text(
        label,
        Modifier.clip(shape)
            .background(if (active) Kh2Colors.You else Kh2Colors.Room)
            .border(
                1.dp,
                when {
                    active -> Color.White
                    accent -> Kh2Colors.Gold
                    else -> Kh2Colors.RoomRim
                },
                shape,
            )
            .let { m -> if (description != null) m.semantics { contentDescription = description } else m }
            .clickable(role = role, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        color = when {
            active -> Color.White
            accent -> Kh2Colors.Gold
            else -> Kh2Colors.Muted
        },
        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = fontSize, maxLines = 1, softWrap = false,
    )
}

/** ALL / CRAFTABLE filter, styled like the Chests tab's filters. */
@Composable
private fun Kh2FilterChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (on) Kh2Colors.You else Kh2Colors.PanelAlt)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        color = if (on) Color.White else Kh2Colors.Muted,
        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp, maxLines = 1, softWrap = false,
    )
}

/** +NOTE / PINNED ✓, matching the chest and boss rows. */
@Composable
private fun Kh2NoteButton(pinned: Boolean, what: String, onPin: () -> Unit) {
    Text(
        if (pinned) "PINNED ✓" else "+NOTE",
        Modifier.clip(RoundedCornerShape(5.dp))
            .background(Kh2Colors.Ground)
            .border(1.dp, if (pinned) Kh2Colors.Gold else Kh2Colors.RoomRim, RoundedCornerShape(5.dp))
            .let { m -> if (pinned) m else m.clickable(role = Role.Button, onClickLabel = "Pin $what to notes", onClick = onPin) }
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = if (pinned) Color.White else Kh2Colors.Gold,
        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp, maxLines = 1, softWrap = false,
    )
}

@Composable
private fun Kh2GuideNote(text: String) {
    Text(text, color = Kh2Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp)
}
