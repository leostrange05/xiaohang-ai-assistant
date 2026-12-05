package edu.xiaohang.assistant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Ink = Color(0xFF182A43)
val Muted = Color(0xFF63748A)
val Blue = Color(0xFF345EEA)
val BlueSoft = Color(0xFFEAF0FF)
val Teal = Color(0xFF167F78)
val TealSoft = Color(0xFFE2F5F0)
val PageBackground = Color(0xFFF6F8FC)
val Line = Color(0xFFE4EAF2)
val Warm = Color(0xFFFFF5E7)

private val StudyColors = lightColorScheme(
    primary = Blue,
    onPrimary = Color.White,
    primaryContainer = BlueSoft,
    onPrimaryContainer = Ink,
    secondary = Teal,
    secondaryContainer = TealSoft,
    background = PageBackground,
    surface = Color.White,
    onBackground = Ink,
    onSurface = Ink,
    outline = Color(0xFFD5DFEB),
)

@Composable
fun StudyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = StudyColors, content = content)
}
