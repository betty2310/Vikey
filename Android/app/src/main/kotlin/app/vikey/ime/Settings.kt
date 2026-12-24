package app.vikey.ime

import android.content.Context
import android.content.SharedPreferences

/** Settings the app writes and the keyboard reads (the key names come from the original apps; keep them, or saved settings are lost). */
object Settings {
    const val AUTO_SWITCH = "AutoSwitchByTyping"
    /** The whole sentence decides the unclear words; off: the engine's rules, word by word (Driver.readSentence). */
    const val READ_SENTENCE = "AutoSwitchBySentence"
    const val PAUSE_AFTER_MANUAL = "PauseAutoAfterManual"
    const val MODERN_ORTHOGRAPHY = "ModernOrthography"
    const val TELEX_STYLE = "TelexStyle"   // Int: 0 Telex, 1 Simple Telex 1, 2 Simple Telex 2 (D56)
    const val SPELLING = "Spelling"
    const val RESTORE_IF_INVALID = "RestoreIfInvalidWord"
    const val ENGLISH_FOR_WEB_FIELDS = "EnglishForWebFields"
    const val AUTO_CAPITALIZE = "AutoCapitalize"
    const val DOUBLE_SPACE_PERIOD = "DoubleSpacePeriod"
    /** The old on/off vibration switch, read only to set [VIBRATION] the first time. */
    const val HAPTICS = "Haptics"
    /** Int: the key vibration strength, OFF … STRONG. */
    const val VIBRATION = "KeyVibration"
    const val OFF = 0; const val LIGHT = 1; const val MEDIUM = 2; const val STRONG = 3
    const val KEY_SOUND = "KeySound"
    const val DIAGNOSTICS = "KeyboardDiagnostics"
    const val SUGGESTIONS = "Suggestions"
    const val QUICK_MATH = "QuickMath"
    const val AUTO_CORRECT = "AutoCorrect"
    /** Experimental: the keys on a rounded panel inside a rim, like Raycast's keyboard (KeyboardView.panelOn). */
    const val FLOATING_PANEL = "FloatingPanel"
    /** Int: the keyboard's colours, TWO_TONE … CHARCOAL (KeyboardColors), in the order the app lists them. */
    const val THEME = "KeyboardTheme"
    const val TWO_TONE = 0; const val SOFT = 1; const val FULL_COLOUR = 2; const val CHARCOAL = 3
    const val LANGUAGE = "Language"
    const val DID_ONBOARD = "didOnboard"
    const val EMOJI_TONE = "emojiTone"
    /** The saved email addresses (EmailBook): address, uses, last use, one per line. */
    const val EMAILS = "EmailBook"
    /** What auto switch learned from the user's corrections: a word and a number per line (private, like the addresses). */
    const val LEARNED_WORDS = "AutoSwitchLearned"
    /** + an app's package name: the language last typed there (private too). */
    const val APP_LANGUAGE = "Language:"

    val defaults = mapOf(
        AUTO_SWITCH to true, READ_SENTENCE to true, PAUSE_AFTER_MANUAL to true, MODERN_ORTHOGRAPHY to true, SPELLING to true,
        RESTORE_IF_INVALID to true, ENGLISH_FOR_WEB_FIELDS to true, AUTO_CAPITALIZE to true, DOUBLE_SPACE_PERIOD to true,
        KEY_SOUND to false, DIAGNOSTICS to false, SUGGESTIONS to true, QUICK_MATH to true, AUTO_CORRECT to true, FLOATING_PANEL to false,
    )

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("vikey", Context.MODE_PRIVATE)

    /** What the user typed (the saved email addresses, corrected words, each app's language): its own file, which Android backup leaves out
     *  (res/xml/backup_rules.xml). The addresses saved in [prefs] before move here on the first read. */
    fun privatePrefs(c: Context): SharedPreferences {
        val p = c.getSharedPreferences("private", Context.MODE_PRIVATE)
        val old = prefs(c)
        old.getString(EMAILS, null)?.let { p.edit().putString(EMAILS, it).commit(); old.edit().remove(EMAILS).apply() }
        return p
    }
    fun bool(c: Context, key: String) = prefs(c).getBoolean(key, defaults[key] ?: false)
    fun theme(p: SharedPreferences) = p.getInt(THEME, TWO_TONE).coerceIn(TWO_TONE, CHARCOAL)
    /** Until the strength is chosen: the old switch, on (the default) as MEDIUM and off as OFF. */
    fun vibration(p: SharedPreferences) = p.getInt(VIBRATION, if (p.getBoolean(HAPTICS, true)) MEDIUM else OFF)
}
