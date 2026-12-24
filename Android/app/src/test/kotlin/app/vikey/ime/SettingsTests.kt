package app.vikey.ime

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

class SettingsTests {
    /** Read-only preferences holding [saved]; a missing key gives the caller's default, as Android's do. */
    private fun prefs(vararg saved: Pair<String, Any>): SharedPreferences {
        val map = mapOf(*saved)
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, args ->
            when (m.name) {
                "getInt", "getBoolean" -> map[args[0] as String] ?: args[1]
                else -> throw UnsupportedOperationException(m.name)
            }
        } as SharedPreferences
    }

    @Test fun vibrationStrengthComesFromTheOldSwitchUntilChosen() {
        assertEquals(Settings.MEDIUM, Settings.vibration(prefs()))                                   // a new install
        assertEquals(Settings.MEDIUM, Settings.vibration(prefs(Settings.HAPTICS to true)))
        assertEquals(Settings.OFF, Settings.vibration(prefs(Settings.HAPTICS to false)))             // off stays off
        assertEquals(Settings.STRONG, Settings.vibration(prefs(Settings.HAPTICS to false, Settings.VIBRATION to Settings.STRONG)))
        assertEquals(Settings.OFF, Settings.vibration(prefs(Settings.HAPTICS to true, Settings.VIBRATION to Settings.OFF)))
    }

    @Test fun keyboardThemeIsTwoToneUntilChosen() {
        assertEquals(Settings.TWO_TONE, Settings.theme(prefs()))
        assertEquals(Settings.CHARCOAL, Settings.theme(prefs(Settings.THEME to Settings.CHARCOAL)))
        assertEquals(Settings.CHARCOAL, Settings.theme(prefs(Settings.THEME to 9)))   // a theme this version does not have
    }

    @Test fun floatingPanelIsOffByDefaultAndLeavesTheKeyboardAsMeasured() {
        assertEquals(false, Settings.defaults[Settings.FLOATING_PANEL])
        KeyboardView.portraitWidth = 400f; KeyboardView.searchTop = null
        try {
            // off: the iOS 26.5 keyboard, 52 to the first row, 3 rows 54 apart, a 43 key, 3 below it
            KeyboardView.panelOn = false
            assertEquals(260f, KeyboardView.keyboardHeight(false), 0.01f)
            // on: 6 more on top, and the keys 4.67 inside a panel 8 inside the window at the bottom (12.67)
            KeyboardView.panelOn = true
            assertEquals(275.67f, KeyboardView.keyboardHeight(false), 0.01f)
        } finally { KeyboardView.panelOn = false }
    }
}
