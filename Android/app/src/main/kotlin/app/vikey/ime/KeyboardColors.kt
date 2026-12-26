package app.vikey.ime

import android.content.Context
import android.graphics.Color
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils.blendARGB
import app.vikey.ui.vikeyColors

/** Every colour the keyboard, its panels and its autofill chips are drawn with. A colour named on… is the text and icons
 *  on that surface; `accent` also marks text and icons on the panel and the cards. */
data class KeyboardColors(
    val dark: Boolean,
    val panel: Int, val rim: Int,
    val key: Int, val text: Int, val secondary: Int,
    val function: Int, val onFunction: Int,      // shift, delete, 123, the language, and the comma beside them
    val onTool: Int,                             // the top bar's icons, on the panel
    val enter: Int, val onEnter: Int,            // the plain return arrow
    val language: Int,                           // the V/E disc
    val accent: Int, val fill: Int, val onFill: Int, val done: Int,
    val selected: Int, val onSelected: Int,      // the chosen tab and emoji category
    val raised: Int, val cursorKey: Int, val error: Int,
    val field: Int, val title: Int,              // the emoji search field and section titles
    // charcoal's own; the others derive or share these
    val pressedKey: Int? = null, val emojiSecondary: Int? = null, val emojiCategory: Int? = null,
    val skinPopup: Int? = null, val chipSecondary: Int? = null,
) {
    /** A key under the finger: Material's pressed state, its text's colour laid over it. */
    fun pressed(bg: Int, on: Int) = pressedKey ?: blendARGB(bg, on, if (dark) 0.2f else 0.14f)
    /** Behind a top bar icon under the finger: a stronger step, as the icon has no fill at rest. */
    val pressedTool get() = blendARGB(panel, onTool, if (dark) 0.24f else 0.2f)

    companion object {
        /** The colours of a theme (Settings.THEME; betty2310 chose two-tone as the default). All but charcoal use the
         *  app's own colours, which follow the wallpaper. */
        fun of(ctx: Context, dark: Boolean, theme: Int = Settings.theme(Settings.prefs(ctx))) = when (theme) {
            Settings.SOFT -> soft(vikeyColors(ctx, dark), dark)
            Settings.FULL_COLOUR -> full(vikeyColors(ctx, dark), dark)
            Settings.CHARCOAL -> charcoal(dark)
            else -> twoTone(vikeyColors(ctx, dark), dark)
        }

        /** One neutral grey for every key, on a darker panel (betty2310's macOS-style reference), with Vikey's indigo. */
        private fun charcoal(dark: Boolean): KeyboardColors {
            val key = if (dark) Color.rgb(60, 60, 60) else Color.WHITE; val text = if (dark) Color.WHITE else Color.BLACK
            val fill = Color.rgb(79, 70, 229)
            return KeyboardColors(dark, panel = if (dark) Color.rgb(31, 31, 31) else Color.rgb(222, 224, 229), rim = if (dark) Color.rgb(14, 14, 15) else Color.rgb(200, 203, 210),
                key = key, text = text, secondary = if (dark) Color.rgb(150, 150, 158) else Color.rgb(110, 110, 118),
                function = key, onFunction = text, onTool = text, enter = key, onEnter = text, language = text,
                accent = if (dark) Color.rgb(158, 153, 255) else Color.rgb(79, 69, 229), fill = fill, onFill = Color.WHITE,
                done = if (dark) Color.rgb(48, 209, 88) else Color.rgb(52, 199, 89), selected = key, onSelected = text,
                raised = if (dark) Color.rgb(82, 82, 85) else Color.WHITE, cursorKey = if (dark) Color.rgb(44, 44, 46) else Color.rgb(236, 237, 240),
                error = Color.rgb(235, 87, 87), field = if (dark) Color.argb(31, 255, 255, 255) else Color.argb(140, 255, 255, 255),
                title = if (dark) Color.argb(77, 235, 235, 245) else Color.argb(77, 60, 60, 67), pressedKey = if (dark) Color.rgb(92, 92, 95) else Color.rgb(196, 199, 206),
                emojiSecondary = if (dark) Color.argb(153, 235, 235, 245) else Color.argb(153, 60, 60, 67),
                emojiCategory = if (dark) Color.argb(41, 255, 255, 255) else Color.argb(20, 0, 0, 0),
                skinPopup = if (dark) Color.rgb(92, 92, 92) else Color.WHITE, chipSecondary = if (dark) Color.rgb(170, 170, 176) else Color.rgb(90, 90, 98))
        }

        /** Charcoal's lightness steps in the wallpaper's greys; the accent only where something is chosen. */
        private fun soft(s: ColorScheme, dark: Boolean): KeyboardColors {
            val panel = (if (dark) s.surfaceContainer else s.surfaceContainerHigh).toArgb()
            val key = (if (dark) s.surfaceBright else s.surfaceContainerLowest).toArgb()
            val text = s.onSurface.toArgb(); val primary = s.primary.toArgb()
            return KeyboardColors(dark, panel = panel, rim = (if (dark) s.surfaceContainerLowest else s.outlineVariant).toArgb(),
                key = key, text = text, secondary = s.onSurfaceVariant.toArgb(),
                function = key, onFunction = text, onTool = text, enter = key, onEnter = text, language = primary,
                accent = primary, fill = primary, onFill = s.onPrimary.toArgb(), done = primary,
                selected = tint(s, dark), onSelected = s.onSecondaryContainer.toArgb(),
                raised = (if (dark) s.surfaceVariant else s.surfaceContainerLowest).toArgb(), cursorKey = blendARGB(key, panel, 0.6f),
                error = s.error.toArgb(), field = key, title = s.onSurfaceVariant.toArgb())
        }

        /** The keys' tint: the light secondary container is as light as the panel, so it goes a step darker there. */
        private fun tint(s: ColorScheme, dark: Boolean) = s.secondaryContainer.toArgb().let { if (dark) it else blendARGB(it, s.primary.toArgb(), 0.08f) }

        /** Gboard's way: the letters as in soft, the keys around them in the wallpaper's colour, Return in its accent. */
        private fun twoTone(s: ColorScheme, dark: Boolean): KeyboardColors {
            val c = tint(s, dark); val on = s.onSecondaryContainer.toArgb()
            return soft(s, dark).copy(function = c, onFunction = on, onTool = on, language = on, enter = s.primary.toArgb(), onEnter = s.onPrimary.toArgb())
        }

        /** The panel itself in the wallpaper's colour, and every key on it. */
        private fun full(s: ColorScheme, dark: Boolean): KeyboardColors {
            val base = twoTone(s, dark)
            val c = s.secondaryContainer.toArgb(); val on = s.onSecondaryContainer.toArgb(); val primary = s.primary.toArgb()
            val panel = if (dark) blendARGB(s.surface.toArgb(), c, 0.45f) else c
            val key = if (dark) c else blendARGB(c, Color.WHITE, 0.72f)
            val function = if (dark) blendARGB(c, primary, 0.18f) else blendARGB(c, primary, 0.2f)
            return base.copy(panel = panel, rim = if (dark) blendARGB(s.surface.toArgb(), c, 0.15f) else blendARGB(c, primary, 0.25f), key = key, text = if (dark) s.onSecondaryContainer.toArgb() else s.onSurface.toArgb(),
                function = function, onFunction = on, onTool = on, language = on,
                selected = function, onSelected = on, raised = if (dark) blendARGB(c, primary, 0.25f) else Color.WHITE,
                cursorKey = blendARGB(key, panel, 0.6f), field = key)
        }
    }
}
