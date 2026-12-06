package cloud.trotter.log.strength.wear.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Typography

@Composable
fun WearConsoleTheme(dayIndex: Int, content: @Composable () -> Unit) {
    val type = Typography()
    MaterialTheme(
        colorScheme = ColorScheme(
            primary = dayAccent(dayIndex), primaryDim = dayAccent(dayIndex), primaryContainer = Surface,
            onPrimary = onDayAccent(dayIndex), onPrimaryContainer = TextPrimary,
            secondary = TextPrimary, secondaryDim = TextSecondary, secondaryContainer = Surface,
            onSecondary = Background, onSecondaryContainer = TextPrimary,
            tertiary = TextPrimary, tertiaryDim = TextSecondary, tertiaryContainer = Surface,
            onTertiary = Background, onTertiaryContainer = TextPrimary,
            background = Background, onBackground = TextPrimary,
            surfaceContainer = Surface, surfaceContainerLow = Surface, surfaceContainerHigh = Surface,
            onSurface = TextPrimary, onSurfaceVariant = TextSecondary, outline = Border, outlineVariant = Border,
            error = Color(0xFFE5677D), errorDim = Color(0xFFE5677D), errorContainer = Surface,
            onError = Background, onErrorContainer = Color(0xFFE5677D),
        ),
        typography = Typography(
            numeralMedium = type.numeralMedium.copy(fontFamily = Condensed, fontFeatureSettings = "tnum", fontSize = 24.sp, lineHeight = 24.sp,
                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)),
            numeralSmall = type.numeralSmall.copy(fontFamily = Condensed, fontFeatureSettings = "tnum", fontSize = 24.sp, lineHeight = 24.sp,
                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)),
            labelMedium = type.labelMedium.copy(fontFeatureSettings = "tnum"),
        ),
        content = content,
    )
}

/** Choices use neutral ink; the bottom commit remains the day's filled action. */
@Composable
fun WearConsoleChoiceTheme(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    MaterialTheme(colorScheme = colors.copy(primary = TextPrimary, primaryDim = TextSecondary,
        onPrimary = Background, onPrimaryContainer = TextPrimary), content = content)
}

val consoleValueStyle: androidx.compose.ui.text.TextStyle
    @Composable get() = MaterialTheme.typography.labelMedium.copy(fontFamily = MaterialTheme.typography.numeralSmall.fontFamily)
