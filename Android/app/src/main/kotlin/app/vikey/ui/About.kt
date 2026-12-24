package app.vikey.ui

import android.content.Intent
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vikey.BuildConfig
import app.vikey.R
import app.vikey.ime.KBLog
import app.vikey.ime.Settings

class Credit(val name: String, val by: String, val license: String, val url: String)

/** The libraries and data Vikey is built from and tested with (same list as ACKNOWLEDGEMENTS.md). */
object Acknowledgements {
    val libraries = listOf(
        Credit("AndroidX and Jetpack Compose", "The Android Open Source Project", "Apache-2.0", "https://github.com/androidx/androidx"),
        Credit("Kotlin", "JetBrains", "Apache-2.0", "https://github.com/JetBrains/kotlin"),
        Credit("Material Symbols", "Google", "Apache-2.0", "https://github.com/google/material-design-icons"),
    )
    val wordData = listOf(
        Credit("FrequencyWords (OpenSubtitles 2018)", "Hermit Dave", "CC BY-SA 4.0", "https://github.com/hermitdave/FrequencyWords"),
        Credit("English Speller Database (SCOWL)", "Kevin Atkinson", "SCOWL license", "https://github.com/en-wl/wordlist"),
        Credit("FineWeb-2 and FineWeb", "Hugging Face", "ODC-By 1.0", "https://huggingface.co/datasets/HuggingFaceFW/fineweb-2"),
        Credit("WildChat", "Allen Institute for AI", "ODC-By 1.0", "https://huggingface.co/datasets/allenai/WildChat-1M"),
        Credit("HPLT v2", "High Performance Language Technologies", "CC0", "https://hplt-project.org"),
        Credit("MADLAD-400", "Google", "ODC-By 1.0", "https://huggingface.co/datasets/allenai/MADLAD-400"),
        Credit("Reddit comments", "tensorshield/reddit_dataset_157", "MIT", "https://huggingface.co/datasets/tensorshield/reddit_dataset_157"),
        Credit("Vietnamese forums and reader comments", "VnExpress, Tuổi Trẻ, Tinhte, Otofun, Dạy Nhau Học", "word statistics", "https://github.com/tonyminibot/Vikey/blob/main/ACKNOWLEDGEMENTS.md"),
        Credit("Emoji names and keywords (CLDR)", "Unicode, Inc.", "Unicode License v3", "https://cldr.unicode.org"),
        Credit("Emojibase", "Miles Johnson", "MIT", "https://emojibase.dev"),
    )
    val testData = listOf(
        Credit("ViLexNorm", "Nguyen et al., EACL 2024", "CC BY-NC-SA 4.0", "https://github.com/ngxtnhi/ViLexNorm"),
        Credit("UIT-ViCTSD", "UIT NLP Group", "research use", "https://huggingface.co/datasets/tarudesu/ViCTSD"),
        Credit("VietMix", "EACL 2026", "research use", "https://huggingface.co/datasets/razent/vietmix"),
        Credit("Tap typing with touch sensing images", "Google Research", "CC BY 4.0", "https://github.com/google-research-datasets/tap-typing-with-touch-sensing-images"),
        Credit("How We Type: Mobile", "Aalto University", "research use", "https://userinterfaces.aalto.fi/how-we-type-mobile"),
        Credit("GitHub Typo Corpus", "Hagiwara & Mita, LREC 2020", "research use", "https://github.com/mhagiwara/github-typo-corpus"),
        Credit("Birkbeck spelling error corpus", "Roger Mitton", "free to use", "https://www.dcs.bbk.ac.uk/~roger/corpora.html"),
        Credit("Lists of common misspellings", "Wikipedia", "CC BY-SA 4.0", "https://en.wikipedia.org/wiki/Wikipedia:Lists_of_common_misspellings"),
    )
}

/** Who made the app, its version and its sources. Five taps on the version show or hide the hidden menu. */
@Composable
fun AboutPage(back: () -> Unit, open: (String) -> Unit) = Page(stringResource(R.string.about), back) {
    val ctx = LocalContext.current
    val prefs = Settings.prefs(ctx)
    var debugMenu by remember { mutableStateOf(prefs.getBoolean("debugMenu", false)) }
    var taps by remember { mutableIntStateOf(0) }
    fun showDebug(on: Boolean) { debugMenu = on; prefs.edit().putBoolean("debugMenu", on).apply() }

    Row(Modifier.clickable(remember { MutableInteractionSource() }, null) { if (++taps >= 5) { taps = 0; showDebug(!debugMenu) } }.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Logo(64.dp)
        Column {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text("${stringResource(R.string.version)} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (debugMenu) DebugMenu { showDebug(false) }
    Section(stringResource(R.string.acknowledgements)) {
        Group(
            { s -> ActionRow(s, "betty2310", stringResource(R.string.credit_android)) },
            { s -> LinkRow(s, "Tony Dinh · tonyminibot/Vikey", stringResource(R.string.credit_original), "https://github.com/tonyminibot/Vikey") },
            { s -> LinkRow(s, "Tuyen Mai · tuyenvm/OpenKey", stringResource(R.string.credit_openkey), "https://github.com/tuyenvm/OpenKey") },
            { s -> ActionRow(s, stringResource(R.string.credit_data), stringResource(R.string.credit_data_text, Acknowledgements.run { libraries.size + wordData.size + testData.size }),
                end = { Symbol(R.drawable.sym_chevron_right) }) { open(Screen.SOURCES) } },
        )
        Hint(stringResource(R.string.footer))
    }
    Group(
        { s -> ActionRow(s, stringResource(R.string.review_onboarding), icon = { Symbol(R.drawable.sym_replay) }) { open(Screen.WELCOME) } },
        { s -> ActionRow(s, stringResource(R.string.source_code), "github.com/betty2310/vikey", icon = { Symbol(R.drawable.sym_code) }, end = { Symbol(R.drawable.sym_open_in_new, Modifier.size(20.dp)) }) { openLink(ctx, "https://github.com/betty2310/vikey") } },
        { s -> ActionRow(s, stringResource(R.string.license_gpl), icon = { Symbol(R.drawable.sym_balance) }) { open(Screen.LICENSE) } },
        { s -> ActionRow(s, stringResource(R.string.license_notices), icon = { Symbol(R.drawable.sym_balance) }) { open(Screen.NOTICES) } },
    )
}

@Composable private fun LinkRow(shapes: ListItemShapes, title: String, text: String, url: String) {
    val ctx = LocalContext.current
    ActionRow(shapes, title, text, end = { Symbol(R.drawable.sym_open_in_new, Modifier.size(20.dp)) }) { openLink(ctx, url) }
}

/** Timings above the keys and their log, for finding slow key presses. */
@Composable private fun DebugMenu(hide: () -> Unit) = Section(stringResource(R.string.sec_hidden)) {
    val ctx = LocalContext.current
    val diagnostics = rememberSetting(Settings.DIAGNOSTICS)
    var log by remember { mutableStateOf(KBLog.read(ctx)) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { log = KBLog.read(ctx) }
    val lines = log.lines().count { it.isNotEmpty() }
    Group(
        { s -> SwitchRow(s, stringResource(R.string.diagnostics), stringResource(R.string.diagnostics_tip), diagnostics) },
        if (!diagnostics.value) null else ({ s -> ActionRow(s, stringResource(R.string.send_log), if (lines == 0) stringResource(R.string.log_empty) else stringResource(R.string.log_lines, lines), icon = { Symbol(R.drawable.sym_share) }) {
            val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Vikey keyboard log").putExtra(Intent.EXTRA_TEXT, log.ifEmpty { ctx.getString(R.string.log_empty_share) })
            ctx.startActivity(Intent.createChooser(i, null))
        } }),
        if (!diagnostics.value) null else ({ s -> ActionRow(s, stringResource(R.string.clear_log), icon = { Symbol(R.drawable.sym_delete) }) { KBLog.clear(ctx); log = "" } }),
        { s -> ActionRow(s, stringResource(R.string.hide_menu), stringResource(R.string.hidden_menu_footer), onClick = hide) },
    )
}

/** The libraries in the app, and the data its word statistics and tests come from. */
@Composable fun SourcesPage(back: () -> Unit) = Page(stringResource(R.string.credit_data), back) {
    Credits(R.string.ack_libraries, Acknowledgements.libraries, null)
    Credits(R.string.ack_words, Acknowledgements.wordData, R.string.ack_words_note)
    Credits(R.string.ack_test, Acknowledgements.testData, R.string.ack_test_note)
}

@Composable private fun Credits(title: Int, items: List<Credit>, note: Int?) = Section(stringResource(title)) {
    Group(*items.map<Credit, @Composable (ListItemShapes) -> Unit> { c -> { s -> LinkRow(s, c.name, "${c.by} · ${c.license}", c.url) } }.toTypedArray())
    if (note != null) Hint(stringResource(note))
}

/** A license text that goes with each copy of the app (an asset, build.gradle.kts copyLegal). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun LegalPage(title: String, file: String, back: () -> Unit) {
    val ctx = LocalContext.current
    // the file breaks its lines at about 75 characters: a long line goes on in the next one, a short one ends there
    val text = remember { ctx.assets.open(file).bufferedReader().readText().split("\n\n").map { it.replace(Regex("(?<=.{50})\n *"), " ").replace(Regex("\n +"), "\n").trim() } }
    val direction = LocalLayoutDirection.current
    Scaffold(containerColor = pageColor, contentWindowInsets = pageInsets, topBar = {
        TopAppBar({ Text(title) }, navigationIcon = { RoundButton(R.drawable.sym_arrow_back, stringResource(R.string.back), Modifier.padding(start = 8.dp, end = 4.dp), onClick = back) },
            windowInsets = pageInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal), colors = TopAppBarDefaults.topAppBarColors(containerColor = pageColor, scrolledContainerColor = pageColor))
    }) { inner ->
        LazyColumn(contentPadding = PaddingValues(start = inner.calculateStartPadding(direction) + 24.dp, end = inner.calculateEndPadding(direction) + 24.dp, top = inner.calculateTopPadding() + 8.dp, bottom = inner.calculateBottomPadding() + 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(text.size) { Text(text[it], style = MaterialTheme.typography.bodySmall) }
        }
    }
}
