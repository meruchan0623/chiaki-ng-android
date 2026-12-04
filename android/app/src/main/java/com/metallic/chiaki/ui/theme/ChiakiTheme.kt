// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object ObsidianColors {
    val Background = Color(0xFF060A12)
    val Surface = Color(0xFF0C1424)
    val SurfaceVariant = Color(0xFF13203A)
    val SurfaceElevated = Color(0xFF1B2D50)
    val Primary = Color(0xFF0070D1)
    val PrimaryBright = Color(0xFF2E9BFF)
    val FocusRing = Color(0xFF56CCF2)
    val TextPrimary = Color(0xFFEEF4FC)
    val TextSecondary = Color(0xFF9BB0CE)
    val Outline = Color(0xFF253A5E)
    val Success = Color(0xFF22C55E)
    val Warning = Color(0xFFF59E0B)
    val Error = Color(0xFFEF4444)
}

private val ObsidianColorScheme = darkColorScheme(
    primary = ObsidianColors.Primary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF003B73),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = ObsidianColors.PrimaryBright,
    onSecondary = Color(0xFF001C38),
    secondaryContainer = ObsidianColors.SurfaceElevated,
    onSecondaryContainer = ObsidianColors.TextPrimary,
    tertiary = ObsidianColors.FocusRing,
    onTertiary = Color(0xFF00202E),
    background = ObsidianColors.Background,
    onBackground = ObsidianColors.TextPrimary,
    surface = ObsidianColors.Surface,
    onSurface = ObsidianColors.TextPrimary,
    surfaceVariant = ObsidianColors.SurfaceVariant,
    onSurfaceVariant = ObsidianColors.TextSecondary,
    outline = ObsidianColors.Outline,
    error = ObsidianColors.Error,
    onError = Color.White
)

private val ChiakiTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

@Composable
fun ChiakiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ObsidianColorScheme,
        typography = ChiakiTypography,
        content = content
    )
}
