package dev.oragent.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val LightColors = lightColorScheme(
    primary = Color(0xFF5B49A2),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5DEFF),
    onPrimaryContainer = Color(0xFF1D0B55),
    secondary = Color(0xFF5D5B70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE4E0F5),
    onSecondaryContainer = Color(0xFF1C1A2E),
    tertiary = Color(0xFF75546A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFD8E9),
    onTertiaryContainer = Color(0xFF2E1124),
    background = Color(0xFFF8F9FD),
    onBackground = Color(0xFF1A1C22),
    surface = Color(0xFFF8F9FD),
    onSurface = Color(0xFF1A1C22),
    surfaceVariant = Color(0xFFE7E8F0),
    onSurfaceVariant = Color(0xFF494B57),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F3F9),
    surfaceContainer = Color(0xFFECEEF5),
    surfaceContainerHigh = Color(0xFFE6E8F0),
    surfaceContainerHighest = Color(0xFFE0E2EB),
    outline = Color(0xFF767884),
    outlineVariant = Color(0xFFD5D7E0),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFCFBDFE),
    onPrimary = Color(0xFF2A1B56),
    primaryContainer = Color(0xFF3E326D),
    onPrimaryContainer = Color(0xFFEFE8FF),
    secondary = Color(0xFFC6C2DC),
    onSecondary = Color(0xFF262438),
    secondaryContainer = Color(0xFF3B365C),
    onSecondaryContainer = Color(0xFFEDE9FF),
    tertiary = Color(0xFFE3B8D2),
    onTertiary = Color(0xFF42263A),
    tertiaryContainer = Color(0xFF5A3B50),
    onTertiaryContainer = Color(0xFFFFD8EC),
    background = Color(0xFF0F1117),
    onBackground = Color(0xFFE8EAED),
    surface = Color(0xFF0F1117),
    onSurface = Color(0xFFE8EAED),
    surfaceVariant = Color(0xFF1E2230),
    onSurfaceVariant = Color(0xFFAFB6C7),
    surfaceContainerLowest = Color(0xFF0B0D12),
    surfaceContainerLow = Color(0xFF151822),
    surfaceContainer = Color(0xFF1A1D27),
    surfaceContainerHigh = Color(0xFF1F2330),
    surfaceContainerHighest = Color(0xFF262A38),
    outline = Color(0xFF4A5062),
    outlineVariant = Color(0xFF262B38),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF5E1F24),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val OpenRouterTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        lineHeight = 31.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 21.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontSize = 18.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 25.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.1.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun OpenRouterTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = OpenRouterTypography,
        content = content,
    )
}
