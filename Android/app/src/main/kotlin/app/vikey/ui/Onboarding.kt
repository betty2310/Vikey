package app.vikey.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vikey.KeyboardStatus
import app.vikey.R

@Composable fun Logo(size: Dp) = Image(painterResource(R.drawable.logo), null, Modifier.size(size).clip(RoundedCornerShape(size * 0.22f)))

/** What Vikey does, typed key by key. */
@Composable fun WelcomePage(next: () -> Unit) = Scaffold(containerColor = pageColor, contentWindowInsets = pageInsets, bottomBar = {
    BottomButton { Button(next, it) { Text(stringResource(R.string.onb_start), style = MaterialTheme.typography.titleMedium) } }
}) { inner ->
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(inner).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = pageWidth)) {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), Alignment.Center) {
                Surface(Modifier.size(144.dp), CircleShape, MaterialTheme.colorScheme.primaryContainer) {}
                Logo(76.dp)
            }
            DemoCard()
            Text(stringResource(R.string.onb_title1), Modifier.padding(start = 8.dp, end = 8.dp, top = 28.dp, bottom = 12.dp), style = MaterialTheme.typography.displaySmall)
            Text(stringResource(R.string.onb_sub1), Modifier.padding(start = 8.dp, end = 8.dp, bottom = 24.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The steps that make Vikey the phone's keyboard. Each one ticks itself when it is done. */
@Composable fun SetupPage(back: () -> Unit, done: () -> Unit) {
    val ctx = LocalContext.current
    val status = rememberKeyboardStatus()
    val ready = status.added && status.selected
    Page(stringResource(R.string.onb_title2), back, bottomBar = {
        BottomButton {
            if (ready) Button(done, it) { Text(stringResource(R.string.onb_done), style = MaterialTheme.typography.titleMedium) }
            else TextButton(done, it) { Text(stringResource(R.string.onb_later), style = MaterialTheme.typography.titleMedium) }
        }
    }) {
        Group(
            { s -> Step(s, 1, R.string.onb_step1, R.string.setup_1_text, status.added, true, R.string.setup_open) { KeyboardStatus.openSettings(ctx) } },
            { s -> Step(s, 2, R.string.select_keyboard, R.string.setup_2_text, ready, status.added, R.string.setup_choose) { KeyboardStatus.showPicker(ctx) } },
            { s -> Step(s, 3, R.string.onb_title3, R.string.onb_sub3, false, ready, null) {} },
        )
        if (ready) TryField(stringResource(R.string.onb_type_here))
        Note(stringResource(R.string.onb_privacy))
    }
}

@Composable private fun Step(shapes: ListItemShapes, n: Int, title: Int, text: Int, done: Boolean, enabled: Boolean, action: Int?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val button: (@Composable () -> Unit)? = if (action == null || done) null else ({ FilledTonalButton(onClick, enabled = enabled) { Text(stringResource(action)) } })
    val below = largeText   // the button would leave the text a narrow column
    SegmentedListItem(
        shapes, enabled = enabled, verticalAlignment = Alignment.CenterVertically, colors = rowColors(), supportingContent = { Column { Text(stringResource(text)); if (below && button != null) Box(Modifier.padding(top = 8.dp)) { button() } } },
        leadingContent = {
            Surface(Modifier.size(36.dp), CircleShape, if (done) colors.primary else colors.secondaryContainer, if (done) colors.onPrimary else colors.onSecondaryContainer) {
                Box(contentAlignment = Alignment.Center) { if (done) Icon(painterResource(R.drawable.sym_check), stringResource(R.string.setup_done), Modifier.size(20.dp)) else Text("$n", style = MaterialTheme.typography.titleSmall) }
            }
        },
        trailingContent = if (below) null else button,
    ) { Text(stringResource(title)) }
}

/** The wide button at the bottom of the intro, on the page's colour. */
@Composable private fun BottomButton(button: @Composable (Modifier) -> Unit) =
    Box(Modifier.fillMaxWidth().background(pageColor).windowInsetsPadding(pageInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(horizontal = 16.dp, vertical = 12.dp), Alignment.Center) {
        button(Modifier.widthIn(max = pageWidth).fillMaxWidth().heightIn(min = 56.dp))
    }
