package app.vikey.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.vikey.R
import app.vikey.ime.Driver
import app.vikey.ime.Phrase
import app.vikey.ime.PhraseBook
import app.vikey.orSayMissing

/** Quick phrases: the list in the order the keyboard shows it (drag the handle to move one), export and import. */
@Composable
fun PhrasesPage(back: () -> Unit, edit: (Int) -> Unit) {
    val ctx = LocalContext.current
    val book = remember { PhraseBook.get(ctx) }
    var list by remember { mutableStateOf(book.entries) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { u -> runCatching { ctx.contentResolver.openOutputStream(u)?.use { it.write(book.export().toByteArray()) } } }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } }.getOrNull() ?: return@rememberLauncherForActivityResult
        val n = book.import(text); list = book.entries
        Toast.makeText(ctx, ctx.getString(R.string.phrase_imported, n), Toast.LENGTH_SHORT).show()
    }
    fun move(from: Int, to: Int) { book.move(from, to); list = book.entries }

    val low = lowWindow
    val newLabel = @Composable { Symbol(R.drawable.sym_add); Spacer(Modifier.width(if (low) 8.dp else 12.dp)); Text(stringResource(R.string.phrase_new)) }
    Page(stringResource(R.string.quick_phrases), back, actions = {
        // in a low window the floating button would cover the handles, so it goes in the bar
        if (low) Button({ edit(-1) }, Modifier.padding(end = 8.dp), colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) { newLabel() }
        var menu by remember { mutableStateOf(false) }
        Box {
            RoundButton(R.drawable.sym_more_vert, stringResource(R.string.more)) { menu = true }
            DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.large) {
                DropdownMenuItem({ Text(stringResource(R.string.phrase_import)) }, { menu = false; orSayMissing(ctx) { importer.launch(arrayOf("text/*")) } }, leadingIcon = { Symbol(R.drawable.sym_download) })
                DropdownMenuItem({ Text(stringResource(R.string.phrase_export)) }, { menu = false; orSayMissing(ctx) { exporter.launch("vikey-phrases.txt") } }, leadingIcon = { Symbol(R.drawable.sym_upload) }, enabled = list.isNotEmpty())
            }
        }
    }, fab = {
        // the overload with a text parameter hides that text from TalkBack
        if (!low) ExtendedFloatingActionButton({ edit(-1) }, containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) { newLabel() }
    }) {
        var dragIndex by remember { mutableIntStateOf(-1) }
        var dragOffset by remember { mutableFloatStateOf(0f) }
        val heights = remember { mutableStateMapOf<Int, Int>() }   // each with the gap below it
        val gap = with(LocalDensity.current) { ListItemDefaults.SegmentedGap.roundToPx() }
        val up = stringResource(R.string.phrase_up); val down = stringResource(R.string.phrase_down)
        if (list.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            for ((i, p) in list.withIndex()) key(p) {
                val lifted = i == dragIndex
                ActionRow(
                    if (lifted) ListItemDefaults.segmentedShapes(0, 1) else ListItemDefaults.segmentedShapes(i, list.size), p.name, PhraseBook.fill(p.text).first.replace(Regex("\\s+"), " ").trim(),
                    Modifier.zIndex(if (lifted) 1f else 0f).onSizeChanged { heights[i] = it.height + gap }.graphicsLayer { translationY = if (lifted) dragOffset else 0f }
                        .semantics { customActions = listOfNotNull(
                            if (i > 0) CustomAccessibilityAction(up) { move(i, i - 1); true } else null,
                            if (i < list.lastIndex) CustomAccessibilityAction(down) { move(i, i + 1); true } else null,
                        ) },
                    oneLine = true, padding = PaddingValues(start = 16.dp, top = 10.dp, end = 4.dp, bottom = 10.dp), colors = rowColors(if (lifted) MaterialTheme.colorScheme.primaryContainer else rowColor),
                    end = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (p.shortcut.isNotEmpty()) Surface(shape = MaterialTheme.shapes.small, color = if (lifted) rowColor else MaterialTheme.colorScheme.secondaryContainer, contentColor = if (lifted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSecondaryContainer) {
                                Text(p.shortcut, Modifier.widthIn(max = 96.dp).padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            // the row follows the finger and changes place with a neighbour past half its height
                            Symbol(R.drawable.sym_drag_handle, Modifier.pointerInput(p) {
                                detectVerticalDragGestures(
                                    onDragStart = { dragIndex = list.indexOf(p); dragOffset = 0f },
                                    onDragEnd = { dragIndex = -1; dragOffset = 0f },
                                    onDragCancel = { dragIndex = -1; dragOffset = 0f },
                                ) { change, amount ->
                                    change.consume()
                                    dragOffset += amount
                                    val below = dragIndex + 1; val above = dragIndex - 1
                                    if (dragOffset > 0 && below < list.size && dragOffset > (heights[below] ?: 0) / 2) {
                                        dragOffset -= heights[below] ?: 0; move(dragIndex, below); dragIndex = below
                                    } else if (dragOffset < 0 && above >= 0 && -dragOffset > (heights[above] ?: 0) / 2) {
                                        dragOffset += heights[above] ?: 0; move(dragIndex, above); dragIndex = above
                                    }
                                }
                            }.padding(12.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                ) { edit(list.indexOf(p)) }
            }
        }
        Note(stringResource(if (list.isEmpty()) R.string.quick_phrases_empty else R.string.quick_phrases_footer))
        if (!low) Spacer(Modifier.height(72.dp))   // the last row and the note clear the button
    }
}

/** One phrase: name, text with the placeholder buttons, and the shortcut with its warnings. `index` -1: a new one.
 *  `top`: it is the open screen, not one on its way out. */
@Composable
fun PhraseEditorPage(index: Int, top: Boolean, back: () -> Unit) {
    val book = PhraseBook.get(LocalContext.current)
    val old = remember { book.entries.getOrNull(index) }
    var name by rememberSaveable { mutableStateOf(old?.name ?: "") }
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(old?.text ?: "")) }
    var shortcut by rememberSaveable { mutableStateOf(old?.shortcut ?: "") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val ask = top && (name != (old?.name ?: "") || text.text != (old?.text ?: "") || shortcut != (old?.shortcut ?: ""))
    BackHandler(ask) { leaving = true }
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
        book.put(Phrase(n, text.text.take(PhraseBook.MAX_TEXT), shortcut), index); back()
    }
    val shape = MaterialTheme.shapes.large
    // a new phrase starts with the keyboard open, once: not again when the phone turns
    val first = remember { FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(old != null) }
    LaunchedEffect(Unit) { if (!focused) { focused = true; first.requestFocus() } }

    Page(old?.name ?: stringResource(R.string.phrase_new), { if (ask) leaving = true else back() }, actions = {
        if (old != null) RoundButton(R.drawable.sym_delete, stringResource(R.string.phrase_delete), Modifier.padding(end = 4.dp)) { deleting = true }
        Button(::save, Modifier.padding(end = 4.dp), enabled = canSave) { Text(stringResource(R.string.phrase_save)) }
    }) {
        TextField(name, { name = it }, Modifier.fillMaxWidth().focusRequester(first), label = { Text(stringResource(R.string.phrase_name)) }, singleLine = true, shape = shape, colors = fieldColors(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phrase_text)) }, minLines = 3, maxLines = 10, shape = shape, colors = fieldColors())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, token, icon) in listOf(Triple(R.string.phrase_cursor, "{cursor}", R.drawable.sym_text_select_start), Triple(R.string.phrase_date, "{date}", R.drawable.sym_event), Triple(R.string.phrase_time, "{time}", R.drawable.sym_schedule)))
                    AssistChip({ insert(token) }, { Text(stringResource(label)) }, leadingIcon = { Symbol(icon, Modifier.size(AssistChipDefaults.IconSize)) }, enabled = token != "{cursor}" || "{cursor}" !in text.text)
            }
        }
        TextField(shortcut, { shortcut = it.lowercase().filter { c -> c in 'a'..'z' }.take(30) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.phrase_shortcut)) }, singleLine = true, isError = !valid || taken != null, shape = shape, colors = fieldColors(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            supportingText = {
                when {
                    taken != null -> Text(stringResource(R.string.phrase_shortcut_taken, shortcut, taken.name))
                    isWord -> Text(stringResource(R.string.phrase_shortcut_word, shortcut), color = MaterialTheme.colorScheme.tertiary)
                    else -> Text(stringResource(R.string.phrase_shortcut_hint))
                }
            })
    }
    if (deleting) AlertDialog({ deleting = false },
        title = { Text(stringResource(R.string.phrase_delete_ask, old?.name ?: "")) },
        confirmButton = { TextButton({ book.remove(index); back() }) { Text(stringResource(R.string.clip_delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.cancel)) } })
    if (leaving) AlertDialog({ leaving = false },
        title = { Text(stringResource(R.string.phrase_discard_ask)) },
        confirmButton = { TextButton({ leaving = false; back() }) { Text(stringResource(R.string.phrase_discard), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ leaving = false }) { Text(stringResource(R.string.phrase_keep_editing)) } })
}
