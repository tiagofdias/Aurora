package app.aurora.ui.common

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aurora.R

/** Aurora's colors, the same as on the desktop: ink navy, with tuner gold for what is on or chosen. */
object Ink {
    val Bg = Color(0xFF0C1322)
    val Panel = Color(0xFF111A2D)
    val Raised = Color(0xFF18233B)
    val Hover = Color(0xFF1F2C49)
    val Line = Color(0xFF22304E)
    val Text = Color(0xFFEEF1F8)
    val Text2 = Color(0xFFAAB3CC)
    val Text3 = Color(0xFF8792B2)
    val Gold = Color(0xFFF5B83D)
    val GoldSoft = Color(0x26F5B83D)
    val GoldInk = Color(0xFF1B1404)
    val Live = Color(0xFFFF6B7C)
    val Danger = Color(0xFFFF8585)
    val Ok = Color(0xFF4FD1A1)
}

object Round {
    val S = RoundedCornerShape(8.dp)
    val M = RoundedCornerShape(12.dp)
    val L = RoundedCornerShape(18.dp)
    val Full = RoundedCornerShape(50)
}

val Manrope = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.manrope_extrabold, FontWeight.ExtraBold),
)

object Type {
    private fun style(size: Int, line: Int, weight: FontWeight, color: Color = Ink.Text, spacing: Double = 0.0) =
        TextStyle(color, size.sp, weight, fontFamily = Manrope, lineHeight = line.sp, letterSpacing = spacing.sp)

    val Display = style(30, 36, FontWeight.Bold, spacing = -0.6)
    val Title = style(22, 28, FontWeight.Bold, spacing = -0.3)
    val Heading = style(18, 24, FontWeight.Bold, spacing = -0.1)
    val Item = style(16, 22, FontWeight.SemiBold)
    val Body = style(15, 22, FontWeight.Normal, Ink.Text2)
    val Label = style(14, 18, FontWeight.SemiBold)
    val Small = style(13, 18, FontWeight.Medium, Ink.Text2)
    val Tiny = style(12, 16, FontWeight.SemiBold, Ink.Text2)
}

/** True on Google TV, where a remote moves a focus ring instead of a finger touching things. */
val LocalIsTv = staticCompositionLocalOf { false }

@Composable
fun AuroraTheme(tv: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ink.Gold, onPrimary = Ink.GoldInk, secondary = Ink.Gold, onSecondary = Ink.GoldInk,
            background = Ink.Bg, onBackground = Ink.Text, surface = Ink.Panel, onSurface = Ink.Text,
            surfaceVariant = Ink.Raised, onSurfaceVariant = Ink.Text2, surfaceContainer = Ink.Panel,
            surfaceContainerLow = Ink.Panel, surfaceContainerHigh = Ink.Raised, outline = Ink.Text3,
            outlineVariant = Ink.Line, error = Ink.Danger, scrim = Color(0xFF060A13),
        ),
    ) {
        CompositionLocalProvider(LocalIsTv provides tv, content = content)
    }
}
