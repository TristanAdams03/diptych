package com.diptych.app.kh2

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.diptych.app.LoopStatus

private val Azure = Color(0xFF7CA7F5)
private val Mono = TextStyle(fontFamily = FontFamily.Monospace, color = Azure, fontSize = 14.sp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Kh2Diagnostics(
    ui: Kh2Ui,
    log: List<String>,
    focusOn: Boolean,
    onFetchModLog: () -> Unit,
    onToggleFocus: () -> Unit,
    onCopyReport: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(Color.Black).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val statusColor = when {
            !ui.connected || ui.loop == LoopStatus.SocketDead -> Color(0xFFCC4444)
            ui.loop == LoopStatus.Stalled -> Color(0xFFFFB642)
            else -> Color(0xFF4FE08A)
        }
        val statusText = when {
            !ui.connected || ui.loop == LoopStatus.SocketDead -> "DISCONNECTED"
            ui.loop == LoopStatus.Stalled -> "STALLED"
            else -> "RUNNING"
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(12.dp).background(statusColor))
            val rtt = ui.rttMs?.let { " | rtt=${it}ms" } ?: ""
            Text("KH2 $statusText$rtt", style = Mono.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold))
        }
        val w = ui.welcome
        val s = ui.state
        DiagLine(if (w == null) "plugin: -" else "plugin ${w.plugin} p${w.protocol} | ${w.gameId} | build=${w.gameBuild} | supported=${w.supported}")
        DiagLine("world=${s?.worldId ?: "-"} room=${s?.roomId ?: "-"} door=${s?.doorId ?: "-"} saveReady=${s?.saveReady ?: "-"} loading=${s?.loading ?: "-"}")
        DiagLine("sora lv=${s?.sora?.level ?: "-"} hp=${s?.sora?.hp ?: "-"}/${s?.sora?.maxHp ?: "-"} mp=${s?.sora?.mp ?: "-"}/${s?.sora?.maxMp ?: "-"} drive=${s?.sora?.drive ?: "-"}/${s?.sora?.maxDrive ?: "-"} (${s?.sora?.driveCharge ?: "-"}%)")
        DiagLine("battle=${s?.battleType ?: "-"} cutscene=${s?.inCutscene ?: "-"} pause=${s?.pauseMenu ?: "-"} openMenu=${s?.openMenu ?: "-"} watchRegions=${s?.regions?.size ?: 0}")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DiagBtn("Fetch mod log", onFetchModLog)
            DiagBtn("Focus mode ${if (focusOn) "on" else "off"}", onToggleFocus)
            DiagBtn("Copy report", onCopyReport)
        }
        DiagLine("last result: ${ui.lastResult ?: "-"}")
        val listState = rememberLazyListState()
        LaunchedEffect(log.size) { if (log.isNotEmpty()) listState.scrollToItem(log.lastIndex) }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().border(1.dp, Azure.copy(alpha = 0.5f)).padding(6.dp),
        ) {
            items(log) { Text(it, style = Mono.copy(fontSize = 12.sp)) }
        }
    }
}

@Composable
private fun DiagLine(text: String) {
    Text(text, style = Mono)
}

@Composable
private fun DiagBtn(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF192748), contentColor = Azure),
    ) {
        Text(label, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}
