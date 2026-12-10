package com.ibfix.ifbbb.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.ibfix.ifbbb.R

@Immutable
data class IfColors(
    val dark: Boolean,
    val bg: Color, val surface: Color, val surface2: Color,
    val text: Color, val muted: Color, val accent: Color,
    val success: Color = Color(0xFF2FD27A), val error: Color = Color(0xFFFF5A6A), val warning: Color = Color(0xFFFFB547),
) {
    val stroke: Color get() = if (dark) Color(0x14FFFFFF) else Color(0x14101320)
}

val DarkColors = IfColors(true, Color(0xFF0B0D12), Color(0xFF151922), Color(0xFF1D2330), Color(0xFFF4F6FB), Color(0xFF9AA3B5), Color(0xFF6C8CFF))
val LightColors = IfColors(false, Color(0xFFF5F6FA), Color(0xFFFFFFFF), Color(0xFFEEF0F6), Color(0xFF10131A), Color(0xFF5C6475), Color(0xFF3D5CFF))

val LocalIf = staticCompositionLocalOf { DarkColors }

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun heebo(w: Int) = Font(R.font.heebo, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
val Heebo = FontFamily(heebo(400), heebo(500), heebo(700), heebo(800), heebo(900))

val Radius = 22.dp
val CardShape = RoundedCornerShape(Radius)

object T {
    private val base = TextStyle(fontFamily = Heebo, textDirection = TextDirection.ContentOrRtl)
    val display = base.copy(fontSize = 34.sp, fontWeight = FontWeight(800), lineHeight = 40.sp, letterSpacing = (-0.5).sp)
    val title = base.copy(fontSize = 30.sp, fontWeight = FontWeight(800), lineHeight = 36.sp, letterSpacing = (-0.4).sp)
    val h2 = base.copy(fontSize = 22.sp, fontWeight = FontWeight(800), lineHeight = 28.sp)
    val h3 = base.copy(fontSize = 18.sp, fontWeight = FontWeight(700), lineHeight = 24.sp)
    val body = base.copy(fontSize = 16.sp, fontWeight = FontWeight(500), lineHeight = 23.sp)
    val bodyBold = base.copy(fontSize = 16.sp, fontWeight = FontWeight(700), lineHeight = 23.sp)
    val small = base.copy(fontSize = 13.sp, fontWeight = FontWeight(500), lineHeight = 18.sp)
    val smallBold = base.copy(fontSize = 13.sp, fontWeight = FontWeight(700), lineHeight = 18.sp)
    val label = base.copy(fontSize = 12.sp, fontWeight = FontWeight(800), lineHeight = 16.sp, letterSpacing = 0.3.sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 15.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp)
}

@Composable
fun IfTheme(dark: Boolean, content: @Composable () -> Unit) {
    val c = if (dark) DarkColors else LightColors
    val scheme = if (dark) darkColorScheme(
        primary = c.accent, onPrimary = Color.White, background = c.bg, onBackground = c.text,
        surface = c.surface, onSurface = c.text, surfaceVariant = c.surface2, onSurfaceVariant = c.muted,
        surfaceContainerHigh = c.surface, surfaceContainerHighest = c.surface2, surfaceContainer = c.surface,
        surfaceContainerLow = c.surface, error = c.error, primaryContainer = c.surface2, onPrimaryContainer = c.text,
        secondaryContainer = c.accent.copy(alpha = 0.25f), onSecondaryContainer = c.text, tertiaryContainer = c.surface2,
        outline = c.muted, outlineVariant = c.surface2,
    ) else lightColorScheme(
        primary = c.accent, onPrimary = Color.White, background = c.bg, onBackground = c.text,
        surface = c.surface, onSurface = c.text, surfaceVariant = c.surface2, onSurfaceVariant = c.muted,
        surfaceContainerHigh = c.surface, surfaceContainerHighest = c.surface2, surfaceContainer = c.surface,
        surfaceContainerLow = c.surface, error = c.error, primaryContainer = c.surface2, onPrimaryContainer = c.text,
        secondaryContainer = c.accent.copy(alpha = 0.18f), onSecondaryContainer = c.text, tertiaryContainer = c.surface2,
        outline = c.muted, outlineVariant = c.surface2,
    )
    val typo = MaterialTheme.typography.let { t ->
        t.copy(
            bodyLarge = t.bodyLarge.copy(fontFamily = Heebo), bodyMedium = t.bodyMedium.copy(fontFamily = Heebo),
            bodySmall = t.bodySmall.copy(fontFamily = Heebo), labelLarge = t.labelLarge.copy(fontFamily = Heebo),
            labelMedium = t.labelMedium.copy(fontFamily = Heebo), labelSmall = t.labelSmall.copy(fontFamily = Heebo),
            titleLarge = t.titleLarge.copy(fontFamily = Heebo, fontWeight = FontWeight(800)),
            titleMedium = t.titleMedium.copy(fontFamily = Heebo), titleSmall = t.titleSmall.copy(fontFamily = Heebo),
            headlineSmall = t.headlineSmall.copy(fontFamily = Heebo, fontWeight = FontWeight(800)),
            headlineMedium = t.headlineMedium.copy(fontFamily = Heebo, fontWeight = FontWeight(800)),
            headlineLarge = t.headlineLarge.copy(fontFamily = Heebo, fontWeight = FontWeight(800)),
            displayLarge = t.displayLarge.copy(fontFamily = Heebo), displayMedium = t.displayMedium.copy(fontFamily = Heebo),
            displaySmall = t.displaySmall.copy(fontFamily = Heebo),
        )
    }
    CompositionLocalProvider(LocalIf provides c) {
        MaterialTheme(colorScheme = scheme, typography = typo, content = content)
    }
}
