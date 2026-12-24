package app.vikey.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.vikey.R

object Screen {
    const val WELCOME = "welcome"; const val SETUP = "setup"; const val HOME = "home"
    const val PHRASES = "phrases"; /** + the phrase's index, -1 for a new one. */ const val EDITOR = "editor:"
    const val AUTO = "auto"; const val VIETNAMESE = "vietnamese"; const val CORRECTIONS = "corrections"; const val FEEL = "feel"; const val LOOK = "look"
    const val ABOUT = "about"; const val SOURCES = "sources"; const val LICENSE = "license"; const val NOTICES = "notices"
}

/** The screen on top of `stack`. A new one slides in from the right, and Back slides it out again. */
@Composable
fun Screens(stack: SnapshotStateList<String>, finishSetup: () -> Unit) {
    val saved = rememberSaveableStateHolder()
    fun key(depth: Int, screen: String) = "$depth $screen"
    fun open(screen: String) { saved.removeState(key(stack.size, screen)); stack += screen }   // opened again: from its top, without an old draft
    val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    BackHandler(stack.size > 1, back)
    AnimatedContent(stack.lastIndex to stack.last(), Modifier.fillMaxSize().background(pageColor), transitionSpec = {
        val way = if (targetState.first >= initialState.first) 1 else -1
        (slideInHorizontally { way * it / 5 } + fadeIn()) togetherWith (slideOutHorizontally { -way * it / 5 } + fadeOut())
    }, label = "screen") { (depth, screen) ->
        // a screen on its way out keeps its taps to itself
        val top = depth == stack.lastIndex && screen == stack.last()
        val leave = { if (top) back() }; val go: (String) -> Unit = { if (top) open(it) }
        saved.SaveableStateProvider(key(depth, screen)) {
            when (screen) {
                Screen.WELCOME -> WelcomePage { go(Screen.SETUP) }
                Screen.SETUP -> SetupPage(leave) { if (top) finishSetup() }
                Screen.PHRASES -> PhrasesPage(leave) { go(Screen.EDITOR + it) }
                Screen.AUTO -> AutoSwitchPage(leave)
                Screen.VIETNAMESE -> VietnamesePage(leave)
                Screen.CORRECTIONS -> CorrectionsPage(leave)
                Screen.FEEL -> FeelPage(leave)
                Screen.LOOK -> LookPage(leave)
                Screen.ABOUT -> AboutPage(leave, go)
                Screen.SOURCES -> SourcesPage(leave)
                Screen.LICENSE -> LegalPage(stringResource(R.string.license_gpl), "LICENSE", leave)
                Screen.NOTICES -> LegalPage(stringResource(R.string.license_notices), "NOTICES.txt", leave)
                else -> if (screen.startsWith(Screen.EDITOR)) PhraseEditorPage(screen.removePrefix(Screen.EDITOR).toInt(), top, leave) else MainScreen(go)
            }
        }
    }
}
