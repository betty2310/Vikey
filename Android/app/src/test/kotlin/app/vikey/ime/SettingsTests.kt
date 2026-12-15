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
}
