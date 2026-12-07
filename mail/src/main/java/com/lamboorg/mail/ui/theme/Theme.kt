@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.lamboorg.mail.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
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
import androidx.compose.ui.unit.sp
import com.lamboorg.mail.R
import com.lamboorg.mail.data.ThemeMode

/**
 * Same palette as Lamboorg Drive and Calendar, plus the mail colors.
 * Light: pure white page, soft gray chrome, OLED-black glossy controls.
 * Dark: true-black page, near-black chrome, gray controls.
 */
@Immutable
data class LamboorgColors(
    val isDark: Boolean,
    val page: Color,
    val chrome: Color,
    val surface: Color,
    val sunken: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val border: Color,
    val borderStrong: Color,
    val hover: Color,
    val selected: Color,
    val accent: Color,
    val onAccent: Color,
    val btnBg: Color,
    val btnFg: Color,
    val navFg: Color,
    val navActiveBg: Color,
    val navActiveFg: Color,
    val tooltipBg: Color,
    val tooltipFg: Color,
    val danger: Color,
    val onDanger: Color,
    val ok: Color,
    val red: Color,
    val onRed: Color,
    /** Lock colors: Proton end-to-end (blue), PGP (green). */
    val lockProton: Color,
    val lockPgp: Color,
    val star: Color,
    val unread: Color,
    val swipeArchive: Color,
    val swipeTrash: Color,
    val swipeRead: Color,
    val swipeStar: Color,
    val swipeSnooze: Color,
    val warnBg: Color,
    val warnFg: Color,
)

val LightColors = LamboorgColors(
    isDark = false,
    page = Color(0xFFFFFFFF),
    chrome = Color(0xFFF0F0F1),
    surface = Color(0xFFFFFFFF),
    sunken = Color(0xFFF4F4F5),
    text = Color(0xFF0B0B0C),
    text2 = Color(0xFF4D4D53),
    text3 = Color(0xFF8A8A91),
    border = Color(0xFFECECEE),
    borderStrong = Color(0xFFD9D9DD),
    hover = Color(0x0A000000),
    selected = Color(0xFFF1F1F2),
    accent = Color(0xFF000000),
    onAccent = Color(0xFFFFFFFF),
    btnBg = Color(0xFFF2F2F3),
    btnFg = Color(0xFF0B0B0C),
    navFg = Color(0xFF6A6A71),
    navActiveBg = Color(0xFF000000),
    navActiveFg = Color(0xFFFFFFFF),
    tooltipBg = Color(0xFF000000),
    tooltipFg = Color(0xFFFFFFFF),
    danger = Color(0xFFD92D43),
    onDanger = Color(0xFFFFFFFF),
    ok = Color(0xFF138A5E),
    red = Color(0xFFE11D2E),
    onRed = Color(0xFFFFFFFF),
    lockProton = Color(0xFF2F6FED),
    lockPgp = Color(0xFF14936B),
    star = Color(0xFFF5A700),
    unread = Color(0xFF2F6FED),
    swipeArchive = Color(0xFF14936B),
    swipeTrash = Color(0xFFE0353F),
    swipeRead = Color(0xFF2F6FED),
    swipeStar = Color(0xFFF5A700),
    swipeSnooze = Color(0xFF7B5CFF),
    warnBg = Color(0xFFFFF4E5),
    warnFg = Color(0xFF8A4B00),
)

val DarkColors = LamboorgColors(
    isDark = true,
    page = Color(0xFF000000),
    chrome = Color(0xFF0D0D0E),
    surface = Color(0xFF0A0A0B),
    sunken = Color(0xFF141416),
    text = Color(0xFFF4F4F5),
    text2 = Color(0xFFA8A8AF),
    text3 = Color(0xFF6D6D74),
    border = Color(0xFF1C1C1F),
    borderStrong = Color(0xFF2C2C30),
    hover = Color(0x0BFFFFFF),
    selected = Color(0xFF151517),
    accent = Color(0xFFE9E9EB),
    onAccent = Color(0xFF000000),
    btnBg = Color(0xFF1A1A1D),
    btnFg = Color(0xFFF1F1F2),
    navFg = Color(0xFF7B7B83),
    navActiveBg = Color(0xFF1F1F23),
    navActiveFg = Color(0xFFFFFFFF),
    tooltipBg = Color(0xFFF2F2F3),
    tooltipFg = Color(0xFF000000),
    danger = Color(0xFFFF5A6A),
    onDanger = Color(0xFF000000),
    ok = Color(0xFF3DDC97),
    red = Color(0xFFFF3347),
    onRed = Color(0xFFFFFFFF),
    lockProton = Color(0xFF6FA0FF),
    lockPgp = Color(0xFF3DDC97),
    star = Color(0xFFFFC233),
    unread = Color(0xFF6FA0FF),
    swipeArchive = Color(0xFF158A63),
    swipeTrash = Color(0xFFD0313B),
    swipeRead = Color(0xFF2F6FED),
    swipeStar = Color(0xFFD89600),
    swipeSnooze = Color(0xFF6B4DEB),
    warnBg = Color(0xFF2A1E0C),
    warnFg = Color(0xFFFFC46B),
)

val LocalLamboorg = staticCompositionLocalOf { LightColors }

private fun inter(w: Int) = Font(R.font.inter, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

/** Inter is a variable font; each weight is an instance of the same file. */
val Inter = FontFamily(inter(400), inter(500), inter(600), inter(700))
val Michroma = FontFamily(Font(R.font.michroma, FontWeight.Normal))

object L {
    val colors: LamboorgColors
        @Composable get() = LocalLamboorg.current
}

private fun typography(): Typography {
    val base = Typography()
    fun TextStyle.inter() = copy(fontFamily = Inter)
    return Typography(
        displayLarge = base.displayLarge.inter(),
        displayMedium = base.displayMedium.inter(),
        displaySmall = base.displaySmall.inter(),
        headlineLarge = base.headlineLarge.inter(),
        headlineMedium = base.headlineMedium.inter(),
        headlineSmall = base.headlineSmall.inter().copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.inter().copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.inter().copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.inter().copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.inter(),
        bodyMedium = base.bodyMedium.inter(),
        bodySmall = base.bodySmall.inter(),
        labelLarge = base.labelLarge.inter().copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.inter(),
        labelSmall = base.labelSmall.inter(),
    )
}

val BrandStyle = TextStyle(fontFamily = Michroma, fontSize = 15.sp, letterSpacing = 1.5.sp)

@Composable
fun LamboorgTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val c = if (dark) DarkColors else LightColors
    val scheme = if (dark) {
        darkColorScheme(
            primary = c.accent, onPrimary = c.onAccent, background = c.page, onBackground = c.text,
            surface = c.page, onSurface = c.text, surfaceVariant = c.sunken, onSurfaceVariant = c.text2,
            surfaceContainer = c.surface, surfaceContainerHigh = c.sunken, surfaceContainerHighest = c.sunken,
            surfaceContainerLow = c.surface, surfaceContainerLowest = c.page,
            secondaryContainer = c.selected, onSecondaryContainer = c.text, outline = c.borderStrong,
            outlineVariant = c.border, error = c.danger, onError = c.onDanger, primaryContainer = c.btnBg,
            onPrimaryContainer = c.text, tertiary = c.accent, secondary = c.text2,
        )
    } else {
        lightColorScheme(
            primary = c.accent, onPrimary = c.onAccent, background = c.page, onBackground = c.text,
            surface = c.page, onSurface = c.text, surfaceVariant = c.sunken, onSurfaceVariant = c.text2,
            surfaceContainer = c.surface, surfaceContainerHigh = c.sunken, surfaceContainerHighest = c.sunken,
            surfaceContainerLow = c.surface, surfaceContainerLowest = c.page,
            secondaryContainer = c.selected, onSecondaryContainer = c.text, outline = c.borderStrong,
            outlineVariant = c.border, error = c.danger, onError = c.onDanger, primaryContainer = c.btnBg,
            onPrimaryContainer = c.text, tertiary = c.accent, secondary = c.text2,
        )
    }
    CompositionLocalProvider(LocalLamboorg provides c) {
        MaterialTheme(colorScheme = scheme, typography = typography(), content = content)
    }
}
