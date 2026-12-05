package com.diptych.app.kh2

import com.diptych.app.display.DisplayInfo
import com.diptych.app.display.pickCompanionDisplay

/** Plain-text KH2 diagnostics report, one key=value per line followed by the link log. */
fun buildKh2Report(ui: Kh2Ui, log: List<String>, device: String, displays: List<DisplayInfo>): String {
    val w = ui.welcome
    val s = ui.state
    return buildString {
        appendLine("Diptych KH2 report")
        appendLine("device=$device")
        appendLine(
            "displays=" + displays.joinToString(", ") {
                "${it.id}:${it.w}x${it.h}" + (if (it.isOn) " on" else " off") + (if (it.isPrivate) " private" else "")
            },
        )
        appendLine("companionDisplay=${pickCompanionDisplay(displays) ?: "none"}")
        appendLine("connected=${ui.connected}")
        appendLine("plugin=${w?.plugin ?: "-"}")
        appendLine("protocol=${w?.protocol ?: "-"}")
        appendLine("gameId=${w?.gameId ?: "-"}")
        appendLine("gameBuild=${w?.gameBuild ?: "-"}")
        appendLine("supported=${w?.supported ?: "-"}")
        appendLine("loop=${ui.loop.label}")
        appendLine("rttMs=${ui.rttMs ?: "-"}")
        appendLine("seq=${s?.seq ?: "-"}")
        appendLine("worldId=${s?.worldId ?: "-"} roomId=${s?.roomId ?: "-"} doorId=${s?.doorId ?: "-"}")
        appendLine("saveReady=${s?.saveReady ?: "-"} loading=${s?.loading ?: "-"}")
        appendLine("sora=lv${s?.sora?.level ?: "-"} hp=${s?.sora?.hp ?: "-"}/${s?.sora?.maxHp ?: "-"} mp=${s?.sora?.mp ?: "-"}/${s?.sora?.maxMp ?: "-"} drive=${s?.sora?.drive ?: "-"}/${s?.sora?.maxDrive ?: "-"}")
        appendLine("proofs=conn:${s?.proofs?.connection ?: "-"},nonex:${s?.proofs?.nonexistence ?: "-"},peace:${s?.proofs?.peace ?: "-"}")
        appendLine("watchRegions=${s?.regions?.size ?: 0}")
        appendLine("lastResult=${ui.lastResult ?: "-"}")
        appendLine("--- log (${log.size}) ---")
        log.forEach { appendLine(it) }
    }
}
