package app.vikey.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vikey.KeyboardStatus
import app.vikey.R
import app.vikey.ime.PhraseBook
import app.vikey.ime.Settings
import java.util.Locale

/** The first screen: whether Vikey is the keyboard, a place to try it, and one row per topic with its current state. */
@Composable
fun MainScreen(open: (String) -> Unit) {
    val ctx = LocalContext.current
    val prefs = Settings.prefs(ctx)
    val status = rememberKeyboardStatus()
    val phrases = remember { PhraseBook.get(ctx).entries.size }
    fun on(key: String) = Settings.bool(ctx, key)
    @Composable fun onOff(key: String) = stringResource(if (on(key)) R.string.state_on else R.string.state_off)
    val colors = MaterialTheme.colorScheme

    Page(stringResource(R.string.app_name), back = null, subtitle = if (!status.selected) null else ({
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Symbol(R.drawable.sym_check_circle, Modifier.size(18.dp), colors.primary)
            Text(stringResource(R.string.current_keyboard), color = colors.primary, style = MaterialTheme.typography.titleSmall)
        }
    })) {
        if (!status.selected) Group({ s ->
            ActionRow(s, stringResource(if (!status.added) R.string.add_keyboard else R.string.select_keyboard), stringResource(if (!status.added) R.string.setup_1_text else R.string.setup_2_text),
                icon = { TopicIcon(R.drawable.sym_keyboard, colors.primary, colors.onPrimary) }, colors = rowColors(colors.primaryContainer, colors.onPrimaryContainer)) {
                if (!status.added) KeyboardStatus.openSettings(ctx) else KeyboardStatus.showPicker(ctx)
            }
        })
        TryField(stringResource(R.string.try_placeholder))
        Group({ s -> ActionRow(s, stringResource(R.string.quick_phrases), if (phrases == 0) stringResource(R.string.phrases_none) else stringResource(R.string.phrases_saved, phrases),
            icon = { TopicIcon(R.drawable.sym_bookmark, colors.primary, colors.onPrimary) }) { open(Screen.PHRASES) } })
        Group(
            { s -> ActionRow(s, stringResource(R.string.sec_auto), stringResource(if (!on(Settings.AUTO_SWITCH)) R.string.state_off else if (on(Settings.READ_SENTENCE)) R.string.auto_on_sentence else R.string.state_on),
                icon = { TopicIcon(R.drawable.sym_swap_horiz) }) { open(Screen.AUTO) } },
            { s -> ActionRow(s, stringResource(R.string.sec_vietnamese), "${telexNames()[prefs.getInt(Settings.TELEX_STYLE, 0).coerceIn(0, 2)]} · ${toneNames[if (on(Settings.MODERN_ORTHOGRAPHY)) 0 else 1]}",
                icon = { TopicIcon(R.drawable.sym_translate) }) { open(Screen.VIETNAMESE) } },
            { s -> ActionRow(s, stringResource(R.string.sec_corrections), listOf(Settings.SUGGESTIONS, Settings.AUTO_CORRECT, Settings.AUTO_CAPITALIZE, Settings.DOUBLE_SPACE_PERIOD, Settings.QUICK_MATH).let { stringResource(R.string.count_on, it.count(::on), it.size) },
                icon = { TopicIcon(R.drawable.sym_spellcheck) }) { open(Screen.CORRECTIONS) } },
        )
        Group(
            { s -> ActionRow(s, stringResource(R.string.sec_feel), stringResource(R.string.feel_state, vibrationNames()[Settings.vibration(prefs).coerceIn(Settings.OFF, Settings.STRONG)], onOff(Settings.KEY_SOUND).lowercase()),
                icon = { TopicIcon(R.drawable.sym_mobile_vibrate) }) { open(Screen.FEEL) } },
            { s -> ActionRow(s, stringResource(R.string.sec_look), stringResource(R.string.look_state, themeNames()[Settings.theme(prefs)], onOff(Settings.FLOATING_PANEL).lowercase()), icon = { TopicIcon(R.drawable.sym_palette) }) { open(Screen.LOOK) } },
        )
        Group(
            // Android 13 and later: the phone's own page for the app's language
            if (Build.VERSION.SDK_INT < 33) null else ({ s -> ActionRow(s, stringResource(R.string.app_language), languageName(stringResource(R.string.lang_code)),
                icon = { TopicIcon(R.drawable.sym_language, colors.secondaryContainer, colors.onSecondaryContainer) }) { KeyboardStatus.openAppLanguage(ctx) } }),
            { s -> ActionRow(s, stringResource(R.string.about), stringResource(R.string.about_text), icon = { TopicIcon(R.drawable.sym_info, colors.secondaryContainer, colors.onSecondaryContainer) }) { open(Screen.ABOUT) } },
        )
    }
}

/** A language in its own words ("Tiếng Việt", "English"). */
private fun languageName(code: String): String { val l = Locale(code); return l.getDisplayLanguage(l).replaceFirstChar { it.uppercase(l) } }
