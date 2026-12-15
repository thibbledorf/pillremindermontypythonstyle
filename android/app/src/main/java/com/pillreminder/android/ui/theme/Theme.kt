package com.pillreminder.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Semantic colour tokens from plan §1.7 (D13). The same values are in
 * `shared/design/tokens.json`; `ThemeTokensTest` checks that they match.
 */
@Immutable
data class PillColors(
    /** Text for Taken and OK. */
    val success: Color,
    /** Fill of every "I took them" button (white text on it). */
    val successFill: Color,
    /** Missed, Superseded, Lapsed, NEEDED. */
    val danger: Color,
    /** Due / Reminding now at 20 sp bold, fills and icons. */
    val warning: Color,
    /** Body-size Due / Reminding now text. */
    val warningText: Color,
    /** Upcoming, "from HH:MM", Before install. */
    val muted: Color,
    /** Active-cycle card background. */
    val activeCardBg: Color,
    /** Text on [activeCardBg]. */
    val onActiveCard: Color,
)

val LightPillColors = PillColors(
    success = Color(0xFF2E7D32),
    successFill = Color(0xFF2E7D32),
    danger = Color(0xFFC62828),
    warning = Color(0xFFE65100),
    warningText = Color(0xFFBF360C),
    muted = Color(0xFF616161),
    activeCardBg = Color(0xFFFFF3E0),
    onActiveCard = Color.Black,
)

val DarkPillColors = PillColors(
    success = Color(0xFF81C784),
    successFill = Color(0xFF2E7D32),
    danger = Color(0xFFEF9A9A),
    warning = Color(0xFFFFB74D),
    warningText = Color(0xFFFFB74D),
    muted = Color(0xFF9E9E9E),
    activeCardBg = Color(0xFF3E2723),
    onActiveCard = Color.White,
)

/** M3 baseline light, with the §1.7 primary and outline. */
val LightColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF6750A4),
    outline = Color(0xFF79747E),
)

/** M3 baseline dark, with the §1.7 primary and outline. */
val DarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFFD0BCFF),
    outline = Color(0xFF938F99),
)

/** Sizes from plan §1.7 (AND-11). */
object Dimens {
    /** Minimum height of every row button, Fix, Undo and dialog button. */
    val minTouch = 56.dp
    /** The primary "I took them" button on the active card. */
    val primaryAck = 72.dp
    val screenPadding = 16.dp
    val cardGap = 12.dp
    val innerGap = 8.dp
    val doseLabel = 20.sp
    val primaryAckText = 24.sp
}

private val LocalPillColors = staticCompositionLocalOf { LightPillColors }

object PillTheme {
    val colors: PillColors
        @Composable @ReadOnlyComposable get() = LocalPillColors.current
}

/** App theme: follows the system dark-mode setting (D13, AND-12). */
@Composable
fun PillReminderTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPillColors provides if (darkTheme) DarkPillColors else LightPillColors) {
        MaterialTheme(colorScheme = if (darkTheme) DarkColors else LightColors, content = content)
    }
}
