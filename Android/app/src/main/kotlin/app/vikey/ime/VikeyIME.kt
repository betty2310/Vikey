package app.vikey.ime

import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.UserDictionary
import android.text.InputType
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import app.vikey.BuildConfig
import app.vikey.R
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * The Vikey keyboard: keys go through the same engine and driver as the Mac app (Engine/Driver),
 * and its edits are applied to the text field. Port of iOS/Keyboard/KeyboardViewController.swift.
 */
class VikeyIME : InputMethodService(), KeyboardView.Listener, EmojiKeyboardView.Listener, ClipboardView.Listener {
    private lateinit var driver: Driver
    private lateinit var root: FrameLayout
    private lateinit var keyboard: KeyboardView
    private var emojiView: EmojiKeyboardView? = null
    /** The user's personal-dictionary shortcuts (Settings › Languages & input › Personal dictionary), like the
     *  system keyboard and iOS Text Replacements: "omw" → "On my way!". Only the current keyboard may read them. */
    private var textReplacements: Map<String, String> = emptyMap()
    private var emojiQuery = ""
    /** Our own copy of the text before the cursor, kept up to date from our edits (asking the app is an IPC). */
    private var lastContext: String? = null
    private var cursorPos = -1                      // where we think the cursor is (UTF-16 units)
    private var selLength = 0                       // characters selected after the cursor
    private val recentContexts = ArrayList<String>()
    private var lastShiftTap = 0.0
    private var lastSpace = 0.0
    private var fieldLanguage: Int? = null          // language to restore after a web/email field
    private var bySentence = true                   // Settings.READ_SENTENCE
    private val privatePrefs by lazy { Settings.privatePrefs(this) }
    private var wordPrefix = StringBuilder()
    private val wordXs = ArrayList<Float>(); private val wordYs = ArrayList<Float>()
    private var wordCaps = 0
    private var candidates: List<Candidate> = emptyList()
    private var willCorrect = false
    private var pendingFix: Pair<String, Boolean>? = null       // text, vietnamese
    private var lastCorrection: Pair<String, String>? = null    // typed, inserted
    private var keepWord: String? = null
    private var webFieldsEnglish = true; private var autoCapitalize = true; private var doubleSpacePeriod = true
    private var suggestionsOn = true; private var autoCorrectOn = true
    private var quickMath = true
    private var rates: ExchangeRates? = null
    private var inputType = 0; private var imeOptions = 0
    private var fieldKind = KeyboardView.Field.DEFAULT
    private val handler = Handler(Looper.getMainLooper())
    private val ic: InputConnection? get() = currentInputConnection
    /** Clipboard history (ClipboardHistory.kt): kept in filesDir, written on its own thread. */
    private var clips = ClipboardHistory()
    private val clipFile by lazy { java.io.File(filesDir, "clipboard-history.bin") }
    private val clipWriter = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var clipsLoaded = false
    /** Copied images (ClipboardImages.kt), private copies in filesDir/clip-images: used on clipWriter only. The UI
     *  reads [imageList], the copy posted back after each change. */
    private val images by lazy { ClipboardImages(java.io.File(filesDir, "clip-images")) }
    private var imageList: List<ClipboardImages.Image> = emptyList()
    /** The last pasted image's read grant: the app it went to keeps it until the next image paste, a delete of
     *  that image, or the keyboard's end. No other app ever gets one (the provider is not exported). */
    private var imageGrant: Pair<String, androidx.core.view.inputmethod.InputContentInfoCompat>? = null
    private var clipView: ClipboardView? = null
    private val clipboard by lazy { getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager }
    /** The newest copy and when it came: a chip in the top bar pastes it for a while, as on Gboard. */
    private var freshClip: Pair<String, Long>? = null
    private val clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener { captureClip(fresh = true) }
    /** The user's email addresses (EmailBook.kt), learned from email fields, offered in the top bar. */
    private lateinit var emails: EmailBook
    private var emailsLearned = false   // this field's addresses are counted once

    /** The keyboard speaks the phone's language, not the app's per-app language (Android 13+), like the iOS keyboard
     *  extension, which a per-app language never reaches (otherwise it would depend on whether this process restarted). */
    private fun str(id: Int): String {
        val cfg = Configuration(resources.configuration); cfg.setLocales(android.content.res.Resources.getSystem().configuration.locales)
        return createConfigurationContext(cfg).getString(id)
    }

    override fun onCreate() {
        super.onCreate()
        driver = Driver()
        KBLog.init(this)
        if (BuildConfig.DEBUG) registerReceiver(debugReceiver, android.content.IntentFilter("app.vikey.DEBUG"), RECEIVER_EXPORTED)
        driver.language = Settings.prefs(this).getInt(Settings.LANGUAGE, 1)
        driver.setLearned(privatePrefs.getString(Settings.LEARNED_WORDS, "") ?: "")
        privatePrefs.let { p -> emails = EmailBook({ p.getString(Settings.EMAILS, "") ?: "" }) { p.edit().putString(Settings.EMAILS, it).apply() } }
        // the suggestion models: only remembered here; nothing is read until the keyboard is up (SuggestLM.warmUp, D64)
        SuggestLM.install(this)
        Thread { EmojiIndex.get(this) }.start()   // the emoji keyboard opens instantly
        loadTextReplacements()
        clipWriter.execute {   // up to 10 MB: read off the main thread
            val loaded = ClipboardHistory().also { it.load(clipFile) }
            images.load(); val loadedImages = images.entries
            handler.post {
                imageList = loadedImages
                // copies made while it loaded go on top of the saved ones
                val early = clips.entries.reversed()
                for (e in early) loaded.add(e.text, e.time)
                clips = loaded; clipsLoaded = true
                if (early.isNotEmpty()) saveClips()
                showClips()
                if (clips.entries.isEmpty()) captureClip(fresh = false)   // the first time: what is on the clipboard now
            }
        }
        clipboard.addPrimaryClipChangedListener(clipListener)
        if (Build.VERSION.SDK_INT >= 31) getSystemService(android.view.WindowManager::class.java).addCrossWindowBlurEnabledListener(mainExecutor, blurListener)
    }
    override fun onDestroy() {
        if (BuildConfig.DEBUG) unregisterReceiver(debugReceiver)
        clipboard.removePrimaryClipChangedListener(clipListener)
        releaseImageGrant()
        if (Build.VERSION.SDK_INT >= 31) getSystemService(android.view.WindowManager::class.java).removeCrossWindowBlurEnabledListener(blurListener)
        clipWriter.shutdown()
        driver.close(); super.onDestroy()
    }

    // MARK: clipboard history

    /** The clipboard's text into the history. Android lets only the current keyboard (and the app in front) read it.
     *  Skipped: copies Android marks as sensitive (passwords, Android 13+). `fresh`: a copy just made, so the chip shows. */
    private fun captureClip(fresh: Boolean) {
        val clip = try { clipboard.primaryClip } catch (_: Exception) { null } ?: return
        if (Build.VERSION.SDK_INT >= 24 && clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        captureImage(clip)
        val text = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }.joinToString("\n")
        if (text.isBlank()) return
        val t = System.currentTimeMillis()
        if (clips.add(text, t)) { if (clipsLoaded) saveClips(); showClips() }
        if (fresh) { freshClip = text to t; updateRecentClip() }
    }

    private fun saveClips() { val list = clips.entries; clipWriter.execute { try { clips.save(list, clipFile) } catch (_: Exception) {} } }
    private fun showClips() { clipView?.show(clips.entries, clips.bytes, imageList) }

    /** An image on the clipboard (a Copy in Gallery, a browser, a chat): a private copy goes into the image history at
     *  once, because Android takes back our read access to the source when the clipboard changes. Only what is on the
     *  clipboard: Vikey never looks in the Gallery and has no access to photos. */
    private fun captureImage(clip: android.content.ClipData) {
        val own = "$packageName.clipimages"
        val uri = (0 until clip.itemCount).firstNotNullOfOrNull { k -> clip.getItemAt(k).uri }
            ?.takeIf { it.scheme == "content" && it.authority != own } ?: return
        val mime = (0 until clip.description.mimeTypeCount).map { clip.description.getMimeType(it) }.firstOrNull { it.startsWith("image/") }
            ?: (try { contentResolver.getType(uri) } catch (_: Exception) { null })?.takeIf { it.startsWith("image/") } ?: return
        val t = System.currentTimeMillis()
        clipWriter.execute {
            val changed = try { contentResolver.openInputStream(uri)?.use { images.add(it, mime, t) } ?: false } catch (_: Exception) { false }
            if (changed) postImages()
        }
    }

    /** On clipWriter: the image list to the UI. */
    private fun postImages() {
        val list = images.entries
        handler.post {
            imageList = list; showClips()
            // a delete or the budget took the pasted image: its grant ends with it
            if (imageGrant?.let { g -> list.none { it.name == g.first } } == true) releaseImageGrant()
        }
    }

    /** The app's field takes this kind of image: it says so in its EditorInfo (Messages, WhatsApp, Telegram, …). */
    private fun takesImage(mime: String): Boolean {
        val info = currentInputEditorInfo ?: return false
        return androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(info).any { android.content.ClipDescription.compareMimeTypes(mime, it) }
    }

    private fun releaseImageGrant() { imageGrant?.second?.releasePermission(); imageGrant = null }

    /** The chip shows the newest copy for 2 minutes, until it is pasted or the keyboard is in a password field. */
    private val recentClipExpiry = Runnable { updateRecentClip() }
    private fun updateRecentClip() {
        if (!::keyboard.isInitialized) return
        val c = freshClip
        val age = if (c == null) Long.MAX_VALUE else System.currentTimeMillis() - c.second
        val fresh = age < 120_000 && !isPasswordField
        keyboard.recentClip = if (fresh) c!!.first else null
        handler.removeCallbacks(recentClipExpiry)
        if (fresh) handler.postDelayed(recentClipExpiry, 120_000 - age + 50)
    }

    private fun pasteText(text: String) {
        ic?.commitText(text, 1)
        driver.resetContext(); clearWord(); afterEdit(0, text)
    }

    /** A panel opens. The word being typed goes on after it, unless the panel put something in. */
    private fun showClipboard(tab: ClipboardView.Tab) {
        handler.removeCallbacks(typingStopped)
        val v = clipView ?: ClipboardView(this) { str(it) }.also { v ->
            v.listener = this
            v.imageFile = { images.file(it) }
            root.addView(v, insidePanel(heightPx()))
            clipView = v
        }
        v.colors = keyboard.colors
        v.layoutParams = insidePanel(heightPx())
        v.imagesTaken = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(currentInputEditorInfo ?: EditorInfo()).any { it.startsWith("image/") || it == "*/*" }
        v.tab = tab; v.reset(); showClips(); v.showPhrases(PhraseBook.get(this).entries)
        keyboard.visibility = View.INVISIBLE
        v.visibility = View.VISIBLE
        syncAutofill()
    }

    override fun clipClose() {
        clipView?.visibility = View.GONE
        keyboard.visibility = View.VISIBLE
        syncAutofill()
        updateAutoShift(lastContext ?: "")
    }
    override fun clipPaste(text: String) { pasteText(text); clipClose() }
    override fun clipPin(text: String, pinned: Boolean) { clips.setPinned(text, pinned); saveClips(); showClips() }
    override fun clipDelete(text: String) {
        clips.remove(text); saveClips(); showClips()
        if (freshClip?.first == text) { freshClip = null; updateRecentClip() }
    }
    /** The image goes in through the app's own content API, with a read grant for this one file and this one app.
     *  A field that takes no images (most plain text fields, which do not list image types) gets the panel's note. */
    override fun imagePaste(image: ClipboardImages.Image) {
        val c = ic
        if (c == null || !takesImage(image.mime)) { clipView?.imagesTaken = false; return }
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.clipimages", images.file(image))
        val content = androidx.core.view.inputmethod.InputContentInfoCompat(uri, android.content.ClipDescription(str(R.string.clip_image), arrayOf(image.mime)), null)
        releaseImageGrant()
        val ok = androidx.core.view.inputmethod.InputConnectionCompat.commitContent(c, currentInputEditorInfo, content,
            androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        if (!ok) { content.releasePermission(); clipView?.imagesTaken = false; return }
        imageGrant = image.name to content
        clipClose()
    }
    override fun imagePin(image: ClipboardImages.Image, pinned: Boolean) { clipWriter.execute { images.setPinned(image.name, pinned); postImages() } }
    override fun imageDelete(image: ClipboardImages.Image) { clipWriter.execute { images.remove(image.name); postImages() } }
    override fun phraseInsert(p: Phrase) { insertPhrase(p); clipClose() }
    /** The app's editor: the keyboard can't type into a form in its own window. */
    override fun phraseNew() {
        clipClose(); requestHideSelf(0)
        startActivity(android.content.Intent(this, app.vikey.MainActivity::class.java).putExtra(app.vikey.MainActivity.NEW_PHRASE, true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }
    override fun clipSaveAsPhrase(text: String) {
        val book = PhraseBook.get(this)
        book.saveCopy(text); clipView?.let { it.showPhrases(book.entries); it.tab = ClipboardView.Tab.PHRASES }
    }
    override fun phraseDelete(p: Phrase) {
        val book = PhraseBook.get(this)
        book.remove(book.entries.indexOf(p)); clipView?.showPhrases(book.entries)
    }

    /** A phrase in place of the `typed` characters before the cursor, its placeholders filled in. The text goes in as
     *  saved: no Telex, and the language stays (not replaceWord, which may switch it to fit the word). With {cursor},
     *  the part after it goes in second with its cursor at its start, so the cursor stops there. */
    private fun insertPhrase(p: Phrase, typed: String = "", undo: Boolean = false) {
        val (text, at) = PhraseBook.fill(p.text)
        val before = if (at < 0) text else text.substring(0, at)
        val after = if (at < 0) "" else text.substring(at)
        val c = ic
        c?.beginBatchEdit()
        if (typed.isNotEmpty()) c?.deleteSurroundingText(typed.length, 0)
        c?.commitText(before, 1)
        if (after.isNotEmpty()) c?.commitText(after, 0)
        c?.endBatchEdit()
        driver.resetContext(); clearWord(); afterEdit(typed.length, before)
        // Backspace right after puts the typed keys back, like an auto-correct. Not with {cursor}: part of the phrase is
        // then after the cursor, where the undo can't see it
        lastCorrection = if (undo && after.isEmpty() && before.isNotEmpty()) typed to before else null
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (Diag.on && level >= TRIM_MEMORY_RUNNING_LOW) { KBLog.add("memory warning (level $level)"); KBLog.flush() }
    }

    /** Reads the personal dictionary off the main thread; shortcuts of ASCII letters only, like iOS. */
    private fun loadTextReplacements() {
        Thread {
            val r = HashMap<String, String>()
            try {
                contentResolver.query(UserDictionary.Words.CONTENT_URI, arrayOf(UserDictionary.Words.SHORTCUT, UserDictionary.Words.WORD),
                    "${UserDictionary.Words.SHORTCUT} IS NOT NULL AND ${UserDictionary.Words.SHORTCUT} != ''", null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val short = c.getString(0) ?: continue; val word = c.getString(1) ?: continue
                        if (short.isNotEmpty() && short.all { it.isLetter() && it.code < 128 } && !short.equals(word, ignoreCase = true)) r[short.lowercase()] = word
                    }
                }
            } catch (_: Exception) {}   // no dictionary provider (some OEMs): no shortcuts
            handler.post { textReplacements = r }
        }.start()
    }

    /** Debug builds only: the live test (Android/Tests/livetest.py) sets the language quietly and toggles settings.
     *  adb shell am broadcast -a app.vikey.DEBUG -p app.betty.vikey --ei lang 1 --ez autocap false */
    private val debugReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            if (i.hasExtra("lang")) { driver.language = i.getIntExtra("lang", 1); driver.resetContext(); clearWord(); if (::keyboard.isInitialized) refresh() }
            if (i.getBooleanExtra("letters", false) && ::keyboard.isInitialized) { keyboard.layer = KeyboardView.Layer.LETTERS; updateAutoShift(lastContext ?: "") }
            if (i.hasExtra("phrase")) PhraseBook.get(c).import(i.getStringExtra("phrase")!!.replace('|', '\t'))   // "name|shortcut|text" (tests, screenshots)
            if (i.hasExtra("replace")) {   // "omw=On my way!;brb=Be right back" (tests)
                textReplacements = i.getStringExtra("replace")!!.split(";").filter { "=" in it }.associate { val (k, v) = it.split("=", limit = 2); k.lowercase() to v }
            }
            fun set(extra: String, key: String) { if (i.hasExtra(extra)) Settings.prefs(c).edit().putBoolean(key, i.getBooleanExtra(extra, true)).commit() }
            set("autocap", Settings.AUTO_CAPITALIZE); set("autocorrect", Settings.AUTO_CORRECT); set("suggestions", Settings.SUGGESTIONS); set("panel", Settings.FLOATING_PANEL); set("sentence", Settings.READ_SENTENCE)
            if (i.hasExtra("theme")) Settings.prefs(c).edit().putInt(Settings.THEME, i.getIntExtra("theme", Settings.TWO_TONE)).commit()
            if ((i.hasExtra("autocap") || i.hasExtra("autocorrect") || i.hasExtra("suggestions") || i.hasExtra("panel") || i.hasExtra("theme") || i.hasExtra("sentence")) && ::keyboard.isInitialized) { loadSettings(); refresh(); updateAutoShift(lastContext ?: "") }
            // the tap model off measures the engine's pick alone
            if (i.hasExtra("tapmodel")) KeyboardView.tapModelOn = i.getBooleanExtra("tapmodel", true)
            if (i.getBooleanExtra("gc", false)) { Runtime.getRuntime().gc(); System.runFinalization(); Runtime.getRuntime().gc(); resultCode = 7 }   // memtest.py checks the 7
            if (i.getBooleanExtra("bench", false) &&SuggestLM.readyEN && SuggestLM.readyVI) {   // the models' cost on this device
                fun ms(f: () -> Unit): Double { val t0 = SystemClock.elapsedRealtimeNanos(); f(); return (SystemClock.elapsedRealtimeNanos() - t0) / 1e6 }
                val texts = listOf("I want to ", "Thank you so much for ", "Can we meet ", "The weather is ", "Let me know if ")
                val next = texts.map { t -> ms { SuggestLM.shared.nextWords(t, 3) } }
                val comp = texts.map { t -> ms { SuggestLM.shared.completions("th", t, 3) } }
                val letters = texts.map { t -> ms { SuggestLM.shared.nextLetters("th", t) } }
                val vi = listOf("cảm ơn ", "hôm nay ", "mình đi ").map { t -> ms { SuggestLM.vietnamese.nextWords(t, 3) } }
                val keys = listOf("mùa ", "kỳ ", "hôm ").map { t -> ms { SuggestLM.vietnamese.nextKeys("th", t, VI_TONE_NOW) } }
                android.util.Log.i("VikeyTest", "bench native=${SuggestNN.nativeLoaded} nextWordsEN=$next completions=$comp nextLetters=$letters nextWordsVI=$vi nextKeys=$keys")
                // the native loops against the Kotlin ones (the JVM tests' path), on the shipped models
                for ((lm, ctx) in listOf(SuggestLM.shared to "Thank you so much for ", SuggestLM.shared to "Can we meet ", SuggestLM.vietnamese to "cảm ơn ", SuggestLM.vietnamese to "hôm nay mình ")) {
                    val nn = lm.nn ?: continue
                    val a = nn.next(ctx)?.copyOf() ?: continue; val b = nn.nextUsingKotlin(ctx) ?: continue
                    var diff = 0f; for (j in a.indices) diff = maxOf(diff, kotlin.math.abs(a[j] - b[j]))
                    fun top(p: FloatArray) = p.indices.sortedByDescending { p[it] }.take(3)
                    android.util.Log.i("VikeyTest", "nn native-vs-kotlin \"$ctx\" maxdiff=$diff sameTop3=${top(a) == top(b)}")
                }
            }
            // the clipboard history's limit: "clipfill" copies of "clipsize" bytes each, added straight to the history
            // the clipboard history's limit: "clipfill" copies of "clipsize" ASCII bytes each, numbered on from the last
            // test copy, added straight to the history; "clipreset" removes the test copies
            fun testNo(e: ClipboardHistory.Entry) = if (e.text.startsWith("Test copy ")) e.text.removePrefix("Test copy ").substringBefore(' ').toIntOrNull() else null
            if (i.getBooleanExtra("clipreset", false)) { for (e in clips.entries.filter { testNo(it) != null }) clips.remove(e.text); saveClips(); showClips() }
            if (i.hasExtra("clipfill")) {
                val n = i.getIntExtra("clipfill", 0); val size = i.getIntExtra("clipsize", 100_000)
                val first = (clips.entries.mapNotNull { testNo(it) }.maxOrNull() ?: 0) + 1; val start = System.currentTimeMillis()
                for (k in 0 until n) { val head = "Test copy ${first + k} - "; clips.add(head + "x".repeat(maxOf(0, size - head.length)), start + k) }
                saveClips(); showClips()
            }
            if (i.getBooleanExtra("emailreset", false)) { for (e in emails.entries) emails.forget(e.address) }
            if (i.getBooleanExtra("learnedreset", false)) { driver.setLearned(""); privatePrefs.edit().remove(Settings.LEARNED_WORDS).apply() }
            if (i.getBooleanExtra("emailreport", false)) android.util.Log.i("VikeyTest", "emails ${emails.entries.joinToString(" | ") { "${it.address} x${it.uses}" }} strip=${if (::keyboard.isInitialized) keyboard.suggestions.joinToString("|") { it.text } else ""}")
            if (i.getBooleanExtra("autofillreport", false)) {
                val at = IntArray(2)
                val chips = autofillChips?.let { c -> (0 until c.childCount).map { c.getChildAt(it) }.filter { it.isShown } } ?: emptyList()
                android.util.Log.i("VikeyTest", "autofill shown=${::keyboard.isInitialized && keyboard.autofillShown} chips=${chips.joinToString(";") { v -> v.getLocationOnScreen(at); "${at[0] + v.width / 2},${at[1] + v.height / 2},${v.width}" }}")
            }
            if (i.getBooleanExtra("keys", false) && ::keyboard.isInitialized) android.util.Log.i("VikeyTest", "keys ${keyboard.keyMap()}")
            if (i.getBooleanExtra("clipreport", false)) {
                val nos = clips.entries.mapNotNull { testNo(it) }
                val others = clips.entries.filter { testNo(it) == null }.joinToString(" | ") { (if (it.pinned) "[pinned] " else "") + it.text.trim() }
                android.util.Log.i("VikeyTest", "clips count=${clips.entries.size} bytes=${clips.bytes} max=${ClipboardHistory.MAX_BYTES} testCopies=${nos.size} (${nos.minOrNull()}..${nos.maxOrNull()}) others=$others")
            }
            // the image history: its list, the files on disk, and where the panel's image cards are (live checks)
            if (i.getBooleanExtra("imagereport", false)) {
                val at = IntArray(2)
                val cards = clipView?.takeIf { it.isShown }?.imageCards()?.joinToString(";") { (name, v) -> v.getLocationOnScreen(at); "${name.take(8)}=${at[0] + v.width / 2},${at[1] + v.height / 2}" } ?: ""
                val files = java.io.File(filesDir, "clip-images").list()?.sorted()?.joinToString(",") { it.take(8) } ?: ""
                android.util.Log.i("VikeyTest", "images count=${imageList.size} bytes=${imageList.sumOf { it.bytes }} max=${ClipboardImages.MAX_BYTES} texts=${clips.entries.size} textBytes=${clips.bytes} " +
                    "list=${imageList.joinToString("|") { "${it.name.take(8)} ${it.mime} ${it.bytes}${if (it.pinned) " pinned" else ""}" }} files=$files grant=${imageGrant?.first?.take(8)} cards=$cards")
            }
            if (i.getBooleanExtra("report", false)) android.util.Log.i("VikeyTest", "frosted=${::keyboard.isInitialized && keyboard.frosted} blur=$blurOn strip=${if (::keyboard.isInitialized) keyboard.suggestions.joinToString("|") { (if (it.highlighted) "*" else "") + it.text } else ""} ready=${SuggestLM.readyEN},${SuggestLM.readyVI} lang=${driver.sentenceLanguage} sentence=${driver.readsSentence}")
        }
    }

    override fun onCreateInputView(): View {
        KeyboardView.searchTop = null
        updatePortraitWidth()
        root = FrameLayout(this)
        // a new view (a theme or size change) starts with the last bar height: its first layout, before the insets
        // come, sized the keyboard's window without it and the bottom row sat under the bar until the next opening
        root.setPadding(0, 0, 0, navInset)
        root.setOnApplyWindowInsetsListener { v, insets ->   // keep the keys above the gesture bar
            // gesture nav: the IME's own back/switcher strip comes as captionBar, taller than the navigationBars handle
            val b = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(android.view.WindowInsets.Type.navigationBars() or android.view.WindowInsets.Type.captionBar()).bottom else @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            navInset = b; v.setPadding(0, 0, 0, b); paintSurface(); insets
        }
        keyboard = KeyboardView(this)
        keyboard.listener = this
        // a password types exactly the key pressed: no guessing the letter from the word before it
        keyboard.wordContext = { if (isPasswordField) null else wordPrefix.toString() to (driver.language == 1) }
        keyboard.letterOdds = {   // a touch only looks them up: read between keys
            if (isPasswordField) null else englishLetterOdds(compute = false)?.let { it to false } ?: vietnameseKeyOdds(compute = false)?.let { it to true }
        }
        keyboard.wordEnds = { letter -> !isPasswordField && wordEnds(letter) }
        surface = KeyboardSurface(keyboard); root.background = surface; paintSurface()
        root.addView(keyboard, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, heightPx()))
        emojiView = null; clipView = null; autofillRow = null
        // draw under the navigation bar: the keyboard's colour goes down to the screen's edge, so the bar below the keys
        // (Samsung's keyboard and hide buttons, the gesture handle) sits on the same colour, not on black
        window.window?.let { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(it, false) }
        return root
    }

    private var navInset = 0   // the system bar under the keys (px), kept for the next view
    private lateinit var surface: KeyboardSurface

    private fun paintSurface() {
        if (!::surface.isInitialized) return
        surface.rim = keyboard.surface; surface.panel = keyboard.panelSurface; surface.bottomInset = navInset
        surface.invalidateSelf()
    }

    /** The clipboard and emoji panels fill the rounded panel, not the rim around it (the whole window without it). */
    private fun insidePanel(h: Int): FrameLayout.LayoutParams {
        val p = (KeyboardView.panelInset * resources.displayMetrics.density).toInt()
        return FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, h - 2 * p).apply { setMargins(p, p, p, p) }
    }

    /** Pro Max-size phones get taller keys (KeyboardView.tallKeys): the phone's width in portrait, in dp. */
    private fun updatePortraitWidth() { val c = resources.configuration; KeyboardView.portraitWidth = min(c.screenWidthDp, c.screenHeightDp).toFloat() }

    override fun onEvaluateFullscreenMode() = false

    private val compact get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && resources.configuration.smallestScreenWidthDp < 600
    private fun heightPx() = (KeyboardView.keyboardHeight(compact) * resources.displayMetrics.density).toInt()
    private fun applyHeight() {
        keyboard.layoutParams = keyboard.layoutParams.apply { height = heightPx() }
        emojiView?.let { if (browsingEmoji) it.layoutParams = insidePanel(emojiHeightPx()) }
        clipView?.let { it.layoutParams = insidePanel(heightPx()) }
        keyboard.relayout(); root.requestLayout()
        syncAutofill()
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!restarting) deleteHold = null   // the next line ends it: not in another field
        keyboard.resetTouches()   // a touch cut off when the keyboard last went away must not hold on to a key
        if (!shown) keyboard.animates = false
        emojiView?.let { if (it.visibility == View.VISIBLE) emojiClose() }
        clipView?.let { if (it.visibility == View.VISIBLE) clipClose() }
        if (KeyboardView.searchTop != null && emojiView?.searching != true) { KeyboardView.searchTop = null; applyHeight() }
        loadSettings()
        startField(info)
        refresh()
        updateRecentClip()
        if (!restarting) loadTextReplacements()   // the user may have edited the personal dictionary
        if (Diag.on) startStallWatch()
        if (Diag.on) KBLog.add("open: vibration=${keyboard.feedback.strength} primitives=${keyboard.feedback.primitives} amplitude=${keyboard.feedback.amplitudeControl} sound=${keyboard.feedback.sound} inputType=${info.inputType} ime=${info.imeOptions} width=${resources.configuration.screenWidthDp}")
    }

    // MARK: password managers (1Password, Bitwarden, Google): Android's inline autofill (Android 11+)

    /** The chips over the top bar. The keyboard never sees the logins: each chip is the password manager's own view,
     *  and a tap on it fills the app's fields through Android, not through the keyboard. */
    private var autofillRow: android.widget.HorizontalScrollView? = null
    private var autofillChips: android.widget.LinearLayout? = null
    private var autofillGeneration = 0

    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest? {
        if (Build.VERSION.SDK_INT < 30) return null
        val d = resources.displayMetrics.density
        val colors = KeyboardColors.of(this, isDark)
        val chip = androidx.autofill.inline.common.ViewStyle.Builder()
            .setBackground(android.graphics.drawable.Icon.createWithResource(this, R.drawable.autofill_chip).setTint(colors.key))
            .setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0).build()
        val style = androidx.autofill.inline.v1.InlineSuggestionUi.newStyleBuilder()
            .setChipStyle(chip)
            .setSingleIconChipStyle(chip)
            .setTitleStyle(androidx.autofill.inline.common.TextViewStyle.Builder().setTextColor(colors.text).setTextSize(14f).build())
            .setSubtitleStyle(androidx.autofill.inline.common.TextViewStyle.Builder().setTextColor(colors.chipSecondary ?: colors.secondary).setTextSize(12f).build())
            .build()
        val styles = androidx.autofill.inline.UiVersions.newStylesBuilder().addStyle(style).build()
        val h = (KeyboardView.ITEM_H * d).toInt()
        val spec = android.widget.inline.InlinePresentationSpec.Builder(android.util.Size((40 * d).toInt(), h), android.util.Size((280 * d).toInt(), h))
            .setStyle(styles).build()
        return android.view.inputmethod.InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(6).build()
    }

    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val gen = ++autofillGeneration
        // the manager's own entry ("open 1Password") is pinned: it goes last, after the logins
        val list = response.inlineSuggestions.sortedBy { it.info.isPinned }
        if (list.isEmpty()) { showAutofill(emptyList()); return true }
        val views = arrayOfNulls<View>(list.size); var left = list.size
        val wrap = android.util.Size(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        for ((i, s) in list.withIndex()) s.inflate(this, wrap, mainExecutor) { v ->
            views[i] = v
            if (--left == 0 && gen == autofillGeneration) showAutofill(views.filterNotNull())
        }
        return true
    }

    private fun showAutofill(views: List<View>) {
        if (!::keyboard.isInitialized) return
        val d = resources.displayMetrics.density
        val row = autofillRow?.takeIf { it.parent === root } ?: android.widget.HorizontalScrollView(this).also { r ->
            r.isHorizontalScrollBarEnabled = false
            val chips = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            r.addView(chips); autofillChips = chips
            // Each chip is a surface of its own over the window, so the row does not clip it: a swiped chip covered VI/EN
            // and took its taps. The chip clips its surface itself.
            fun clip() { for (i in 0 until chips.childCount) chips.getChildAt(i).let { c -> val left = r.scrollX - c.left; c.clipBounds = android.graphics.Rect(left, 0, left + r.width, c.height) } }
            r.setOnScrollChangeListener { _, _, _, _, _ -> clip() }
            r.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> clip() }
            root.addView(r); autofillRow = r
        }
        val chips = autofillChips ?: return
        chips.removeAllViews()
        // keep the width Android measured for the chip: it is a surface, so WRAP_CONTENT here would make it 0 wide
        for (v in views) chips.addView(v, android.widget.LinearLayout.LayoutParams(v.layoutParams?.width ?: android.view.ViewGroup.LayoutParams.WRAP_CONTENT, (KeyboardView.ITEM_H * d).toInt()).apply { marginEnd = (6 * d).toInt() })
        row.scrollTo(0, 0)   // another form's chips start at the first one
        keyboard.autofillShown = views.isNotEmpty()
        syncAutofill()
    }

    override fun keyboardLoginsChanged() = syncAutofill()

    /** The chips show only over the letters' top bar: not over its tools, the clipboard or emoji panels, the number pad or
     *  the emoji search. */
    private fun syncAutofill() {
        val row = autofillRow ?: return
        val a = keyboard.autofillArea()
        val shown = a != null && keyboard.loginsShown && keyboard.visibility == View.VISIBLE
        row.visibility = if (shown) View.VISIBLE else View.GONE
        if (a == null || !shown) return
        val h = (KeyboardView.ITEM_H * resources.displayMetrics.density).toInt()
        row.layoutParams = android.widget.FrameLayout.LayoutParams(a.width().toInt(), h).apply { leftMargin = a.left.toInt(); topMargin = (a.centerY() - h / 2f).toInt() }
        row.bringToFront()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        learnEmails()
        handler.removeCallbacks(typingStopped)
        driver.learned()?.let { privatePrefs.edit().putString(Settings.LEARNED_WORDS, it).apply() }
        stopStallWatch(); KBLog.flush(); super.onFinishInputView(finishingInput)
    }

    // MARK: saved email addresses

    /** The addresses in an email field, once per field: when it is sent, left for another field, or the keyboard goes
     *  away. Read from our own copy of the text (another field in the same app comes without a finish call, and by
     *  then the app's connection is the new field's). Never from a password field. */
    private fun learnEmails() {
        if (emailsLearned || fieldKind != KeyboardView.Field.EMAIL || isPasswordField) return
        val text = lastContext ?: return
        if (EmailBook.find(text).isEmpty()) return
        emails.learn(text, System.currentTimeMillis()); emailsLearned = true
    }

    /** What is being typed as an address: the text since the last space, comma or semicolon. */
    private fun emailToken() = (lastContext ?: "").takeLastWhile { !it.isWhitespace() && it != ',' && it != ';' && it != '<' }

    /** Saved addresses that go on from the token: in email fields from the first letter (all of them in an empty
     *  field), elsewhere once the token has an @. null: none, the usual strip. */
    private fun emailSuggestions(): List<Suggestion>? {
        if (isPasswordField || selLength != 0) return null
        val token = emailToken()
        if (fieldKind != KeyboardView.Field.EMAIL && '@' !in token) return null
        return emails.matches(token).map { Suggestion(it, kind = Suggestion.Kind.EMAIL) }.ifEmpty { null }
    }

    private fun insertEmail(address: String) {
        val token = emailToken()
        val c = ic
        c?.beginBatchEdit(); if (token.isNotEmpty()) c?.deleteSurroundingText(token.length, 0); c?.commitText(address, 1); c?.endBatchEdit()
        driver.resetContext(); clearWord(); afterEdit(token.length, address)
    }

    override fun keyboardHoldSuggestion(index: Int) {
        val cell = keyboard.suggestions.getOrNull(index) ?: return
        if (cell.kind != Suggestion.Kind.EMAIL) return
        emails.forget(cell.text); keyboard.suggestions = emptyList(); scheduleSuggestions()
    }

    /** Warm up the suggestion models (D64). */
    private var shown = false
    override fun onWindowShown() {
        super.onWindowShown()
        shown = true
        if (!::keyboard.isInitialized) return
        keyboard.animates = true
        SuggestLM.warmUp(vietnameseFirst = driver.language == 1) {
            scheduleSuggestions()
            if (updateReading() && wordPrefix.isEmpty()) matchText()
        }
    }

    /** The keyboard went away: the models' pages may be dropped before it's back, so the next opening reads them again
     *  in the background (SuggestLM.coolDown). */
    override fun onWindowHidden() {
        super.onWindowHidden()
        shown = false
        SuggestLM.coolDown()
        driver.readSentence(false)
    }

    /** Debug log only: any main-thread freeze over 50 ms, and the key it followed (port of the iOS CADisplayLink watch). */
    private var stallWatching = false
    private var lastFrame = 0L
    private val frameTick = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (!stallWatching) return
            val gap = if (lastFrame == 0L) 0.0 else (t - lastFrame) / 1e6
            lastFrame = t
            if (gap > 50) KBLog.add("stall ${Diag.time(gap)} after key=${Diag.lastKind}")
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private fun startStallWatch() { if (stallWatching) return; stallWatching = true; lastFrame = 0; Choreographer.getInstance().postFrameCallback(frameTick) }
    private fun stopStallWatch() { stallWatching = false; Choreographer.getInstance().removeFrameCallback(frameTick) }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        updatePortraitWidth()
        if (::keyboard.isInitialized) { keyboard.colors = KeyboardColors.of(this, isDark); applyHeight(); refresh() }
    }

    private fun loadSettings() {
        val p = Settings.prefs(this)
        keyboard.colors = KeyboardColors.of(this, isDark)
        fun b(k: String) = p.getBoolean(k, Settings.defaults[k] ?: false)
        driver.autoSwitch = b(Settings.AUTO_SWITCH)
        driver.pauseAfterManual = if (b(Settings.PAUSE_AFTER_MANUAL)) 5.0 else 0.0
        driver.modernOrthography = b(Settings.MODERN_ORTHOGRAPHY)
        driver.telexStyle = p.getInt(Settings.TELEX_STYLE, 0)
        driver.spelling = b(Settings.SPELLING)
        driver.restoreIfInvalid = b(Settings.RESTORE_IF_INVALID)
        driver.applySettings()
        bySentence = driver.autoSwitch && b(Settings.READ_SENTENCE)
        updateReading()
        webFieldsEnglish = b(Settings.ENGLISH_FOR_WEB_FIELDS)
        autoCapitalize = b(Settings.AUTO_CAPITALIZE)
        doubleSpacePeriod = b(Settings.DOUBLE_SPACE_PERIOD)
        keyboard.feedback.strength = Settings.vibration(p)
        keyboard.feedback.sound = b(Settings.KEY_SOUND)
        suggestionsOn = b(Settings.SUGGESTIONS)
        quickMath = b(Settings.QUICK_MATH)
        rates = if (quickMath) ExchangeRates.latest(this) else null
        autoCorrectOn = b(Settings.AUTO_CORRECT)
        Diag.on = b(Settings.DIAGNOSTICS)
        KeyboardView.panelOn = b(Settings.FLOATING_PANEL)   // applyHeight below lays the keys out for it
        keyboard.diagnostics = if (Diag.on) str(R.string.diag_hint) else null
        keyboard.showsGlobe = if (Build.VERSION.SDK_INT >= 28) shouldOfferSwitchingToNextInputMethod() else true
        applyHeight()
    }

    private val isWebField: Boolean get() {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        val v = inputType and InputType.TYPE_MASK_VARIATION
        return v == InputType.TYPE_TEXT_VARIATION_URI || v == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || v == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
    }

    /** Passwords go in exactly as pressed: no Telex, no auto switch (English mode switches too), no smart punctuation. */
    private val isPasswordField: Boolean get() {
        val v = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> v == InputType.TYPE_TEXT_VARIATION_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> v == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** The layout for the field, like the system keyboard: a number pad for number/phone/decimal fields, the 123 page for
     *  signed numbers, dates and times, @ . for email, . for web addresses (iOS UIKeyboardType, from the field's input
     *  type). The decimal pad types ".": Android's number fields take that in every locale. */
    private fun applyFieldLayout() {
        val cls = inputType and InputType.TYPE_MASK_CLASS; val v = inputType and InputType.TYPE_MASK_VARIATION
        fieldKind = when (cls) {
            InputType.TYPE_CLASS_NUMBER -> when {
                inputType and InputType.TYPE_NUMBER_FLAG_SIGNED != 0 -> KeyboardView.Field.NUMBERS_PUNCTUATION
                inputType and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0 -> KeyboardView.Field.DECIMAL_PAD
                else -> KeyboardView.Field.NUMBER_PAD
            }
            InputType.TYPE_CLASS_PHONE -> KeyboardView.Field.PHONE_PAD
            InputType.TYPE_CLASS_DATETIME -> KeyboardView.Field.NUMBERS_PUNCTUATION
            InputType.TYPE_CLASS_TEXT -> when (v) {
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> KeyboardView.Field.EMAIL
                InputType.TYPE_TEXT_VARIATION_URI -> KeyboardView.Field.URL
                else -> KeyboardView.Field.DEFAULT
            }
            else -> KeyboardView.Field.DEFAULT
        }
        keyboard.fieldType = fieldKind
        // Android has no number-pad toolbars: the pad keeps a Return key when the field has an action (Next, Done)
        keyboard.numpadReturn = hasEnterAction
        when (fieldKind) {
            KeyboardView.Field.NUMBER_PAD, KeyboardView.Field.PHONE_PAD, KeyboardView.Field.DECIMAL_PAD -> keyboard.layer = KeyboardView.Layer.NUMPAD
            KeyboardView.Field.NUMBERS_PUNCTUATION -> keyboard.layer = KeyboardView.Layer.NUMBERS
            else -> if (keyboard.layer == KeyboardView.Layer.NUMPAD) keyboard.layer = KeyboardView.Layer.LETTERS
        }
    }

    /** A new text field: start fresh; web addresses, email and passwords start in English (and go back after). */
    private fun startField(info: EditorInfo) {
        learnEmails()   // the field being left
        handler.removeCallbacks(typingStopped)
        inputType = info.inputType; imeOptions = info.imeOptions; appName = info.packageName ?: ""
        driver.resetContext()
        driver.setLearns(!isPrivate)
        applyFieldLayout()
        updateReading()
        if (isPasswordField || (isWebField && webFieldsEnglish)) {
            if (fieldLanguage == null) fieldLanguage = driver.sentenceLanguage
            driver.language = 0
        } else {
            fieldLanguage?.let { driver.language = it; fieldLanguage = null }
            if (bySentence) appLanguage()
        }
        readContext()
        matchText()
        val known = info.initialSelStart >= 0 && info.initialSelEnd >= 0   // -1 when the editor doesn't know
        cursorPos = if (known) minOf(info.initialSelStart, info.initialSelEnd) else -1
        selLength = if (known) abs(info.initialSelEnd - info.initialSelStart) else 0   // start > end when selected backwards
        recentPositions.clear()   // the last field's positions mean nothing here
        emailsLearned = false
        deleteHold = null; deleteUndo = null; highlightEnd = -1
        lastCorrection = null; keepWord = null   // nor its auto-correct: Backspace here deletes, it doesn't undo an old fix
        clearWord()
        updateAutoShift(lastContext ?: "")
        scheduleSuggestions()   // next words, if the cursor sits after a word and a space
    }

    /** The whole sentence decides once the word files are in memory (D64), but not in web and email fields: an address is no
     *  sentence. True when that starts now. */
    private fun updateReading(): Boolean {
        val was = driver.readsSentence
        driver.readSentence(bySentence && !isWebField)
        return driver.readsSentence && !was
    }

    /** The app being typed in: each app goes on in the language last typed there. A new one starts in the last language used. */
    private var appName = ""
    private fun appLanguage() {
        val key = Settings.APP_LANGUAGE + appName
        if (privatePrefs.contains(key)) driver.language = privatePrefs.getInt(key, 1) else saveAppLanguage()
    }
    private fun saveAppLanguage() {
        if (bySentence && fieldLanguage == null && !isPrivate) privatePrefs.edit().putInt(Settings.APP_LANGUAGE + appName, driver.sentenceLanguage).apply()
    }
    /** The field asks keyboards to remember nothing (a private tab). */
    private val isPrivate get() = imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0

    /** Text that wasn't typed (a draft, a picked suggestion) picks the language to go on in. */
    private fun matchText() {
        if (!driver.readsSentence || fieldLanguage != null) return
        val l = driver.languageAfter(lastContext ?: "")
        if (l != driver.sentenceLanguage) { driver.language = l; saveLanguage(); refresh() }
    }

    private fun readContext() {
        val t0 = SystemClock.elapsedRealtimeNanos()
        lastContext = ic?.getTextBeforeCursor(2000, 0)?.toString()
        Diag.readMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
    }

    /** Auto-correct and suggestions only where the system keyboard offers them. */
    private val correctsHere: Boolean get() {
        if (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return false
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls != InputType.TYPE_CLASS_TEXT) return false
        return !(isWebField || isPasswordField)
    }

    private val now get() = SystemClock.uptimeMillis() / 1000.0

    private val isDark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    /** Android blurs what is behind a window (Android 12 and later; off in power saving and on some phones). */
    private var blurOn = false
    private val blurListener = java.util.function.Consumer<Boolean> { on -> blurOn = on; if (::keyboard.isInitialized) refresh() }

    private fun refresh() {
        keyboard.frosted = blurOn
        paintSurface()
        window.window?.let { w ->
            if (Build.VERSION.SDK_INT >= 31) {   // the app behind shows through, blurred; with no blur the keyboard stays solid
                if (blurOn) { w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)); w.setFormat(android.graphics.PixelFormat.TRANSLUCENT) }
                w.setBackgroundBlurRadius(if (blurOn) (14 * resources.displayMetrics.density).toInt() else 0)
            }
            @Suppress("DEPRECATION") w.navigationBarColor = keyboard.surface   // before Android 15, or where the window isn't edge to edge
            if (Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
            androidx.core.view.WindowInsetsControllerCompat(w, w.decorView).isAppearanceLightNavigationBars = !keyboard.dark
        }
        clipView?.colors = keyboard.colors
        emojiView?.setBackgroundColor(android.graphics.Color.TRANSPARENT)   // the window draws the surface under the panels
        keyboard.languageShort = if (driver.sentenceLanguage == 1) "VI" else "EN"
        val (icon, blue) = returnAction()
        keyboard.returnIcon = icon; keyboard.returnIsBlue = blue
        emojiView?.colors = keyboard.colors
        if (emojiView?.searching == true) updateEmojiQuery()   // VI/EN changes how the query reads
    }

    /** Enter runs the field's action unless the app says no: Android sets NO_ENTER_ACTION on its multi-line fields (chats,
     *  notes). TYPE_TEXT_FLAG_MULTI_LINE alone is no "no": search boxes that can wrap set it, and got a new line here. */
    private val hasEnterAction get() = imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0
            && (imeOptions and EditorInfo.IME_MASK_ACTION).let { it != EditorInfo.IME_ACTION_NONE && it != EditorInfo.IME_ACTION_UNSPECIFIED }
    private fun returnAction(): Pair<Int, Boolean> {
        if (!hasEnterAction) return R.drawable.ic_return to false
        return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> R.drawable.ic_go to true
            EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_search to true
            EditorInfo.IME_ACTION_SEND -> R.drawable.ic_send to true
            EditorInfo.IME_ACTION_DONE -> R.drawable.ic_check to true
            EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_next to false
            else -> R.drawable.ic_return to false
        }
    }

    // MARK: text changes from outside (cursor moved, field cleared, another keyboard)

    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, candStart: Int, candEnd: Int) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candStart, candEnd)
        if (!::keyboard.isInitialized) return
        val sliding = deleteHold?.slides == true
        if (newStart != newEnd && (sliding || maxOf(newStart, newEnd) == highlightEnd)) return   // our own highlight
        if (!sliding && newStart == cursorPos) highlightEnd = -1
        selLength = abs(newEnd - newStart)   // start > end when selected backwards
        // the app may lag a few of our edits behind: a position we produced recently is not a move. It reports them
        // in order, so the ones before it are done with: a tap back onto one of them later is a move ("tô|i" + s → "tôsi")
        val i = if (newStart == newEnd) recentPositions.indexOf(newStart) else -1
        if (i >= 0) { recentPositions.subList(0, i + 1).clear(); return }
        if (newStart == newEnd && newStart == cursorPos) return   // the app caught up with our edit
        if (sliding) return   // the lift checks what is highlighted
        deleteUndo = null
        if (Diag.on) KBLog.add("reset: text changed outside the keyboard (cursor moved, or the app changed it)")
        driver.resetContext()
        clearWord()
        lastCorrection = null; keepWord = null
        recentContexts.clear(); recentPositions.clear()
        readContext()
        cursorPos = minOf(newStart, newEnd)
        updateAutoShift(lastContext ?: "")
        refresh()
        scheduleSuggestions()   // next words at the new spot (none while text is selected)
    }
    private val recentPositions = ArrayList<Int>()

    // MARK: keys

    override fun keyboardDidTap(kind: KeyKind) {
        if (emojiView?.searching == true && emojiSearchKey(kind)) return
        if (Diag.on) Diag.lastKind = when (kind) { is KeyKind.Char -> if (kind.c[0].isLetter()) "letter" else "symbol"; KeyKind.Space -> "space"; KeyKind.Backspace -> "delete"; KeyKind.Return -> "return"; else -> "other" }
        when (kind) {
            is KeyKind.Char -> if (kind.c.length > 1) {   // ".com"
                clearWord()
                for (ch in kind.c) type(ch.toString())
            } else {
                val c = kind.c
                if (!isPasswordField && snapsBack(c)) {   // "this ." → "this." like the system keyboard (Tony); our own delete, so not a Backspace undo of an auto switch
                    ic?.deleteSurroundingText(1, 0); driver.resetContext(); afterEdit(1, "")
                }
                val before = lastContext ?: ""
                if (c == "-" && before.endsWith("-") && !before.endsWith("--") && smartDashesHere) {   // smart dashes: "--" → "—"
                    backspace(); clearWord(); type("—"); return
                }
                lastCorrection = null
                if (c in listOf(".", ",", "?", "!") && wordPrefix.isNotEmpty() && autoCorrectAtBreak(c)) {   // "dont?" → "don't?"
                    if (c != ",") updateAutoShift(lastContext ?: "")
                    return
                }
                val ch = c[0]
                if (ch.isLetter() && ch.code < 128 && wordPrefix.length < 30) {
                    wordPrefix.append(ch)
                    val t = keyboard.lastTapPoint ?: (Float.NaN to Float.NaN)
                    keyboard.lastTapPoint = null
                    wordXs.add(t.first); wordYs.add(t.second)
                    if (keyboard.layer == KeyboardView.Layer.LETTERS && keyboard.shift != KeyboardView.Shift.OFF) wordCaps++
                } else clearWord()
                var s = c
                if (keyboard.layer == KeyboardView.Layer.LETTERS && keyboard.shift != KeyboardView.Shift.OFF) s = c.uppercase()
                type(s)
                if (keyboard.shift == KeyboardView.Shift.ON) keyboard.shift = KeyboardView.Shift.OFF
                if (keyboard.layer != KeyboardView.Layer.LETTERS && keyboard.layer != KeyboardView.Layer.NUMPAD && c == "'") keyboard.layer = KeyboardView.Layer.LETTERS
            }
            KeyKind.Space -> {
                if (!autoCorrectAtBreak()) spaceKey()
                clearWord()
            }
            KeyKind.Return -> {
                clearWord()
                // like space: a new line starts on ABC (Tony), with its capital
                if (keyboard.layer == KeyboardView.Layer.NUMBERS || keyboard.layer == KeyboardView.Layer.SYMBOLS) keyboard.layer = KeyboardView.Layer.LETTERS
                if (hasEnterAction) {
                    // the word ends first, as on iOS ("server" was searched for as "sẻver"); Enter never fixes it (D62)
                    if (!isPasswordField) { driver.follow(lastContext ?: ""); val e = driver.typeCharacter("\n", now); apply(Edit(e.deleteCount, e.text.removeSuffix("\n"), e.languageChanged)) }
                    driver.resetContext(); learnEmails(); ic?.performEditorAction(imeOptions and EditorInfo.IME_MASK_ACTION)
                } else type("\n")
            }
            KeyKind.Backspace -> pressDelete()
            KeyKind.Shift -> {
                val t = now
                keyboard.shift = if (keyboard.shift == KeyboardView.Shift.LOCKED) KeyboardView.Shift.OFF
                    else if (t - lastShiftTap < 0.35) KeyboardView.Shift.LOCKED
                    else if (keyboard.shift == KeyboardView.Shift.ON) KeyboardView.Shift.OFF else KeyboardView.Shift.ON
                lastShiftTap = t
            }
            is KeyKind.Layer -> {
                keyboard.layer = kind.l
                if (kind.l == KeyboardView.Layer.LETTERS) updateAutoShift(lastContext ?: "")   // back on ABC after a new line or ". ": the capital shows
            }
            KeyKind.Language -> {
                lastCorrection = null; driver.manualSwitch(now); fieldLanguage = null; saveLanguage(); refresh()
            }
            KeyKind.Globe -> if (Build.VERSION.SDK_INT >= 28) switchToNextInputMethod(false) else keyboardGlobeHold()
            KeyKind.Emoji -> showEmoji()
            KeyKind.Clipboard -> showClipboard(ClipboardView.Tab.CLIPBOARD)
            KeyKind.Phrases -> showClipboard(ClipboardView.Tab.PHRASES)
            KeyKind.Paste -> freshClip?.let { pasteText(it.first); freshClip = null; updateRecentClip() }
            KeyKind.Tools -> {}   // the view shows the tools
        }
    }

    override fun keyboardGlobeHold() { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() }

    override fun keyboardInsertAlternate(text: String) {
        clearWord()
        for (ch in text) type(ch.toString())   // one character at a time (".vn"); unknown ones pass through and start a new word
        if (keyboard.shift == KeyboardView.Shift.ON) keyboard.shift = KeyboardView.Shift.OFF
    }

    /** A line move happened in this cursor drag: arrow keys move the cursor until the finger lifts. The app reports
     *  where an arrow key put the cursor late, so a position we set from our own count could start from an old spot. */
    private var cursorByKeys = false

    override fun keyboardMoveCursor(by: Int): Boolean {
        if (cursorByKeys) return arrowKeys(if (by < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT, abs(by))
        val c = ic ?: return false
        val pos = if (cursorPos >= 0) cursorPos else (appCursor(c) ?: return false)
        // stop at the end: the app ignores a cursor past it, and the way back would start with dead steps
        val np = if (by > 0) pos + (c.getTextAfterCursor(by, 0)?.length ?: by) else maxOf(0, pos + by)
        c.setSelection(np, np); cursorPos = np; selLength = 0
        return np != pos
    }

    /** Up or down a line with the arrow keys: only the app knows where its lines wrap. */
    override fun keyboardMoveCursorLine(by: Int): Boolean {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT || inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0) return false   // one line: nowhere to go
        if (!cursorByKeys) {
            // Compose text fields keep the column of their last ↑ ↓ until a ← or → key, even after typing or our own
            // cursor moves: the first line move of a drag would start from that old column. ← → (→ ← at the start)
            // first. Sent as a pair: the app may not have moved for the first key when we ask it about the second
            cursorByKeys = true
            val c = ic ?: return false
            val atStart = c.getTextBeforeCursor(1, 0).isNullOrEmpty()
            if (!atStart || !c.getTextAfterCursor(1, 0).isNullOrEmpty()) {
                sendDownUpKeyEvents(if (atStart) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
                sendDownUpKeyEvents(if (atStart) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)
                cursorPos = -1; selLength = 0; recentPositions.clear()
            }
        }
        return arrowKeys(if (by < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, abs(by))
    }

    /** Presses an arrow key n times. Not at the start (← ↑) or end (→ ↓) of the text: the app doesn't use the key
     *  there and moves the focus to another field instead. On the first (last) line, ↑ (↓) goes to the start (end).
     *  Whether it pressed one. */
    private fun arrowKeys(code: Int, n: Int): Boolean {
        val c = ic ?: return false
        val back = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP
        var pressed = false
        for (i in 1..n) {
            val past = if (back) c.getTextBeforeCursor(1, 0) else c.getTextAfterCursor(1, 0)
            if (past.isNullOrEmpty()) break
            sendDownUpKeyEvents(code)
            pressed = true
            // only the app knows where the cursor is now: onUpdateSelection tells, and no earlier position is ours
            cursorPos = -1; selLength = 0; recentPositions.clear()
        }
        return pressed
    }

    /** The cursor's position, asked of the app. */
    private fun appCursor(c: InputConnection): Int? {
        if (Build.VERSION.SDK_INT >= 31) c.getSurroundingText(0, 0, 0)?.let { if (it.offset >= 0) return it.offset + it.selectionStart }
        return c.getTextBeforeCursor(4000, 0)?.length
    }

    override fun keyboardCursorModeEnded() {
        cursorByKeys = false
        if (cursorPos < 0) ic?.let { cursorPos = appCursor(it) ?: -1 }   // after arrow keys, if the app's report hasn't come
        driver.resetContext()
        clearWord()
        lastCorrection = null; keepWord = null; deleteUndo = null
        readContext()
        updateAutoShift(lastContext ?: "")
    }

    private fun spaceKey() {
        // double space: ". " like the system keyboard
        val before = lastContext ?: ""
        if (doubleSpacePeriod && !isPasswordField && now - lastSpace < 0.6 && before.endsWith(" ") && before.length >= 2 && before[before.length - 2].let { it.isLetterOrDigit() }) {
            val c = ic
            c?.beginBatchEdit(); c?.deleteSurroundingText(1, 0); c?.commitText(". ", 1); c?.endBatchEdit()
            driver.resetContext()
            lastSpace = 0.0
            afterEdit(1, ". ")
            return
        }
        type(" ")
        lastSpace = now
        if (keyboard.layer == KeyboardView.Layer.NUMBERS || keyboard.layer == KeyboardView.Layer.SYMBOLS) {   // space on 123 goes back to ABC: with the capital after ". " (Tony: "this. build")
            keyboard.layer = KeyboardView.Layer.LETTERS
            updateAutoShift(lastContext ?: "")
        }
    }

    private fun type(s: String) {
        if (isPasswordField) { apply(Edit(0, s, false)); return }   // the engine never sees a password
        driver.follow(lastContext ?: "")
        val e = driver.typeCharacter(s, now)
        apply(e)
        handler.removeCallbacks(typingStopped)
        if (driver.readsSentence && s[0].isLetter()) handler.postDelayed(typingStopped, 500)
    }

    /** No key for half a second: the word being typed is decided now, since a message's last word gets no space. Only
     *  while the app still has it: it may be sent already, with the news on its way (onUpdateSelection). */
    private val typingStopped = Runnable {
        val word = shownWord
        if (selLength != 0 || word.isEmpty() || ic?.getTextBeforeCursor(word.length, 0)?.toString() != word) return@Runnable
        driver.follow(lastContext ?: "")
        val e = driver.pause()
        if (!e.isEmpty) apply(e)
    }
    /** One press of Delete until the finger lifts. `full`: the text before the cursor that the slide and Undo bring back.
     *  `onlyLetter`: nothing went yet but the letter that the press took. */
    private class DeleteHold(var full: String, var onlyLetter: Boolean) {
        var tookWords = false
        // the slide: the cursor and the text before it when it began, and where each step lands in that text and in `full`
        var slides = false; var cursor = 0; var base = ""; var left = emptyList<Int>(); var right = emptyList<Int>(); var words = 0
    }
    private var deleteHold: DeleteHold? = null
    /** What the last held Delete took, while the text is still as it left it: before, after. */
    private var deleteUndo: Pair<String, String>? = null
    /** Where our own highlight ended: the app reports it after the slide too, and it is no selection of the user's. */
    private var highlightEnd = -1

    private fun pressDelete() {
        deleteHold = null
        val before = lastContext ?: ""
        if (selLength != 0) {
            val selected = if (selLength <= 20_000) ic?.getSelectedText(0)?.toString() ?: "" else ""   // more may not fit through Android's binder
            deleteSelection()
            deleteHold = DeleteHold(before + selected, onlyLetter = false)
            return
        }
        if (!undoCorrection()) backspace()
        val after = lastContext ?: ""
        // the press may have undone a fix instead: the text it put back is what the hold starts from
        deleteHold = if (before.startsWith(after)) DeleteHold(before, onlyLetter = true) else DeleteHold(after, onlyLetter = false)
    }

    override fun keyboardDeleteRepeat(word: Boolean): Boolean {
        if (emojiView?.searching == true) { val had = emojiQuery.isNotEmpty(); emojiSearchKey(KeyKind.Backspace); return had }
        if (deleteSelection()) return true
        val h = deleteHold
        if (lastContext.isNullOrEmpty()) { readContext(); h?.full = (lastContext ?: "") + (h?.full ?: "") }   // a long text: we knew its end only
        h?.onlyLetter = false
        val before = lastContext ?: ""
        if (!word) { driver.dropUndo(); backspace() }
        else if (before.isNotEmpty()) { putBefore(before.dropLast(HeldDelete.lastWord(before, isWebField))); h?.tookWords = true }
        return before.isNotEmpty() || inputType == InputType.TYPE_NULL   // a terminal doesn't tell its text
    }
    override fun keyboardDeletesWords() = !isPasswordField && emojiView?.searching != true && !lastContext.isNullOrEmpty()
    override fun keyboardAtLineStart() = emojiView?.searching != true && lastContext?.endsWith('\n') == true

    override fun keyboardDeleteSlideBegan(): Pair<Int, Int>? {
        val h = deleteHold ?: return null
        val c = ic ?: return null
        if (isPasswordField || emojiView?.searching == true || h.full.isEmpty()) return null
        if (cursorPos < 0) cursorPos = appCursor(c) ?: return null
        if (h.onlyLetter) putBefore(h.full)   // whole words go from here on: back at the start, nothing is gone
        h.slides = true; h.cursor = cursorPos; h.base = lastContext ?: ""
        h.left = HeldDelete.stops(h.base, isWebField)
        h.right = (HeldDelete.stops(h.full, isWebField) + h.full.length).filter { it > h.base.length }.sorted()
        return h.left.size to h.right.size
    }

    override fun keyboardDeleteSlide(words: Int) {
        val h = deleteHold ?: return
        val c = ic ?: return
        if (h.words > 0 && words <= 0) { c.setSelection(h.cursor, h.cursor); recentPositions.add(h.cursor) }
        if (words < 0 || h.words < 0) putBefore(if (words < 0) h.full.take(h.right[-words - 1]) else h.base)
        if (words > 0) { highlightEnd = h.cursor; c.setSelection(h.cursor - (h.base.length - h.left[words - 1]), h.cursor) }
        h.words = words
    }

    override fun keyboardDeleteEnded(lifted: Boolean) {
        val h = deleteHold ?: return
        deleteHold = null
        if (h.words > 0) ic?.let { c ->
            val marked = h.base.substring(h.left[h.words - 1])
            cursorPos = h.cursor; lastContext = h.base; selLength = 0
            if (lifted && c.getSelectedText(0)?.toString() == marked) {
                c.commitText("", 1); driver.resetContext(); clearWord(); afterEdit(marked.length, "")
            } else {
                c.setSelection(h.cursor, h.cursor)
                // an app that can't highlight: still only the words we meant
                if (lifted && c.getTextBeforeCursor(marked.length, 0)?.toString() == marked) putBefore(h.base.dropLast(marked.length))
            }
        }
        val left = lastContext ?: ""
        if ((h.slides || h.tookWords) && left.length < h.full.length) { deleteUndo = h.full to left; scheduleSuggestions() }
    }

    /** Makes this the text before the cursor, sending the app only what changes. */
    private fun putBefore(text: String) {
        val now = lastContext ?: ""
        val same = now.commonPrefixWith(text).length
        val c = ic
        c?.beginBatchEdit()
        if (same < now.length) c?.deleteSurroundingText(now.length - same, 0)
        if (same < text.length) c?.commitText(text.substring(same), 1)
        c?.endBatchEdit()
        driver.resetContext(); clearWord(); afterEdit(now.length - same, text.substring(same))
    }

    /** Delete with text selected removes the selection, like the system keyboard (deleteSurroundingText skips it). */
    private fun deleteSelection(): Boolean {
        if (selLength == 0) return false
        ic?.commitText("", 1); driver.resetContext(); clearWord(); afterEdit(0, "")
        return true
    }
    private fun backspace() {
        handler.removeCallbacks(typingStopped)
        val before = lastContext ?: ""
        if (before.isNotEmpty() && wordPrefix.isEmpty() && !before.last().isLetterOrDigit()) {   // emoji, symbols: delete one grapheme, not one code unit
            val n = HeldDelete.lastGrapheme(before)
            if (n > 1) { ic?.deleteSurroundingText(n, 0); driver.resetContext(); afterEdit(n, ""); return }
        }
        if (!isPasswordField) driver.follow(before)
        val e = driver.backspace(now)
        if (wordPrefix.isNotEmpty() && !e.undone) {   // every delete shortens the word, a held Delete too ("isnt", held back to "i", + t is "it")
            wordPrefix.setLength(wordPrefix.length - 1); wordXs.removeAt(wordXs.size - 1); wordYs.removeAt(wordYs.size - 1)
            wordCaps = minOf(wordCaps, wordPrefix.length)
        }
        apply(e)
    }

    private fun apply(e: Edit) {
        // Send only what changes: "toi" + s comes back as delete "oi", insert "ói"; the "o" is kept.
        var deletes = e.deleteCount
        var insert = e.text
        val before = lastContext
        if (deletes > 0 && before != null && before.length >= deletes) {
            val old = before.takeLast(deletes)
            var same = 0
            while (same < old.length && same < insert.length && old[same] == insert[same]) same++
            deletes -= same
            insert = insert.substring(same)
        }
        val c = ic
        c?.beginBatchEdit()
        if (deletes > 0) c?.deleteSurroundingText(deletes, 0)
        if (insert.isNotEmpty()) c?.commitText(insert, 1)
        c?.endBatchEdit()
        Diag.edits += deletes + (if (insert.isEmpty()) 0 else 1)
        if (e.languageChanged) { saveLanguage(); refresh() }
        afterEdit(deletes, insert)
    }

    private fun afterEdit(deleted: Int, inserted: String) {
        selLength = 0   // our edit replaced any selection; onUpdateSelection may not have come yet
        var c = lastContext ?: ""
        c = c.dropLast(minOf(deleted, c.length)) + inserted
        if (c.length > 4000) c = c.takeLast(2000)
        lastContext = c
        if (cursorPos >= 0) { cursorPos = maxOf(0, cursorPos - deleted) + inserted.length; recentPositions.add(cursorPos); if (recentPositions.size > 12) recentPositions.removeAt(0) }
        updateAutoShift(c)
        scheduleSuggestions()
        if (Diag.on) {
            val end = SystemClock.uptimeMillis()
            val hold = maxOf(0L, Diag.touchUp - Diag.touchStart).toDouble(); val work = maxOf(0L, end - Diag.touchUp).toDouble()
            keyboard.diagnostics = "finger down ${Diag.time(hold)} · lift→text ${Diag.time(work)} · read ${Diag.time(Diag.readMs)}\nvibrations ${Diag.haptics} · touches ${Diag.touches} · edits ${Diag.edits}"
            KBLog.add("key=${Diag.lastKind} hold=${Diag.time(hold)} work=${Diag.time(work)} read=${Diag.time(Diag.readMs)} vib=${Diag.haptics} late=${Diag.late} delay=${Diag.time(Diag.delayMs)} touches=${Diag.touches} edits=${Diag.edits} suggest=${Diag.time(Diag.suggestMs)} lang=${driver.language}")
            Diag.haptics = 0; Diag.touches = 0; Diag.edits = 0; Diag.late = 0; Diag.suggestMs = 0.0; Diag.delayMs = 0.0; Diag.readMs = 0.0
        }
    }

    // MARK: suggestions and auto-correct

    private fun clearWord() {
        wordPrefix.setLength(0); wordXs.clear(); wordYs.clear(); wordCaps = 0
        candidates = emptyList(); willCorrect = false; pendingFix = null
        if (::keyboard.isInitialized) keyboard.suggestions = emptyList()
    }

    /** The word before the cursor as it shows in the field (after Telex: "tôi" for "tooi"). */
    private val shownWord: String get() { val c = lastContext ?: ""; var i = c.length; while (i > 0 && c[i - 1].isLetter()) i--; return c.substring(i) }
    /** The text before the word being typed. */
    private val beforeWord: String get() { val c = lastContext ?: ""; return c.dropLast(shownWord.length) }

    /** English mode, a word under way (TapModel, D65): the next letter's chances after the word's letters so far (all of
     *  them, as shown: also those typed before the keyboard opened) and the words before; one reading per keystroke.
     *  compute false (a touch): only what was read between keys. */
    private var oddsKey: String? = null; private var oddsCache: DoubleArray? = null
    private fun englishLetterOdds(compute: Boolean = true): DoubleArray? {
        val word = shownWord
        if (driver.language != 0 || emojiView?.searching == true || word.isEmpty() || !word.all { it.code < 128 } || !SuggestLM.readyEN || SuggestLM.shared.isEmpty) return null
        val key = beforeWord + "\u0001" + word
        if (oddsKey == key) return oddsCache
        if (!compute) return null
        oddsReads++
        val o = SuggestLM.shared.nextLetters(word.lowercase(), beforeWord)
        oddsKey = key; oddsCache = o
        return o
    }

    /** Vietnamese mode, a word under way (TapModel, D66): the next Telex key's chances after the keys typed so far and
     *  the words before; one reading per keystroke. */
    private var viOddsKey: String? = null; private var viOddsCache: DoubleArray? = null
    private fun vietnameseKeyOdds(compute: Boolean = true): DoubleArray? {
        if (driver.language != 1 || emojiView?.searching == true || wordPrefix.isEmpty() || !SuggestLM.readyVI || SuggestLM.vietnamese.isEmpty) return null
        val key = beforeWord + "\u0001" + wordPrefix
        if (viOddsKey == key) return viOddsCache
        if (!compute) return null
        oddsReads++
        val o = SuggestLM.vietnamese.nextKeys(wordPrefix.toString(), beforeWord, toneNow = VI_TONE_NOW)
        viOddsKey = key; viOddsCache = o
        return o
    }
    private var oddsReads = 0   // how often the next letter's chances were worked out (never at a touch)

    /** A touch between the bottom letters and the space bar: space when the word so far is a word (either language) and
     *  none goes on with `letter`. Not for Telex's x and z in Vietnamese mode (tones). */
    private fun wordEnds(letter: String): Boolean {
        // the whole word: in English mode as shown (also letters typed before the keyboard opened), in Vietnamese mode its Telex keys
        val w = (if (driver.language == 0) shownWord else wordPrefix.toString()).lowercase()
        if (emojiView?.searching == true || w.length < 2 || !w.all { it.code < 128 && it.isLetter() } || (driver.language == 1 && (letter == "x" || letter == "z"))) return false
        val en = SuggestLM.readyEN && !SuggestLM.shared.isEmpty
        if (!(Driver.isWord(false, w) || Driver.isWord(true, w) || (en && SuggestLM.shared.id(w) != null))) return false
        val next = w + letter.lowercase()
        val goesOn = Driver.completions(next, false, 1).isNotEmpty() || Driver.completions(next, true, 1).isNotEmpty() || (en && SuggestLM.shared.startsWord(next))
        return !goesOn
    }

    /** Capitalised like the typed word ("Teh" → "The"). */
    private fun cased(s: String) = if (shownWord.firstOrNull()?.isUpperCase() == true) s.substring(0, 1).uppercase() + s.substring(1) else s

    /** The strip is worked out after the key's text has gone to the app, so it never delays typing; keys typed faster
     *  than that skip the in-between words. */
    private var suggestionsDirty = false
    private fun scheduleSuggestions() {
        if (suggestionsDirty) return
        suggestionsDirty = true
        handler.post { updateSuggestionsIfNeeded() }
    }
    private fun updateSuggestionsIfNeeded() {
        if (!suggestionsDirty || !::keyboard.isInitialized) return
        val t0 = SystemClock.elapsedRealtimeNanos()
        updateSuggestions()
        if (!isPasswordField) { englishLetterOdds(); vietnameseKeyOdds() }   // read now, between keys, for the next touch (TapModel); never a password
        Diag.suggestMs = maxOf(Diag.suggestMs, (SystemClock.elapsedRealtimeNanos() - t0) / 1e6)
    }

    /** The quick phrase whose shortcut the keys of this word spell (before Telex, so the language never matters).
     *  Never in a password field. Only when the word on screen is these keys (Telex only shortens them): after a cursor
     *  move into an old word, the insert would delete more than was typed. */
    private fun phraseForWord(): Phrase? {
        if (isPasswordField || selLength != 0 || wordPrefix.length < 2 || shownWord.length > wordPrefix.length) return null
        return PhraseBook.get(this).match(wordPrefix.toString().lowercase())
    }

    /** The phrase for the strip: the exact shortcut first, else one the text before the cursor names or starts
     *  (PhraseBook.find). Never in a password field or over a selection. */
    private fun phraseMatch(): PhraseBook.Match? {
        if (isPasswordField || selLength != 0) return null
        phraseForWord()?.let { return PhraseBook.Match(it, shownWord.length) }
        return PhraseBook.get(this).find(lastContext ?: "")
    }

    /** The strip with a phrase: what Space puts in (the highlighted fix, or the typed word) and the phrase, which is
     *  long, so two cells; the phrase alone when no word is being typed. */
    private fun showPhrase(m: PhraseBook.Match) {
        val fix = pendingFix
        val first = if (willCorrect && fix != null) Suggestion(fix.first, highlighted = true) else if (shownWord.isNotEmpty()) Suggestion(shownWord, quoted = true) else null
        keyboard.suggestions = listOfNotNull(first, Suggestion(m.phrase.text, kind = Suggestion.Kind.PHRASE))
    }

    /** The strip for the word being typed. `correctionOnly`: just decide what space would put in (willCorrect,
     *  pendingFix), for a word ended before its strip came: the strip itself is about to give way to next words. */
    private fun updateSuggestions(correctionOnly: Boolean = false) {
        suggestionsDirty = false
        deleteUndo?.let { (full, left) ->
            if (lastContext != left) deleteUndo = null
            else if (!correctionOnly) {
                candidates = emptyList(); willCorrect = false; pendingFix = null
                keyboard.suggestions = listOf(Suggestion(full.substring(full.commonPrefixWith(left).length), kind = Suggestion.Kind.UNDO), Suggestion("×", kind = Suggestion.Kind.CLOSE))
                return
            }
        }
        if (!correctionOnly) emailSuggestions()?.let { candidates = emptyList(); willCorrect = false; pendingFix = null; keyboard.suggestions = it; return }
        val stripOn = suggestionsOn || autoCorrectOn
        val match = if (correctionOnly) null else phraseMatch()
        if (match == null && mathAllowed && (wordPrefix.isEmpty() || wordPrefix.toString().lowercase() !in textReplacements)) {
            val answer = QuickMath.find(lastContext ?: "", rates)
            if (answer != null) {
                candidates = emptyList(); willCorrect = false; pendingFix = null
                if (!correctionOnly) keyboard.suggestions = listOf(Suggestion(answer.text, answer = answer))
                return
            }
        }
        // no word under way (after a space, after digits): nothing for Space to fix, the phrase before next words
        if (match != null && wordPrefix.isEmpty()) { candidates = emptyList(); willCorrect = false; pendingFix = null; showPhrase(match); return }
        if (stripOn && correctsHere && !correctionOnly && showNextWords()) return
        if (!stripOn || !correctsHere || wordPrefix.isEmpty() || shownWord.isEmpty()) {
            if (match != null) { candidates = emptyList(); willCorrect = false; pendingFix = null; showPhrase(match); return }
            if (candidates.isNotEmpty() || keyboard.suggestions.isNotEmpty()) { candidates = emptyList(); willCorrect = false; pendingFix = null; keyboard.suggestions = emptyList() }
            return
        }
        val typed = wordPrefix.toString().lowercase()
        val vi = driver.language == 1
        val rects = keyboard.keyRects
        if (rects.isEmpty) return
        val touched = wordXs.none { it.isNaN() }   // keys typed without a touch (tests): key centres only
        candidates = Driver.candidates(typed, if (touched) wordXs.toFloatArray() else null, if (touched) wordYs.toFloatArray() else null, vi, rects, 6)
        // never auto-correct acronyms / names typed with capitals inside, or a word put back by backspace
        willCorrect = autoCorrectOn && wordCaps < 2 && keepWord != typed && wordPrefix.length >= 3 && Driver.shouldCorrect(typed, candidates)
        pendingFix = if (willCorrect) candidates.firstOrNull()?.let { cased(it.text) to it.vietnamese } else null
        // English: ways to finish the word, ranked by the words before it (SuggestLM). In Vietnamese mode too, for
        // letters that can't be Vietnamese ("peop", "resi"; not "the", which can)
        val lm = if (SuggestLM.readyEN && !SuggestLM.shared.isEmpty && isEnglish(typed, driver.language == 0)) SuggestLM.shared else null
        // letters that start English words aren't a typo: "resi" goes on to resident, not to "res"
        val fixNow = pendingFix
        if (willCorrect && lm != null && fixNow != null && lm.prefersFinishing(typed, fixNow.first, beforeWord)) { willCorrect = false; pendingFix = null }
        // English slips onto neighbouring keys, read back with the words before: fixes the engine's one-key edits miss
        // ("rhonk" → think) or that the sentence makes clear (D63)
        if (autoCorrectOn && lm != null && touched && wordCaps < 2 && keepWord != typed && typed.length >= (if (SLIP_STRICT) 3 else 2)) {
            slipFix(lm, typed, beforeWord, rects)?.let { pendingFix = cased(it) to false; willCorrect = true }
        }
        // "dont" → "don't" from the keys typed (in Vietnamese mode "thats" shows as "thát" until the end of the word);
        // a common Vietnamese word in Vietnamese mode stays ("im")
        val shownNow = shownWord
        val typedCased = if (wordCaps == wordPrefix.length && wordPrefix.length > 1) typed.uppercase()
            else if (shownNow.firstOrNull()?.isUpperCase() == true) typed.substring(0, 1).uppercase() + typed.substring(1) else typed
        if (autoCorrectOn && keepWord != typed) Contractions.fix(typedCased)?.let { c ->
            if (driver.language == 0 || Driver.wordScore(true, typed) < 10) { pendingFix = c to false; willCorrect = true }
        }
        if (autoCorrectOn && keepWord != typed) textReplacements[typed]?.let { r ->   // the user's own shortcuts win
            pendingFix = r to (driver.language == 1); willCorrect = true
        }
        // a phrase's shortcut is never auto-corrected ("dchi" + Space was "Chi "): Space keeps it as typed
        if (phraseForWord() != null) { willCorrect = false; pendingFix = null }
        if (correctionOnly) return
        // a name or text match leaves Space as it was: the fix it puts in shows in the first cell
        if (match != null) { showPhrase(match); return }
        // Vietnamese: the engine's ways to finish the keys (Telex-aware), its Vietnamese ones re-ranked by the words
        // before them (SuggestLM.vietnamese)
        val viLM = if (vi && lm == null && SuggestLM.readyVI && !SuggestLM.vietnamese.isEmpty) SuggestLM.vietnamese else null
        var comp = if (suggestionsOn) Driver.completions(typed, vi, if (viLM == null) 6 else 10) else emptyList()
        if (viLM != null && comp.size > 1) {
            val p = viLM.probabilities(comp.map { if (it.vietnamese) it.text else "" }, beforeWord)
            // Vietnamese words the model knows by its probability, then the rest as the engine had them
            comp = comp.indices.sortedWith { a, b ->
                val pa = if (comp[a].vietnamese) p[a] else -1.0; val pb = if (comp[b].vietnamese) p[b] else -1.0
                if (pa != pb) pb.compareTo(pa) else a.compareTo(b)
            }.map { comp[it] }
        }
        val shown = shownWord
        val cells = arrayListOf(Suggestion(shown, quoted = true))
        val seen = hashSetOf(shown.lowercase())
        fun add(c: Candidate) {
            val t = cased(c.text)
            if (cells.size >= 3 || t.lowercase() in seen) return
            seen.add(t.lowercase()); cells.add(Suggestion(t))
        }
        pendingFix?.let { fix -> if (willCorrect && fix.first != shown && cells.drop(1).none { it.text == fix.first }) { seen.add(fix.first.lowercase()); cells.add(Suggestion(fix.first, highlighted = true)) } }   // "i" → "I" shows too
        if (suggestionsOn && lm != null) {
            // the system keyboard's way: while the letters start a word, ways to finish it come first
            val finishes = ArrayList(lm.completions(typed, beforeWord, 3))
            // a whole word with little to finish it: its possessive, as the system keyboard offers ("darkness's")
            if (finishes.size < 2 && lm.id(typed) != null && !typed.endsWith("'s")) finishes.add("$typed's")
            for (f in finishes) {
                if (cells.size >= 3) break
                val t = cased(f)
                if (t.lowercase() in seen) continue   // already shown (the highlighted fix, say)
                seen.add(t.lowercase()); cells.add(Suggestion(t))
            }
        }
        if (suggestionsOn) {
            // a typed word that isn't a word: fixes first; otherwise ways to finish it
            val isWord = candidates.any { it.letters == typed }
            val fixes = candidates.filter { it.score > -9 }
            for (c in if (isWord) comp + fixes else fixes + comp) add(c)
        }
        if (cells.size == 1) cells[0] = cells[0].copy(quoted = false)
        keyboard.suggestions = if (!suggestionsOn && !willCorrect) emptyList() else cells
    }

    /** Next words, after a word and a space at a plain cursor (with text selected, a tap would replace it). True when it
     *  filled the strip. */
    private fun showNextWords(): Boolean {
        val before = lastContext ?: return false
        if (!suggestionsOn || selLength != 0 || wordPrefix.isNotEmpty() || !before.endsWith(" ")) return false
        keyboard.suggestions = nextWords(before).map { Suggestion(it, kind = Suggestion.Kind.NEXT) }
        return true
    }

    /** The next words: English after an English word (in Vietnamese mode: one that can't be Vietnamese), else
     *  Vietnamese from the Vietnamese model in Vietnamese mode, else the next-word table. */
    private fun nextWords(before: String): List<String> {
        val last = NextWords.lastWords(before).lastOrNull() ?: ""
        var out: List<String> = if (SuggestLM.readyEN && !SuggestLM.shared.isEmpty && (driver.language == 0 || (isEnglish(last, false) && SuggestLM.shared.id(last) != null)))
            SuggestLM.shared.nextWords(before, 3) else emptyList()
        if (out.isEmpty() && driver.language == 1 && SuggestLM.readyVI && !SuggestLM.vietnamese.isEmpty) out = SuggestLM.vietnamese.nextWords(before, 3)
        if (out.isEmpty() && SuggestLM.readyTable) out = NextWords.shared.predict(before)   // the table is a model file too: paged in once the keyboard is up
        if (keyboard.shift == KeyboardView.Shift.ON) out = out.map { it.substring(0, 1).uppercase() + it.substring(1) }   // a sentence start
        return out.take(3)
    }

    private fun insertNextWord(w: String) {
        val text = "$w "
        ic?.commitText(text, 1)
        driver.resetContext()
        clearWord()
        lastSpace = now
        afterEdit(0, text)
        matchText()
    }

    /** The word the taps of `typed` were most likely meant to spell, when that is clearly not `typed` itself (D63): its
     *  closeness to the taps plus its likelihood after `before` beats the typed letters' by a margin (more when the typed
     *  letters are a word themselves). Never for shorthand the engine keeps, nor letters that spell Vietnamese. */
    private fun slipFix(lm: SuggestLM, typed: String, before: String, keys: KeyRects): String? {
        if (SLIP_STRICT) {   // Decision 26's limits: never a real word (either language), a Vietnamese spelling or under 3 letters
            if (Driver.keepTyped(typed) || Driver.isWord(false, typed) || Driver.isWord(true, typed) || lm.id(typed) != null) return null
        } else if (if (driver.language == 0) Driver.keepWord(typed) else Driver.keepTyped(typed)) return null
        val reads = lm.readTaps(wordXs.toFloatArray(), wordYs.toFloatArray(), keys, before)
        val best = reads.firstOrNull() ?: return null
        if (best.word.lowercase() == typed) return null
        val typedIsWord = lm.id(typed) != null
        val typedScore = reads.firstOrNull { it.word.lowercase() == typed }?.score
            ?: if (typedIsWord) ln(max(lm.probabilities(listOf(typed), before)[0], 1e-12)) else -40.0   // its own keys: closeness ~0
        if (best.score - typedScore <= (if (typedIsWord) SLIP_MARGIN_WORD else SLIP_MARGIN)) return null
        // letters on their way to a likelier word ("peop" → people) aren't a slip for a word of their length ("prop")
        return if (lm.prefersFinishing(typed, best.word, before)) null else best.word
    }

    /** Space after a word: put in the correction (like the system keyboard). Returns true when it typed the space itself. */
    private fun autoCorrectAtBreak(end: String = " "): Boolean {
        if (suggestionsDirty) updateSuggestions(correctionOnly = true)   // typed faster than the strip: decide on the whole word now
        if (!willCorrect) return false
        val fix = pendingFix ?: return false
        replaceWord(fix.first, fix.second, recordUndo = true, end = end)
        return true
    }

    private fun replaceWord(word: String, vietnamese: Boolean, recordUndo: Boolean, end: String = " ") {
        val old = shownWord
        val insert = word + end
        val c = ic
        c?.beginBatchEdit(); if (old.isNotEmpty()) c?.deleteSurroundingText(old.length, 0); c?.commitText(insert, 1); c?.endBatchEdit()
        Diag.edits += old.length + 1
        driver.resetContext()
        if (!driver.readsSentence && (driver.language == 1) != vietnamese && driver.autoSwitch) { driver.language = if (vietnamese) 1 else 0; saveLanguage(); refresh() }
        lastCorrection = if (recordUndo) old to insert else null
        lastSpace = if (end == " ") now else 0.0
        clearWord()
        afterEdit(old.length, insert)
        matchText()
    }

    /** Backspace right after an auto-correct puts the typed word back (and keeps it this time). */
    private fun undoCorrection(): Boolean {
        val c = lastCorrection
        if (c == null || (lastContext ?: "").endsWith(c.second).not()) { lastCorrection = null; return false }
        lastCorrection = null
        val conn = ic
        conn?.beginBatchEdit(); conn?.deleteSurroundingText(c.second.length, 0); conn?.commitText(c.first, 1); conn?.endBatchEdit()
        driver.resetContext()
        keepWord = c.first.lowercase()
        clearWord()
        afterEdit(c.second.length, c.first)
        return true
    }

    private val mathAllowed get() = quickMath && correctsHere && !isPrivate && selLength == 0 &&
        !keyboard.autofillShown && emojiView?.searching != true

    /** A tap can race a cursor move, an app edit or the half-second Telex correction. */
    private fun acceptAnswer(answer: MathAnswer) {
        if (!mathAllowed) return
        val c = ic ?: return
        val before = c.getTextBeforeCursor(QuickMath.LIMIT + 1, 0)?.toString() ?: return
        if (!c.getSelectedText(0).isNullOrEmpty() || before != lastContext?.takeLast(QuickMath.LIMIT + 1) ||
            QuickMath.find(before, rates) != answer) {
            keyboard.suggestions = emptyList()
            return
        }
        handler.removeCallbacks(typingStopped)
        driver.resetContext(); clearWord()
        apply(Edit(answer.replace.length, answer.text, false))
        lastCorrection = answer.replace to answer.text
    }

    override fun keyboardPickSuggestion(index: Int) {
        val cells = keyboard.suggestions
        val cell = cells.getOrNull(index) ?: return
        cell.answer?.let { acceptAnswer(it); return }
        if (cell.kind == Suggestion.Kind.UNDO) { deleteUndo?.let { (full, left) -> deleteUndo = null; if (lastContext == left) putBefore(full) }; return }
        if (cell.kind == Suggestion.Kind.CLOSE) { deleteUndo = null; scheduleSuggestions(); return }
        if (cell.kind == Suggestion.Kind.NEXT) { insertNextWord(cell.text); return }
        if (cell.kind == Suggestion.Kind.EMAIL) { insertEmail(cell.text); return }
        if (cell.kind == Suggestion.Kind.PHRASE) { phraseMatch()?.let { insertPhrase(it.phrase, typed = (lastContext ?: "").takeLast(it.replace), undo = true) }; return }
        lastCorrection = null
        if (cell.quoted || cell.text == shownWord) {
            // keep what was typed: a space, and don't correct it
            keepWord = wordPrefix.toString().lowercase()
            willCorrect = false
            spaceKey(); clearWord()
            return
        }
        val c = candidates.firstOrNull { cased(it.text) == cell.text }
        var vi = driver.language == 1
        if (c != null) vi = c.vietnamese
        else Driver.completions(wordPrefix.toString().lowercase(), driver.language == 1, 6).firstOrNull { cased(it.text) == cell.text }?.let { vi = it.vietnamese }
        replaceWord(cell.text, vi, recordUndo = false)
    }

    private fun saveLanguage() { Settings.prefs(this).edit().putInt(Settings.LANGUAGE, driver.sentenceLanguage).apply(); saveAppLanguage() }

    /** iOS turns smart dashes off for web, email and password fields; Android has no field flag, so the same rule. */
    private val smartDashesHere: Boolean get() = correctsHere

    /** Punctuation typed right after a space goes back onto the word: "this ." → "this.", "hello "" → "hello"".
     *  Quotes and brackets only when they close one that is open in this paragraph. Not : or ; (Tony): they start
     *  emoticons, "haha :)" must not become "haha:)", and "Hello : " stays as typed. */
    private fun snapsBack(c: String): Boolean {
        if (c.length != 1 || c[0] !in ".,?!)\"") return false
        val before = lastContext ?: return false
        if (!before.endsWith(" ") || before.length < 2) return false
        val p = before[before.length - 2]
        if (p == ' ' || p == '\n') return false
        val para = before.substringAfterLast('\n')
        if (c == ")") return para.count { it == '(' } > para.count { it == ')' }
        if (c == "\"") return para.count { it == '"' } % 2 == 1
        return true
    }

    /** Capital letter at the start of a sentence, like the system keyboard. */
    private fun updateAutoShift(before: String) {
        if (keyboard.layer != KeyboardView.Layer.LETTERS || keyboard.shift == KeyboardView.Shift.LOCKED) return
        val capAll = inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0
        val capWords = inputType and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0
        val capSentences = inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0
        if (!autoCapitalize || !(capAll || capWords || capSentences)) { if (keyboard.shift == KeyboardView.Shift.ON) keyboard.shift = KeyboardView.Shift.OFF; return }
        val trimmed = before.replace(" ", "")
        var start = before.isEmpty() || before.endsWith("\n")
        // a sentence ends at . ? ! … , also with closing quotes or brackets after it: go." Then, (wow.) Next
        val core = trimmed.trimEnd('"', '”', '’', '\'', ')', ']')
        if (!start && before.endsWith(" ") && core.isNotEmpty()) start = core.last() in ".?!…"
        if (capAll) { keyboard.shift = KeyboardView.Shift.ON; return }
        if (capWords && (before.isEmpty() || before.endsWith(" "))) start = true
        keyboard.shift = if (start) KeyboardView.Shift.ON else KeyboardView.Shift.OFF
    }

    private companion object {
        /** Whether typed letters go to the English model: always in English mode; in Vietnamese mode when they can't spell
         *  Vietnamese (Telex keys included: "tooi" can, "peop" can't). */
        fun isEnglish(letters: String, inEnglishMode: Boolean): Boolean {
            if (inEnglishMode) return true
            if (letters.isEmpty() || !letters.all { it.code < 128 && it.isLetter() }) return false
            return !Driver.isVietnameseSpelling(letters.lowercase())
        }
        const val VI_TONE_NOW = 0.03   // how often a pending tone comes before the word's last letters (D66)
        const val SLIP_MARGIN = 3.0; const val SLIP_MARGIN_WORD = 4.0
        /** Decision 26's limits for slips too (iOS: the relaxed English mode was TestFlight 58 only, Tony's call). */
        const val SLIP_STRICT = true
    }

    // MARK: emoji keyboard

    /** Browsing the emoji (not searching): the grid is taller than the letters, like the system emoji keyboard. */
    private val browsingEmoji get() = emojiView.let { it != null && it.visibility == View.VISIBLE && !it.searching }
    /** The letters' height (the top bar is always there), plus the extra. */
    private fun emojiHeightPx() = ((KeyboardView.keyboardHeight(compact) + EmojiKeyboardView.extraHeight(resources)) * resources.displayMetrics.density).toInt()

    private fun showEmoji() {
        handler.removeCallbacks(typingStopped)   // the word goes on after the panel, as in showClipboard
        val ev = emojiView ?: EmojiKeyboardView(this).also { v ->
            v.listener = this
            root.addView(v, insidePanel(heightPx()))
            emojiView = v
        }
        ev.colors = keyboard.colors; ev.feedback = keyboard.feedback
        ev.load()
        browseEmoji()
    }

    private fun browseEmoji() {
        val ev = emojiView ?: return
        KeyboardView.searchTop = null
        endEmojiSearchKeys()
        applyHeight()
        keyboard.visibility = View.INVISIBLE
        ev.visibility = View.VISIBLE
        syncAutofill()
        ev.layoutParams = insidePanel(emojiHeightPx())
        ev.setSearching(false)
    }

    override fun emojiClose() {
        KeyboardView.searchTop = null
        endEmojiSearchKeys()
        emojiView?.run { visibility = View.GONE; setSearching(false) }   // or the next field's keys would go to the search
        applyHeight()
        keyboard.visibility = View.VISIBLE
        keyboard.layer = KeyboardView.Layer.LETTERS
        updateAutoShift(lastContext ?: "")
        scheduleSuggestions()   // the strip as it was
        syncAutofill()
    }

    /** ‹ left of the search field: out of the search, or back to the letters. */
    override fun emojiBack() { if (emojiView?.searching == true) browseEmoji() else emojiClose() }

    override fun emojiStartSearch() {
        val ev = emojiView ?: return
        clearWord(); driver.resetContext()   // the keys spell the search now
        KeyboardView.searchTop = EmojiKeyboardView.SEARCH_HEIGHT
        keyboard.fieldType = KeyboardView.Field.DEFAULT   // the search uses plain letters, whatever the app's field is (no @ or / key, not a number pad)
        keyboard.returnIsDone = true                       // Return is a checkmark: done searching
        applyHeight()
        keyboard.visibility = View.VISIBLE
        keyboard.layer = KeyboardView.Layer.LETTERS
        keyboard.shift = KeyboardView.Shift.OFF
        ev.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (EmojiKeyboardView.SEARCH_HEIGHT * resources.displayMetrics.density).toInt())   // over the keys: the whole width
        ev.bringToFront()
        ev.setSearching(true)
        emojiQuery = ""
        updateEmojiQuery()
    }

    /** Back to the app's own keys: its field layout and Return key. */
    private fun endEmojiSearchKeys() {
        keyboard.returnIsDone = false
        keyboard.fieldType = fieldKind
    }

    override fun emojiInsert(text: String) {
        ic?.commitText(text, 1)
        driver.resetContext()
        clearWord()
        afterEdit(0, text)
    }

    override fun emojiDelete() {
        if (deleteSelection()) return
        val before = lastContext ?: ""
        val n = if (before.isEmpty()) 1 else HeldDelete.lastGrapheme(before)
        ic?.deleteSurroundingText(n, 0)
        driver.resetContext()
        clearWord()
        afterEdit(n, "")
    }

    /** Keys while searching go to the query, not the app. Returns false for keys that work as usual. */
    private fun emojiSearchKey(kind: KeyKind): Boolean {
        when (kind) {
            is KeyKind.Char -> emojiQuery += kind.c.lowercase()
            KeyKind.Space -> if (emojiQuery.isNotEmpty() && !emojiQuery.endsWith(" ")) emojiQuery += " "
            KeyKind.Backspace -> if (emojiQuery.isNotEmpty()) emojiQuery = emojiQuery.dropLast(1)
            KeyKind.Return, KeyKind.Emoji -> { browseEmoji(); return true }
            else -> return false
        }
        if (keyboard.shift == KeyboardView.Shift.ON) keyboard.shift = KeyboardView.Shift.OFF
        updateEmojiQuery()
        return true
    }

    /** The query reads as Telex in Vietnamese mode ("nguwaj" shows "ngựa"); search uses the raw keys too. Nothing typed
     *  yet: the frequently used ones, never an empty row (Tony). */
    private fun updateEmojiQuery() {
        val ev = emojiView ?: return
        val vi = driver.language == 1
        val shown = if (vi) Telex.convert(emojiQuery) else emojiQuery
        val index = EmojiIndex.get(this)
        val found = if (emojiQuery.trim().isEmpty()) EmojiUsage.frequent(PrefsStore(Settings.prefs(this)), 24).mapNotNull { index.byChar[it] }
            else index.search(emojiQuery, 80)
        ev.setQuery(shown, found)
    }
}

/** The keyboard window's background: the rim to the screen's edges (under the navigation bar too), and the rounded
 *  panel the keys sit on, above the navigation bar. Its corners are concentric with the keys. */
internal class KeyboardSurface(private val keyboard: KeyboardView) : android.graphics.drawable.Drawable() {
    var rim = 0; var panel = 0; var bottomInset = 0
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val r = android.graphics.RectF()

    override fun draw(c: android.graphics.Canvas) {
        val d = keyboard.resources.displayMetrics.density; val p = KeyboardView.panelInset * d; val b = bounds
        paint.color = rim; c.drawRect(b, paint)
        r.set(b.left + p, b.top + p, b.right - p, b.bottom - bottomInset - p)
        val radius = (KeyboardView.KEY_R + KeyboardView.keyMargin - KeyboardView.panelInset) * d
        paint.color = panel; c.drawRoundRect(r, radius, radius, paint)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
