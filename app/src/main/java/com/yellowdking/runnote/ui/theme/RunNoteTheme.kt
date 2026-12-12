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
    MorandiColor("ink", "墨", "#162A2E", "#E6F4F5", Color(0xFF162A2E), Color(0xFFE6F4F5)),
    MorandiColor("jade", "玉", "#2E8B8A", "#5CC6C4", Color(0xFF2E8B8A), Color(0xFF5CC6C4)),
    MorandiColor("blue", "蓝", "#387CA6", "#66B0DC", Color(0xFF387CA6), Color(0xFF66B0DC)),
    MorandiColor("amber", "琥", "#C4884E", "#E0A36A", Color(0xFFC4884E), Color(0xFFE0A36A)),
    MorandiColor("rose", "绛", "#C4686D", "#DC8388", Color(0xFFC4686D), Color(0xFFDC8388)),
    MorandiColor("plum", "梅", "#8772A8", "#A893C7", Color(0xFF8772A8), Color(0xFFA893C7)),
    MorandiColor("bamboo", "竹", "#549674", "#7BC29E", Color(0xFF549674), Color(0xFF7BC29E)),
    MorandiColor("stone", "石", "#7B999E", "#94B5BA", Color(0xFF7B999E), Color(0xFF94B5BA)),
)

fun parseHexColor(hex: String?, fallback: Color = Color(0xFF2E8B8A)): Color {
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
    bgApp = Color(0xFFDCE5E6),
    bgSidebar = Color(0xFFD1DDDE),
    bgSurface = Color(0xFFE8EFEF),
    bgSurfaceHover = Color(0xFFDFE9EA),
    bgInset = Color(0xFFD5E1E2),
    textPrimary = Color(0xFF162A2E),
    textSecondary = Color(0xFF415B60),
    textMuted = Color(0xFF688287),
    accent = Color(0xFF2E8B8A),
    accentSoft = Color(0xFFCBE4E3),
    onAccent = Color(0xFFEFF7F7),
    amber = Color(0xFFC4884E),
    danger = Color(0xFFC6585A),
    info = Color(0xFF387CA6),
    success = Color(0xFF2E8E7A),
    border = Color(0xFFAABEC1),
    borderSubtle = Color(0xFFC0D0D2),
)

val DarkRunNoteColors = RunNoteColors(
    isDark = true,
    bgApp = Color(0xFF0F1A1D),
    bgSidebar = Color(0xFF132125),
    bgSurface = Color(0xFF18292E),
    bgSurfaceHover = Color(0xFF1F343A),
    bgInset = Color(0xFF122024),
    textPrimary = Color(0xFFE6F4F5),
    textSecondary = Color(0xFF94B5BA),
    textMuted = Color(0xFF5F8086),
    accent = Color(0xFF5CC6C4),
    accentSoft = Color(0xFF193A3D),
    onAccent = Color(0xFF0A1A1D),
    amber = Color(0xFFE0A36A),
    danger = Color(0xFFE0787B),
    info = Color(0xFF66B0DC),
    success = Color(0xFF58C4A8),
    border = Color(0xFF29424A),
    borderSubtle = Color(0xFF1E3238),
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
                window.decorView.setBackgroundColor(colors.bgApp.toArgb())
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
