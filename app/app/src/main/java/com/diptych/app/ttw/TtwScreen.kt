package com.diptych.app.ttw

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.diptych.app.LoopStatus
import com.diptych.app.kh1.ui.ConnectionLabel
import java.util.Locale

/** The Pip-Boy's stock green: the theme until the game reports its own colour, or when that one is unreadable. */
val PIP_GREEN = Color(0xFF1AFF80)

enum class TtwTab(val label: String) {
    Status("STATUS"),
    Gear("GEAR & AID"),
    World("WORLD"),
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

/** HP as 0..1 for the gauge; null when either value is missing or the maximum isn't positive. */
fun hpFraction(s: TtwState?): Float? = fraction(s?.hp, s?.hpMax)

/** AP as 0..1 for the gauge; null when either value is missing or the maximum isn't positive. */
fun apFraction(s: TtwState?): Float? = fraction(s?.ap, s?.apMax)

private fun whole(v: Double?): String = v?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "-"

private fun pairText(cur: Double?, max: Double?): String = "${whole(cur)} / ${whole(max)}"

fun hpText(s: TtwState?): String = pairText(s?.hp, s?.hpMax)

fun apText(s: TtwState?): String = pairText(s?.ap, s?.apMax)

fun weightText(s: TtwState?): String = pairText(s?.weight, s?.carryMax)

/** True when carried weight strictly exceeds carry capacity. */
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

/** Below this a colour can't be read on the screen's black. */
private const val MIN_LUMINANCE = 0.08f

/** Why there is no dashboard, or null when there is one to show. */
fun ttwBanner(connection: ConnectionLabel, ui: TtwUi): String? = when {
    connection == ConnectionLabel.Unsupported -> TTW_NOT_LOADED
    connection == ConnectionLabel.Waiting || ui.state == null -> "Waiting for the wasteland…"
    !ui.state.saveLoaded -> "Load a save to begin"
    else -> null
}

const val TTW_NOT_LOADED = "Tale of Two Wastelands isn't loaded in this New Vegas"

/** A line for a link that is up but not delivering frames, or null while the game loop runs. */
fun stallNote(ui: TtwUi): String? = when (ui.loop) {
    LoopStatus.Alive -> null
    LoopStatus.Stalled -> "GAME LOOP PAUSED (loading or menu)"
    LoopStatus.SocketDead -> "LINK LOST"
}

/** (cell, worldspace) as shown; an interior cell has no worldspace of its own. */
fun locationLines(s: TtwState?): Pair<String, String> =
    (s?.cell ?: "-") to (s?.worldspace ?: if (s?.interior == true) "Interior" else "-")

private val Ground = Color(0xFF020503)

private fun mono(color: Color, size: Int, bold: Boolean = false) = TextStyle(
    fontFamily = FontFamily.Monospace,
    color = color,
    fontSize = size.sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
    letterSpacing = 0.5.sp,
)

/**
 * The TTW companion screen (bottom display): a multi-tab Pip-Boy CRT interface in the game's own Pip-Boy colour
 * (Status vitals & limb condition, Gear & Aid quick-equip/use, World survey). The top-left 56x48 dp belongs to the
 * hinge button, so the header starts to its right.
 */
@Composable
fun TtwScreen(
    ui: TtwUi,
    connection: ConnectionLabel,
    onEquip: () -> Unit,
    onDumpWorld: () -> Unit,
    onRefreshInventory: () -> Unit = {},
    onEquipItem: (String) -> Unit = {},
    initialTab: TtwTab = TtwTab.Status,
) {
    val pip = pipColor(ui.state)
    Box(Modifier.fillMaxSize().background(Ground)) {
        val banner = ttwBanner(connection, ui)
        if (banner != null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    banner,
                    Modifier.widthIn(max = 420.dp).border(1.dp, pip).padding(horizontal = 28.dp, vertical = 22.dp),
                    style = mono(pip, 18, bold = true),
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            Dashboard(
                ui = ui,
                s = ui.state!!,
                pip = pip,
                initialTab = initialTab,
                onEquip = onEquip,
                onDumpWorld = onDumpWorld,
                onRefreshInventory = onRefreshInventory,
                onEquipItem = onEquipItem,
            )
        }
    }
}

private fun hasExtraVitals(s: TtwState): Boolean =
    s.ap != null || s.apMax != null || s.weight != null || s.carryMax != null || s.rads != null

@Composable
private fun Dashboard(
    ui: TtwUi,
    s: TtwState,
    pip: Color,
    initialTab: TtwTab,
    onEquip: () -> Unit,
    onDumpWorld: () -> Unit,
    onRefreshInventory: () -> Unit,
    onEquipItem: (String) -> Unit,
) {
    var activeTab by remember { mutableStateOf(initialTab) }
    val dim = pip.copy(alpha = 0.58f)
    val softFill = pip.copy(alpha = 0.06f)
    val rim = pip.copy(alpha = 0.36f)

    LaunchedEffect(activeTab, s.saveLoaded) {
        if (activeTab == TtwTab.Gear && s.saveLoaded && ui.inventory == null && ui.inventorySupported) {
            onRefreshInventory()
        }
    }

    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        // Header, clear of the hinge button (56 dp) on the left.
        Row(
            Modifier.fillMaxWidth().height(46.dp).padding(start = 46.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("STAT", style = mono(pip, 18, bold = true))
            if (s.level != null) {
                Text(levelText(s), Modifier.padding(start = 10.dp), style = mono(dim, 13, bold = true))
            }
            s.gameTime?.let {
                Text(it, Modifier.padding(start = 12.dp), style = mono(dim, 11))
            }
            Spacer(Modifier.weight(1f))
            Text(wasteland(s).label, style = mono(pip, 13, bold = true))
        }
        Box(Modifier.fillMaxWidth().height(2.dp).background(pip))
        Spacer(Modifier.height(10.dp))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                TtwTab.Status -> StatusTab(ui, s, pip, dim, softFill, rim, onEquipItem) {
                    activeTab = TtwTab.Gear
                    if (ui.inventory == null && ui.inventorySupported) onRefreshInventory()
                }
                TtwTab.Gear -> GearTab(ui, s, pip, dim, softFill, rim, onRefreshInventory, onEquipItem)
                TtwTab.World -> WorldTab(ui, s, pip, dim, softFill, rim, onDumpWorld, onEquip)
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
                        Modifier.weight(1f).background(pip).padding(horizontal = 8.dp, vertical = 3.dp),
                        style = mono(Ground, 12, bold = true),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                transientNote?.let {
                    Text(
                        "> $it",
                        Modifier.weight(1f).border(1.dp, rim).background(softFill).padding(horizontal = 8.dp, vertical = 3.dp),
                        style = mono(pip, 12, bold = true),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (tab in TtwTab.entries) {
                val active = tab == activeTab
                Box(
                    Modifier.weight(1f).height(38.dp)
                        .background(if (active) pip else softFill)
                        .border(if (active) 2.dp else 1.dp, if (active) pip else rim)
                        .clickable(role = Role.Tab) { activeTab = tab },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(tab.label, style = mono(if (active) Ground else pip, 13, bold = true))
                }
            }
        }
    }
}

@Composable
private fun StatusTab(
    ui: TtwUi,
    s: TtwState,
    pip: Color,
    dim: Color,
    softFill: Color,
    rim: Color,
    onEquipItem: (String) -> Unit,
    onOpenGear: () -> Unit,
) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1.38f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("HP", style = mono(pip, 24, bold = true))
                if (s.hardcore == true) {
                    Text(
                        "HARDCORE",
                        Modifier.padding(start = 10.dp, bottom = 5.dp).border(1.dp, pip).padding(horizontal = 5.dp, vertical = 1.dp),
                        style = mono(pip, 10, bold = true),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(hpText(s), style = mono(pip, 24, bold = true))
            }
            Spacer(Modifier.height(4.dp))
            PipGaugeBar(hpFraction(s), pip, height = 18.dp, innerPad = 3.dp)

            if (hasExtraVitals(s)) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("AP", style = mono(pip, 14, bold = true))
                    Spacer(Modifier.weight(1f))
                    Text(apText(s), style = mono(pip, 14, bold = true))
                }
                Spacer(Modifier.height(3.dp))
                PipGaugeBar(apFraction(s), pip, height = 11.dp, innerPad = 2.dp)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatCell("WG", weightText(s), pip, dim, softFill, rim, Modifier.weight(1.3f), badge = if (overEncumbered(s)) "OVER" else null)
                    StatCell("RAD", radsText(s), pip, dim, softFill, rim, Modifier.weight(0.8f))
                    StatCell("CAPS", (s.caps ?: ui.inventory?.caps)?.toString() ?: "-", pip, dim, softFill, rim, Modifier.weight(0.9f))
                }
            }
            if (s.dt != null || s.dr != null || s.karma != null) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatCell("DT", whole(s.dt), pip, dim, softFill, rim, Modifier.weight(1f))
                    StatCell("DR", whole(s.dr), pip, dim, softFill, rim, Modifier.weight(1f))
                    StatCell("KRM", karmaText(s.karma), pip, dim, softFill, rim, Modifier.weight(1f))
                }
            }
            needsLine(s)?.let {
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().background(softFill).border(1.dp, rim).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(it, style = mono(pip, 12, bold = true))
                }
            }

            Spacer(Modifier.weight(1f))
            val (cell, world) = locationLines(s)
            Column(Modifier.fillMaxWidth().background(softFill).border(1.dp, rim).padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text("LOCATION", style = mono(dim, 10, bold = true))
                Spacer(Modifier.height(2.dp))
                Text(cell, style = mono(pip, 19, bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(world, style = mono(dim, 12), maxLines = 1, overflow = TextOverflow.Ellipsis)
                s.equippedWeapon?.let { w ->
                    Spacer(Modifier.height(4.dp))
                    Text("ARMED: $w", style = mono(pip, 11, bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PipPanel("LIMB CONDITION", pip, dim, softFill, rim, Modifier.weight(1f)) {
                val limbs = s.limbs
                if (limbs == null) {
                    Spacer(Modifier.weight(1f))
                    Text("Limb telemetry n/a", style = mono(dim, 12))
                    Spacer(Modifier.weight(1f))
                } else {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
                        for ((name, pct) in limbs.rows()) {
                            LimbRow(name, pct, pip, dim)
                        }
                    }
                }
            }
            val quickAid = quickAidItems(ui.inventory)
            if (quickAid.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (aid in quickAid) {
                        PipButton("${aid.name.uppercase()} (${aid.count})", pip, softFill, Modifier.fillMaxWidth(), height = 36) {
                            onEquipItem(aid.formId)
                        }
                    }
                }
            } else {
                PipButton(
                    if (ui.inventorySupported) "GEAR & AID" else "SURVEY WORLD",
                    pip,
                    softFill,
                    Modifier.fillMaxWidth(),
                    height = 38,
                    onClick = onOpenGear,
                )
            }
        }
    }
}

@Composable
private fun GearTab(
    ui: TtwUi,
    s: TtwState,
    pip: Color,
    dim: Color,
    softFill: Color,
    rim: Color,
    onRefreshInventory: () -> Unit,
    onEquipItem: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val caps = ui.inventory?.caps ?: s.caps
            Text("CAPS ${caps ?: "-"}   WG ${weightText(s)}", style = mono(pip, 13, bold = true))
            if (overEncumbered(s)) {
                Text("OVER", Modifier.background(pip).padding(horizontal = 4.dp, vertical = 1.dp), style = mono(Ground, 10, bold = true))
            }
            Spacer(Modifier.weight(1f))
            PipButton("REFRESH", pip, softFill, Modifier.width(104.dp), height = 32, onClick = onRefreshInventory)
        }
        val inv = ui.inventory
        when {
            !ui.inventorySupported -> Box(Modifier.fillMaxSize().border(1.dp, rim).padding(16.dp), contentAlignment = Alignment.Center) {
                Text("Update ttw_dualscreen.dll to browse and equip inventory items.", style = mono(pip, 13), textAlign = TextAlign.Center)
            }
            inv == null -> Box(Modifier.fillMaxSize().border(1.dp, rim).padding(16.dp), contentAlignment = Alignment.Center) {
                Text("Reading inventory…", style = mono(dim, 14, bold = true))
            }
            else -> Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PipPanel("WEAPONS (${inv.weapons.size})", pip, dim, softFill, rim, Modifier.weight(1f).fillMaxHeight()) {
                    if (inv.weapons.isEmpty()) {
                        Text("No weapons carried", style = mono(dim, 12))
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            items(inv.weapons, key = { it.formId }) { w ->
                                InventoryRow(
                                    name = w.name,
                                    tag = if (w.equipped) "EQUIPPED" else if (w.count > 1) "×${w.count}" else "EQUIP",
                                    highlighted = w.equipped,
                                    pip = pip,
                                    rim = rim,
                                    onClick = { onEquipItem(w.formId) },
                                )
                            }
                        }
                    }
                }
                PipPanel("AID (${inv.aid.size})", pip, dim, softFill, rim, Modifier.weight(1f).fillMaxHeight()) {
                    if (inv.aid.isEmpty()) {
                        Text("No aid carried", style = mono(dim, 12))
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            items(inv.aid, key = { it.formId }) { a ->
                                InventoryRow(
                                    name = a.name,
                                    tag = "USE ×${a.count}",
                                    highlighted = false,
                                    pip = pip,
                                    rim = rim,
                                    onClick = { onEquipItem(a.formId) },
                                )
                            }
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
    pip: Color,
    dim: Color,
    softFill: Color,
    rim: Color,
    onDumpWorld: () -> Unit,
    onEquip: () -> Unit,
) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PipPanel("WORLD SURVEY", pip, dim, softFill, rim, Modifier.weight(1.2f).fillMaxHeight()) {
            val d = ui.worldDump
            val (cell, world) = locationLines(s)
            KeyValLine("CELL", d?.cell ?: cell, pip, dim)
            KeyValLine("WORLDSPACE", d?.worldspace ?: world, pip, dim)
            KeyValLine("PARENT", d?.parentWorldspace ?: "-", pip, dim)
            KeyValLine("ZONE", if (s.interior == true || d?.interior == true) "Interior" else "Exterior", pip, dim)
            val coords = d?.pos?.takeIf { it.size >= 3 }?.joinToString("  ") { "%.0f".format(Locale.ROOT, it) } ?: "Tap Survey below"
            KeyValLine("COORDS", coords, pip, dim)
            Spacer(Modifier.weight(1f))
            PipButton("SURVEY LOCATION", pip, softFill, Modifier.fillMaxWidth(), height = 40, onClick = onDumpWorld)
        }
        PipPanel("CHARACTER & LINK", pip, dim, softFill, rim, Modifier.weight(1f).fillMaxHeight()) {
            KeyValLine("XP", s.xp?.toString() ?: "-", pip, dim)
            KeyValLine("KARMA", karmaText(s.karma), pip, dim)
            KeyValLine("PLUGIN", ui.welcome?.plugin ?: "-", pip, dim)
            KeyValLine("xNVSE", ui.welcome?.xnvse ?: "-", pip, dim)
            val fps = ui.fps?.let { "%.1f fps".format(Locale.ROOT, it) } ?: "-"
            val rtt = ui.rttMs?.let { " / ${it}ms" } ?: ""
            KeyValLine("LINK", "$fps$rtt", pip, dim)
            Spacer(Modifier.weight(1f))
            PipButton("EQUIP NEXT WEAPON", pip, softFill, Modifier.fillMaxWidth(), height = 40, onClick = onEquip)
        }
    }
}

@Composable
private fun PipPanel(
    title: String,
    pip: Color,
    dim: Color,
    softFill: Color,
    rim: Color,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.background(softFill).border(1.dp, rim).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = mono(dim, 11, bold = true))
        Box(Modifier.fillMaxWidth().height(1.dp).background(rim))
        content()
    }
}

@Composable
private fun StatCell(
    label: String,
    value: String,
    pip: Color,
    dim: Color,
    softFill: Color,
    rim: Color,
    modifier: Modifier,
    badge: String? = null,
) {
    Column(modifier.background(softFill).border(1.dp, rim).padding(horizontal = 7.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = mono(dim, 10, bold = true))
            if (badge != null) {
                Spacer(Modifier.width(4.dp))
                Text(badge, Modifier.background(pip).padding(horizontal = 3.dp), style = mono(Ground, 9, bold = true))
            }
        }
        Text(value, style = mono(pip, 13, bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LimbRow(name: String, pct: Int, pip: Color, dim: Color) {
    val low = pct < 30
    val frac = (pct / 100f).coerceIn(0f, 1f)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(48.dp), style = mono(if (low) pip else dim, 11, bold = true))
        Box(Modifier.weight(1f).height(8.dp).border(1.dp, if (low) pip else dim).padding(1.dp)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(pip))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            if (pct <= 0) "CRIP" else "$pct%",
            Modifier.width(34.dp),
            style = mono(if (low) pip else dim, 11, bold = low),
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun InventoryRow(
    name: String,
    tag: String,
    highlighted: Boolean,
    pip: Color,
    rim: Color,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(if (highlighted) pip else Color.Transparent)
            .border(1.dp, if (highlighted) pip else rim)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            Modifier.weight(1f),
            style = mono(if (highlighted) Ground else pip, 12, bold = highlighted),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(6.dp))
        Text(tag, style = mono(if (highlighted) Ground else pip, 11, bold = true))
    }
}

@Composable
private fun KeyValLine(label: String, value: String, pip: Color, dim: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(84.dp), style = mono(dim, 11, bold = true))
        Text(value, Modifier.weight(1f), style = mono(pip, 12, bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PipGaugeBar(fraction: Float?, pip: Color, height: androidx.compose.ui.unit.Dp, innerPad: androidx.compose.ui.unit.Dp) {
    Box(Modifier.fillMaxWidth().height(height).border(2.dp, pip).padding(innerPad)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction ?: 0f).background(pip))
    }
}

@Composable
private fun PipButton(
    label: String,
    pip: Color,
    fill: Color,
    modifier: Modifier,
    height: Int = 44,
    onClick: () -> Unit,
) {
    Box(
        modifier.height(height.dp).background(fill).border(2.dp, pip).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = mono(pip, 12, bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis) }
}
