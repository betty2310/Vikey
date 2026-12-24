package app.vikey.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as SysSettings
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.vikey.R
import app.vikey.ime.ExchangeRates
import app.vikey.ime.KeyHaptics
import app.vikey.ime.KeyboardColors
import app.vikey.ime.KeyboardSurface
import app.vikey.ime.KeyboardView
import app.vikey.ime.Settings
import app.vikey.ime.Suggestion
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The two ways to place the tone mark, the new one first. */
val toneNames = listOf("hoà, thuý", "hòa, thúy")
@Composable fun telexNames() = listOf("Telex", stringResource(R.string.telex_simple1), stringResource(R.string.telex_simple2))
/** In the order of Settings.TWO_TONE … CHARCOAL. */
@Composable fun themeNames() = listOf(R.string.theme_two_tone, R.string.theme_soft, R.string.theme_full, R.string.theme_charcoal).map { stringResource(it) }
@Composable fun vibrationNames() = listOf(R.string.vibration_off, R.string.vibration_light, R.string.vibration_medium, R.string.vibration_strong).map { stringResource(it) }

@Composable fun AutoSwitchPage(back: () -> Unit) = Page(stringResource(R.string.sec_auto), back) {
    val auto = rememberSetting(Settings.AUTO_SWITCH)
    val sentence = rememberSetting(Settings.READ_SENTENCE); val pause = rememberSetting(Settings.PAUSE_AFTER_MANUAL); val web = rememberSetting(Settings.ENGLISH_FOR_WEB_FIELDS)
    val colors = MaterialTheme.colorScheme
    Example {
        Text(stringResource(R.string.example_typed), style = MaterialTheme.typography.labelMedium)
        Text("meeting lucs ba giowf nhes", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.example_written), style = MaterialTheme.typography.labelMedium)
        // what the engine writes with auto switch on and off (assets/demo.json)
        Text(buildAnnotatedString {
            withStyle(SpanStyle(if (auto.value) colors.primary else colors.error, fontWeight = FontWeight.SemiBold)) { append(if (auto.value) "meeting" else "mêting") }
            append(" lúc ba giờ nhé")
        }, style = MaterialTheme.typography.titleLarge)
    }
    Group({ s -> SwitchRow(s, stringResource(R.string.auto_switch), null, auto, colors = rowColors(colors.primaryContainer, colors.onPrimaryContainer)) })
    Group(
        { s -> SwitchRow(s, stringResource(R.string.read_sentence), stringResource(R.string.read_sentence_tip), sentence, enabled = auto.value) },
        { s -> SwitchRow(s, stringResource(R.string.pause), stringResource(R.string.pause_tip), pause, enabled = auto.value) },
        { s -> SwitchRow(s, stringResource(R.string.web_english), stringResource(R.string.web_english_tip), web) },
    )
    Note(stringResource(R.string.auto_note))
}

@Composable fun VietnamesePage(back: () -> Unit) = Page(stringResource(R.string.sec_vietnamese), back) {
    val prefs = Settings.prefs(LocalContext.current)
    val modern = rememberSetting(Settings.MODERN_ORTHOGRAPHY); val spelling = rememberSetting(Settings.SPELLING); val restore = rememberSetting(Settings.RESTORE_IF_INVALID)
    var telex by remember { mutableIntStateOf(prefs.getInt(Settings.TELEX_STYLE, 0).coerceIn(0, 2)) }
    Example { Text(if (modern.value) "hoà  thuý" else "hòa  thúy", Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp), style = MaterialTheme.typography.displaySmall) }
    Section(stringResource(R.string.tone_placement)) { ChoiceButtons(toneNames, if (modern.value) 0 else 1) { modern.value = it == 0 } }
    Section(stringResource(R.string.telex_style)) {
        RadioRows(telexNames().mapIndexed { i, n -> n to stringResource(listOf(R.string.telex_w_types, R.string.telex_w_stays, R.string.telex_same)[i]) }, telex) { telex = it; prefs.edit().putInt(Settings.TELEX_STYLE, it).apply() }
    }
    Section(stringResource(R.string.sec_spelling)) {
        Group(
            { s -> SwitchRow(s, stringResource(R.string.spelling), stringResource(R.string.spelling_tip), spelling) },
            { s -> SwitchRow(s, stringResource(R.string.restore), stringResource(R.string.restore_tip), restore, enabled = spelling.value) },
        )
    }
    Note(stringResource(R.string.telex_style_tip))
}

@Composable fun CorrectionsPage(back: () -> Unit) = Page(stringResource(R.string.sec_corrections), back) {
    val suggestions = rememberSetting(Settings.SUGGESTIONS)
    val correct = rememberSetting(Settings.AUTO_CORRECT); val capital = rememberSetting(Settings.AUTO_CAPITALIZE); val period = rememberSetting(Settings.DOUBLE_SPACE_PERIOD)
    KeyboardPreview(if (suggestions.value) listOf("chào", "cháo", "chao") else emptyList(), Settings.bool(LocalContext.current, Settings.FLOATING_PANEL))
    Group(
        { s -> SwitchRow(s, stringResource(R.string.suggestions), stringResource(R.string.suggestions_tip), suggestions) },
        { s -> SwitchRow(s, stringResource(R.string.autocorrect), stringResource(R.string.autocorrect_tip), correct) },
        { s -> SwitchRow(s, stringResource(R.string.autocap), stringResource(R.string.autocap_tip), capital) },
        { s -> SwitchRow(s, stringResource(R.string.double_space), stringResource(R.string.double_space_tip), period) },
    )
    Note(stringResource(R.string.corrections_note))
    val math = rememberSetting(Settings.QUICK_MATH)
    Group({ s -> SwitchRow(s, stringResource(R.string.quick_math), stringResource(R.string.quick_math_tip), math) })
    if (math.value) RateSettings()
}

@Composable private fun RateSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rates by remember { mutableStateOf(ExchangeRates.latest(ctx)) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                // The download has just three short lines. Don't read an arbitrary picked file into memory.
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        val csv = reader.readLinesLimited() ?: return@use false
                        ExchangeRates.import(ctx, csv)
                    } == true
                }.getOrDefault(false)
            }
            if (ok) rates = ExchangeRates.latest(ctx)
            Toast.makeText(ctx, if (ok) R.string.rates_ok else R.string.rates_error, Toast.LENGTH_LONG).show()
        }
    }
    val date = rates?.takeIf { it.current(LocalDate.now()) }?.date?.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
    Section(stringResource(R.string.rates_title)) {
        Group(
            { s -> ActionRow(s, stringResource(R.string.rates_download), icon = { Symbol(R.drawable.sym_open_in_new) }) {
                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, ExchangeRates.DOWNLOAD.toUri())) }
                catch (_: android.content.ActivityNotFoundException) { Toast.makeText(ctx, R.string.rates_no_browser, Toast.LENGTH_LONG).show() }
            } },
            { s -> ActionRow(s, stringResource(R.string.rates_import), icon = { Symbol(R.drawable.sym_download) }) {
                try { picker.launch(arrayOf("*/*")) }
                catch (_: android.content.ActivityNotFoundException) { Toast.makeText(ctx, R.string.rates_no_picker, Toast.LENGTH_LONG).show() }
            } },
        )
        Hint(if (date == null) stringResource(R.string.rates_missing) else stringResource(R.string.rates_date, date))
    }
}

private fun java.io.Reader.readLinesLimited(): String? {
    val text = StringBuilder()
    while (text.length <= 1024) {
        val ch = read()
        if (ch == -1) return text.toString()
        text.append(ch.toChar())
    }
    return null
}

@Composable fun FeelPage(back: () -> Unit) = Page(stringResource(R.string.sec_feel), back) {
    val ctx = LocalContext.current
    val prefs = Settings.prefs(ctx)
    val feedback = remember { KeyHaptics(ctx) }
    var strength by remember { mutableIntStateOf(Settings.vibration(prefs).coerceIn(Settings.OFF, Settings.STRONG)) }
    val sound = rememberSetting(Settings.KEY_SOUND)
    var phoneOff by remember { mutableStateOf(touchVibrationOff(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { phoneOff = touchVibrationOff(ctx) }
    Section(stringResource(R.string.vibration)) {
        // each strength plays its key click, so it can be felt before the keyboard is open
        ChoiceButtons(vibrationNames(), strength) { strength = it; prefs.edit().putInt(Settings.VIBRATION, it).apply(); feedback.strength = it; feedback.play(KeyHaptics.Feel.KEY) }
        Hint(stringResource(R.string.vibration_tip))
    }
    if (strength != Settings.OFF && phoneOff) Group({ s ->
        ActionRow(s, stringResource(R.string.open_sound_settings), stringResource(R.string.touch_vibration_off), colors = rowColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)) {
            // some builds have no Sound page (or no Settings app): then the phone's Settings, or nothing
            runCatching { ctx.startActivity(Intent(SysSettings.ACTION_SOUND_SETTINGS)) }.recoverCatching { ctx.startActivity(Intent(SysSettings.ACTION_SETTINGS)) }
        }
    })
    Section(stringResource(R.string.sec_sound)) {
        Group({ s -> SwitchRow(s, stringResource(R.string.key_sound), stringResource(R.string.key_sound_tip), sound) { feedback.sound = it; feedback.click() } })
    }
}

/** The phone's touch vibration switch is off: Android then drops Vikey's key vibrations (touch feedback). */
private fun touchVibrationOff(c: Context) = SysSettings.System.getInt(c.contentResolver, SysSettings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0

@Composable fun LookPage(back: () -> Unit) = Page(stringResource(R.string.sec_look), back) {
    val panel = rememberSetting(Settings.FLOATING_PANEL)
    val blur = rememberBlur()
    val prefs = Settings.prefs(LocalContext.current)
    var theme by remember { mutableIntStateOf(Settings.theme(prefs)) }
    KeyboardPreview(emptyList(), panel.value, theme)
    Section(stringResource(R.string.keyboard_theme)) {
        val tips = listOf(R.string.theme_two_tone_tip, R.string.theme_soft_tip, R.string.theme_full_tip, R.string.theme_charcoal_tip)
        RadioRows(themeNames().mapIndexed { i, n -> n to stringResource(tips[i]) }, theme) { theme = it; prefs.edit().putInt(Settings.THEME, it).apply() }
    }
    Group(
        { s -> SwitchRow(s, stringResource(R.string.floating_panel), stringResource(R.string.floating_panel_tip), panel) },
        { s -> ActionRow(s, stringResource(R.string.blur_status), stringResource(when (blur) {
            Blur.ON -> R.string.blur_phone; Blur.OLD -> R.string.blur_old; Blur.SAVING -> R.string.blur_off_power; Blur.OFF -> R.string.blur_off_hint
        }), end = { Text(stringResource(if (blur == Blur.ON) R.string.state_on else R.string.state_off), style = MaterialTheme.typography.labelLarge) }) },
    )
    Note(stringResource(R.string.blur_status_tip))
}

private enum class Blur { ON, OFF, SAVING, OLD }

/** Whether the phone blurs what is behind the keyboard now (its frosted background, betty2310), kept current: Android
 *  turns blur off in power saving and with Reduce transparency and blur, and some phones never have it. */
@Composable private fun rememberBlur(): Blur {
    if (Build.VERSION.SDK_INT < 31) return Blur.OLD
    val ctx = LocalContext.current
    val wm = ctx.getSystemService(WindowManager::class.java); val power = ctx.getSystemService(PowerManager::class.java)
    fun read() = if (wm.isCrossWindowBlurEnabled) Blur.ON else if (power.isPowerSaveMode) Blur.SAVING else Blur.OFF
    var blur by remember { mutableStateOf(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { blur = read() }
    DisposableEffect(Unit) {
        val listener = java.util.function.Consumer<Boolean> { blur = read() }
        wm.addCrossWindowBlurEnabledListener(ctx.mainExecutor, listener)
        onDispose { wm.removeCrossWindowBlurEnabledListener(listener) }
    }
    return blur
}

/** The keyboard as it is with the phone upright, drawn smaller to fit the page and without touches, so a setting shows
 *  what it changes. */
@Composable private fun ColumnScope.KeyboardPreview(words: List<String>, panel: Boolean, theme: Int = Settings.theme(Settings.prefs(LocalContext.current))) {
    val dark = isSystemInDarkTheme()
    val config = LocalConfiguration.current
    val width = minOf(config.screenWidthDp, config.screenHeightDp)
    // the keyboard runs in this process and sets both again from the same settings each time it opens
    val height = remember(panel, width) { KeyboardView.panelOn = panel; KeyboardView.portraitWidth = width.toFloat(); KeyboardView.keyboardHeight(false) + if (panel) 0f else 4f }   // as much room below the keys as above them
    Surface(Modifier.align(Alignment.CenterHorizontally).widthIn(max = width.dp).fillMaxWidth().clearAndSetSemantics {}, MaterialTheme.shapes.large, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        BoxWithConstraints {
            val scale = maxWidth / width.dp
            Box(Modifier.fillMaxWidth().height(height.dp * scale), Alignment.Center) {
                AndroidView({ PreviewKeyboard(it.createConfigurationContext(Configuration(it.resources.configuration).apply { orientation = Configuration.ORIENTATION_PORTRAIT })) }, Modifier.requiredSize(width.dp, height.dp).graphicsLayer { scaleX = scale; scaleY = scale }) { it.show(words, dark, panel, theme) }
            }
        }
    }
}

private class PreviewKeyboard(ctx: Context) : FrameLayout(ctx) {
    private val keyboard = KeyboardView(ctx)
    private val surface = KeyboardSurface(keyboard)
    init { keyboard.showsGlobe = ctx.getSystemService(InputMethodManager::class.java).enabledInputMethodList.size > 1; background = surface; addView(keyboard) }
    /** `panel` too, so that a change of it alone draws the picture again. */
    fun show(words: List<String>, dark: Boolean, panel: Boolean, theme: Int) {
        KeyboardView.panelOn = panel; keyboard.colors = KeyboardColors.of(context, dark, theme); keyboard.suggestions = words.map { Suggestion(it) }; keyboard.relayout()
        surface.rim = keyboard.surface; surface.panel = keyboard.panelSurface; surface.invalidateSelf()
    }
    override fun dispatchTouchEvent(e: MotionEvent) = false
}
