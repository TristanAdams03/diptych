package com.diptych.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class WalkthroughStep(val title: String, val detail: String, val visualTag: String)

fun walkthroughStepsFor(gameId: String): List<WalkthroughStep> = when (gameId) {
    "ttw" -> listOf(
        WalkthroughStep(
            "1. Build TTW from FO3 + FNV",
            "On Thor (Termux) run `thor_ttw_install.sh` with your FO3, FNV, and TTW `.mpi` files—or copy your PC-built TTW folder.",
            "FO3 + FNV → TTW",
        ),
        WalkthroughStep(
            "2. One-tap install & Thor tuning",
            "Tap One-tap install on TTW's card and pick your FNV/TTW folder. Diptych installs `ttw_dualscreen.dll`, 60 FPS INIs, `dxvk.conf`, and `ttw_thor_setup.bat`.",
            "One-tap install",
        ),
        WalkthroughStep(
            "3. Run setup once & launch",
            "Inside GameNative run `ttw_thor_setup.bat` once, then launch via `nvse_loader.exe` with `TaleOfTwoWastelands.esm` active.",
            "Top: FNV · Bottom: Pip-Boy",
        ),
    )
    else -> listOf(
        WalkthroughStep(
            "1. Save the KH1 mod zip",
            "Tap Download zip on KH1's card to save `Diptych-KH1-mod-*.zip` into `Download/Diptych/`.",
            "Download/Diptych/",
        ),
        WalkthroughStep(
            "2. Import into GameNative",
            "Open GameNative → `KH 1.5+2.5` → Edit container → Mods → Import, then select `Diptych-KH1-mod-*.zip`.",
            "Mods → Import",
        ),
        WalkthroughStep(
            "3. Set WINEDLLOVERRIDES",
            "Under Container → Environment variables, add `WINEDLLOVERRIDES` = `dinput8=n,b` so Wine loads Diptych's proxy DLL.",
            "dinput8=n,b",
        ),
        WalkthroughStep(
            "4. Launch on top, companion on bottom",
            "Play KH1 on display 0. Diptych switches automatically once connected; use the bottom-right hinge button anytime to return.",
            "Top: KH1 · Bottom: Map",
        ),
    )
}

/**
 * In-app "Show me how" walkthrough overlay: offline step-by-step pictures + schematic of the Thor setup for [entry].
 */
@Composable
fun SetupWalkthroughSheet(
    entry: GameEntry,
    onOpenUrl: (String) -> Unit,
    onClose: () -> Unit,
) {
    val steps = walkthroughStepsFor(entry.id)
    Box(
        Modifier.fillMaxSize().background(ShellColors.Ground.copy(alpha = 0.85f)).clickable(role = Role.Button, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .padding(14.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(ShellColors.Raised)
                .border(1.dp, ShellColors.Brass, RoundedCornerShape(16.dp))
                .clickable(enabled = false) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("How to set up ${entry.ribbonName}", color = ShellColors.Ink, style = displayText(19.sp))
                    if (entry.requiredBuild.isNotEmpty()) {
                        Text(entry.requiredBuild, color = ShellColors.Muted, style = bodyText(12.sp))
                    }
                }
                ShellButton("Done", primary = true, onClick = onClose)
            }
            // Dual-screen schematic picture
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                    .clip(RoundedCornerShape(10.dp)).background(ShellColors.Ground)
                    .border(1.dp, ShellColors.Line, RoundedCornerShape(10.dp)).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SchematicBox("Display 0 (Top)", "${entry.ribbonName} runs here", Modifier.weight(1f))
                Box(Modifier.width(2.dp).fillMaxHeight().background(ShellColors.Brass))
                SchematicBox("Bottom Display", entry.companionSummary.removePrefix("Bottom · "), Modifier.weight(1f))
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                steps.forEachIndexed { idx, step ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(ShellColors.Surface)
                            .border(1.dp, ShellColors.Line, RoundedCornerShape(10.dp)).padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).background(ShellColors.Brass),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("${idx + 1}", color = ShellColors.OnBrass, style = bodyText(12.sp).copy(fontWeight = FontWeight.Bold))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(step.title, color = ShellColors.Ink, style = bodyText(13.sp).copy(fontWeight = FontWeight.Bold))
                                Text(
                                    step.visualTag,
                                    Modifier.background(ShellColors.Raised, RoundedCornerShape(4.dp))
                                        .border(1.dp, ShellColors.Line, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    color = ShellColors.Brass,
                                    style = bodyText(11.sp),
                                )
                            }
                            Text(
                                withCode(step.detail, SpanStyle(fontFamily = FontFamily.Monospace, color = ShellColors.Brass, fontSize = 12.sp)),
                                color = ShellColors.Muted, style = bodyText(12.sp),
                            )
                        }
                    }
                }
            }
            entry.guideUrl?.let { url ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ShellButton("Open full web guide", primary = false) { onOpenUrl(url) }
                }
            }
        }
    }
}

@Composable
private fun SchematicBox(title: String, sub: String, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(6.dp)).background(ShellColors.Surface)
            .border(1.dp, ShellColors.Line, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(title, color = ShellColors.Brass, style = bodyText(11.sp).copy(fontWeight = FontWeight.Bold))
        Text(sub, color = ShellColors.Ink, style = bodyText(12.sp))
    }
}
