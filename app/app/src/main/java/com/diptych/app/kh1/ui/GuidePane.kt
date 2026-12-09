package com.diptych.app.kh1.ui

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.diptych.app.kh1.Kh1Guide
import com.diptych.app.kh1.MapView
import com.diptych.app.kh1.RecipeStatus
import com.diptych.app.kh1.SynthRecipe
import com.diptych.app.kh1.SynthesisStock
import com.diptych.app.kh1.WorldSummary
import com.diptych.app.notes.FieldNote

enum class GuideSubTab(val label: String) { World("THIS WORLD"), Synth("SYNTH"), Endgame("100%") }

/**
 * Guide pane state. The Journal hoists it, so the sub-tab, the picked world and the filters survive a switch to
 * NOTES (to check a pin) and back.
 */
@Stable
class GuidePaneState(initialSubTab: GuideSubTab = GuideSubTab.World) {
    var subTab by mutableStateOf(initialSubTab)

    /** A world picked with < / > or a chip; null follows the player's current world. */
    var pickedWorldId by mutableStateOf<Int?>(null)

    /** The last world the player stood in, so the guide stays put on the Gummi Ship or in unmapped areas. */
    var lastHereWorldId by mutableStateOf<Int?>(null)
    var craftableOnly by mutableStateOf(false)
    var expandedRecipes by mutableStateOf(emptySet<String>())
    var expandedEndgame by mutableStateOf(emptySet<String>())
    var collapsedSections by mutableStateOf(emptySet<String>())
}

@Composable
fun rememberGuidePaneState(initialSubTab: GuideSubTab = GuideSubTab.World): GuidePaneState =
    remember { GuidePaneState(initialSubTab) }

/** The world THIS WORLD shows: the player's pick, else where they are (or last were), else the first guide world. */
internal fun guideWorldId(pickedId: Int?, hereId: Int?, playableIds: List<Int>): Int? =
    pickedId ?: hereId ?: playableIds.firstOrNull()

/** The playable world [delta] steps from [currentId], wrapping. An id outside the list steps onto the first or last world. */
internal fun stepGuideWorld(playableIds: List<Int>, currentId: Int?, delta: Int): Int? {
    if (playableIds.isEmpty()) return null
    val idx = playableIds.indexOf(currentId)
    if (idx < 0) return if (delta >= 0) playableIds.first() else playableIds.last()
    return playableIds[(idx + delta).mod(playableIds.size)]
}

/** The pick to store: choosing the world the player is in clears the pick, so the tab follows them again. */
internal fun pickedWorldFor(targetId: Int?, hereId: Int?): Int? = if (targetId == hereId) null else targetId

/** Short label for a world chip. */
internal fun guideChipLabel(worldName: String): String = when (worldName) {
    "Dive into the Heart" -> "Heart"
    "Destiny Islands" -> "Destiny"
    "Disney Castle" -> "Castle"
    "Traverse Town" -> "Traverse"
    "Deep Jungle" -> "Jungle"
    "100 Acre Wood" -> "100 Acre"
    "Halloween Town" -> "Halloween"
    "Olympus Coliseum" -> "Olympus"
    "Hollow Bastion" -> "Hollow B."
    "End of the World" -> "End/World"
    else -> worldName
}

/** "Here · 3/21 chests · 1/5★" for the current world (live counts), "37 chests · 5★" elsewhere. */
internal fun worldProgressLine(summary: WorldSummary?): String {
    if (summary == null) return ""
    val live = summary.current
    val chests = if (live && summary.chestsOpened != null) {
        "${summary.chestsOpened}/${summary.chestsTotal} chests"
    } else {
        "${summary.chestsTotal} chests"
    }
    val trinities = when {
        summary.trinitiesTotal == 0 -> ""
        live && summary.trinitiesOpened != null -> " · ${summary.trinitiesOpened}/${summary.trinitiesTotal}★"
        else -> " · ${summary.trinitiesTotal}★"
    }
    return (if (live) "Here · " else "") + chests + trinities
}

/** The save's live numbers above the 100% checklist; a null field is not read (yet). */
internal data class Kh1EndgameLive(
    val puppiesFound: Int?,
    val puppiesTotal: Int,
    /** Complete trios (all three puppies of a set found). */
    val puppyTrios: Int?,
    val puppyTriosTotal: Int,
    val tornPages: Int?,
    val tornPagesTotal: Int,
    /** The world the player stands in (live chest and trinity counts), or null between worlds. */
    val here: WorldSummary?,
    /** Materials still short for Ultima Weapon (0 = ready to synthesize); null while synthesis stock isn't read. */
    val ultimaShort: Int?,
)

internal fun kh1EndgameLive(view: MapView): Kh1EndgameLive {
    val col = view.collectibles
    val ultima = Kh1Guide.RECIPES.firstOrNull { it.name == "Ultima Weapon" }
    val stock = col.synthMaterials
    return Kh1EndgameLive(
        puppiesFound = col.puppiesFound,
        puppiesTotal = col.puppiesTotal,
        puppyTrios = col.puppyTriosFound.takeIf { col.puppiesFound != null && it.isNotEmpty() }?.count { it },
        puppyTriosTotal = col.puppiesTotal / 3,
        tornPages = col.tornPages,
        tornPagesTotal = col.tornPagesTotal,
        here = view.worlds.firstOrNull { it.current },
        ultimaShort = if (ultima == null || stock.isEmpty()) null else Kh1Guide.evaluateRecipe(ultima, stock).missing.sumOf { it.second },
    )
}

/** The live tag a 100% section header carries ("Here 3/10★", "Ultima ready"), or null when nothing live fits it. */
internal fun kh1EndgameSectionLive(sectionTitle: String, live: Kh1EndgameLive): String? = when {
    sectionTitle.contains("Trinit", ignoreCase = true) ->
        live.here?.takeIf { it.trinitiesTotal > 0 && it.trinitiesOpened != null }
            ?.let { "Here ${it.trinitiesOpened}/${it.trinitiesTotal}★" }
    sectionTitle.contains("Ultimate", ignoreCase = true) ->
        live.ultimaShort?.let { if (it == 0) "Ultima ready" else "Ultima: $it short" }
    else -> null
}

/** One recipe ingredient against live stock. */
internal data class IngredientLine(val material: String, val have: Int, val need: Int, val farm: String?) {
    val short: Boolean get() = have < need
}

internal data class SynthRow(val recipe: SynthRecipe, val ready: Boolean, val lines: List<IngredientLine>)

/** Have/need per ingredient, from [RecipeStatus.ownedByMaterial] with the raw stock as a fallback. */
internal fun ingredientLines(recipe: SynthRecipe, status: RecipeStatus, stock: List<SynthesisStock>): List<IngredientLine> {
    val byName = stock.associate { it.name.lowercase() to it.count }
    return recipe.ingredients.map { ing ->
        val have = status.ownedByMaterial[ing.material] ?: byName[ing.material.lowercase()] ?: 0
        IngredientLine(ing.material, have, ing.count, Kh1Guide.SYNTH_FARM_SPOTS[ing.material])
    }
}

internal fun synthNoteBase(recipe: SynthRecipe): String = "Synth ${recipe.name}:"

/** "Synth Elixir: need 2× Lucid Shard (Shadow · Traverse Town)", or "Synth Elixir: ready to craft". */
internal fun synthNoteText(recipe: SynthRecipe, lines: List<IngredientLine>): String {
    val missing = lines.filter { it.short }
    if (missing.isEmpty()) return "${synthNoteBase(recipe)} ready to craft"
    return missing.joinToString(", ", prefix = "${synthNoteBase(recipe)} need ") { l ->
        "${l.need - l.have}× ${l.material}" + (l.farm?.let { " ($it)" } ?: "")
    }
}

/** One 100% checklist line, split at its first ": " ("Report 1" / "defeat Jafar (Agrabah)"). */
internal data class GuideItem(val title: String, val detail: String)

internal fun splitGuideEntry(entry: String): GuideItem {
    val cut = entry.indexOf(": ")
    return if (cut <= 0) GuideItem(entry.trim(), "") else GuideItem(entry.substring(0, cut).trim(), entry.substring(cut + 2).trim())
}

internal fun endgameNoteBase(sectionTitle: String, item: GuideItem): String = "$sectionTitle: ${item.title}"

internal fun endgameNoteText(sectionTitle: String, item: GuideItem): String =
    endgameNoteBase(sectionTitle, item) + if (item.detail.isBlank()) "" else " — ${item.detail}"

/** The [FieldNote.tag] for a pin from a 100% section. */
internal fun endgameNoteTag(sectionTitle: String): String = when {
    sectionTitle.contains("Report", ignoreCase = true) -> "REPORT"
    sectionTitle.contains("Trinit", ignoreCase = true) -> "TRINITY"
    sectionTitle.contains("Weapon", ignoreCase = true) -> "WEAPON"
    sectionTitle.contains("Boss", ignoreCase = true) || sectionTitle.contains("Cup", ignoreCase = true) -> "BOSS"
    else -> "100%"
}

/** Whether a note with [base] is pinned. The trailing space keeps "Report 1" from matching "Report 10". */
internal fun List<FieldNote>.hasPin(base: String): Boolean = any { it.text == base || it.text.startsWith("$base ") }

private fun Set<String>.toggled(key: String): Set<String> = if (key in this) this - key else this + key

/**
 * Journal -> 100% GUIDE. THIS WORLD walks the current world's steps, missables, puppies and bosses (it follows the
 * player unless they pick another world), SYNTH checks every recipe against live stock with drop spots, and 100% is
 * the endgame checklist. Every pin goes to the shared field notes via [onPinNote].
 */
@Composable
fun GuidePane(
    view: MapView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
    modifier: Modifier = Modifier,
    state: GuidePaneState = rememberGuidePaneState(),
) {
    val liveHereId = view.worlds.firstOrNull { it.current }?.id
    LaunchedEffect(liveHereId) {
        if (liveHereId != null) {
            state.lastHereWorldId = liveHereId
            // Reaching the picked world resumes following the player.
            if (state.pickedWorldId == liveHereId) state.pickedWorldId = null
        }
    }
    val hereId = liveHereId ?: state.lastHereWorldId
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GuideSubTabs(active = state.subTab, onSelect = { state.subTab = it })
        when (state.subTab) {
            GuideSubTab.World -> WorldGuideTab(view = view, hereId = hereId, state = state)
            GuideSubTab.Synth -> SynthGuideTab(
                stock = view.collectibles.synthMaterials,
                notes = notes,
                onPinNote = onPinNote,
                state = state,
            )
            GuideSubTab.Endgame -> EndgameGuideTab(view = view, notes = notes, onPinNote = onPinNote, state = state)
        }
    }
}

@Composable
private fun GuideSubTabs(active: GuideSubTab, onSelect: (GuideSubTab) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (tab in GuideSubTab.entries) {
            val on = tab == active
            val shape = RoundedCornerShape(7.dp)
            Box(
                Modifier.weight(1f).height(24.dp)
                    .clip(shape)
                    .background(if (on) Kh1Colors.Ground else Kh1Colors.Room, shape)
                    .border(if (on) 1.5.dp else 1.dp, if (on) Kh1Colors.Gold else Kh1Colors.KeyRim, shape)
                    .clickable(role = Role.Tab) { onSelect(tab) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tab.label,
                    color = if (on) Kh1Colors.Gold else Kh1Colors.Muted,
                    fontFamily = Fredoka, fontWeight = if (on) FontWeight.W700 else FontWeight.W600, fontSize = 10.sp,
                    letterSpacing = 0.5.sp, maxLines = 1, softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.WorldGuideTab(view: MapView, hereId: Int?, state: GuidePaneState) {
    val playable = Kh1Guide.WORLDS
    val ids = remember(playable) { playable.map { it.worldId } }
    val shownId = guideWorldId(state.pickedWorldId, hereId, ids)
    val entry = remember(shownId) { shownId?.let { Kh1Guide.worldGuide(it) } }
    val summary = view.worlds.firstOrNull { it.id == shownId }
    val pick: (Int?) -> Unit = { id -> state.pickedWorldId = pickedWorldFor(id, hereId) }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        GuideChip("<", active = false, onClick = { pick(stepGuideWorld(ids, shownId, -1)) }, fontSize = 11.sp, description = "Previous world")
        Column(Modifier.weight(1f)) {
            Text(
                entry?.worldName ?: summary?.name ?: "No world guide",
                color = Kh1Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 13.sp,
                lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val progress = worldProgressLine(summary)
            if (progress.isNotEmpty()) {
                Text(
                    progress,
                    color = if (summary?.current == true) Kh1Colors.Gold else Kh1Colors.Muted,
                    fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp, lineHeight = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (state.pickedWorldId != null && hereId != null) {
            GuideChip("HERE", active = false, accent = true, onClick = { state.pickedWorldId = null }, description = "Back to your current world")
        }
        GuideChip(">", active = false, onClick = { pick(stepGuideWorld(ids, shownId, 1)) }, fontSize = 11.sp, description = "Next world")
    }

    val chipState = rememberLazyListState()
    val shownIdx = ids.indexOf(shownId)
    LaunchedEffect(shownIdx) {
        if (shownIdx >= 0) chipState.animateScrollToItem((shownIdx - 1).coerceAtLeast(0))
    }
    LazyRow(state = chipState, modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(playable) { w ->
            GuideChip(
                guideChipLabel(w.worldName),
                active = w.worldId == shownId,
                accent = w.worldId == hereId,
                onClick = { pick(w.worldId) },
                role = Role.Tab,
            )
        }
    }

    if (entry == null) {
        GuideNote("No guide for this world yet.")
    } else {
        // A fresh scroll position per world, so switching worlds starts at the top.
        val listState = remember(shownId) { LazyListState() }
        val col = view.collectibles
        val puppiesTitle = col.puppiesFound?.let { "PUPPIES · $it/${col.puppiesTotal} FOUND" } ?: "PUPPIES"
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (entry.summary.isNotBlank()) {
                item {
                    Text(
                        entry.summary,
                        color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                        lineHeight = 14.sp,
                    )
                }
            }
            if (entry.steps.isNotEmpty()) item { GuideListCard("STEPS", entry.steps, numbered = true) }
            if (entry.missablesOrRevisits.isNotEmpty()) {
                item { GuideListCard("MISSABLES & REVISITS", entry.missablesOrRevisits, accent = Kh1Colors.HpLow) }
            }
            if (entry.puppies.isNotEmpty()) item { GuideListCard(puppiesTitle, entry.puppies, accent = Kh1Colors.Gold) }
            if (entry.bossesAndUnlocks.isNotEmpty()) item { GuideListCard("BOSSES & UNLOCKS", entry.bossesAndUnlocks) }
        }
    }
}

@Composable
private fun ColumnScope.SynthGuideTab(
    stock: List<SynthesisStock>,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
    state: GuidePaneState,
) {
    val rows = remember(stock) {
        Kh1Guide.RECIPES.map { r ->
            val status = Kh1Guide.evaluateRecipe(r, stock)
            SynthRow(r, status.craftableNow, ingredientLines(r, status, stock))
        }
    }
    val readyCount = rows.count { it.ready }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        GuideChip("ALL ${rows.size}", active = !state.craftableOnly, onClick = { state.craftableOnly = false }, role = Role.Tab)
        GuideChip("CRAFTABLE $readyCount", active = state.craftableOnly, onClick = { state.craftableOnly = true }, role = Role.Tab)
        Spacer(Modifier.weight(1f))
        Text(
            if (stock.isEmpty()) "STOCK NOT READ" else "LIVE STOCK",
            color = if (stock.isEmpty()) Kh1Colors.HpLow else Kh1Colors.Dim,
            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 9.sp, maxLines = 1, softWrap = false,
        )
    }
    val shown = if (state.craftableOnly) rows.filter { it.ready } else rows
    if (shown.isEmpty()) {
        GuideNote(
            if (stock.isEmpty()) "Synthesis inventory isn't readable here yet."
            else "Nothing craftable yet. Check ALL for where to farm.",
        )
    } else {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(shown) { row ->
                val name = row.recipe.name
                SynthRecipeCard(
                    row = row,
                    expanded = name in state.expandedRecipes,
                    pinned = notes.hasPin(synthNoteBase(row.recipe)),
                    onToggle = { state.expandedRecipes = state.expandedRecipes.toggled(name) },
                    onPin = { onPinNote(synthNoteText(row.recipe, row.lines), "SYNTH") },
                )
            }
        }
    }
}

@Composable
private fun SynthRecipeCard(
    row: SynthRow,
    expanded: Boolean,
    pinned: Boolean,
    onToggle: () -> Unit,
    onPin: () -> Unit,
) {
    val recipe = row.recipe
    val shape = RoundedCornerShape(9.dp)
    val shortCount = row.lines.count { it.short }
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(Kh1Colors.Room, shape)
            .border(if (row.ready) 1.5.dp else 1.dp, if (row.ready) Kh1Colors.Hp else Kh1Colors.KeyRim, shape)
            .clickable(
                role = Role.Button,
                onClickLabel = if (expanded) "Hide farm details" else "Show farm details",
                onClick = onToggle,
            )
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    append(recipe.name)
                    withStyle(SpanStyle(color = Kh1Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 9.sp)) {
                        append("  T${recipe.tier}")
                        if (recipe.category.isNotBlank()) append(" · ${recipe.category}")
                    }
                },
                Modifier.weight(1f),
                color = Color.White, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 12.sp,
                lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                if (row.ready) "READY" else "NEED $shortCount",
                color = if (row.ready) Kh1Colors.Hp else Kh1Colors.HpLow,
                fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 9.sp, maxLines = 1, softWrap = false,
            )
            Spacer(Modifier.width(4.dp))
            GuidePinButton(pinned = pinned, what = recipe.name, onPin = onPin)
        }
        for (l in row.lines) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(
                    "${l.have}/${l.need}",
                    Modifier.width(34.dp),
                    color = if (l.short) Kh1Colors.HpLow else Kh1Colors.Gold,
                    fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp, lineHeight = 13.sp,
                    maxLines = 1, softWrap = false,
                )
                // Drop spots show for what's short; tap the card to see them for every ingredient, unclipped.
                val showFarm = l.farm != null && (l.short || expanded)
                Text(
                    buildAnnotatedString {
                        append(l.material)
                        if (showFarm) withStyle(SpanStyle(color = Kh1Colors.Dim)) { append(" · ${l.farm}") }
                    },
                    Modifier.weight(1f),
                    color = if (l.short) Kh1Colors.Text else Kh1Colors.Muted,
                    fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp, lineHeight = 13.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (expanded) {
            Kh1Guide.TIER_UNLOCKS[recipe.tier]?.let { unlock ->
                Text(
                    "Tier ${recipe.tier}: $unlock",
                    color = Kh1Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp, lineHeight = 13.sp,
                )
            }
            if (recipe.note.isNotBlank()) {
                Text(
                    recipe.note,
                    color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp, lineHeight = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.EndgameGuideTab(
    view: MapView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
    state: GuidePaneState,
) {
    val live = remember(view.collectibles, view.worlds) { kh1EndgameLive(view) }
    EndgameLiveSummary(live)
    val sections = remember { Kh1Guide.ENDGAME_SECTIONS.map { it.title to it.entries.map(::splitGuideEntry) } }
    if (sections.isEmpty()) {
        GuideNote("No 100% checklist yet.")
    } else {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for ((title, entries) in sections) {
                val collapsed = title in state.collapsedSections
                item {
                    EndgameSectionHeader(
                        title = title,
                        count = entries.size,
                        pinnedCount = entries.count { notes.hasPin(endgameNoteBase(title, it)) },
                        collapsed = collapsed,
                        onToggle = { state.collapsedSections = state.collapsedSections.toggled(title) },
                        live = kh1EndgameSectionLive(title, live),
                    )
                }
                if (!collapsed) {
                    items(entries) { entry ->
                        val base = endgameNoteBase(title, entry)
                        EndgameItemCard(
                            item = entry,
                            expanded = base in state.expandedEndgame,
                            pinned = notes.hasPin(base),
                            onToggle = { state.expandedEndgame = state.expandedEndgame.toggled(base) },
                            onPin = { onPinNote(endgameNoteText(title, entry), endgameNoteTag(title)) },
                        )
                    }
                }
            }
        }
    }
}

/** Live puppies / torn pages, this world's chests and trinities, and Ultima Weapon materials, read from the save. */
@Composable
private fun EndgameLiveSummary(live: Kh1EndgameLive) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        EndgameLiveTile(
            "PUPPIES ${live.puppiesFound ?: "-"}/${live.puppiesTotal}",
            listOfNotNull(
                live.puppyTrios?.let { "$it/${live.puppyTriosTotal} sets" },
                "Pages ${live.tornPages ?: "-"}/${live.tornPagesTotal}",
            ).joinToString(" · "),
            Modifier.weight(1f),
        )
        val here = live.here
        EndgameLiveTile(
            if (here != null) "HERE · ${guideChipLabel(here.name).uppercase()}" else "HERE",
            if (here == null) {
                "Not in a world"
            } else {
                listOfNotNull(
                    here.chestsOpened?.let { "$it/${here.chestsTotal} chests" } ?: "${here.chestsTotal} chests",
                    here.trinitiesOpened?.takeIf { here.trinitiesTotal > 0 }?.let { "$it/${here.trinitiesTotal}★" },
                ).joinToString(" · ")
            },
            Modifier.weight(1f),
        )
        EndgameLiveTile(
            "ULTIMA WEAPON",
            when (val short = live.ultimaShort) {
                null -> "Stock not read"
                0 -> "Ready to synthesize"
                else -> "$short materials short"
            },
            Modifier.weight(1f),
            accent = live.ultimaShort == 0,
        )
    }
}

@Composable
private fun EndgameLiveTile(title: String, detail: String, modifier: Modifier, accent: Boolean = false) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier.background(Kh1Colors.Room, shape)
            .border(1.dp, if (accent) Kh1Colors.Gold else Kh1Colors.KeyRim, shape)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            title,
            color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 10.sp,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
        Text(
            detail,
            color = if (accent) Kh1Colors.Hp else Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700,
            fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EndgameSectionHeader(
    title: String,
    count: Int,
    pinnedCount: Int,
    collapsed: Boolean,
    onToggle: () -> Unit,
    live: String? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClickLabel = if (collapsed) "Expand" else "Collapse", onClick = onToggle)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (collapsed) "▸" else "▾",
            Modifier.width(14.dp),
            color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
        )
        Text(
            title.uppercase(),
            Modifier.weight(1f),
            color = Kh1Colors.Muted, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
            letterSpacing = 1.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (live != null) {
            Spacer(Modifier.width(4.dp))
            Text(
                live,
                color = Kh1Colors.Hp, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 9.sp,
                maxLines = 1, softWrap = false,
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(
            if (pinnedCount > 0) "$pinnedCount pinned · $count" else "$count",
            color = if (pinnedCount > 0) Kh1Colors.Gold else Kh1Colors.Dim,
            fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 9.sp, maxLines = 1, softWrap = false,
        )
    }
}

@Composable
private fun EndgameItemCard(
    item: GuideItem,
    expanded: Boolean,
    pinned: Boolean,
    onToggle: () -> Unit,
    onPin: () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(Kh1Colors.Room, shape)
            .border(1.dp, if (pinned) Kh1Colors.Gold else Kh1Colors.KeyRim, shape)
            .clickable(role = Role.Button, onClickLabel = if (expanded) "Show less" else "Show more", onClick = onToggle)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.title,
                Modifier.weight(1f),
                color = Color.White, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp,
                lineHeight = 14.sp, maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
            GuidePinButton(pinned = pinned, what = item.title, onPin = onPin)
        }
        if (item.detail.isNotBlank()) {
            Text(
                item.detail,
                color = Kh1Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp,
                lineHeight = 13.sp, maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GuideListCard(title: String, lines: List<String>, numbered: Boolean = false, accent: Color = Kh1Colors.Muted) {
    val shape = RoundedCornerShape(9.dp)
    Column(
        Modifier.fillMaxWidth()
            .background(Kh1Colors.Room, shape)
            .border(1.dp, Kh1Colors.KeyRim, shape)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            title,
            color = accent, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp, letterSpacing = 1.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        lines.forEachIndexed { i, line ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(
                    if (numbered) "${i + 1}." else "•",
                    Modifier.width(18.dp),
                    color = Kh1Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
                    lineHeight = 14.sp,
                )
                Text(
                    line,
                    Modifier.weight(1f),
                    color = Kh1Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                    lineHeight = 14.sp,
                )
            }
        }
    }
}

/** Compact chip: blue when [active], gold-rimmed when [accent] (the player's world, HERE), otherwise quiet. */
@Composable
private fun GuideChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    role: Role = Role.Button,
    fontSize: TextUnit = 9.sp,
    description: String? = null,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier.clip(shape)
            .background(if (active) Kh1Colors.You else Kh1Colors.Room, shape)
            .border(
                1.dp,
                when {
                    active -> Color.White
                    accent -> Kh1Colors.Gold
                    else -> Kh1Colors.KeyRim
                },
                shape,
            )
            .let { m -> if (description != null) m.semantics { contentDescription = description } else m }
            .clickable(role = role, onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = when {
                active -> Color.White
                accent -> Kh1Colors.Gold
                else -> Kh1Colors.Muted
            },
            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = fontSize, maxLines = 1, softWrap = false,
        )
    }
}

/** PIN chip matching the chest cards' +NOTE; once pinned it reads PINNED ✓ and stops taking taps. */
@Composable
private fun GuidePinButton(pinned: Boolean, what: String, onPin: () -> Unit) {
    val shape = RoundedCornerShape(5.dp)
    Text(
        if (pinned) "PINNED ✓" else "PIN",
        Modifier.clip(shape)
            .background(Kh1Colors.Ground, shape)
            .border(1.dp, if (pinned) Kh1Colors.Gold else Kh1Colors.KeyRim, shape)
            .let { m ->
                if (pinned) m else m.clickable(role = Role.Button, onClickLabel = "Pin $what to notes", onClick = onPin)
            }
            .padding(horizontal = 7.dp, vertical = 3.dp),
        color = if (pinned) Kh1Colors.YouCount else Kh1Colors.Gold,
        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp, maxLines = 1, softWrap = false,
    )
}

@Composable
private fun GuideNote(text: String) {
    Text(text, color = Kh1Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp)
}
