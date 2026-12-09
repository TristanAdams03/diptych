package com.diptych.app.ttw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.diptych.app.LoopStatus
import com.diptych.app.kh1.ui.ConnectionLabel
import com.diptych.app.notes.FieldNote
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The Pip-Boy's stock green: the theme until the game reports its own colour, or when that one is unreadable. */
val PIP_GREEN = Color(0xFF1AFF80)

enum class TtwTab(val label: String) {
    Status("STAT"),
    Gear("GEAR"),
    Char("CHAR"),
    Quests("QUESTS"),
    World("WORLD"),
}

private enum class GearCategory(val label: String) {
    Weapons("WEAPONS"),
    Armor("APPAREL"),
    Aid("AID"),
    Ammo("AMMO"),
    Misc("MISC"),
}

/** Which of TTW's two wastelands the player is in, from its `bInDCWasteland` / `bInNVWasteland` globals. */
enum class Wasteland(val label: String) {
    Capital("CAPITAL WASTELAND"), Mojave("MOJAVE WASTELAND"), Unknown("WASTELAND UNKNOWN")
}

fun wasteland(s: TtwState?): Wasteland = when {
    s?.bInDCWasteland == 1 -> Wasteland.Capital
    s?.bInNVWasteland == 1 -> Wasteland.Mojave
    else -> Wasteland.Unknown
}

private fun fraction(cur: Double?, max: Double?): Float? {
    val c = cur ?: return null
    val m = max ?: return null
    if (m <= 0.0) return null
    return (c / m).toFloat().coerceIn(0f, 1f)
}

fun hpFraction(s: TtwState?): Float? = fraction(s?.hp, s?.hpMax)
fun apFraction(s: TtwState?): Float? = fraction(s?.ap, s?.apMax)
private fun whole(v: Double?): String = v?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "-"
private fun pairText(cur: Double?, max: Double?): String = "${whole(cur)} / ${whole(max)}"
fun hpText(s: TtwState?): String = pairText(s?.hp, s?.hpMax)
fun apText(s: TtwState?): String = pairText(s?.ap, s?.apMax)
fun weightText(s: TtwState?): String = pairText(s?.weight, s?.carryMax)
fun overEncumbered(s: TtwState?): Boolean = s?.weight != null && s.carryMax != null && s.weight > s.carryMax
fun radsText(s: TtwState?): String = whole(s?.rads)
fun levelText(s: TtwState?): String = s?.level?.let { "LVL $it" } ?: ""

/** Picks up to two high-value aid items (Stimpak, RadAway, Doctor's Bag, etc.) for Status quick-use. */
fun quickAidItems(inv: TtwInventory?): List<TtwInventoryItem> {
    val aid = inv?.aid.orEmpty().filter { it.count > 0 }
    if (aid.isEmpty()) return emptyList()
    val priority = listOf("Super Stimpak", "Stimpak", "RadAway", "Doctor's Bag", "Rad-X", "Purified Water")
    return aid.sortedWith(
        compareBy<TtwInventoryItem> { item ->
            val idx = priority.indexOfFirst { item.name.equals(it, ignoreCase = true) }
            if (idx >= 0) idx else priority.size
        }.thenBy { it.name },
    ).take(2)
}

/** Formats Karma cleanly with explicit `+` for positive karma. */
fun karmaText(karma: Int?): String = when {
    karma == null -> "-"
    karma > 0 -> "+$karma"
    else -> karma.toString()
}

/** Formats plugin snapshot latency cleanly (e.g. `180us` or `1.4ms`). */
fun snapLatencyText(snapUs: Long?): String = when {
    snapUs == null -> "-"
    snapUs >= 1000L -> String.format(Locale.ROOT, "%.1fms", snapUs / 1000.0)
    else -> "${snapUs}us"
}

/** Short 3-letter SPECIAL code for dense display. */
fun specialCode(name: String): String = when {
    name.startsWith("Luck", ignoreCase = true) -> "LCK"
    else -> name.take(3).uppercase(Locale.ROOT)
}

/** Hardcore H2O/FOD/SLP summary line, or null when not in hardcore mode or no need readings are present. */
fun needsLine(s: TtwState?): String? {
    if (s?.hardcore != true) return null
    if (s.h2o == null && s.fod == null && s.slp == null) return null
    return "H2O ${whole(s.h2o)}   FOD ${whole(s.fod)}   SLP ${whole(s.slp)}"
}

/** The theme colour: the game's own Pip-Boy colour when it is a readable `[r,g,b]`, else [PIP_GREEN]. */
fun pipColor(s: TtwState?): Color {
    val rgb = s?.colors?.pipboy ?: return PIP_GREEN
    if (rgb.size < 3 || rgb.take(3).any { it !in 0..255 }) return PIP_GREEN
    val c = Color(rgb[0], rgb[1], rgb[2])
    return if (c.luminance() < MIN_LUMINANCE) PIP_GREEN else c
}

private const val MIN_LUMINANCE = 0.08f

/** Why there is no dashboard, or null when there is one to show. */
fun ttwBanner(connection: ConnectionLabel, ui: TtwUi): String? = when {
    connection == ConnectionLabel.Unsupported -> TTW_NOT_LOADED
    connection == ConnectionLabel.Waiting || ui.state == null -> "Waiting for the wasteland…"
    !ui.state.saveLoaded -> "Load a save to begin"
    else -> null
}

const val TTW_NOT_LOADED = "Tale of Two Wastelands isn't loaded in this New Vegas"

fun stallNote(ui: TtwUi): String? = when (ui.loop) {
    LoopStatus.Alive -> null
    LoopStatus.Stalled -> "GAME LOOP PAUSED (loading or menu)"
    LoopStatus.SocketDead -> "LINK LOST"
}

fun locationLines(s: TtwState?): Pair<String, String> =
    (s?.cell ?: "-") to (s?.worldspace ?: if (s?.interior == true) "Interior" else "-")

/** Whether [q] gets a TRACK chip: a running, unfinished quest that isn't already the tracked one. */
fun canTrackQuest(q: TtwQuest, activeQuestId: String?): Boolean =
    q.active && !q.completed && !q.formId.equals(activeQuestId, ignoreCase = true)

private val GRID_MARKER_REGEX = Regex("^DC\\d{2}[A-Za-z]?$")

/** Skips internal FO3/TTW region-grid markers such as `DC15a` or blank labels. */
fun filterDisplayMarkers(markers: List<TtwMapMarker>): List<TtwMapMarker> =
    markers.filter { it.name.isNotBlank() && !GRID_MARKER_REGEX.matches(it.name.trim()) }

/** Compact Pip-Boy landmark tag from xNVSE `ExtraMapMarker::type` (0..14). */
fun mapMarkerTag(type: Int): String = when (type) {
    1 -> "CITY"
    2 -> "TOWN"
    3 -> "CAMP"
    4 -> "SITE"
    5 -> "CAVE"
    6 -> "FCTY"
    7 -> "MNMT"
    8 -> "MIL"
    9 -> "OFFC"
    10 -> "RUIN"
    11 -> "URBN"
    12 -> "SEWR"
    13 -> "MTR"
    14 -> "VLT"
    else -> "POI"
}

/** Auto-scales the world radar radius (in Fallout units; ~70 units = 1m) so nearby landmarks plot cleanly. */
fun radarRangeUnits(markers: List<TtwMapMarker>, pos: List<Double>?): Double {
    val px = pos?.getOrNull(0) ?: return 35_000.0
    val py = pos.getOrNull(1) ?: return 35_000.0
    val dists = markers.map { hypot(it.x - px, it.y - py) }.filter { it > 1.0 }.sorted()
    if (dists.isEmpty()) return 35_000.0
    val sample = dists.getOrElse(5) { dists.last() }
    return (sample * 1.2).coerceIn(16_000.0, 140_000.0)
}

private val Ground = Color(0xFF020503)

@Immutable
private data class PipPalette(
    val pip: Color,
    val dim: Color,
    val softFill: Color,
    val rim: Color,
    val trackedFill: Color,
    val activeRim: Color,
)

private fun mono(color: Color, size: Int, bold: Boolean = false) = TextStyle(
    fontFamily = FontFamily.Monospace,
    color = color,
    fontSize = size.sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
    letterSpacing = 0.5.sp,
)

@Immutable
private class PipStyles(pal: PipPalette) {
    val h24Bold = mono(pal.pip, 24, bold = true)
    val h18Bold = mono(pal.pip, 18, bold = true)
    val h14Bold = mono(pal.pip, 14, bold = true)
    val h13Bold = mono(pal.pip, 13, bold = true)
    val h13Dim = mono(pal.dim, 13)
    val h13DimBold = mono(pal.dim, 13, bold = true)
    val h12 = mono(pal.pip, 12)
    val h12Bold = mono(pal.pip, 12, bold = true)
    val h12Dim = mono(pal.dim, 12)
    val h12GroundBold = mono(Ground, 12, bold = true)
    val h11 = mono(pal.pip, 11)
    val h11Bold = mono(pal.pip, 11, bold = true)
    val h11Dim = mono(pal.dim, 11)
    val h11DimBold = mono(pal.dim, 11, bold = true)
    val h11GroundBold = mono(Ground, 11, bold = true)
    val h11StrikeDim = mono(pal.dim, 11).copy(textDecoration = TextDecoration.LineThrough)
    val h10Bold = mono(pal.pip, 10, bold = true)
    val h10DimBold = mono(pal.dim, 10, bold = true)
    val h10StrikeDim = mono(pal.dim, 10).copy(textDecoration = TextDecoration.LineThrough)
    val h10GroundBold = mono(Ground, 10, bold = true)
    val h9Bold = mono(pal.pip, 9, bold = true)
    val h9DimBold = mono(pal.dim, 9, bold = true)
    val h9GroundBold = mono(Ground, 9, bold = true)
}

@Composable
fun TtwScreen(
    ui: TtwUi,
    connection: ConnectionLabel,
    onEquip: () -> Unit,
    onDumpWorld: () -> Unit,
    onRefreshInventory: () -> Unit = {},
    onEquipItem: (String) -> Unit = {},
    onRefreshCharacter: () -> Unit = {},
    onRefreshQuests: () -> Unit = {},
    onSetActiveQuest: (String) -> Unit = {},
    onQuickSave: () -> Unit = {},
    notes: List<FieldNote> = emptyList(),
    onAddNote: (String, String?) -> Unit = { _, _ -> },
    onToggleNote: (Long) -> Unit = {},
    onDeleteNote: (Long) -> Unit = {},
    onClearDoneNotes: () -> Unit = {},
    liveUiFlow: StateFlow<TtwUi>? = null,
    initialTab: TtwTab = TtwTab.Status,
) {
    val pip = pipColor(ui.state)
    val (pal, st) = remember(pip) {
        val p = PipPalette(
            pip = pip,
            dim = pip.copy(alpha = 0.58f),
            softFill = pip.copy(alpha = 0.06f),
            rim = pip.copy(alpha = 0.36f),
            trackedFill = pip.copy(alpha = 0.12f),
            activeRim = pip.copy(alpha = 0.6f),
        )
        p to PipStyles(p)
    }
    Box(Modifier.fillMaxSize().background(Ground)) {
        val banner = ttwBanner(connection, ui)
        if (banner != null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    banner,
                    Modifier.widthIn(max = 420.dp).border(1.dp, pal.pip).padding(horizontal = 28.dp, vertical = 22.dp),
                    style = st.h18Bold,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            Dashboard(
                ui = ui,
                s = ui.state!!,
                pal = pal,
                st = st,
                initialTab = initialTab,
                onEquip = onEquip,
                onDumpWorld = onDumpWorld,
                onRefreshInventory = onRefreshInventory,
                onEquipItem = onEquipItem,
                onRefreshCharacter = onRefreshCharacter,
                onRefreshQuests = onRefreshQuests,
                onSetActiveQuest = onSetActiveQuest,
                onQuickSave = onQuickSave,
                notes = notes,
                onAddNote = onAddNote,
                onToggleNote = onToggleNote,
                onDeleteNote = onDeleteNote,
                onClearDoneNotes = onClearDoneNotes,
                liveUiFlow = liveUiFlow,
            )
        }
        PipCrtOverlay(pal.pip, Modifier.fillMaxSize())
    }
}

private fun hasExtraVitals(s: TtwState): Boolean =
    s.ap != null || s.apMax != null || s.weight != null || s.carryMax != null || s.rads != null

@Composable
private fun Dashboard(
    ui: TtwUi,
    s: TtwState,
    pal: PipPalette,
    st: PipStyles,
    initialTab: TtwTab,
    onEquip: () -> Unit,
    onDumpWorld: () -> Unit,
    onRefreshInventory: () -> Unit,
    onEquipItem: (String) -> Unit,
    onRefreshCharacter: () -> Unit,
    onRefreshQuests: () -> Unit,
    onSetActiveQuest: (String) -> Unit,
    onQuickSave: () -> Unit,
    notes: List<FieldNote>,
    onAddNote: (String, String?) -> Unit,
    onToggleNote: (Long) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearDoneNotes: () -> Unit,
    liveUiFlow: StateFlow<TtwUi>?,
) {
    var activeTab by remember { mutableStateOf(initialTab) }

    // One refresh per tab switch (or save load). No periodic poll: every heavy read runs on the game's main
    // thread, and TtwClient already re-fetches when the 5 Hz snapshot shows the data changed.
    LaunchedEffect(activeTab, s.saveLoaded) {
        if (!s.saveLoaded) return@LaunchedEffect
        when (activeTab) {
            TtwTab.Gear -> if (ui.inventorySupported) onRefreshInventory()
            TtwTab.Char -> if (ui.characterSupported) onRefreshCharacter()
            TtwTab.Quests -> if (ui.questsSupported) onRefreshQuests()
            TtwTab.World -> onDumpWorld()
            else -> Unit
        }
    }

    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        // Header, clear of the hinge button (56 dp) on the left.
        Row(
            Modifier.fillMaxWidth().height(46.dp).padding(start = 46.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(activeTab.label, style = st.h18Bold)
            if (s.level != null) {
                Text(levelText(s), Modifier.padding(start = 10.dp), style = st.h13DimBold)
            }
            s.gameTime?.let {
                Text(it, Modifier.padding(start = 12.dp), style = st.h11Dim)
            }
            Spacer(Modifier.weight(1f))
            Text(wasteland(s).label, style = st.h13Bold)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Box(Modifier.width(3.dp).height(8.dp).background(pal.pip))
            Box(Modifier.weight(1f).height(2.dp).background(pal.pip))
            Box(Modifier.width(3.dp).height(8.dp).background(pal.pip))
        }
        Spacer(Modifier.height(6.dp))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                TtwTab.Status -> StatusTab(ui, s, pal, st, onEquipItem) { target ->
                    activeTab = target
                }
                TtwTab.Gear -> GearTab(ui, s, pal, st, onRefreshInventory, onEquipItem)
                TtwTab.Char -> CharTab(ui, pal, st, onRefreshCharacter)
                TtwTab.Quests -> QuestsTab(
                    ui = ui,
                    s = s,
                    pal = pal,
                    st = st,
                    onRefreshQuests = onRefreshQuests,
                    onSetActiveQuest = onSetActiveQuest,
                    notes = notes,
                    onAddNote = onAddNote,
                    onToggleNote = onToggleNote,
                    onDeleteNote = onDeleteNote,
                    onClearDoneNotes = onClearDoneNotes,
                )
                TtwTab.World -> WorldTab(ui, s, pal, st, liveUiFlow, onDumpWorld, onEquip, onQuickSave)
            }
        }

        val bannerNote = stallNote(ui)
        val transientNote = ui.actionNote
        if (bannerNote != null || transientNote != null) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                bannerNote?.let {
                    Text(
                        it,
                        Modifier.weight(1f).background(pal.pip).padding(horizontal = 8.dp, vertical = 3.dp),
                        style = st.h12GroundBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                transientNote?.let {
                    Text(
                        "> $it",
                        Modifier.weight(1f).border(1.dp, pal.rim).background(pal.softFill).padding(horizontal = 8.dp, vertical = 3.dp),
                        style = st.h12Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (tab in TtwTab.entries) {
                val active = tab == activeTab
                Box(
                    Modifier.weight(1f).height(38.dp)
                        .background(if (active) pal.pip else pal.softFill)
                        .border(if (active) 2.dp else 1.dp, if (active) pal.pip else pal.rim)
                        .clickable(role = Role.Tab) { activeTab = tab },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(tab.label, style = if (active) st.h12GroundBold else st.h12Bold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun StatusTab(
    ui: TtwUi,
    s: TtwState,
    pal: PipPalette,
    st: PipStyles,
    onEquipItem: (String) -> Unit,
    onOpenTab: (TtwTab) -> Unit,
) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1.38f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("HP", style = st.h24Bold)
                if (s.hardcore == true) {
                    Text(
                        "HARDCORE",
                        Modifier.padding(start = 10.dp, bottom = 5.dp).border(1.dp, pal.pip).padding(horizontal = 5.dp, vertical = 1.dp),
                        style = st.h10Bold,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(hpText(s), style = st.h24Bold)
            }
            Spacer(Modifier.height(4.dp))
            PipGaugeBar(hpFraction(s), pal.pip, height = 18.dp, innerPad = 3.dp)

            if (hasExtraVitals(s)) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("AP", style = st.h14Bold)
                    Spacer(Modifier.weight(1f))
                    Text(apText(s), style = st.h14Bold)
                }
                Spacer(Modifier.height(3.dp))
                PipGaugeBar(apFraction(s), pal.pip, height = 11.dp, innerPad = 2.dp)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatCell("WG", weightText(s), pal, st, Modifier.weight(1.3f), badge = if (overEncumbered(s)) "OVER" else null)
                    StatCell("RAD", radsText(s), pal, st, Modifier.weight(0.8f))
                    StatCell("CAPS", (s.caps ?: ui.inventory?.caps)?.toString() ?: "-", pal, st, Modifier.weight(0.9f))
                }
            }
            if (s.dt != null || s.dr != null || s.karma != null) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatCell("DT", whole(s.dt), pal, st, Modifier.weight(1f))
                    StatCell("DR", whole(s.dr), pal, st, Modifier.weight(1f))
                    StatCell("KRM", karmaText(s.karma), pal, st, Modifier.weight(1f))
                }
            }
            needsLine(s)?.let {
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().background(pal.softFill).border(1.dp, pal.rim).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(it, style = st.h12Bold)
                }
            }

            Spacer(Modifier.weight(1f))
            val (cell, world) = locationLines(s)
            Column(Modifier.fillMaxWidth().background(pal.softFill).border(1.dp, pal.rim).padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text("LOCATION", style = st.h10DimBold)
                Spacer(Modifier.height(2.dp))
                Text(cell, style = st.h18Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(world, style = st.h11Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                s.equippedWeapon?.let { w ->
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpenTab(TtwTab.Gear) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("ARMED: $w", Modifier.weight(1f), style = st.h11Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        s.equippedWeaponCondition?.let { cnd ->
                            Spacer(Modifier.width(6.dp))
                            Text("CND ${cnd.toInt()}%", style = st.h10Bold)
                        }
                    }
                    val ammoStr = weaponAmmoLine(s)
                    if (ammoStr != null) {
                        Text(ammoStr, style = st.h10DimBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                s.radioStation?.let { rad ->
                    Spacer(Modifier.height(2.dp))
                    val pwr = s.radioPower?.let { " · ${it}%" } ?: ""
                    Text("RADIO: $rad$pwr", style = st.h10DimBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                s.activeQuest?.let { q ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "QUEST: $q",
                        Modifier.clickable(role = Role.Button) { onOpenTab(TtwTab.Quests) },
                        style = st.h10DimBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PipPanel("LIMB CONDITION", pal, st, Modifier.weight(1f)) {
                val limbs = s.limbs
                if (limbs == null) {
                    Spacer(Modifier.weight(1f))
                    Text("Limb telemetry n/a", style = st.h12Dim)
                    Spacer(Modifier.weight(1f))
                } else {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
                        for ((name, pct) in limbs.rows()) {
                            LimbRow(name, pct, pal, st)
                        }
                    }
                }
            }
            val quickAid = remember(ui.inventory) { quickAidItems(ui.inventory) }
            if (quickAid.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (aid in quickAid) {
                        PipButton("${aid.name.uppercase()} (${aid.count})", pal, st, Modifier.fillMaxWidth(), height = 36) {
                            onEquipItem(aid.formId)
                        }
                    }
                }
            } else {
                PipButton(
                    if (ui.inventorySupported) "GEAR & AID" else "SURVEY WORLD",
                    pal,
                    st,
                    Modifier.fillMaxWidth(),
                    height = 38,
                    onClick = { onOpenTab(TtwTab.Gear) },
                )
            }
        }
    }
}

@Composable
private fun GearTab(
    ui: TtwUi,
    s: TtwState,
    pal: PipPalette,
    st: PipStyles,
    onRefreshInventory: () -> Unit,
    onEquipItem: (String) -> Unit,
) {
    var cat by remember { mutableStateOf(GearCategory.Weapons) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val caps = ui.inventory?.caps ?: s.caps
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (c in GearCategory.entries) {
                val active = c == cat
                Box(
                    Modifier.background(if (active) pal.pip else pal.softFill)
                        .border(1.dp, if (active) pal.pip else pal.rim)
                        .clickable(role = Role.Tab) { cat = c }
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                ) {
                    val count = when (c) {
                        GearCategory.Weapons -> ui.inventory?.weapons?.size
                        GearCategory.Armor -> ui.inventory?.armor?.size
                        GearCategory.Aid -> ui.inventory?.aid?.size
                        GearCategory.Ammo -> ui.inventory?.ammo?.size
                        GearCategory.Misc -> ui.inventory?.misc?.size
                    }
                    val label = if (count != null) "${c.label} ($count)" else c.label
                    Text(label, style = if (active) st.h10GroundBold else st.h10Bold, maxLines = 1)
                }
            }
            Spacer(Modifier.weight(1f))
            PipButton("REFRESH", pal, st, Modifier.width(74.dp), height = 28, onClick = onRefreshInventory)
        }
        val inv = ui.inventory
        when {
            !ui.inventorySupported -> CenteredBoxNote("Update ttw_dualscreen.dll to browse inventory items.", pal, st)
            inv == null -> CenteredBoxNote("Reading inventory…", pal, st, dimText = true)
            else -> PipPanel("${cat.label} · CAPS ${caps ?: "-"} · WG ${weightText(s)}", pal, st, Modifier.weight(1f).fillMaxWidth()) {
                val list = remember(inv, cat) {
                    when (cat) {
                        GearCategory.Weapons -> inv.weapons.sortedByDescending { it.equipped }
                        GearCategory.Armor -> inv.armor.sortedByDescending { it.equipped }
                        GearCategory.Aid -> inv.aid
                        GearCategory.Ammo -> inv.ammo
                        GearCategory.Misc -> inv.misc
                    }
                }
                if (list.isEmpty()) {
                    Text("No items in ${cat.label.lowercase(Locale.ROOT)}", style = st.h12Dim)
                } else {
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(list, key = { "${cat.name}:${it.formId}" }) { item ->
                            val actionable = cat != GearCategory.Ammo && cat != GearCategory.Misc
                            val hk = item.hotkey?.let { "[$it] " } ?: ""
                            val cnd = item.condition?.takeIf { it >= 0.0 }?.let { "${it.toInt()}% · " } ?: ""
                            val tag = when (cat) {
                                GearCategory.Weapons -> "$hk$cnd" + if (item.equipped) "EQUIPPED" else if (item.count > 1) "×${item.count}" else "EQUIP"
                                GearCategory.Armor -> {
                                    val dtStr = item.dt?.takeIf { it > 0.0 }?.let { "DT ${it.toInt()} · " } ?: ""
                                    "$hk$cnd$dtStr" + if (item.equipped) "WORN" else "EQUIP"
                                }
                                GearCategory.Aid -> "${hk}USE ×${item.count}"
                                GearCategory.Ammo, GearCategory.Misc -> "×${item.count}"
                            }
                            InventoryRow(
                                name = item.name,
                                tag = tag,
                                highlighted = item.equipped,
                                actionable = actionable,
                                pal = pal,
                                st = st,
                                onClick = { if (actionable) onEquipItem(item.formId) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CharTab(
    ui: TtwUi,
    pal: PipPalette,
    st: PipStyles,
    onRefreshCharacter: () -> Unit,
) {
    val ch = ui.character
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("CHARACTER SHEET · S.P.E.C.I.A.L., SKILLS & PERKS", style = st.h11DimBold)
            Spacer(Modifier.weight(1f))
            PipButton("REFRESH", pal, st, Modifier.width(92.dp), height = 30, onClick = onRefreshCharacter)
        }
        when {
            !ui.characterSupported -> CenteredBoxNote("Update ttw_dualscreen.dll to view S.P.E.C.I.A.L., Skills & Perks.", pal, st)
            ch == null -> CenteredBoxNote("Reading character sheet…", pal, st, dimText = true)
            else -> Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PipPanel("S.P.E.C.I.A.L.", pal, st, Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (special in ch.special) {
                                Column(
                                    Modifier.weight(1f).border(1.dp, pal.rim).background(pal.softFill).padding(vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(specialCode(special.name), style = st.h9DimBold)
                                    val delta = special.value - special.base
                                    val suffix = when {
                                        delta > 0 -> "+"
                                        delta < 0 -> "-"
                                        else -> ""
                                    }
                                    Text("${special.value}$suffix", style = st.h14Bold)
                                }
                            }
                        }
                    }
                    PipPanel("PERKS & TRAITS (${ch.perks.size})", pal, st, Modifier.weight(1f).fillMaxWidth()) {
                        if (ch.perks.isEmpty()) {
                            Text("No perks learned yet", style = st.h12Dim)
                        } else {
                            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(ch.perks, key = { it.name }) { pk ->
                                    Row(
                                        Modifier.fillMaxWidth().border(1.dp, pal.rim).padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(pk.name, Modifier.weight(1f), style = st.h12Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val tag = if (pk.trait) "TRAIT" else if (pk.rank > 1) "RNK ${pk.rank}" else "PERK"
                                        Text(tag, style = st.h10DimBold)
                                    }
                                }
                            }
                        }
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PipPanel("SKILLS (${ch.skills.size})", pal, st, Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(ch.skills, key = { it.name }) { sk ->
                                Row(
                                    Modifier.fillMaxWidth().border(1.dp, pal.rim).padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(sk.name, Modifier.weight(1f), style = st.h12, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val mod = if (sk.value != sk.base) " (${sk.base})" else ""
                                    Text("${sk.value}$mod", style = st.h12Bold)
                                }
                            }
                        }
                    }
                    PipPanel("FACTIONS (${ch.reputations.size})", pal, st, Modifier.weight(0.75f).fillMaxWidth()) {
                        if (ch.reputations.isEmpty()) {
                            Text("No known wasteland standings yet", style = st.h12Dim)
                        } else {
                            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(ch.reputations, key = { it.name }) { rep ->
                                    Row(
                                        Modifier.fillMaxWidth().border(1.dp, pal.rim).padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(rep.name, Modifier.weight(1f), style = st.h11Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Spacer(Modifier.width(6.dp))
                                        Text(rep.standing.uppercase(Locale.ROOT), style = st.h10DimBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuestsTab(
    ui: TtwUi,
    s: TtwState,
    pal: PipPalette,
    st: PipStyles,
    onRefreshQuests: () -> Unit,
    onSetActiveQuest: (String) -> Unit,
    notes: List<FieldNote>,
    onAddNote: (String, String?) -> Unit,
    onToggleNote: (Long) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearDoneNotes: () -> Unit,
) {
    var showDone by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PipPanel("QUEST LOG", pal, st, Modifier.weight(1.1f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip("ACTIVE", !showDone, pal, st) { showDone = false }
                FilterChip("DONE", showDone, pal, st) { showDone = true }
                Spacer(Modifier.weight(1f))
                PipButton("REFRESH", pal, st, Modifier.width(80.dp), height = 26, onClick = onRefreshQuests)
            }
            val qLog = ui.quests
            when {
                !ui.questsSupported -> Text("Update ttw_dualscreen.dll for live quests.", style = st.h12Dim)
                qLog == null -> Text("Reading quest log…", style = st.h12Dim)
                else -> {
                    val filtered = remember(qLog, showDone) {
                        qLog.quests.filter { if (showDone) it.completed else !it.completed }
                    }
                    if (filtered.isEmpty()) {
                        Text(if (showDone) "No completed quests" else "No active quests", style = st.h12Dim)
                    } else {
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(filtered, key = { it.formId }) { q ->
                                val isTracked = q.formId == qLog.activeQuestId
                                Column(
                                    Modifier.fillMaxWidth()
                                        .background(if (isTracked) pal.trackedFill else Ground)
                                        .border(if (isTracked) 2.dp else 1.dp, if (isTracked) pal.pip else pal.rim)
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            (if (isTracked) "▶ " else "") + q.name,
                                            Modifier.weight(1f),
                                            style = st.h12Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (ui.questSwitchSupported && canTrackQuest(q, qLog.activeQuestId)) {
                                            Text(
                                                "TRACK",
                                                Modifier.border(1.dp, pal.pip)
                                                    .clickable(role = Role.Button) { onSetActiveQuest(q.formId) }
                                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                                style = st.h9Bold,
                                            )
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Text(
                                            "+NOTE",
                                            Modifier.border(1.dp, pal.rim)
                                                .clickable(role = Role.Button) {
                                                    val nextObj = q.objectives.firstOrNull { !it.completed }?.text
                                                    val line = if (nextObj != null) "${q.name}: $nextObj" else q.name
                                                    onAddNote(line, "QUEST")
                                                }
                                                .padding(horizontal = 5.dp, vertical = 2.dp),
                                            style = st.h9Bold,
                                        )
                                    }
                                    for (obj in q.objectives.take(3)) {
                                        Text(
                                            (if (obj.completed) "[✓] " else "[ ] ") + obj.text,
                                            style = if (obj.completed) st.h10StrikeDim else st.h10Bold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        PipPanel("FIELD NOTES (${notes.size})", pal, st, Modifier.weight(0.95f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f).height(30.dp).border(1.dp, pal.rim).background(Ground).padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.isEmpty()) {
                        Text("Make a note…", style = st.h11Dim)
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        textStyle = st.h11Bold,
                        cursorBrush = SolidColor(pal.pip),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                PipButton("ADD", pal, st, Modifier.width(56.dp), height = 30) {
                    if (draft.isNotBlank()) {
                        onAddNote(draft, null)
                        draft = ""
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val activeQ = ui.quests?.quests?.firstOrNull { it.formId == ui.quests.activeQuestId }
                PipButton("+ QUEST", pal, st, Modifier.weight(1f), height = 26) {
                    val qTitle = activeQ?.name ?: s.activeQuest
                    val obj = activeQ?.objectives?.firstOrNull { !it.completed }?.text
                    val noteText = when {
                        qTitle != null && obj != null -> "$qTitle — $obj"
                        qTitle != null -> qTitle
                        else -> "Current objective (${s.cell ?: "Wasteland"})"
                    }
                    onAddNote(noteText, "QUEST")
                }
                PipButton("+ LOC", pal, st, Modifier.weight(1f), height = 26) {
                    val (cell, world) = locationLines(s)
                    onAddNote("$cell ($world)", "LOC")
                }
                if (notes.any { it.done }) {
                    PipButton("CLEAR", pal, st, Modifier.width(58.dp), height = 26, onClick = onClearDoneNotes)
                }
            }
            if (notes.isEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("No notes yet. Type above or pin your active quest/location.", style = st.h11Dim)
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(notes, key = { it.id }) { n ->
                        Row(
                            Modifier.fillMaxWidth()
                                .border(1.dp, if (n.done) pal.rim else pal.activeRim)
                                .clickable(role = Role.Checkbox) { onToggleNote(n.id) }
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (n.done) "[✓]" else "[ ]", style = st.h11Bold)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                (n.tag?.let { "[$it] " } ?: "") + n.text,
                                Modifier.weight(1f),
                                style = if (n.done) st.h11StrikeDim else st.h11,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "×",
                                Modifier.clickable(role = Role.Button) { onDeleteNote(n.id) }.padding(horizontal = 4.dp),
                                style = st.h13DimBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldTab(
    ui: TtwUi,
    s: TtwState,
    pal: PipPalette,
    st: PipStyles,
    liveUiFlow: StateFlow<TtwUi>?,
    onDumpWorld: () -> Unit,
    onEquip: () -> Unit,
    onQuickSave: () -> Unit,
) {
    val live = if (liveUiFlow != null) liveUiFlow.collectAsState().value else ui
    val liveState = live.state ?: s
    val d = ui.worldDump
    val curPos = liveState.pos ?: d?.pos
    val curRotZ = liveState.rotZ ?: d?.rotZ
    val markers = remember(d) { filterDisplayMarkers(d?.markers.orEmpty()) }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PipPanel("LOCAL RADAR & LANDMARKS", pal, st, Modifier.weight(1.08f).fillMaxHeight()) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LocalRadarCanvas(
                    pos = curPos,
                    rotZ = curRotZ,
                    markers = markers,
                    pal = pal,
                    st = st,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val (cell, world) = locationLines(s)
                    Text(d?.cell ?: cell, style = st.h13Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${d?.worldspace ?: world} · ${if (s.interior == true || d?.interior == true) "INT" else "EXT"}", style = st.h10DimBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(compassHeadingText(curRotZ), style = st.h10Bold)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(pal.rim))
                    if (markers.isEmpty()) {
                        Text("Tap Survey to scan local markers.", style = st.h11Dim)
                    } else {
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(markers.take(16), key = { "${it.name}:${it.x}:${it.y}" }) { m ->
                                val dist = curPos?.takeIf { it.size >= 2 }?.let {
                                    hypot(m.x - it[0], m.y - it[1]) / 70.0
                                }
                                Column(Modifier.fillMaxWidth().border(1.dp, pal.rim).padding(horizontal = 6.dp, vertical = 4.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(if (m.canTravel) "◆" else "◇", style = st.h10Bold)
                                        Spacer(Modifier.width(4.dp))
                                        Text(m.name, Modifier.weight(1f), style = st.h10Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Spacer(Modifier.width(12.dp))
                                        Text(mapMarkerTag(m.type) + if (m.canTravel) " · FT" else "", Modifier.weight(1f), style = st.h9DimBold, maxLines = 1)
                                        if (dist != null) Text("${dist.toInt()}m", style = st.h9DimBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            PipButton("SURVEY LOCATION", pal, st, Modifier.fillMaxWidth(), height = 36, onClick = onDumpWorld)
        }
        PipPanel("CHARACTER & LINK", pal, st, Modifier.weight(0.97f).fillMaxHeight()) {
            KeyValLine("XP", s.xp?.toString() ?: "-", st)
            KeyValLine("KARMA", karmaText(s.karma), st)
            s.radioStation?.let { rad ->
                val pwr = s.radioPower?.let { " ($it%)" } ?: ""
                KeyValLine("RADIO", "$rad$pwr", st)
            }
            val coords = curPos?.takeIf { it.size >= 3 }?.joinToString(" ") { "%.0f".format(Locale.ROOT, it) } ?: "-"
            KeyValLine("COORDS", coords, st)
            KeyValLine("PLUGIN", ui.welcome?.plugin ?: "-", st)
            KeyValLine("xNVSE", ui.welcome?.xnvse ?: "-", st)
            KeyValLine("SNAPSHOT", snapLatencyText(liveState.snapUs), st)
            val fps = live.fps?.let { "%.1f fps".format(Locale.ROOT, it) } ?: "-"
            val rtt = live.rttMs?.let { " / ${it}ms" } ?: ""
            KeyValLine("LINK", "$fps$rtt", st)
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PipButton("QUICK SAVE", pal, st, Modifier.weight(1f), height = 38, onClick = onQuickSave)
                PipButton("EQUIP NEXT", pal, st, Modifier.weight(1f), height = 38, onClick = onEquip)
            }
        }
    }
}

private fun weaponAmmoLine(s: TtwState): String? {
    val ammo = s.equippedWeaponAmmo ?: return null
    val cnt = s.equippedWeaponAmmoCount?.toString() ?: "-"
    val clip = s.equippedWeaponClip?.takeIf { it > 0 }?.let { " · CLIP $it" } ?: ""
    return "AMMO: $ammo ×$cnt$clip"
}

private fun compassHeadingText(rotZ: Double?): String {
    if (rotZ == null || rotZ.isNaN()) return "HDG --"
    val deg = (((rotZ * 180.0 / PI) % 360.0) + 360.0) % 360.0
    val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val card = dirs[((deg + 22.5) / 45.0).toInt() % 8]
    return "HDG ${deg.toInt()}° $card"
}

@Composable
private fun LocalRadarCanvas(
    pos: List<Double>?,
    rotZ: Double?,
    markers: List<TtwMapMarker>,
    pal: PipPalette,
    st: PipStyles,
    modifier: Modifier,
) {
    val maxRange = remember(markers, pos) { radarRangeUnits(markers, pos) }
    val rangeMeters = (maxRange / 70.0).toInt()
    Box(modifier.border(1.dp, pal.rim).background(Ground).padding(6.dp)) {
        Text("N", Modifier.align(Alignment.TopCenter), style = st.h9DimBold)
        Text("S", Modifier.align(Alignment.BottomCenter), style = st.h9DimBold)
        Text("W", Modifier.align(Alignment.CenterStart), style = st.h9DimBold)
        Text("E", Modifier.align(Alignment.CenterEnd), style = st.h9DimBold)
        Text("R:${rangeMeters}m", Modifier.align(Alignment.TopStart), style = st.h9DimBold)
        Canvas(Modifier.fillMaxSize().padding(12.dp)) {
            val c = center
            val radius = size.minDimension * 0.45f
            drawCircle(pal.rim, radius = radius, center = c, style = Stroke(width = 1.5f))
            drawCircle(pal.rim.copy(alpha = 0.25f), radius = radius * 0.5f, center = c, style = Stroke(width = 1f))
            drawLine(pal.rim.copy(alpha = 0.25f), Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), strokeWidth = 1f)
            drawLine(pal.rim.copy(alpha = 0.25f), Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), strokeWidth = 1f)
            for (i in 0 until 8) {
                val a = i * (PI / 4.0)
                val inner = if (i % 2 == 0) radius - 6f else radius - 4f
                drawLine(
                    pal.pip.copy(alpha = 0.55f),
                    Offset(c.x + (cos(a) * inner).toFloat(), c.y + (sin(a) * inner).toFloat()),
                    Offset(c.x + (cos(a) * radius).toFloat(), c.y + (sin(a) * radius).toFloat()),
                    strokeWidth = if (i % 2 == 0) 1.5f else 1f,
                )
            }

            val deg = ((rotZ ?: 0.0) * 180.0 / PI).toFloat()
            drawArc(
                color = pal.pip.copy(alpha = 0.14f),
                startAngle = deg - 117f,
                sweepAngle = 54f,
                useCenter = true,
                topLeft = Offset(c.x - radius, c.y - radius),
                size = Size(radius * 2f, radius * 2f),
            )

            val px = pos?.getOrNull(0)
            val py = pos?.getOrNull(1)
            if (px != null && py != null) {
                for (m in markers) {
                    val dx = m.x - px
                    val dy = m.y - py
                    val d = hypot(dx, dy)
                    val clamped = d > maxRange
                    val scale = if (clamped && d > 0.0) (radius / d).toFloat() else (radius / maxRange).toFloat()
                    val mx = c.x + dx.toFloat() * scale
                    val my = c.y - dy.toFloat() * scale
                    val r = if (clamped) 3.5f else if (m.canTravel) 5.5f else 4.5f
                    val diamond = Path().apply {
                        moveTo(mx, my - r)
                        lineTo(mx + r, my)
                        lineTo(mx, my + r)
                        lineTo(mx - r, my)
                        close()
                    }
                    if (m.canTravel && !clamped) {
                        drawPath(diamond, color = pal.pip, style = Fill)
                    } else {
                        drawPath(diamond, color = Ground, style = Fill)
                        drawPath(
                            diamond,
                            color = if (clamped) pal.dim else pal.pip,
                            style = Stroke(width = if (clamped) 1f else 1.5f),
                        )
                    }
                    if (d > 1.0 && !clamped && m.type == 14) {
                        drawCircle(pal.pip, radius = 1.5f, center = Offset(mx, my))
                    }
                }
            }
            rotate(degrees = deg, pivot = c) {
                val arrow = Path().apply {
                    moveTo(c.x, c.y - 9f)
                    lineTo(c.x + 6f, c.y + 6f)
                    lineTo(c.x, c.y + 2f)
                    lineTo(c.x - 6f, c.y + 6f)
                    close()
                }
                drawPath(arrow, color = pal.pip)
            }
        }
    }
}

@Composable
private fun CenteredBoxNote(text: String, pal: PipPalette, st: PipStyles, dimText: Boolean = false) {
    Box(Modifier.fillMaxSize().border(1.dp, pal.rim).padding(16.dp), contentAlignment = Alignment.Center) {
        Text(text, style = if (dimText) st.h13DimBold else st.h13Bold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, pal: PipPalette, st: PipStyles, onClick: () -> Unit) {
    Box(
        Modifier.background(if (selected) pal.pip else pal.softFill)
            .border(1.dp, if (selected) pal.pip else pal.rim)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(label, style = if (selected) st.h10GroundBold else st.h10Bold)
    }
}

@Composable
private fun PipPanel(
    title: String,
    pal: PipPalette,
    st: PipStyles,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .background(pal.softFill)
            .border(1.dp, pal.rim)
            .drawBehind {
                val tick = 10f
                val w = size.width
                val h = size.height
                drawLine(pal.pip, Offset(0f, 0f), Offset(tick, 0f), strokeWidth = 2f)
                drawLine(pal.pip, Offset(0f, 0f), Offset(0f, tick), strokeWidth = 2f)
                drawLine(pal.pip, Offset(w, 0f), Offset(w - tick, 0f), strokeWidth = 2f)
                drawLine(pal.pip, Offset(w, 0f), Offset(w, tick), strokeWidth = 2f)
                drawLine(pal.pip, Offset(0f, h), Offset(tick, h), strokeWidth = 2f)
                drawLine(pal.pip, Offset(0f, h), Offset(0f, h - tick), strokeWidth = 2f)
                drawLine(pal.pip, Offset(w, h), Offset(w - tick, h), strokeWidth = 2f)
                drawLine(pal.pip, Offset(w, h), Offset(w, h - tick), strokeWidth = 2f)
            }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("■ $title", style = st.h11DimBold)
        Box(Modifier.fillMaxWidth().height(1.dp).background(pal.rim))
        content()
    }
}

@Composable
private fun StatCell(
    label: String,
    value: String,
    pal: PipPalette,
    st: PipStyles,
    modifier: Modifier,
    badge: String? = null,
) {
    Column(modifier.background(pal.softFill).border(1.dp, pal.rim).padding(horizontal = 7.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = st.h10DimBold)
            if (badge != null) {
                Spacer(Modifier.width(4.dp))
                Text(badge, Modifier.background(pal.pip).padding(horizontal = 3.dp), style = st.h9GroundBold)
            }
        }
        Text(value, style = st.h13Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LimbRow(name: String, pct: Int, pal: PipPalette, st: PipStyles) {
    val low = pct < 30
    val frac = (pct / 100f).coerceIn(0f, 1f)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(48.dp), style = if (low) st.h11Bold else st.h11DimBold)
        Box(Modifier.weight(1f).height(8.dp).border(1.dp, if (low) pal.pip else pal.dim).padding(1.dp)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(pal.pip))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            if (pct <= 0) "CRIP" else "$pct%",
            Modifier.width(34.dp),
            style = if (low) st.h11Bold else st.h11Dim,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun InventoryRow(
    name: String,
    tag: String,
    highlighted: Boolean,
    actionable: Boolean,
    pal: PipPalette,
    st: PipStyles,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(if (highlighted) pal.pip else Color.Transparent)
            .border(1.dp, if (highlighted) pal.pip else pal.rim)
            .let { m -> if (actionable) m.clickable(role = Role.Button, onClick = onClick) else m }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            Modifier.weight(1f),
            style = if (highlighted) st.h12GroundBold else st.h12,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(6.dp))
        Text(tag, style = if (highlighted) st.h11GroundBold else st.h11Bold)
    }
}

@Composable
private fun KeyValLine(label: String, value: String, st: PipStyles) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(64.dp), style = st.h10DimBold)
        Text(value, Modifier.weight(1f), style = st.h10Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PipGaugeBar(fraction: Float?, pip: Color, height: Dp, innerPad: Dp) {
    Box(Modifier.fillMaxWidth().height(height).border(2.dp, pip).padding(innerPad)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction ?: 0f).background(pip))
        Canvas(Modifier.fillMaxSize()) {
            val segments = 10
            for (i in 1 until segments) {
                val x = size.width * (i.toFloat() / segments)
                drawLine(Ground, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
            }
        }
    }
}

@Composable
private fun PipCrtOverlay(pip: Color, modifier: Modifier) {
    Canvas(modifier) {
        val step = 3.dp.toPx()
        var y = 0f
        while (y < size.height) {
            drawLine(
                color = Color.Black.copy(alpha = 0.14f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx(),
            )
            y += step
        }
        drawRect(color = pip.copy(alpha = 0.22f), style = Stroke(width = 1.dp.toPx()))
    }
}

@Composable
private fun PipButton(
    label: String,
    pal: PipPalette,
    st: PipStyles,
    modifier: Modifier,
    height: Int = 44,
    onClick: () -> Unit,
) {
    Box(
        modifier.height(height.dp).background(pal.softFill).border(2.dp, pal.pip).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = st.h12Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}
