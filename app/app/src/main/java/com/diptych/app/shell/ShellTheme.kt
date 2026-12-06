package com.diptych.app.shell

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.diptych.app.R

/** Minimalist matte obsidian and mint-teal palette matching the Diptych icon. */
object ShellColors {
    val Ground = Color(0xFF0E1117)
    val Surface = Color(0xFF161B24)
    val Raised = Color(0xFF1E2532)
    val Ink = Color(0xFFE6ECF5)
    val Muted = Color(0xFF8C97AB)
    val Brass = Color(0xFF5EEAD4)
    val Line = Color(0xFF2B3445)
    /** SET UP / UPDATE and other "needs you" text. */
    val Amber = Color(0xFF7DD3FC)
    /** Something Diptych checked and found fine (the status line's GameNative). */
    val Ok = Color(0xFF6EE7B7)
    /** Text on a primary accent fill. */
    val OnBrass = Color(0xFF081414)
}

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, w: Int, opsz: Float? = null) =
    Font(
        res, FontWeight(w),
        variationSettings = FontVariation.Settings(
            *listOfNotNull(FontVariation.weight(w), opsz?.let { FontVariation.opticalSizing(it.sp) }).toTypedArray(),
        ),
    )

/** Display = Fraunces 700 (variable, OFL); body = Manrope (variable, OFL). */
object ShellType {
    val display = FontFamily(variable(R.font.fraunces, 500, 20f), variable(R.font.fraunces, 700, 20f))
    val body = FontFamily(variable(R.font.manrope, 400), variable(R.font.manrope, 600), variable(R.font.manrope, 700))
}
