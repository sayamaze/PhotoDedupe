package com.photodedupe.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Apple HIG / iOS Photos 风格色彩系统：
 * 浅色模式采用经典分组浅灰基底 (#F2F2F7) + 纯白内嵌圆角卡片 (#FFFFFF) + 克制的 Apple Blue (#007AFF)；
 * 深色模式采用纯黑基底 (#000000) + 分层深灰卡片 (#1C1C1E / #2C2C2E)。
 */
object ApplePalette {
    val SystemBlueLight = Color(0xFF007AFF)
    val SystemBlueDark = Color(0xFF0A84FF)
    val SystemGreenLight = Color(0xFF34C759)
    val SystemGreenDark = Color(0xFF30D158)
    val SystemRedLight = Color(0xFFFF3B30)
    val SystemRedDark = Color(0xFFFF453A)
    val SystemOrangeLight = Color(0xFFFF9500)
    val SystemOrangeDark = Color(0xFFFF9F0A)
    val SystemIndigoLight = Color(0xFF5856D6)
    val SystemIndigoDark = Color(0xFF5E5CE6)
}

private val AppleLightColors = lightColorScheme(
    primary = ApplePalette.SystemBlueLight,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE8F2FF),
    onPrimaryContainer = Color(0xFF004A99),
    secondary = ApplePalette.SystemGreenLight,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE9F8EE),
    onSecondaryContainer = Color(0xFF145E2A),
    tertiary = ApplePalette.SystemIndigoLight,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEEEDFC),
    onTertiaryContainer = Color(0xFF2E2C8A),
    error = ApplePalette.SystemRedLight,
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFECEB),
    onErrorContainer = Color(0xFF9E1A14),
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF1C1C1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1C1E),
    surfaceVariant = Color(0xFFE5E5EA),
    onSurfaceVariant = Color(0xFF6E6E73),
    outline = Color(0xFFC7C7CC),
    outlineVariant = Color(0xFFE5E5EA)
)

private val AppleDarkColors = darkColorScheme(
    primary = ApplePalette.SystemBlueDark,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF0C2A4D),
    onPrimaryContainer = Color(0xFF8CC5FF),
    secondary = ApplePalette.SystemGreenDark,
    onSecondary = Color(0xFF00210A),
    secondaryContainer = Color(0xFF12361D),
    onSecondaryContainer = Color(0xFF8CEBA6),
    tertiary = ApplePalette.SystemIndigoDark,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF232257),
    onTertiaryContainer = Color(0xFFC2C0FF),
    error = ApplePalette.SystemRedDark,
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF471513),
    onErrorContainer = Color(0xFFFFA59E),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF1C1C1E),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFF98989D),
    outline = Color(0xFF48484A),
    outlineVariant = Color(0xFF38383A)
)

@Composable
fun PhotoDedupeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) AppleDarkColors else AppleLightColors

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
