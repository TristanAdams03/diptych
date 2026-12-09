package com.diptych.app.kh2

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.diptych.app.kh1.ui.ConnectionLabel
import com.diptych.app.kh1.ui.Fredoka
import com.diptych.app.kh1.ui.Nunito
import com.diptych.app.notes.FieldNote
import com.diptych.app.ui.KeepAliveTabSlot
import kotlin.math.roundToInt

enum class Kh2Tab(val label: String) {
    Map("MAP"),
    Forms("FORMS"),
    Chests("CHESTS"),
    Notes("NOTES"),
    Guide("GUIDE"),
}

enum class Kh2ChestsSubTab(val label: String) {
    Chests("CHESTS"),
    Endgame("ENDGAME"),
    Synth("SYNTH"),
}

private enum class ChestFilter(val label: String) {
    Unopened("UNOPENED"),
    All("ALL"),
    Opened("OPENED"),
}

private enum class EndgameFilter(val label: String) {
    All("ALL"),
    Pending("REMAINING"),
    Defeated("DEFEATED"),
}

private enum class SynthFilter(val label: String) {
    Owned("IN BAG"),
    All("ALL"),
    Rare("RARE"),
}

@Composable
fun Kh2Screen(
    view: Kh2MapView?,
    connection: ConnectionLabel,
    initialTab: Kh2Tab = Kh2Tab.Map,
    initialChestsSubTab: Kh2ChestsSubTab = Kh2ChestsSubTab.Chests,
    notes: List<FieldNote> = emptyList(),
    onAddNote: (String, String?) -> Unit = { _, _ -> },
    onToggleNote: (Long) -> Unit = {},
    onDeleteNote: (Long) -> Unit = {},
    onClearDoneNotes: () -> Unit = {},
) {
    Box(Modifier.fillMaxSize().background(Kh2Colors.Ground)) {
        when {
            connection == ConnectionLabel.Unsupported -> Kh2Banner(
                "This KH2 build isn't supported yet.\nNeeds Kingdom Hearts II Final Mix PC 1.0.0.10 (Steam or EGS).",
            )
            view == null -> Kh2Banner(
                if (connection == ConnectionLabel.Connected) "Reading Kingdom Hearts II state..."
                else "Waiting for Kingdom Hearts II Final Mix...",
            )
            else -> Kh2CompanionContent(
                view = view,
                connection = connection,
                initialTab = initialTab,
                initialChestsSubTab = initialChestsSubTab,
                notes = notes,
                onAddNote = onAddNote,
                onToggleNote = onToggleNote,
                onDeleteNote = onDeleteNote,
                onClearDoneNotes = onClearDoneNotes,
            )
        }
    }
}

@Composable
private fun Kh2CompanionContent(
    view: Kh2MapView,
    connection: ConnectionLabel,
    initialTab: Kh2Tab,
    initialChestsSubTab: Kh2ChestsSubTab,
    notes: List<FieldNote>,
    onAddNote: (String, String?) -> Unit,
    onToggleNote: (Long) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearDoneNotes: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(initialTab) }
    var visitedTabs by remember { mutableStateOf(setOf(initialTab)) }
    val selectTab: (Kh2Tab) -> Unit = { tab ->
        activeTab = tab
        visitedTabs = visitedTabs + tab
    }
    var inspectedRoomId by remember(view.worldId) { mutableStateOf<Int?>(null) }

    Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Kh2Header(view = view, connection = connection)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (Kh2Tab.Map in visitedTabs) {
                KeepAliveTabSlot(activeTab == Kh2Tab.Map) {
                    Kh2MapTab(
                        view = view,
                        inspectedRoomId = inspectedRoomId ?: view.primaryRoomId,
                        onSelectRoom = { inspectedRoomId = it },
                        notes = notes,
                        onPinNote = onAddNote,
                    )
                }
            }
            if (Kh2Tab.Forms in visitedTabs) {
                KeepAliveTabSlot(activeTab == Kh2Tab.Forms) {
                    Kh2FormsTab(view = view)
                }
            }
            if (Kh2Tab.Chests in visitedTabs) {
                KeepAliveTabSlot(activeTab == Kh2Tab.Chests) {
                    Kh2ChestsTab(
                        view = view,
                        initialSubTab = initialChestsSubTab,
                        notes = notes,
                        onPinNote = onAddNote,
                    )
                }
            }
            if (Kh2Tab.Notes in visitedTabs) {
                KeepAliveTabSlot(activeTab == Kh2Tab.Notes) {
                    Kh2NotesTab(
                        notes = notes,
                        onAddNote = onAddNote,
                        onToggleNote = onToggleNote,
                        onDeleteNote = onDeleteNote,
                        onClearDoneNotes = onClearDoneNotes,
                    )
                }
            }
            if (Kh2Tab.Guide in visitedTabs) {
                KeepAliveTabSlot(activeTab == Kh2Tab.Guide) {
                    Kh2GuidePane(view = view, notes = notes, onPinNote = onAddNote)
                }
            }
        }
        Kh2TabBar(activeTab = activeTab, onSelect = selectTab)
    }
}

@Composable
private fun Kh2Header(view: Kh2MapView, connection: ConnectionLabel) {
    val opened = view.currentWorldChests.count { it.opened == true }
    val total = view.currentWorldChests.size
    val statusBadge = when {
        connection != ConnectionLabel.Connected -> "WAITING" to Kh2Colors.HpLow
        view.loading -> "LOADING" to Kh2Colors.Dim
        view.inCutscene -> "CUTSCENE" to Kh2Colors.Muted
        view.battleType >= 2 -> "BOSS" to Kh2Colors.Valor
        view.battleType == 1 -> "BATTLE" to Kh2Colors.DriveGlow
        else -> "CALM" to Kh2Colors.Hp
    }
    Row(
        Modifier.fillMaxWidth().kh2Panel().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (view.worldCode.isNotEmpty()) {
            Text(
                view.worldCode,
                Modifier.background(Kh2Colors.You, RoundedCornerShape(7.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
                color = Color.White, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp,
            )
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    view.worldName.uppercase(),
                    color = Kh2Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    statusBadge.first,
                    Modifier.border(1.dp, statusBadge.second, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                    color = statusBadge.second, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 9.sp,
                )
            }
            val chestStr = if (total > 0) " · Chests $opened/$total" else ""
            val keybladeStr = view.weaponName?.let { " · $it" }.orEmpty()
            val munnyStr = view.munny?.let { " · %,d M".format(it) }.orEmpty()
            Text(
                "${view.roomName.ifEmpty { "Field" }}$chestStr$keybladeStr$munnyStr",
                color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        val sora = view.sora
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val hpTxt = sora?.let { "${it.hp ?: "-"}/${it.maxHp ?: "-"}" } ?: "-"
            val mpTxt = sora?.let { "${it.mp ?: "-"}/${it.maxMp ?: "-"}" } ?: "-"
            Text(
                "LV ${sora?.level ?: "-"} · HP $hpTxt · MP $mpTxt",
                color = Kh2Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp,
            )
            DriveGaugePill(sora)
        }
    }
}

@Composable
private fun DriveGaugePill(sora: Kh2SoraState?) {
    val cur = sora?.drive ?: 0
    val max = (sora?.maxDrive ?: 3).coerceIn(1, 9)
    val charge = (sora?.driveCharge ?: 0).coerceIn(0, 100)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("DRIVE $cur/$max", color = Kh2Colors.DriveBar, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp)
        Box(
            Modifier.width(64.dp).height(8.dp).clip(RoundedCornerShape(4.dp))
                .background(Kh2Colors.PanelAlt).border(1.dp, Kh2Colors.DriveBar.copy(alpha = 0.6f), RoundedCornerShape(4.dp)),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(charge / 100f).background(Kh2Colors.DriveGlow))
        }
        Text("${charge}%", color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp)
    }
}

@Composable
private fun Kh2MapTab(
    view: Kh2MapView,
    inspectedRoomId: Int?,
    onSelectRoom: (Int) -> Unit,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
) {
    val activeRoom = remember(view.rooms, inspectedRoomId) {
        view.rooms.firstOrNull { it.id == inspectedRoomId } ?: view.rooms.firstOrNull { it.current }
    }
    val roomChests = remember(view.currentWorldChests, activeRoom) {
        if (activeRoom == null) emptyList() else view.currentWorldChests.filter { it.roomId == activeRoom.id }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(0.58f).fillMaxWidth().kh2Panel().padding(8.dp)) {
            Kh2RoomGraphCanvas(
                rooms = view.rooms,
                edges = view.edges,
                selectedRoomId = activeRoom?.id,
                onSelectRoom = onSelectRoom,
            )
        }
        Column(
            Modifier.weight(0.42f).fillMaxWidth().kh2Panel().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    activeRoom?.name?.uppercase() ?: "ROOM",
                    color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val countLabel = if (roomChests.isEmpty()) "No chests" else "${roomChests.count { it.opened == true }}/${roomChests.size} opened"
                Text(countLabel, color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 11.sp)
            }
            if (roomChests.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No tracked chests in ${activeRoom?.name ?: "this room"}",
                        color = Kh2Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp,
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(roomChests, key = { it.id }) { chest ->
                        Kh2ChestRow(
                            worldName = view.worldName,
                            chest = chest,
                            notes = notes,
                            onPinNote = onPinNote,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Kh2RoomGraphCanvas(
    rooms: List<Kh2RoomView>,
    edges: List<Pair<Int, Int>>,
    selectedRoomId: Int?,
    onSelectRoom: (Int) -> Unit,
) {
    if (rooms.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No map data", color = Kh2Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp)
        }
        return
    }
    val cols = (rooms.maxOfOrNull { it.col } ?: 0) + 1
    val rows = (rooms.maxOfOrNull { it.row } ?: 0) + 1
    val roomsById = remember(rooms) { rooms.associateBy { it.id } }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val fitCols = cols.coerceAtLeast(1)
        val pad = 8f
        val gapX = 10f
        val gapY = 8f
        val boxW = if (cols <= 4) ((maxWidth.value - pad * 2 - gapX * (fitCols - 1)) / fitCols).coerceIn(82f, 150f) else 112f
        val boxH = if (rows <= 4) ((maxHeight.value - pad * 2 - gapY * (rows - 1).coerceAtLeast(1)) / rows.coerceAtLeast(1)).coerceIn(42f, 64f) else 48f
        val pitchX = boxW + gapX
        val pitchY = boxH + gapY
        val contentW = pad * 2 + (cols - 1) * pitchX + boxW
        val contentH = pad * 2 + (rows - 1) * pitchY + boxH
        val maxPanX = (contentW - maxWidth.value).coerceAtLeast(0f)
        val maxPanY = (contentH - maxHeight.value).coerceAtLeast(0f)
        val current = rooms.firstOrNull { it.current }
        val density = LocalDensity.current

        var panX by remember(rooms.size, cols) {
            val target = current?.let { (pad + it.col * pitchX + boxW / 2f) - maxWidth.value / 2f } ?: 0f
            mutableStateOf((-target).coerceIn(-maxPanX, 0f))
        }
        var panY by remember(rooms.size, rows) {
            val target = current?.let { (pad + it.row * pitchY + boxH / 2f) - maxHeight.value / 2f } ?: 0f
            mutableStateOf((-target).coerceIn(-maxPanY, 0f))
        }

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(maxPanX, maxPanY) {
                    if (maxPanX > 0f || maxPanY > 0f) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            panX = (panX + drag.x / density.density).coerceIn(-maxPanX, 0f)
                            panY = (panY + drag.y / density.density).coerceIn(-maxPanY, 0f)
                        }
                    }
                },
            contentAlignment = Alignment.TopStart,
        ) {
            val ox = (panX * density.density).roundToInt()
            val oy = (panY * density.density).roundToInt()
            Box(
                Modifier
                    .wrapContentSize(Alignment.TopStart, unbounded = true)
                    .requiredSize(contentW.dp, contentH.dp)
                    .offset { IntOffset(ox, oy) },
            ) {
                Spacer(
                    Modifier.fillMaxSize().drawWithCache {
                        val dp = this.density
                        val segments = edges.mapNotNull { (aId, bId) ->
                            val a = roomsById[aId] ?: return@mapNotNull null
                            val b = roomsById[bId] ?: return@mapNotNull null
                            Offset((pad + a.col * pitchX + boxW / 2f) * dp, (pad + a.row * pitchY + boxH / 2f) * dp) to
                                Offset((pad + b.col * pitchX + boxW / 2f) * dp, (pad + b.row * pitchY + boxH / 2f) * dp)
                        }
                        val strokePx = 2.dp.toPx()
                        onDrawBehind {
                            segments.forEach { (p1, p2) ->
                                drawLine(Kh2Colors.Edge, p1, p2, strokeWidth = strokePx)
                            }
                        }
                    },
                )
                rooms.forEach { r ->
                    val left = (pad + r.col * pitchX).dp
                    val top = (pad + r.row * pitchY).dp
                    val selected = r.id == selectedRoomId
                    val fill = when {
                        r.current -> Kh2Colors.You
                        selected -> Kh2Colors.Panel
                        else -> Kh2Colors.Room
                    }
                    val rim = when {
                        r.current -> Color.White
                        selected -> Kh2Colors.Gold
                        else -> Kh2Colors.RoomRim
                    }
                    Column(
                        Modifier
                            .offset(left, top)
                            .requiredSize(boxW.dp, boxH.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(fill)
                            .border(if (r.current || selected) 2.dp else 1.dp, rim, RoundedCornerShape(9.dp))
                            .clickable(role = Role.Button) { onSelectRoom(r.id) }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            r.name,
                            color = if (r.current) Color.White else Kh2Colors.Text,
                            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 10.sp, lineHeight = 11.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        if (r.chestsTotal > 0) {
                            val allOpen = r.chestsOpened == r.chestsTotal
                            Text(
                                "${r.chestsOpened}/${r.chestsTotal}",
                                color = if (allOpen) Kh2Colors.Hp else Kh2Colors.Gold,
                                fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Kh2FormsTab(view: Kh2MapView) {
    val forms = view.forms ?: Kh2FormsState()
    val proofs = view.proofs ?: Kh2ProofsState()
    val sora = view.sora
    val mask = view.reportsMask ?: 0
    val reportCount = Integer.bitCount(mask and 0x1FFF)
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(0.47f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.fillMaxWidth().kh2Panel().padding(horizontal = 9.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("PARTY", color = Kh2Colors.Rim, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp)
                    view.weaponName?.let {
                        Text(it, color = Kh2Colors.Gold, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                PartyStatRow("Sora (Lv ${sora?.level ?: "-"})", sora?.hp, sora?.maxHp, sora?.mp, sora?.maxMp)
                if (view.allyViews.isNotEmpty()) {
                    view.allyViews.forEach { a ->
                        PartyStatRow(a.name, a.hp, a.maxHp, a.mp, a.maxMp)
                    }
                } else {
                    view.allies.forEachIndexed { idx, a ->
                        PartyStatRow("Ally ${idx + 1}", a.hp, a.maxHp, a.mp, a.maxMp)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().kh2Panel().padding(horizontal = 9.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "PROOFS (${proofs.count}/3)",
                    color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp,
                )
                ProofRow("Proof of Connection", "Lingering Will", (proofs.connection ?: 0) > 0)
                ProofRow("Proof of Nonexistence", "Data Org XIII", (proofs.nonexistence ?: 0) > 0)
                ProofRow("Proof of Peace", "Mushroom XIII", (proofs.peace ?: 0) > 0)
            }
            Column(Modifier.fillMaxWidth().weight(1f).kh2Panel().padding(horizontal = 9.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("REPORTS ($reportCount/13)", color = Kh2Colors.Rim, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp)
                    Text(
                        "TORN PAGES ${view.tornPages ?: "-"}/5",
                        color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (i in 0 until 13) ReportPill(i + 1, ((mask ushr i) and 1) != 0, Modifier.weight(1f))
                }
            }
        }
        Column(Modifier.weight(0.53f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.fillMaxWidth().weight(1f).kh2Panel().padding(horizontal = 9.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("DRIVE FORMS & GROWTH", color = Kh2Colors.Rim, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp)
                FormRow("Valor Form", "High Jump", forms.valor, Kh2Colors.Valor)
                FormRow("Wisdom Form", "Quick Run", forms.wisdom, Kh2Colors.Wisdom)
                FormRow("Limit Form", "Dodge Roll", forms.limit, Kh2Colors.Limit)
                FormRow("Master Form", "Aerial Dodge", forms.master, Kh2Colors.Master)
                FormRow("Final Form", "Glide", forms.final, Kh2Colors.Final)
            }
            Column(Modifier.fillMaxWidth().kh2Panel().padding(horizontal = 9.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val m = view.magic ?: Kh2MagicState()
                val s = view.summons ?: Kh2SummonsState()
                Text("MAGIC & SUMMONS", color = Kh2Colors.Rim, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MagicChip(magicTierName(m.fire, "Fire", "Fira", "Firaga"), (m.fire ?: 0) > 0, Kh2Colors.Valor, Modifier.weight(1f))
                    MagicChip(magicTierName(m.blizzard, "Blizzard", "Blizzara", "Blizzaga"), (m.blizzard ?: 0) > 0, Kh2Colors.Wisdom, Modifier.weight(1f))
                    MagicChip(magicTierName(m.thunder, "Thunder", "Thundara", "Thundaga"), (m.thunder ?: 0) > 0, Kh2Colors.Master, Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MagicChip(magicTierName(m.cure, "Cure", "Cura", "Curaga"), (m.cure ?: 0) > 0, Kh2Colors.Hp, Modifier.weight(1f))
                    MagicChip(magicTierName(m.magnet, "Magnet", "Magnera", "Magnega"), (m.magnet ?: 0) > 0, Kh2Colors.Limit, Modifier.weight(1f))
                    MagicChip(magicTierName(m.reflect, "Reflect", "Reflera", "Reflega"), (m.reflect ?: 0) > 0, Kh2Colors.Final, Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    SummonChip("Stitch", s.stitch == true, Modifier.weight(1f))
                    SummonChip("C. Little", s.chickenLittle == true, Modifier.weight(1f))
                    SummonChip("Genie", s.genie == true, Modifier.weight(1f))
                    SummonChip("Peter Pan", s.peterPan == true, Modifier.weight(1f))
                }
            }
        }
    }
}

private fun magicTierName(tier: Int?, t1: String, t2: String, t3: String): String = when (tier) {
    1 -> t1
    2 -> t2
    3 -> t3
    else -> t1
}

@Composable
private fun ReportPill(num: Int, found: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(6.dp))
            .background(if (found) Kh2Colors.Room else Kh2Colors.PanelAlt)
            .border(1.dp, if (found) Kh2Colors.Gold else Kh2Colors.Dim.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "$num",
            color = if (found) Kh2Colors.Gold else Kh2Colors.Dim,
            fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
        )
    }
}

@Composable
private fun MagicChip(label: String, unlocked: Boolean, accent: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(6.dp))
            .background(if (unlocked) Kh2Colors.Room else Kh2Colors.PanelAlt)
            .border(1.dp, if (unlocked) accent else Kh2Colors.Dim.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (unlocked) accent else Kh2Colors.Dim,
            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SummonChip(label: String, unlocked: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(6.dp))
            .background(if (unlocked) Kh2Colors.Room else Kh2Colors.PanelAlt)
            .border(1.dp, if (unlocked) Kh2Colors.Gold else Kh2Colors.Dim.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (unlocked) Kh2Colors.Text else Kh2Colors.Dim,
            fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PartyStatRow(name: String, hp: Int?, maxHp: Int?, mp: Int?, maxMp: Int?) {
    Column(Modifier.fillMaxWidth().background(Kh2Colors.PanelAlt, RoundedCornerShape(7.dp)).padding(horizontal = 7.dp, vertical = 3.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, color = Kh2Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 10.sp)
            Text(
                "HP ${hp ?: "-"}/${maxHp ?: "-"} · MP ${mp ?: "-"}/${maxMp ?: "-"}",
                color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 9.sp,
            )
        }
        val hpFrac = if (hp != null && maxHp != null && maxHp > 0) (hp.toFloat() / maxHp).coerceIn(0f, 1f) else 0f
        val mpFrac = if (mp != null && maxMp != null && maxMp > 0) (mp.toFloat() / maxMp).coerceIn(0f, 1f) else 0f
        Spacer(Modifier.height(2.dp))
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Kh2Colors.Room)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(hpFrac).background(if (hpFrac < 0.28f) Kh2Colors.HpLow else Kh2Colors.Hp))
        }
        Spacer(Modifier.height(1.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Kh2Colors.Room)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(mpFrac).background(Kh2Colors.Mp))
        }
    }
}

@Composable
private fun FormRow(name: String, growth: String, form: Kh2FormState, accent: Color) {
    val unlocked = form.unlocked == true
    val lv = form.level ?: 1
    Row(
        Modifier.fillMaxWidth()
            .background(if (unlocked) Kh2Colors.Room else Kh2Colors.PanelAlt, RoundedCornerShape(7.dp))
            .border(1.dp, if (unlocked) accent.copy(alpha = 0.75f) else Kh2Colors.Dim.copy(alpha = 0.35f), RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            color = if (unlocked) accent else Kh2Colors.Dim,
            fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "· $growth",
            Modifier.weight(1f),
            color = if (unlocked) Kh2Colors.Muted else Kh2Colors.Dim,
            fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (unlocked) "LV $lv/7" else "LOCKED",
            color = if (unlocked) Kh2Colors.Text else Kh2Colors.Dim,
            fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
        )
    }
}

@Composable
private fun ProofRow(name: String, source: String, obtained: Boolean) {
    Row(
        Modifier.fillMaxWidth()
            .background(Kh2Colors.PanelAlt, RoundedCornerShape(7.dp))
            .border(1.dp, if (obtained) Kh2Colors.Hp else Kh2Colors.Dim.copy(alpha = 0.3f), RoundedCornerShape(7.dp))
            .padding(horizontal = 7.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$name · $source",
            Modifier.weight(1f),
            color = if (obtained) Kh2Colors.Text else Kh2Colors.Muted,
            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 10.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (obtained) "✓" else "—",
            color = if (obtained) Kh2Colors.Hp else Kh2Colors.Dim,
            fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
        )
    }
}

@Composable
private fun Kh2ChestsTab(
    view: Kh2MapView,
    initialSubTab: Kh2ChestsSubTab = Kh2ChestsSubTab.Chests,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
) {
    var subTab by remember { mutableStateOf(initialSubTab) }
    Column(Modifier.fillMaxSize().kh2Panel().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Kh2ChestsSubTab.entries.forEach { st ->
                val on = subTab == st
                Text(
                    st.label,
                    Modifier.clip(RoundedCornerShape(7.dp))
                        .background(if (on) Kh2Colors.Gold else Kh2Colors.PanelAlt)
                        .border(1.dp, if (on) Kh2Colors.Gold else Kh2Colors.RoomRim, RoundedCornerShape(7.dp))
                        .clickable(role = Role.Tab) { subTab = st }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    color = if (on) Kh2Colors.Ground else Kh2Colors.Muted,
                    fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 11.sp,
                )
            }
            Spacer(Modifier.weight(1f))
            val summary = when (subTab) {
                Kh2ChestsSubTab.Chests -> {
                    val total = view.worldChestGroups.sumOf { it.total }
                    val opened = view.worldChestGroups.sumOf { it.opened }
                    "Total $opened/$total"
                }
                Kh2ChestsSubTab.Endgame -> "${view.endgameChecks.count { it.defeated == true }}/${view.endgameChecks.size} defeated"
                Kh2ChestsSubTab.Synth -> "${view.synthMaterials.count { (it.count ?: 0) > 0 }}/${view.synthMaterials.size} types"
            }
            Text(summary, color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp)
        }
        when (subTab) {
            Kh2ChestsSubTab.Chests -> Kh2WorldChestsPane(view, notes, onPinNote)
            Kh2ChestsSubTab.Endgame -> Kh2EndgamePane(view, notes, onPinNote)
            Kh2ChestsSubTab.Synth -> Kh2SynthPane(view, notes, onPinNote)
        }
    }
}

@Composable
private fun Kh2WorldChestsPane(
    view: Kh2MapView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
) {
    var selectedWorldId by remember(view.worldId) {
        mutableIntStateOf(view.worldChestGroups.firstOrNull { it.worldId == view.worldId }?.worldId ?: view.worldChestGroups.firstOrNull()?.worldId ?: 2)
    }
    var filter by remember { mutableStateOf(ChestFilter.Unopened) }
    val group = view.worldChestGroups.firstOrNull { it.worldId == selectedWorldId }
    val filtered = remember(group, filter) {
        val list = group?.chests.orEmpty()
        when (filter) {
            ChestFilter.Unopened -> list.filter { it.opened != true }
            ChestFilter.Opened -> list.filter { it.opened == true }
            ChestFilter.All -> list
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            view.worldChestGroups.forEach { w ->
                val active = w.worldId == selectedWorldId
                Text(
                    "${w.worldCode} ${w.opened}/${w.total}",
                    Modifier.clip(RoundedCornerShape(7.dp))
                        .background(if (active) Kh2Colors.You else Kh2Colors.Room)
                        .border(1.dp, if (active) Color.White else Kh2Colors.RoomRim, RoundedCornerShape(7.dp))
                        .clickable(role = Role.Button) { selectedWorldId = w.worldId }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    color = if (active) Color.White else Kh2Colors.Muted,
                    fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 11.sp,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${group?.worldName ?: "World"} (${group?.opened ?: 0}/${group?.total ?: 0})",
                color = Kh2Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 14.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                ChestFilter.entries.forEach { f ->
                    val on = filter == f
                    Text(
                        f.label,
                        Modifier.clip(RoundedCornerShape(6.dp))
                            .background(if (on) Kh2Colors.You else Kh2Colors.PanelAlt)
                            .clickable(role = Role.Button) { filter = f }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        color = if (on) Color.White else Kh2Colors.Muted,
                        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
                    )
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(filtered, key = { it.id }) { chest ->
                Kh2ChestRow(
                    worldName = group?.worldName ?: "",
                    chest = chest,
                    notes = notes,
                    onPinNote = onPinNote,
                )
            }
        }
    }
}

@Composable
private fun Kh2EndgamePane(
    view: Kh2MapView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
) {
    var filter by remember { mutableStateOf(EndgameFilter.All) }
    val filtered = remember(view.endgameChecks, filter) {
        when (filter) {
            EndgameFilter.All -> view.endgameChecks
            EndgameFilter.Pending -> view.endgameChecks.filter { it.defeated != true }
            EndgameFilter.Defeated -> view.endgameChecks.filter { it.defeated == true }
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("SUPERBOSSES & ORG XIII", color = Kh2Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                EndgameFilter.entries.forEach { f ->
                    val on = filter == f
                    Text(
                        f.label,
                        Modifier.clip(RoundedCornerShape(6.dp))
                            .background(if (on) Kh2Colors.You else Kh2Colors.PanelAlt)
                            .clickable(role = Role.Button) { filter = f }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        color = if (on) Color.White else Kh2Colors.Muted,
                        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
                    )
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(filtered, key = { it.id }) { b ->
                val done = b.defeated == true
                val pinned = notes.any { it.text.startsWith(b.name) }
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (done) Kh2Colors.PanelAlt else Kh2Colors.Room, RoundedCornerShape(8.dp))
                        .border(1.dp, if (done) Kh2Colors.Hp else Kh2Colors.RoomRim, RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (done) "${b.name} ✓" else b.name,
                            color = if (done) Kh2Colors.Hp else Kh2Colors.Text,
                            fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp,
                        )
                        Text(b.category, color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp)
                    }
                    if (!done) {
                        Text(
                            if (pinned) "PINNED ✓" else "+NOTE",
                            Modifier.clip(RoundedCornerShape(5.dp))
                                .background(Kh2Colors.Ground)
                                .border(1.dp, if (pinned) Kh2Colors.Gold else Kh2Colors.RoomRim, RoundedCornerShape(5.dp))
                                .let { m -> if (pinned) m else m.clickable(role = Role.Button) { onPinNote(b.name, "BOSS") } }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            color = if (pinned) Color.White else Kh2Colors.Gold,
                            fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Kh2SynthPane(
    view: Kh2MapView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
) {
    var filter by remember { mutableStateOf(SynthFilter.Owned) }
    val filtered = remember(view.synthMaterials, filter) {
        when (filter) {
            SynthFilter.Owned -> view.synthMaterials.filter { (it.count ?: 0) > 0 }
            SynthFilter.All -> view.synthMaterials
            SynthFilter.Rare -> view.synthMaterials.filter { it.family == "Rare" || it.name.endsWith("Crystal") }
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("SYNTHESIS MATERIALS", color = Kh2Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SynthFilter.entries.forEach { f ->
                    val on = filter == f
                    Text(
                        f.label,
                        Modifier.clip(RoundedCornerShape(6.dp))
                            .background(if (on) Kh2Colors.You else Kh2Colors.PanelAlt)
                            .clickable(role = Role.Button) { filter = f }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        color = if (on) Color.White else Kh2Colors.Muted,
                        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
                    )
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(filtered, key = { it.id }) { m ->
                val count = m.count ?: 0
                val rare = m.family == "Rare"
                val pinned = notes.any { it.text.startsWith("Farm ${m.name}") }
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (count > 0) Kh2Colors.Room else Kh2Colors.PanelAlt, RoundedCornerShape(8.dp))
                        .border(1.dp, if (rare && count > 0) Kh2Colors.Gold else Kh2Colors.RoomRim.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "${m.count ?: "-"}",
                        Modifier.width(28.dp),
                        color = if (count > 0) Kh2Colors.Gold else Kh2Colors.Dim,
                        fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp, textAlign = TextAlign.End,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(m.name, color = if (count > 0) Kh2Colors.Text else Kh2Colors.Dim, fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp)
                        Text(m.family, color = Kh2Colors.Muted, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp)
                    }
                    Text(
                        if (pinned) "PINNED ✓" else "+NOTE",
                        Modifier.clip(RoundedCornerShape(5.dp))
                            .background(Kh2Colors.Ground)
                            .border(1.dp, if (pinned) Kh2Colors.Gold else Kh2Colors.RoomRim, RoundedCornerShape(5.dp))
                            .let { mod -> if (pinned) mod else mod.clickable(role = Role.Button) { onPinNote("Farm ${m.name}", "SYNTH") } }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        color = if (pinned) Color.White else Kh2Colors.Gold,
                        fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun Kh2ChestRow(
    worldName: String,
    chest: Kh2ChestView,
    notes: List<FieldNote>,
    onPinNote: (String, String?) -> Unit,
) {
    val opened = chest.opened == true
    val noteText = "$worldName · ${chest.name}"
    val pinned = notes.any { it.text.startsWith(noteText) }
    Row(
        Modifier.fillMaxWidth()
            .background(if (opened) Kh2Colors.PanelAlt else Kh2Colors.Room, RoundedCornerShape(8.dp))
            .border(1.dp, if (opened) Kh2Colors.RoomRim.copy(alpha = 0.4f) else Kh2Colors.Gold, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (opened) "${chest.name} ✓" else chest.name,
                color = if (opened) Kh2Colors.Dim else Kh2Colors.Text,
                fontFamily = Nunito, fontWeight = FontWeight.W800, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                chest.roomName,
                color = if (opened) Kh2Colors.Dim else Kh2Colors.Muted,
                fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (!opened) {
            Text(
                if (pinned) "PINNED ✓" else "+NOTE",
                Modifier.clip(RoundedCornerShape(5.dp))
                    .background(Kh2Colors.Ground)
                    .border(1.dp, if (pinned) Kh2Colors.Gold else Kh2Colors.RoomRim, RoundedCornerShape(5.dp))
                    .let { m -> if (pinned) m else m.clickable(role = Role.Button) { onPinNote(noteText, "CHEST") } }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                color = if (pinned) Color.White else Kh2Colors.Gold,
                fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp,
            )
        }
    }
}

@Composable
private fun Kh2NotesTab(
    notes: List<FieldNote>,
    onAddNote: (String, String?) -> Unit,
    onToggleNote: (Long) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onClearDoneNotes: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("CHEST") }
    val tags = listOf("CHEST", "BOSS", "FORM", "SYNTH", "NOTE")

    Column(Modifier.fillMaxSize().kh2Panel().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            tags.forEach { t ->
                val on = tag == t
                Text(
                    t,
                    Modifier.clip(RoundedCornerShape(6.dp))
                        .background(if (on) Kh2Colors.You else Kh2Colors.PanelAlt)
                        .clickable(role = Role.Button) { tag = t }
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    color = if (on) Color.White else Kh2Colors.Muted,
                    fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
                )
            }
            Spacer(Modifier.weight(1f))
            if (notes.any { it.done }) {
                Text(
                    "CLEAR DONE",
                    Modifier.clip(RoundedCornerShape(6.dp))
                        .background(Kh2Colors.PanelAlt)
                        .clickable(role = Role.Button, onClick = onClearDoneNotes)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    color = Kh2Colors.Gold, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 10.sp,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).background(Kh2Colors.PanelAlt, RoundedCornerShape(8.dp))
                    .border(1.dp, Kh2Colors.RoomRim, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                if (draft.isEmpty()) {
                    Text("Add reminder (boss tactic, synthesis, chest)...", color = Kh2Colors.Dim, fontFamily = Nunito, fontSize = 12.sp)
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    textStyle = TextStyle(color = Kh2Colors.Text, fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp),
                    cursorBrush = SolidColor(Kh2Colors.Gold),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                "ADD",
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(Kh2Colors.You)
                    .clickable(role = Role.Button) {
                        if (draft.isNotBlank()) {
                            onAddNote(draft, tag)
                            draft = ""
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                color = Color.White, fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 12.sp,
            )
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(notes, key = { it.id }) { n ->
                Row(
                    Modifier.fillMaxWidth()
                        .background(Kh2Colors.PanelAlt, RoundedCornerShape(8.dp))
                        .clickable(role = Role.Checkbox) { onToggleNote(n.id) }
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (n.done) "✓" else "○",
                        Modifier.width(16.dp),
                        color = if (n.done) Kh2Colors.Hp else Kh2Colors.Gold,
                        fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                    n.tag?.let { t ->
                        Text(
                            t,
                            Modifier.background(Kh2Colors.Room, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                            color = Kh2Colors.Rim, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 9.sp,
                        )
                    }
                    Text(
                        n.text,
                        Modifier.weight(1f),
                        color = if (n.done) Kh2Colors.Dim else Kh2Colors.Text,
                        fontFamily = Nunito, fontWeight = FontWeight.W700, fontSize = 12.sp,
                        textDecoration = if (n.done) TextDecoration.LineThrough else null,
                    )
                    Text(
                        "✕",
                        Modifier.clickable(role = Role.Button) { onDeleteNote(n.id) }.padding(horizontal = 4.dp),
                        color = Kh2Colors.Dim, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun Kh2TabBar(activeTab: Kh2Tab, onSelect: (Kh2Tab) -> Unit) {
    Row(Modifier.fillMaxWidth().kh2Panel().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Kh2Tab.entries.forEach { t ->
            val on = t == activeTab
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(9.dp))
                    .background(if (on) Kh2Colors.You else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(t) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    t.label,
                    color = if (on) Color.White else Kh2Colors.TabText,
                    fontFamily = Fredoka, fontWeight = FontWeight.W700, fontSize = 13.sp, letterSpacing = 0.8.sp,
                    maxLines = 1, softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun Kh2Banner(message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = 420.dp).kh2Panel().padding(horizontal = 28.dp, vertical = 22.dp)) {
            Text(
                message, color = Kh2Colors.Text, fontFamily = Fredoka, fontWeight = FontWeight.W600, fontSize = 17.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
