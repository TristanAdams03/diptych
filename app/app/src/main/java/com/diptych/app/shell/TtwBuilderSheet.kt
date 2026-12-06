package com.diptych.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class TtwBuilderPaths(
    val fo3Path: String = "",
    val fnvPath: String = "",
    val mpiPath: String = "",
    val destPath: String = "",
)

@Composable
fun TtwBuilderSheet(
    hasAllFilesAccess: Boolean,
    paths: TtwBuilderPaths,
    progress: TtwBuildProgress,
    onGrantFilesAccess: () -> Unit,
    onPickFo3: () -> Unit,
    onPickFnv: () -> Unit,
    onPickMpi: () -> Unit,
    onPickDest: () -> Unit,
    onStartBuild: () -> Unit,
    onClose: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(ShellColors.Ground.copy(alpha = 0.86f))
            .clickable(enabled = !progress.running) { onClose() }
            .padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        val sheetShape = RoundedCornerShape(14.dp)
        Column(
            Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .clip(sheetShape)
                .background(ShellColors.Surface)
                .border(1.dp, ShellColors.Line, sheetShape)
                .clickable(enabled = false) {}
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Build TTW on device", color = ShellColors.Ink, style = displayText(19.sp))
                    Text(
                        "Needs Fallout 3, New Vegas, and your TTW .mpi (no PC required).",
                        color = ShellColors.Muted,
                        style = bodyText(12.sp),
                    )
                }
                ShellButton("Close", primary = false) { if (!progress.running) onClose() }
            }

            if (!hasAllFilesAccess) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ShellColors.Raised)
                        .border(1.dp, ShellColors.Amber, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Allow \"All files access\" so Diptych can read FO3/FNV and write TTW directly.",
                        color = ShellColors.Ink,
                        style = bodyText(12.sp),
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    ShellButton("Allow", primary = true, onClick = onGrantFilesAccess)
                }
            }

            PickerRow("Fallout 3 folder", paths.fo3Path, enabled = !progress.running, onPick = onPickFo3)
            PickerRow("New Vegas folder", paths.fnvPath, enabled = !progress.running, onPick = onPickFnv)
            PickerRow("TTW .mpi file", paths.mpiPath, enabled = !progress.running, onPick = onPickMpi)
            PickerRow("Output TTW folder", paths.destPath, enabled = !progress.running, onPick = onPickDest)

            if (progress.running || progress.status.isNotEmpty() || progress.error != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ShellColors.Ground)
                        .border(1.dp, ShellColors.Line, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (progress.running) {
                        val frac = progress.fraction
                        if (frac != null) {
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = ShellColors.Brass,
                                trackColor = ShellColors.Raised,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = ShellColors.Brass,
                                trackColor = ShellColors.Raised,
                            )
                        }
                    }
                    val statusColor = when {
                        progress.error != null -> ShellColors.Amber
                        progress.finishedOk -> ShellColors.Ok
                        else -> ShellColors.Ink
                    }
                    Text(
                        progress.error ?: progress.status,
                        color = statusColor,
                        style = bodyText(12.sp).copy(fontWeight = FontWeight.SemiBold),
                    )
                    if (progress.logTail.isNotEmpty()) {
                        Text(
                            progress.logTail.joinToString("\n"),
                            color = ShellColors.Muted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                        )
                    }
                }
            }

            val ready = hasAllFilesAccess &&
                paths.fo3Path.isNotBlank() &&
                paths.fnvPath.isNotBlank() &&
                paths.mpiPath.isNotBlank() &&
                paths.destPath.isNotBlank() &&
                !progress.running

            Spacer(Modifier.height(2.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                ShellButton(
                    if (progress.running) "Building…" else "Build & Optimize TTW",
                    primary = ready,
                ) {
                    if (ready) onStartBuild()
                }
            }
        }
    }
}

@Composable
private fun PickerRow(label: String, value: String, enabled: Boolean, onPick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ShellColors.Raised)
            .border(1.dp, ShellColors.Line, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label, color = ShellColors.Ink, style = bodyText(12.sp).copy(fontWeight = FontWeight.SemiBold))
            Text(
                value.ifBlank { "Not selected" },
                color = if (value.isBlank()) ShellColors.Muted else ShellColors.Brass,
                style = bodyText(11.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ShellButton(if (value.isBlank()) "Pick" else "Change", primary = value.isBlank()) {
            if (enabled) onPick()
        }
    }
}
