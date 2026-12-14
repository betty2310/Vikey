package app.vikey.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vikey.R
import app.vikey.ime.Driver
import app.vikey.ime.Phrase
import app.vikey.ime.PhraseBook

/** Quick phrases: the list in the order the keyboard shows it (hold ≡ and drag to move one), export and import, and
 *  the editor. `startNew`: opened from the keyboard's "+ New", straight to an empty editor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhrasesScreen(startNew: Boolean, back: () -> Unit) {
    val ctx = LocalContext.current
    val book = remember { PhraseBook.get(ctx) }
    var list by remember { mutableStateOf(book.entries) }
    /** The phrase being edited: its index, -1 for a new one, null for the list. */
    var editing by remember { mutableStateOf<Int?>(if (startNew) -1 else null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { u -> runCatching { ctx.contentResolver.openOutputStream(u)?.use { it.write(book.export().toByteArray()) } } }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } }.getOrNull() ?: return@rememberLauncherForActivityResult
        val n = book.import(text); list = book.entries
        Toast.makeText(ctx, ctx.getString(R.string.phrase_imported, n), Toast.LENGTH_SHORT).show()
    }

    editing?.let { i ->
        PhraseEditor(book, i, done = { list = book.entries; editing = null })
        return
    }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        TopAppBar(title = { Text(stringResource(R.string.quick_phrases)) }, navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = {
                TextButton({ importer.launch(arrayOf("text/*")) }) { Text(stringResource(R.string.phrase_import)) }
                TextButton({ exporter.launch("vikey-phrases.txt") }, enabled = list.isNotEmpty()) { Text(stringResource(R.string.phrase_export)) }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            Card {
                LinkRow(stringResource(R.string.phrase_add)) { editing = -1 }
                var dragIndex by remember { mutableStateOf(-1) }
                var dragOffset by remember { mutableStateOf(0f) }
                val heights = remember { mutableStateMapOf<Int, Int>() }
                for ((i, p) in list.withIndex()) key(p) {
                    val lifted = i == dragIndex
                    Row(Modifier.fillMaxWidth().onSizeChanged { heights[i] = it.height }
                        .graphicsLayer { translationY = if (lifted) dragOffset else 0f; shadowElevation = if (lifted) 8f else 0f }
                        .background(MaterialTheme.colorScheme.surfaceVariant).clickable { editing = list.indexOf(p) }
                        .padding(start = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(p.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (p.shortcut.isNotEmpty()) Text(p.shortcut, Modifier.padding(start = 8.dp).clip(RoundedCornerShape(6.dp)).background(brand.copy(alpha = 0.12f)).padding(horizontal = 6.dp),
                                    style = MaterialTheme.typography.labelSmall, color = brand)
                            }
                            Text(PhraseBook.fill(p.text).first.replace(Regex("\\s+"), " ").trim(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        // hold and drag: the row follows the finger and changes place with a neighbour past half its height
                        Icon(Icons.Outlined.DragHandle, null, Modifier.padding(horizontal = 12.dp).size(24.dp).pointerInput(p) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragIndex = list.indexOf(p); dragOffset = 0f },
                                onDragEnd = { dragIndex = -1; dragOffset = 0f },
                                onDragCancel = { dragIndex = -1; dragOffset = 0f },
                            ) { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                                val down = dragIndex + 1; val up = dragIndex - 1
                                if (dragOffset > 0 && down < list.size && dragOffset > (heights[down] ?: 0) / 2) {
                                    book.move(dragIndex, down); list = book.entries; dragOffset -= heights[down] ?: 0; dragIndex = down
                                } else if (dragOffset < 0 && up >= 0 && -dragOffset > (heights[up] ?: 0) / 2) {
                                    book.move(dragIndex, up); list = book.entries; dragOffset += heights[up] ?: 0; dragIndex = up
                                }
                            }
                        }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (i < list.size - 1) HorizontalDivider(Modifier.padding(start = 16.dp))
                }
            }
            Footer(stringResource(R.string.quick_phrases_footer))
        }
    }
}

/** One phrase: name, text with the placeholder buttons, and the shortcut with its warnings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhraseEditor(book: PhraseBook, index: Int, done: () -> Unit) {
    val old = book.entries.getOrNull(index)
    var name by remember { mutableStateOf(old?.name ?: "") }
    var text by remember { mutableStateOf(TextFieldValue(old?.text ?: "")) }
    var shortcut by remember { mutableStateOf(old?.shortcut ?: "") }
    val taken = book.owner(shortcut, index)
    val valid = shortcut.isEmpty() || PhraseBook.validShortcut(shortcut)
    // a word in either language (or shorthand the engine keeps): its chip would show each time it is typed
    val isWord = remember(shortcut) { PhraseBook.validShortcut(shortcut) && (Driver.isWord(true, shortcut) || Driver.isWord(false, shortcut) || Driver.keepTyped(shortcut)) }
    val canSave = text.text.isNotBlank() && valid && taken == null
    fun insert(token: String) {
        val s = text.selection
        text = TextFieldValue(text.text.replaceRange(s.min, s.max, token), TextRange(s.min + token.length))
    }
    fun save() {
        val n = name.trim().ifEmpty { text.text.trim().lineSequence().first().trim().take(30) }
        book.put(Phrase(n, text.text.take(PhraseBook.MAX_TEXT), shortcut), index); done()
    }
    BackHandler(onBack = done)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().imePadding()) {
        TopAppBar(title = { Text(if (old == null) stringResource(R.string.phrase_new) else old.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(done) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = { TextButton(::save, enabled = canSave) { Text(stringResource(R.string.phrase_save)) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phrase_name)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phrase_text)) }, minLines = 3, maxLines = 10)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, token) in listOf(R.string.phrase_cursor to "{cursor}", R.string.phrase_date to "{date}", R.string.phrase_time to "{time}"))
                    AssistChip({ insert(token) }, { Text(stringResource(label)) }, enabled = token != "{cursor}" || "{cursor}" !in text.text)
            }
            OutlinedTextField(shortcut, { shortcut = it.lowercase().filter { c -> c in 'a'..'z' }.take(30) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.phrase_shortcut)) }, singleLine = true, isError = !valid || taken != null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                supportingText = {
                    when {
                        taken != null -> Text(stringResource(R.string.phrase_shortcut_taken, shortcut, taken.name))
                        isWord -> Text(stringResource(R.string.phrase_shortcut_word, shortcut), color = MaterialTheme.colorScheme.tertiary)
                        else -> Text(stringResource(R.string.phrase_shortcut_hint))
                    }
                })
            if (old != null) TextButton({ book.remove(index); done() }) { Text(stringResource(R.string.phrase_delete), color = MaterialTheme.colorScheme.error) }
        }
    }
}
