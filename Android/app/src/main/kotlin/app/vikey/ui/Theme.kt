package app.vikey.ui

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.platform.LocalContext

/** Material's current design in the colours of the phone's wallpaper (betty2310), as Google's apps have it. Android before
 *  12 has no wallpaper colours: there the app is indigo. */
@Composable
fun VikeyTheme(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(colorScheme = vikeyColors(LocalContext.current, isSystemInDarkTheme()), content = content)
}

/** The app's colours, and the keyboard's (KeyboardColors). */
fun vikeyColors(ctx: Context, dark: Boolean): ColorScheme = when {
    Build.VERSION.SDK_INT >= 31 -> wallpaperColors(ctx, dark)
    dark -> IndigoDark
    else -> IndigoLight
}

/** What the pages and their rows are drawn on: rows are lighter than the page in both themes. */
val pageColor: Color @Composable get() = if (isSystemInDarkTheme()) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer
val rowColor: Color @Composable get() = if (isSystemInDarkTheme()) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLowest

/** Material's scheme from the phone's wallpaper palettes. Compose's own (dynamicLightColorScheme) reads Android 14's
 *  system_primary_light and the like, which Samsung leaves at a fixed blue since One UI 6 (material-components-android
 *  issue 3924); the palettes follow the wallpaper there too. The greys between the palette's steps are its hue at that
 *  lightness, as Compose makes them for Android 12. */
@RequiresApi(31)
private fun wallpaperColors(ctx: Context, dark: Boolean): ColorScheme {
    fun c(id: Int) = Color(ctx.getColor(id))
    val grey = c(android.R.color.system_neutral2_600).convert(ColorSpaces.CieLab)
    fun n(lightness: Float) = Color(lightness, grey.green, grey.blue, colorSpace = ColorSpaces.CieLab).convert(ColorSpaces.Srgb)
    val a90 = c(android.R.color.system_accent1_100); val a80 = c(android.R.color.system_accent1_200); val a40 = c(android.R.color.system_accent1_600); val a30 = c(android.R.color.system_accent1_700)
    val b90 = c(android.R.color.system_accent2_100); val b30 = c(android.R.color.system_accent2_700)
    val t90 = c(android.R.color.system_accent3_100); val t30 = c(android.R.color.system_accent3_700)
    return if (dark) darkColorScheme(
        primary = a80, onPrimary = c(android.R.color.system_accent1_800), primaryContainer = a30, onPrimaryContainer = a90, inversePrimary = a40, surfaceTint = a80,
        secondary = c(android.R.color.system_accent2_200), onSecondary = c(android.R.color.system_accent2_800), secondaryContainer = b30, onSecondaryContainer = b90,
        tertiary = c(android.R.color.system_accent3_200), onTertiary = c(android.R.color.system_accent3_800), tertiaryContainer = t30, onTertiaryContainer = t90,
        background = n(6f), onBackground = n(90f), surface = n(6f), onSurface = n(90f), surfaceVariant = n(30f), onSurfaceVariant = n(80f),
        inverseSurface = n(90f), inverseOnSurface = n(20f), outline = n(60f), outlineVariant = n(30f), surfaceDim = n(6f), surfaceBright = n(24f),
        surfaceContainerLowest = n(4f), surfaceContainerLow = n(10f), surfaceContainer = n(12f), surfaceContainerHigh = n(17f), surfaceContainerHighest = n(22f),
    ) else lightColorScheme(
        primary = a40, onPrimary = Color.White, primaryContainer = a90, onPrimaryContainer = a30, inversePrimary = a80, surfaceTint = a40,
        secondary = c(android.R.color.system_accent2_600), onSecondary = Color.White, secondaryContainer = b90, onSecondaryContainer = b30,
        tertiary = c(android.R.color.system_accent3_600), onTertiary = Color.White, tertiaryContainer = t90, onTertiaryContainer = t30,
        background = n(98f), onBackground = n(10f), surface = n(98f), onSurface = n(10f), surfaceVariant = n(90f), onSurfaceVariant = n(30f),
        inverseSurface = n(20f), inverseOnSurface = n(95f), outline = n(50f), outlineVariant = n(80f), surfaceDim = n(87f), surfaceBright = n(98f),
        surfaceContainerLowest = Color.White, surfaceContainerLow = n(96f), surfaceContainer = n(94f), surfaceContainerHigh = n(92f), surfaceContainerHighest = n(90f),
    )
}

// Material's scheme for the indigo of the app's icon (#4F46E5), with that indigo itself as the light theme's accent
private val IndigoLight = lightColorScheme(
    primary = Color(0xFF4F46E5), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFE2DFFF), onPrimaryContainer = Color(0xFF35309E),
    inversePrimary = Color(0xFFC3C0FF), secondary = Color(0xFF5E5C71), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFE3E0F9),
    onSecondaryContainer = Color(0xFF464559), tertiary = Color(0xFF7A5368), onTertiary = Color(0xFFFFFFFF), tertiaryContainer = Color(0xFFFFD8EA),
    onTertiaryContainer = Color(0xFF603C50), error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF), errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A), background = Color(0xFFFCF8FF), onBackground = Color(0xFF1B1B21), surface = Color(0xFFFCF8FF),
    onSurface = Color(0xFF1B1B21), surfaceVariant = Color(0xFFE4E1EC), onSurfaceVariant = Color(0xFF47464F), inverseSurface = Color(0xFF313036),
    inverseOnSurface = Color(0xFFF3EFF7), outline = Color(0xFF787680), outlineVariant = Color(0xFFC8C5D0), surfaceDim = Color(0xFFDCD9E0),
    surfaceBright = Color(0xFFFCF8FF), surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF6F2FA),
    surfaceContainer = Color(0xFFF0ECF4), surfaceContainerHigh = Color(0xFFEAE7EF), surfaceContainerHighest = Color(0xFFE5E1E9),
)
private val IndigoDark = darkColorScheme(
    primary = Color(0xFFC3C0FF), onPrimary = Color(0xFF2B2A60), primaryContainer = Color(0xFF424178), onPrimaryContainer = Color(0xFFE2DFFF),
    inversePrimary = Color(0xFF5A5892), secondary = Color(0xFFC7C4DD), onSecondary = Color(0xFF2F2E42), secondaryContainer = Color(0xFF464559),
    onSecondaryContainer = Color(0xFFE3E0F9), tertiary = Color(0xFFEAB9D1), onTertiary = Color(0xFF472639), tertiaryContainer = Color(0xFF603C50),
    onTertiaryContainer = Color(0xFFFFD8EA), error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6), background = Color(0xFF131318), onBackground = Color(0xFFE5E1E9), surface = Color(0xFF131318),
    onSurface = Color(0xFFE5E1E9), surfaceVariant = Color(0xFF47464F), onSurfaceVariant = Color(0xFFC8C5D0), inverseSurface = Color(0xFFE5E1E9),
    inverseOnSurface = Color(0xFF313036), outline = Color(0xFF928F9A), outlineVariant = Color(0xFF47464F), surfaceDim = Color(0xFF131318),
    surfaceBright = Color(0xFF39383F), surfaceContainerLowest = Color(0xFF0E0E13), surfaceContainerLow = Color(0xFF1B1B21),
    surfaceContainer = Color(0xFF201F25), surfaceContainerHigh = Color(0xFF2A292F), surfaceContainerHighest = Color(0xFF35343A),
)
