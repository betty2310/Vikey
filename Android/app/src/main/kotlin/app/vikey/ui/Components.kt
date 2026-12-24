package app.vikey.ui

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SysSettings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.vikey.KeyboardStatus
import app.vikey.R
import app.vikey.ime.Settings

/** A setting on screen: the switch the keyboard reads, saved as soon as it changes. */
@Composable fun rememberSetting(key: String): MutableState<Boolean> {
    val prefs = Settings.prefs(LocalContext.current)
    val state = remember(key) { mutableStateOf(prefs.getBoolean(key, Settings.defaults[key] ?: false)) }
    return remember(state) {
        object : MutableState<Boolean> by state {
            override var value: Boolean
                get() = state.value
                set(v) { state.value = v; prefs.edit().putBoolean(key, v).apply() }
        }
    }
}

class Added(val added: Boolean, val selected: Boolean)

/** Whether Vikey is turned on and is the current keyboard, kept current: the phone's keyboard switcher is a dialog, so
 *  a choice there does not resume the app. */
@Composable fun rememberKeyboardStatus(): Added {
    val ctx = LocalContext.current
    fun read() = Added(KeyboardStatus.isAdded(ctx), KeyboardStatus.isSelected(ctx))
    var status by remember { mutableStateOf(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { status = read() }
    DisposableEffect(Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(self: Boolean) { status = read() } }
        ctx.contentResolver.registerContentObserver(SysSettings.Secure.getUriFor(SysSettings.Secure.DEFAULT_INPUT_METHOD), false, observer)
        onDispose { ctx.contentResolver.unregisterContentObserver(observer) }
    }
    return status
}

fun openLink(ctx: Context, url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

@Composable fun Symbol(id: Int, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) = Icon(painterResource(id), null, modifier, tint)

/** What a page keeps clear of: the system bars, and the camera when the phone lies on its side. */
val pageInsets: WindowInsets @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** Too low for a large title and a floating button, as when the phone lies on its side. */
val lowWindow: Boolean @Composable get() = LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 480.dp.roundToPx() }

/** The widest a page's rows get. A wider window has them in its middle. */
val pageWidth = 640.dp

/** A screen: a large title that folds into the bar as the page scrolls (a small one in a low window), and groups of rows 16 dp apart. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Page(
    title: String, back: (() -> Unit)?, subtitle: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {},
    fab: @Composable () -> Unit = {}, bottomBar: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val bar = rememberTopAppBarState()
    // a page that fits keeps its large title
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(bar, canScroll = { bar.collapsedFraction > 0f || scroll.canScrollForward || scroll.canScrollBackward })
    val insets = pageInsets; val density = LocalDensity.current; val direction = LocalLayoutDirection.current
    // the bar starts and ends where the rows do
    val room = LocalWindowInfo.current.containerSize.width - insets.getLeft(density, direction) - insets.getRight(density, direction)
    val side = with(density) { ((room - (pageWidth + 32.dp).roundToPx()) / 2).coerceAtLeast(0) }
    val low = lowWindow
    val barInsets = insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = side, right = side))
    val barColors = TopAppBarDefaults.topAppBarColors(containerColor = pageColor, scrolledContainerColor = pageColor)
    val barTitle = @Composable { Text(title, maxLines = if (low) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis) }
    val barBack = @Composable { if (back != null) RoundButton(R.drawable.sym_arrow_back, stringResource(R.string.back), Modifier.padding(start = 8.dp, end = 4.dp), onClick = back) }
    val barActions: @Composable RowScope.() -> Unit = { actions(); Spacer(Modifier.width(8.dp)) }
    Scaffold(
        if (low) Modifier else Modifier.nestedScroll(behavior.nestedScrollConnection), containerColor = pageColor, floatingActionButton = fab, bottomBar = bottomBar,
        contentWindowInsets = insets,
        topBar = {
            if (low) TopAppBar(barTitle, subtitle ?: {}, navigationIcon = barBack, actions = barActions, windowInsets = barInsets, colors = barColors)
            else LargeFlexibleTopAppBar(barTitle, subtitle = subtitle, navigationIcon = barBack, actions = barActions, windowInsets = barInsets, colors = barColors, scrollBehavior = behavior)
        },
    ) { inner ->
        Column(
            Modifier.fillMaxSize().padding(top = inner.calculateTopPadding()).consumeWindowInsets(inner).imePadding().verticalScroll(scroll)
                .padding(start = inner.calculateStartPadding(direction) + 16.dp, end = inner.calculateEndPadding(direction) + 16.dp, top = 8.dp, bottom = inner.calculateBottomPadding() + 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { Column(Modifier.widthIn(max = pageWidth).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp), content = content) }
    }
}

@Composable fun RoundButton(icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    FilledIconButton(onClick, modifier, colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface)) {
        Icon(painterResource(icon), label)
    }

/** Rows that belong together: 2 dp apart, round at the group's corners. Each row gets its shape; null rows are left out. */
@Composable fun Group(vararg rows: (@Composable (ListItemShapes) -> Unit)?) {
    val shown = rows.filterNotNull()
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        shown.forEachIndexed { i, row -> row(ListItemDefaults.segmentedShapes(i, shown.size)) }
    }
}

@Composable fun rowColors(container: Color = rowColor, content: Color = Color.Unspecified) =
    ListItemDefaults.segmentedColors(containerColor = container, contentColor = content, disabledContainerColor = container)

/** A row that opens something, or only says something (no `onClick`). */
@Composable fun ActionRow(
    shapes: ListItemShapes, title: String, text: String? = null, modifier: Modifier = Modifier, icon: (@Composable () -> Unit)? = null,
    end: (@Composable () -> Unit)? = null, colors: ListItemColors = rowColors(), oneLine: Boolean = false,
    padding: PaddingValues = ListItemDefaults.ContentPadding, onClick: (() -> Unit)? = null,
) {
    val lines = if (oneLine) 1 else Int.MAX_VALUE
    val supporting: (@Composable () -> Unit)? = text?.let { { Text(it, maxLines = lines, overflow = TextOverflow.Ellipsis) } }
    if (onClick == null) SegmentedListItem(shapes, modifier, leadingContent = icon, trailingContent = end, supportingContent = supporting, verticalAlignment = Alignment.CenterVertically, colors = colors, contentPadding = padding) { Text(title, maxLines = lines, overflow = TextOverflow.Ellipsis) }
    else SegmentedListItem(onClick, shapes, modifier, leadingContent = icon, trailingContent = end, supportingContent = supporting, verticalAlignment = Alignment.CenterVertically, colors = colors, contentPadding = padding) { Text(title, maxLines = lines, overflow = TextOverflow.Ellipsis) }
}

/** The round icon of a topic on the first screen. */
@Composable fun TopicIcon(icon: Int, container: Color = MaterialTheme.colorScheme.primaryContainer, content: Color = MaterialTheme.colorScheme.onPrimaryContainer) =
    Surface(shape = CircleShape, color = container, contentColor = content) { Symbol(icon, Modifier.padding(9.dp).size(22.dp)) }

/** A setting that is on or off. The whole row is the switch. */
@Composable fun SwitchRow(shapes: ListItemShapes, title: String, text: String?, setting: MutableState<Boolean>, enabled: Boolean = true, colors: ListItemColors = rowColors(), changed: (Boolean) -> Unit = {}) {
    val on = setting.value
    SegmentedListItem(
        onClick = { setting.value = !on; changed(!on) }, shapes = shapes, enabled = enabled, colors = colors, verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics { role = Role.Switch; toggleableState = ToggleableState(on) },
        supportingContent = text?.let { { Text(it) } },
        trailingContent = { Switch(on, null, enabled = enabled, thumbContent = if (on) ({ Symbol(R.drawable.sym_check, Modifier.size(SwitchDefaults.IconSize)) }) else null) },
    ) { Text(title) }
}

/** One of a few choices, as rows. */
@Composable fun RadioRows(options: List<Pair<String, String?>>, chosen: Int, choose: (Int) -> Unit) = Box(Modifier.selectableGroup()) {
    Group(*options.mapIndexed<Pair<String, String?>, @Composable (ListItemShapes) -> Unit> { i, (title, text) -> { shapes ->
        ActionRow(shapes, title, text, Modifier.semantics { role = Role.RadioButton; selected = i == chosen }, icon = { RadioButton(i == chosen, null) }) { choose(i) }
    } }.toTypedArray())
}

/** Text so large that things do not fit side by side. */
val largeText: Boolean @Composable get() = LocalDensity.current.fontScale > 1.3f

/** One of a few short choices, side by side. With large text they would not fit, so they become rows. */
@Composable fun ChoiceButtons(options: List<String>, chosen: Int, choose: (Int) -> Unit) {
    if (largeText) return RadioRows(options.map { it to null }, chosen, choose)
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, label ->
            ToggleButton(
                i == chosen, { choose(i) }, Modifier.weight(1f).heightIn(min = 52.dp).semantics { role = Role.RadioButton },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(containerColor = rowColor, contentColor = MaterialTheme.colorScheme.onSurface),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) { Text(label, maxLines = 1, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** A titled part of a page. */
@Composable fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Column {
    Text(title, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    content()
}

/** What does not fit in a row, at the end of a page. */
@Composable fun Note(text: String) = Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Symbol(R.drawable.sym_info, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable fun Hint(text: String) = Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** The tinted card at the top of a page that shows what its settings do. */
@Composable fun Example(content: @Composable ColumnScope.() -> Unit) =
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.extraLarge, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer) {
        Column(Modifier.padding(20.dp), content = content)
    }

/** The rounded one-line or taller field to try the keyboard in. */
@Composable fun TryField(hint: String, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("") }
    TextField(
        text, { text = it }, modifier.fillMaxWidth(), placeholder = { Text(hint) }, leadingIcon = { Symbol(R.drawable.sym_keyboard, Modifier.padding(start = 8.dp)) }, maxLines = 5,
        shape = MaterialTheme.shapes.extraLarge, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
        colors = fieldColors(),
    )
}

@Composable fun fieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = rowColor, unfocusedContainerColor = rowColor, errorContainerColor = rowColor,
    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
)
