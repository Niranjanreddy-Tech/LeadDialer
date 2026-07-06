package com.adyapan.leaddialer.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.googlefonts.Font
import androidx.compose.ui.text.googlefonts.GoogleFont
import androidx.compose.ui.unit.sp
import com.adyapan.leaddialer.R

val provider = GoogleFont.Provider(
    providerAuthority = "com.google.android.gms.fonts",
    providerPackage = "com.google.android.gms",
    certificates = R.array.com_google_android_gms_fonts_certs
)

val OutfitFontName = GoogleFont("Outfit")

val OutfitFontFamily = FontFamily(
    Font(googleFont = OutfitFontName, fontProvider = provider, weight = FontWeight.Normal),
    Font(googleFont = OutfitFontName, fontProvider = provider, weight = FontWeight.Medium),
    Font(googleFont = OutfitFontName, fontProvider = provider, weight = FontWeight.SemiBold),
    Font(googleFont = OutfitFontName, fontProvider = provider, weight = FontWeight.Bold)
)

// iOS & Flutter Brand Design Colors
val Primary = Color(0xFFFF7A00) // Brand Orange
val PrimaryLight = Color(0xFFFFF3E8)
val PrimaryDark = Color(0xFFE06500)
val Success = Color(0xFF34C759)
val Danger = Color(0xFFFF3B30)

val BgPrimary = Color(0xFFFFFFFF)
val BgSecondary = Color(0xFFF2F2F7) // iOS grey6
val BgTertiary = Color(0xFFE5E5EA)  // iOS grey5

val TextPrimary = Color(0xFF000000)
val TextSecondary = Color(0xFF6C6C70)
val TextMuted = Color(0xFFAEAEB2)

val LightColorScheme = lightColorScheme(
    primary = Primary,
    secondary = Color(0xFF007AFF), // iOS Blue
    background = BgSecondary,
    surface = BgPrimary,
    error = Danger,
    onPrimary = Color.White,
    onBackground = TextPrimary,
    onSurface = TextPrimary
)

val Typography = Typography(
    bodyLarge = TextStyle(
        fontFamily = OutfitFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = OutfitFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp
    ),
    titleLarge = TextStyle(
        fontFamily = OutfitFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp
    ),
    titleMedium = TextStyle(
        fontFamily = OutfitFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp
    ),
    labelSmall = TextStyle(
        fontFamily = OutfitFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    )
)

@Composable
fun LeadDialerTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = LightColorScheme,
        typography = Typography,
        content = content
    )
}
