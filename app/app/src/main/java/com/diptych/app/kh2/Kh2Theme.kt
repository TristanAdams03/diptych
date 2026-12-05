package com.diptych.app.kh2

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Final Mix dark obsidian-azure palette tuned for OLED dual-screen legibility. */
object Kh2Colors {
    val Ground = Color(0xFF0A0F1E)
    val Panel = Color(0xFF131D38)
    val PanelAlt = Color(0xFF0E162B)
    val Rim = Color(0xFF7CA7F5)
    val Room = Color(0xFF101933)
    val RoomRim = Color(0xFF5D7BB8)
    val You = Color(0xFF3378F6)
    val Gold = Color(0xFFFFD166)
    val DriveBar = Color(0xFFFFB74D)
    val DriveGlow = Color(0xFFFF7043)
    val Hp = Color(0xFF4FE08A)
    val HpLow = Color(0xFFFF9F43)
    val Mp = Color(0xFF5AA8FF)
    val Text = Color(0xFFF2F6FF)
    val Muted = Color(0xFFA7B7DE)
    val Dim = Color(0xFF7A89B0)
    val TabText = Color(0xFFDCE6FF)
    val Edge = Color(0xFF5F82CA)
    val Valor = Color(0xFFEF5350)
    val Wisdom = Color(0xFF29B6F6)
    val Limit = Color(0xFFFFCA28)
    val Master = Color(0xFFFFEE58)
    val Final = Color(0xFFE2E8FF)
    val Danger = Color(0xFFFF6B6B)
}

val Kh2PanelShape = RoundedCornerShape(14.dp)

fun Modifier.kh2Panel(): Modifier =
    background(Kh2Colors.Panel, Kh2PanelShape).border(1.5.dp, Kh2Colors.Rim, Kh2PanelShape)
