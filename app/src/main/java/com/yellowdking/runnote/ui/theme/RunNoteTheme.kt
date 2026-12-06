package com.yellowdking.runnote.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

@Immutable
data class MorandiColor(
    val id: String,
    val label: String,
    val lightHex: String,
    val darkHex: String,
    val lightColor: Color,
    val darkColor: Color,
) {
    fun color(isDark: Boolean): Color = if (isDark) darkColor else lightColor
    fun hex(isDark: Boolean): String = if (isDark) darkHex else lightHex
}

val MorandiPalette: List<MorandiColor> = listOf(
    MorandiColor("ink", "墨", "#2B3530", "#E7EFEA", Color(0xFF2B3530), Color(0xFFE7EFEA)),
    MorandiColor("jade", "青", "#4B8B78", "#6BB39B", Color(0xFF4B8B78), Color(0xFF6BB39B)),
    MorandiColor("blue", "蓝", "#4E7FA8", "#6FA2CC", Color(0xFF4E7FA8), Color(0xFF6FA2CC)),
    MorandiColor("amber", "琥", "#C88A52", "#DFA26A", Color(0xFFC88A52), Color(0xFFDFA26A)),
    MorandiColor("rose", "绛", "#C4686D", "#DC8388", Color(0xFFC4686D), Color(0xFFDC8388)),
    MorandiColor("plum", "梅", "#8772A8", "#A893C7", Color(0xFF8772A8), Color(0xFFA893C7)),
    MorandiColor("bamboo", "竹", "#6C9A5E", "#86B778", Color(0xFF6C9A5E), Color(0xFF86B778)),
    MorandiColor("stone", "石", "#8F9994", "#9FAEA7", Color(0xFF8F9994), Color(0xFF9FAEA7)),
)

fun parseHexColor(hex: String?, fallback: Color = Color(0xFF4B8B78)): Color {
    val clean = hex?.trim()?.removePrefix("#").orEmpty()
    if (clean.length != 6 && clean.length != 8) return fallback
    return try {
        val value = clean.toLong(16)
        if (clean.length == 6) Color(value or 0xFF000000L) else Color(value)
    } catch (_: Exception) {
        fallback
    }
}

fun colorToHex(color: Color): String {
    val argb = color.toArgb()
    return String.format("#%06X", 0xFFFFFF and argb)
}

@Immutable
data class RunNoteColors(
    val isDark: Boolean,
    val bgApp: Color,
    val bgSidebar: Color,
    val bgSurface: Color,
    val bgSurfaceHover: Color,
    val bgInset: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val amber: Color,
    val danger: Color,
    val info: Color,
    val success: Color,
    val border: Color,
    val borderSubtle: Color,
)

object RunNoteRadii {
    val xs: Dp = 8.dp
    val sm: Dp = 12.dp
    val md: Dp = 14.dp
    val card: Dp = 16.dp
    val sheet: Dp = 18.dp
    val modal: Dp = 24.dp
    val pill: Dp = 999.dp
}

val LightRunNoteColors = RunNoteColors(
    isDark = false,
    bgApp = Color(0xFFF4F2EC),
    bgSidebar = Color(0xFFECEAE2),
    bgSurface = Color(0xFFFCFBF8),
    bgSurfaceHover = Color(0xFFF5F3ED),
    bgInset = Color(0xFFF0EFE9),
    textPrimary = Color(0xFF232B27),
    textSecondary = Color(0xFF5B6862),
    textMuted = Color(0xFF8B9791),
    accent = Color(0xFF4B8B78),
    accentSoft = Color(0xFFE5F1EC),
    onAccent = Color(0xFFFFFFFF),
    amber = Color(0xFFC88A52),
    danger = Color(0xFFC75D57),
    info = Color(0xFF4D7FA8),
    success = Color(0xFF4F9473),
    border = Color(0xFFE0DDD3),
    borderSubtle = Color(0xFFEAE7DF),
)

val DarkRunNoteColors = RunNoteColors(
    isDark = true,
    bgApp = Color(0xFF161B19),
    bgSidebar = Color(0xFF1B221F),
    bgSurface = Color(0xFF212A26),
    bgSurfaceHover = Color(0xFF28332E),
    bgInset = Color(0xFF181F1C),
    textPrimary = Color(0xFFE7EFEA),
    textSecondary = Color(0xFF9FB0A7),
    textMuted = Color(0xFF6B7D74),
    accent = Color(0xFF6BB39B),
    accentSoft = Color(0xFF22362F),
    onAccent = Color(0xFF0F1715),
    amber = Color(0xFFDFA26A),
    danger = Color(0xFFE07B75),
    info = Color(0xFF6EA1CB),
    success = Color(0xFF6BB39B),
    border = Color(0xFF2D3833),
    borderSubtle = Color(0xFF252F2B),
)

val LocalRunNoteColors = staticCompositionLocalOf { LightRunNoteColors }
val LocalWindowSecure = compositionLocalOf { false }
val LocalNotifyUserActivity = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
fun SyncDialogWindowSecureFlag() {
    val windowSecure = LocalWindowSecure.current
    val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect {
        if (dialogWindow != null && windowSecure) {
            dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

private val RunNoteShapes = Shapes(
    extraSmall = RoundedCornerShape(RunNoteRadii.xs),
    small = RoundedCornerShape(RunNoteRadii.sm),
    medium = RoundedCornerShape(RunNoteRadii.card),
    large = RoundedCornerShape(RunNoteRadii.sheet),
    extraLarge = RoundedCornerShape(RunNoteRadii.modal),
)

private val RunNoteTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
)

@Composable
fun RunNoteTheme(
    themeMode: String = "light",
    windowSecure: Boolean = LocalWindowSecure.current,
    onNotifyUserActivity: () -> Unit = LocalNotifyUserActivity.current,
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        "dark" -> true
        "system" -> isSystemInDarkTheme()
        else -> false
    }
    val colors = if (isDark) DarkRunNoteColors else LightRunNoteColors

    val materialScheme = if (isDark) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            primaryContainer = colors.accentSoft,
            onPrimaryContainer = colors.accent,
            secondary = colors.info,
            background = colors.bgApp,
            onBackground = colors.textPrimary,
            surface = colors.bgSurface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.bgInset,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.border,
            outlineVariant = colors.borderSubtle,
            error = colors.danger,
            onError = colors.onAccent,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            primaryContainer = colors.accentSoft,
            onPrimaryContainer = colors.accent,
            secondary = colors.info,
            background = colors.bgApp,
            onBackground = colors.textPrimary,
            surface = colors.bgSurface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.bgInset,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.border,
            outlineVariant = colors.borderSubtle,
            error = colors.danger,
            onError = colors.onAccent,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    CompositionLocalProvider(
        LocalRunNoteColors provides colors,
        LocalWindowSecure provides windowSecure,
        LocalNotifyUserActivity provides onNotifyUserActivity,
    ) {
        MaterialTheme(
            colorScheme = materialScheme,
            shapes = RunNoteShapes,
            typography = RunNoteTypography,
            content = content,
        )
    }
}

object RunNoteTheme {
    val colors: RunNoteColors
        @Composable get() = LocalRunNoteColors.current
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
