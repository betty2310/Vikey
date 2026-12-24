package app.vikey

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateListOf
import app.vikey.ime.Settings
import app.vikey.ui.Screen
import app.vikey.ui.Screens
import app.vikey.ui.VikeyTheme

/** Whether the user has enabled Vikey in Settings › Keyboards, and whether it is the current keyboard. */
object KeyboardStatus {
    fun isAdded(c: Context): Boolean {
        val imm = c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        return imm.enabledInputMethodList.any { it.packageName == c.packageName }
    }
    fun isSelected(c: Context) = SysSettings.Secure.getString(c.contentResolver, SysSettings.Secure.DEFAULT_INPUT_METHOD)?.startsWith(c.packageName) == true
    fun openSettings(c: Context) = orSayMissing(c) { c.startActivity(Intent(SysSettings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    /** Settings › Apps › Vikey › Language (Android 13+). */
    fun openAppLanguage(c: Context) = orSayMissing(c) { c.startActivity(Intent(SysSettings.ACTION_APP_LOCALE_SETTINGS, android.net.Uri.fromParts("package", c.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    fun showPicker(c: Context) = (c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
}

/** Opens a page of another app, such as Settings or the file picker. A phone without that app gets a message, not a crash. */
fun orSayMissing(c: Context, open: () -> Unit) {
    try { open() } catch (_: ActivityNotFoundException) { Toast.makeText(c, R.string.app_missing, Toast.LENGTH_LONG).show() }
}

class MainActivity : ComponentActivity() {
    companion object { /** The keyboard's "+ New": open an empty phrase editor. */ const val NEW_PHRASE = "newPhrase"; private const val STACK = "screens" }
    /** The open screens, the one shown last. */
    private val stack = mutableStateListOf<String>()

    private fun newPhrase() {
        val editor = Screen.EDITOR + -1
        if (stack.lastOrNull() != editor) { stack.clear(); stack += listOf(Screen.HOME, Screen.PHRASES, editor) }   // a draft that is open stays
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); if (intent.getBooleanExtra(NEW_PHRASE, false)) newPhrase() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putStringArrayList(STACK, ArrayList(stack)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Settings.prefs(this)
        stack += savedInstanceState?.getStringArrayList(STACK) ?: listOf(if (prefs.getBoolean(Settings.DID_ONBOARD, false)) Screen.HOME else Screen.WELCOME)
        if (savedInstanceState == null && intent.getBooleanExtra(NEW_PHRASE, false)) newPhrase()
        enableEdgeToEdge()
        setContent { VikeyTheme { Screens(stack) { prefs.edit().putBoolean(Settings.DID_ONBOARD, true).apply(); stack.clear(); stack += Screen.HOME } } }
    }
}
