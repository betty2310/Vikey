package app.vikey.ime

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import app.vikey.R
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** What a key does. */
sealed class KeyKind {
    data class Char(val c: String) : KeyKind()     // inserts this (letters stored lowercase; a longer string types every character)
    object Shift : KeyKind(); object Backspace : KeyKind(); object Space : KeyKind(); object Return : KeyKind()
    object Globe : KeyKind(); object Language : KeyKind(); object Emoji : KeyKind()
    object Clipboard : KeyKind()   // opens the clipboard history
    object Phrases : KeyKind()     // opens the quick phrases (the same panel, its other tab)
    object Paste : KeyKind()       // the chip with the newest copy
    object Tools : KeyKind()       // the button at the bar's right end: the tools in place of the words, and back
    data class Layer(val l: KeyboardView.Layer) : KeyKind()
}

/** One cell of the suggestion strip: a word for the one being typed, or a next word after a space. */
data class Suggestion(val text: String, val quoted: Boolean = false, val highlighted: Boolean = false, val kind: Kind = Kind.WORD, val answer: MathAnswer? = null) {
    enum class Kind { WORD, NEXT, EMAIL, PHRASE, UNDO, CLOSE }   // EMAIL: a saved address (EmailBook), held to forget it; PHRASE: a quick phrase whose shortcut was typed; UNDO: what a held Delete took; CLOSE: the x at that chip's end
}

/**
 * The iOS 26.5 system keyboard, measured on iOS (iPhone 17 Pro 402 pt, Pro Max 440 pt) and copied in dp: key 43 tall
 * (45 on Pro Max-size phones), rows 54 apart (56), 6 gaps, the side margin and the gaps fixed, the function keys
 * growing with the width, a 44 strip on top for tools or suggestions. One canvas, handling its own
 * touches, so fast typing between keys never gets lost. Port of iOS/Keyboard/KeyboardView.swift.
 */
class KeyboardView(ctx: Context) : View(ctx) {
    enum class Layer { LETTERS, NUMBERS, SYMBOLS, NUMPAD }   // NUMPAD: number, phone and decimal fields
    enum class Shift { OFF, ON, LOCKED }
    /** The text field's kind, like iOS's UIKeyboardType: email and web fields get @ and . keys, number fields a pad. */
    enum class Field { DEFAULT, EMAIL, URL, NUMBER_PAD, PHONE_PAD, DECIMAL_PAD, NUMBERS_PUNCTUATION }

    interface Listener {
        fun keyboardDidTap(kind: KeyKind)
        fun keyboardInsertAlternate(text: String)
        // Delete held (HeldDelete): the press itself came as a tap
        /** Takes one more letter or word. False when nothing is left. */
        fun keyboardDeleteRepeat(word: Boolean): Boolean
        /** Whether whole words can go here (not in a password). */
        fun keyboardDeletesWords(): Boolean
        fun keyboardAtLineStart(): Boolean
        /** The finger slides from here on: how many words it can pick to the left, and bring back to the right. null: no slide here. */
        fun keyboardDeleteSlideBegan(): Pair<Int, Int>?
        /** Highlights this many words, or, below 0, brings words back. */
        fun keyboardDeleteSlide(words: Int)
        /** The finger lifted: the highlighted words go. Not lifted (the touch was cancelled): they stay. */
        fun keyboardDeleteEnded(lifted: Boolean)
        /** Whether the cursor moved (it stops at the text's start and end). */
        fun keyboardMoveCursor(by: Int): Boolean
        fun keyboardMoveCursorLine(by: Int): Boolean   // by < 0: up
        fun keyboardCursorModeEnded()
        fun keyboardPickSuggestion(index: Int)
        fun keyboardGlobeHold()
        fun keyboardHoldSuggestion(index: Int)
        /** The tools came in place of the login chips, or went away again. */
        fun keyboardLoginsChanged()
    }

    var listener: Listener? = null
    var layer: Layer = Layer.LETTERS
        set(v) { if (field != v) { field = v; rebuild() } }
    var shift: Shift = Shift.OFF
        set(v) { if (field != v) { field = v; invalidate() } }
    var colors = KeyboardColors.of(ctx, false)
        set(v) { if (field != v) { field = v; invalidate() } }
    val dark get() = colors.dark
    var showsGlobe = false
        set(v) { if (field != v) { field = v; rebuild() } }
    var fieldType = Field.DEFAULT
        set(v) { if (field != v) { field = v; rebuild() } }
    /** The decimal pad's separator. */
    var decimalSeparator = "."
    /** The number pad keeps a Return key (a column on the right) when the field has an action: Android apps don't add
     *  a Done bar above the pad the way iOS apps do. */
    var numpadReturn = false
        set(v) { if (field != v) { field = v; if (layer == Layer.NUMPAD) rebuild() } }
    /** Emoji search: Return is a checkmark ("done searching"), like the system keyboard (Tony). */
    var returnIsDone = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val languageChange = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 300
        interpolator = android.view.animation.OvershootInterpolator(1.3f)   // the strokes swing a little past and settle
        addUpdateListener { invalidate() }
    }
    var languageShort = "VI"
        set(v) {
            if (field == v) return
            field = v
            if (animates) languageChange.start() else languageChange.cancel()
            invalidate()
        }
    /** Off while the keyboard comes up (the saved language and the first words are set, not switched to), on once it's shown. */
    var animates = false
    /** What Return does in this field: a new line, or its action (search, send…). An icon, as the key is too narrow for a word. */
    var returnIcon = R.drawable.ic_return
        set(v) { if (field != v) { field = v; invalidate() } }
    var returnIsBlue = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var diagnostics: String? = null
        set(v) { field = v; invalidate() }
    var suggestions: List<Suggestion> = emptyList()
        set(v) { if (field != v) { cancelBar(); field = v; if (v.isNotEmpty()) strip = v; layoutBar(); invalidate() } }
    /** The last words there were: they are still drawn while they fade out. */
    private var strip: List<Suggestion> = emptyList()
    /** The letters typed so far in the current word and the mode, for the fat-finger model. */
    var wordContext: (() -> Pair<String, Boolean>?)? = null   // null: no fat-finger guessing (password fields)
    /** A word under way: the chances of the next letter (a…z, then the word ending here), from the sentence
     *  (SuggestLM.nextLetters / nextKeys), and whether they are Vietnamese. Touches then go by TapModel. */
    var letterOdds: (() -> Pair<DoubleArray, Boolean>?)? = null
    /** Whether the word so far is finished and no word goes on with this letter (a touch just above the space bar
     *  then types space). */
    var wordEnds: ((String) -> Boolean)? = null
    /** Where the last typed key was touched (dp); taken (set to null) by the controller. */
    var lastTapPoint: Pair<Float, Float>? = null
    var keyRects = KeyRects(ByteArray(0), FloatArray(0)); private set
    val feedback = KeyHaptics(ctx)
    /** The newest copy while it is fresh: a chip in the top bar pastes it, as on Gboard. */
    var recentClip: String? = null
        set(v) { if (field != v) { field = v; rebuild() } }
    /** The button at the bar's right end was tapped: the tools show in place of the words, until the next tap on it or
     *  the next key. */
    private var toolsForced = false
        set(v) { if (field != v) { field = v; if (autofillShown) listener?.keyboardLoginsChanged() } }
    /** Until when (uptime) the top bar takes no touch: its button, a panel's back button or the x just put something else
     *  there, and the second tap of a double tap must not switch the language or the keyboard, or type a word. */
    private var barSettles = 0L
    private fun settleBar() { barSettles = SystemClock.uptimeMillis() + ViewConfiguration.getDoubleTapTimeout() }
    override fun setVisibility(v: Int) {
        if (v == VISIBLE && visibility != VISIBLE) { settleBar(); barJumps = true }   // back from a panel: the words are there at once
        super.setVisibility(v)
    }

    companion object {
        const val BAR_H = 44f
        /** What sits in the top bar (dp): chips, the highlight behind a pressed icon, and the panels' headers, which take the
         *  bar's place. They have the keys' corners; the icons have no shape of their own (betty2310). */
        const val ITEM_H = 36f
        val itemTop get() = keyMargin + 1
        /** An icon's key and the highlight behind it when pressed, about as wide as Shift (dp). */
        const val TOOL_W = 44f
        /** The x that closes the Undo chip: a full touch target, the rest of the chip is Undo. */
        const val CLOSE_W = 48f
        /** Experimental (Settings.FLOATING_PANEL, off by default): the keys sit on a rounded panel 8 dp inside the
         *  window's edges, with a darker rim around it, like Raycast's keyboard (betty2310). VikeyIME draws both
         *  (KeyboardSurface) under the keys and the panels. */
        var panelOn = false
        /** The panel's inset from the window's edges (dp); 0 without the panel. */
        val panelInset get() = if (panelOn) 8f else 0f
        /** The keys' and the top bar's margin from the window's edges: 6.67 as measured on iOS, or the panel's inset
         *  and 4.67 inside it (dp). */
        val keyMargin get() = if (panelOn) panelInset + 4.67f else 6.67f
        /** The panel's extra room on top, and at the bottom, over the iOS measurements (dp). */
        private val moreTop get() = keyMargin - 6.67f
        private val moreBottom get() = if (panelOn) keyMargin - 3f else 0f
        /** The keys' corner radius (dp). */
        const val KEY_R = 8.5f
        var tapModelOn = true   // tests: off measures the engine's pick alone
        /** Emoji search: the search field and a row of results take the top instead of the strip (dp). */
        var searchTop: Float? = null
        /** The phone's width in portrait (dp): Pro Max-size phones (428 dp and up) get taller keys, as on iOS. */
        var portraitWidth = 400f
        val tallKeys get() = portraitWidth >= 428
        fun diagH(compact: Boolean) = if (Diag.on) (if (compact) 30f else 40f) else 0f
        data class Metrics(val top: Float, val keyH: Float, val pitch: Float, val bottom: Float)
        fun metrics(compact: Boolean): Metrics {
            val keyH = if (tallKeys) 45f else 43f; val pitch = if (tallKeys) 56f else 54f
            // the panel takes more room on top and at the bottom, so the keys keep 4.67 from its edges
            searchTop?.let { t -> return if (compact) Metrics(t, 34f, 40f, 4f + moreBottom) else Metrics(t, keyH, pitch, 3f + moreBottom) }
            // the top bar holds suggestions or tools
            val extra = diagH(compact) + BAR_H
            if (compact) return Metrics(8f + moreTop + extra, 34f, 40f, 4f + moreBottom)
            // Pro Max: rows 51.33 below the keyboard's top edge, 2.67 higher than with a 3 bottom (measured on iOS 26.5)
            if (tallKeys) return Metrics(11f + moreTop + extra - 3.67f, keyH, pitch, 5.67f + moreBottom)
            return Metrics(11f + moreTop + extra - 3f, keyH, pitch, 3f + moreBottom)
        }
        /** Keyboard height in dp. */
        fun keyboardHeight(compact: Boolean): Float { val m = metrics(compact); return m.top + 3 * m.pitch + m.keyH + m.bottom }

        val alternateTable: Map<String, List<String>> = mapOf(
            "a" to listOf("a", "ă", "â", "á", "à", "ả", "ã", "ạ"), "e" to listOf("e", "ê", "é", "è", "ẻ", "ẽ", "ẹ"),
            "o" to listOf("o", "ô", "ơ", "ó", "ò", "ỏ", "õ", "ọ"), "u" to listOf("u", "ư", "ú", "ù", "ủ", "ũ", "ụ"),
            "i" to listOf("i", "í", "ì", "ỉ", "ĩ", "ị"), "y" to listOf("y", "ý", "ỳ", "ỷ", "ỹ", "ỵ"), "d" to listOf("d", "đ"),
            "." to listOf(".", "?", "!", "…"), "," to listOf(",", ".", ";", ":"), "-" to listOf("-", "–", "—", "•"), "'" to listOf("'", "’", "‘", "`"), "\"" to listOf("\"", "“", "”", "„", "«", "»"),
            "!" to listOf("!", "¡"), "?" to listOf("?", "¿"), "$" to listOf("$", "₫", "€", "£", "¥", "₩", "¢"), "0" to listOf("0", "°"), "&" to listOf("&", "§"),
            "/" to listOf("/", "\\"), "%" to listOf("%", "‰"),
        )
    }

    /** A value on its way from where it was when the bar last changed to where it belongs. What [fades] goes in the first
     *  half and comes a little later, so that words and tools hardly show over each other. */
    private class Glide(val fades: Boolean = false) {
        var from = 0f; var to = 0f
        fun at(t: Float) = from + (to - from) * (if (!fades) t else if (to < from) min(1f, 2 * t) else max(0f, (t - 0.2f) / 0.8f))
    }
    private class Key(val kind: KeyKind) {
        val frame = RectF(); var pressed = false
        val x = Glide(); val alpha = Glide(fades = true)   // in the top bar: where it is drawn (its centre, px) and how solid
    }
    private var keys: List<Key> = emptyList()
    private val letterKeys = HashMap<Char, Key>()
    private val d = resources.displayMetrics.density
    private val compact get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && resources.configuration.smallestScreenWidthDp < 600
    private val compactWidth get() = resources.configuration.screenWidthDp < 600
    /** Emoji search replaces the strip. The number pad uses the full height. */
    private val barVisible get() = searchTop == null && layer != Layer.NUMPAD
    private fun isTool(k: KeyKind) = k == KeyKind.Clipboard || k == KeyKind.Phrases || k == KeyKind.Emoji || k == KeyKind.Globe || k == KeyKind.Paste
    private fun inBar(k: KeyKind) = isTool(k) || k == KeyKind.Tools || (k == KeyKind.Language && barVisible)
    /** A password manager's logins (Android's inline autofill) fill the top bar: VikeyIME lays their
     *  chips over it, so the bar draws nothing there and takes no touches. */
    var autofillShown = false
        set(v) { if (field != v) { field = v; layoutBar(); invalidate() } }
    /** Whether the login chips are in the bar now, not the tools. */
    val loginsShown get() = autofillShown && !toolsForced
    /** The button: there are words or logins to switch to and from. */
    private val switchShown get() = barVisible && (autofillShown || suggestions.isNotEmpty())
    private val toolsShown get() = barVisible && (!switchShown || toolsForced)
    private val wordsShown get() = switchShown && !toolsForced && !autofillShown
    private fun hidden(k: Key) = (isTool(k.kind) && !toolsShown) || (k.kind == KeyKind.Tools && !switchShown)

    // touches
    private var pointerId = -1                 // the touch that owns the current key
    private var touchKey: Key? = null
    private var touchStartX = 0f; private var touchStartY = 0f
    private var slideFromLayer = false
    private val handler = Handler(Looper.getMainLooper())
    private var hold: Runnable? = null
    private var deleting = false               // Delete is down
    private var deleteDown = 0L; private var lettersRepeated = 0; private var wordsRepeated = 0
    private var linePaused = false             // the hold waits at the start of a line
    private var wordSlide: WordSlide? = null; private var slideRefused = false
    private var edgeWay = 0; private var edgeX = 0f   // the edge the finger is at (1 left, -1 right), and how far into it it got
    private var cursorMode = false
    private var cursorAnchorX = 0f; private var cursorAnchorY = 0f
    private var cursorDirX = 0f; private var cursorDirY = 0f   // the finger's recent direction
    // popup + alternates
    private var popupKey: Key? = null
    private var alternatesFor: Key? = null
    private var alternates: List<String> = emptyList()
    private var alternateIndex = 0
    private val alternatesRect = RectF()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tmp = RectF()
    private val inkBounds = android.graphics.Rect()
    private val clearMode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
    private val cutMode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val icons = HashMap<Int, Drawable>()
    private val toolIcon = (19 * d * 1.2f).toInt()   // the top bar icons' box (px)
    private var lastX = 0f; private var lastY = 0f

    init { rebuild() }

    private fun icon(id: Int): Drawable = icons.getOrPut(id) { ContextCompat.getDrawable(context, id)!!.mutate() }

    // MARK: layout

    private fun rowKinds(): List<List<KeyKind>> {
        fun chars(s: String) = s.map { KeyKind.Char(it.toString()) as KeyKind }
        val left = when {
            layer == Layer.LETTERS && fieldType == Field.EMAIL -> "@"
            layer == Layer.LETTERS && fieldType == Field.URL -> "/"
            else -> ","
        }
        val bottom = listOfNotNull(
            if (layer == Layer.LETTERS) KeyKind.Layer(Layer.NUMBERS) else KeyKind.Layer(Layer.LETTERS),
            if (searchTop != null) KeyKind.Language else null, KeyKind.Char(left), KeyKind.Space,   // emoji search has no top bar
            KeyKind.Char("."), KeyKind.Return,
        )
        return when (layer) {
            Layer.NUMPAD -> {
                val left: KeyKind? = when (fieldType) { Field.DECIMAL_PAD -> KeyKind.Char(decimalSeparator); Field.PHONE_PAD -> KeyKind.Char("+"); else -> null }
                listOf(chars("123") + (if (numpadReturn) listOf(KeyKind.Return) else emptyList()), chars("456"), chars("789"), listOfNotNull(left) + listOf(KeyKind.Char("0"), KeyKind.Backspace))
            }
            Layer.LETTERS -> listOf(chars("qwertyuiop"), chars("asdfghjkl"), listOf(KeyKind.Shift) + chars("zxcvbnm") + listOf(KeyKind.Backspace), bottom)
            Layer.NUMBERS -> listOf(chars("1234567890"), chars("-/:;()$&@\""), listOf<KeyKind>(KeyKind.Layer(Layer.SYMBOLS)) + chars(".,?!'") + listOf(KeyKind.Backspace), bottom)
            Layer.SYMBOLS -> listOf(chars("[]{}#%^*+="), chars("_\\|~<>€£¥•"), listOf<KeyKind>(KeyKind.Layer(Layer.NUMBERS)) + chars(".,?!'") + listOf(KeyKind.Backspace), bottom)
        }
    }

    /** The top bar's keys: the language, always in the left corner; the tools (a chip with the newest copy, clipboard,
     *  phrases, emoji, globe); and, while there are words, the button that switches between them and the tools. */
    private fun topKinds(): List<KeyKind> = if (!barVisible) emptyList() else
        listOfNotNull(KeyKind.Language, if (recentClip != null) KeyKind.Paste else null, KeyKind.Clipboard, KeyKind.Phrases, KeyKind.Emoji,
            if (showsGlobe) KeyKind.Globe else null, KeyKind.Tools)

    private fun rebuild() {
        keys = (rowKinds().flatten() + topKinds()).map { Key(it) }
        touchKey = null; popupKey = null; alternatesFor = null
        layoutKeys()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { layoutKeys() }
    /** The rows depend on the emoji search (searchTop) too. */
    fun relayout() = rebuild()

    /** Positions in dp, like the iOS points they were measured in. */
    private fun layoutKeys() {
        if (width <= 0) return
        val W = width / d
        val m = metrics(compact)
        // measured on the iOS 26.5 system keyboard at 402 and 440 pt: the side margin and the gaps don't scale, the
        // letter keys take the rest; function keys grow with the width
        val s = W / 402
        val side = keyMargin; val gap = 6f
        val key = (W - 2 * side - 9 * gap) / 10
        fun lerp(at402: Float, at440: Float) = at402 + (W - 402) * (at440 - at402) / 38
        val rows = rowKinds()
        val frames = ArrayList<RectF>()
        val dh = diagH(compact)
        if (layer == Layer.NUMPAD) {   // 3 × 4, the whole height, like the system number pad
            val g = 6 * s; val top = if (panelOn) keyMargin else 8f; val bottomPad = if (panelOn) keyMargin else 4f
            val n = if (numpadReturn) 4 else 3
            val kw = (W - 2 * side - (n - 1) * g) / n; val kh = (height / d - top - bottomPad - 3 * g) / 4
            for ((r, row) in rows.withIndex()) {
                val cols = if (row.size == 2) listOf(1, 2) else listOf(0, 1, 2)   // number pad: no key bottom left
                for ((i, kind) in row.withIndex()) {
                    if (kind == KeyKind.Return) { val x = side + 3 * (kw + g); frames.add(RectF(x, top, x + kw, top + 4 * kh + 3 * g)); continue }   // the whole height
                    val x = side + cols[i] * (kw + g); val y = top + r * (kh + g); frames.add(RectF(x, y, x + kw, y + kh))
                }
            }
        } else for ((r, row) in rows.withIndex()) {
            val y = m.top + r * m.pitch
            fun rect(x: Float, w: Float) = RectF(x, y, x + w, y + m.keyH)
            when (r) {
                0 -> for (i in row.indices) frames.add(rect(side + i * (key + gap), key))
                1 -> if (row.size == 9) { val x0 = side + (key + gap) / 2; for (i in 0 until 9) frames.add(rect(x0 + i * (key + gap), key)) }
                     else for (i in row.indices) frames.add(rect(side + i * (key + gap), key))
                2 -> {
                    val fn = lerp(45.5f, 50.17f)   // shift and delete
                    frames.add(rect(side, fn))
                    val inner = row.size - 2
                    if (inner == 7) { val x0 = side + (key + gap) * 1.5f; for (i in 0 until 7) frames.add(rect(x0 + i * (key + gap), key)) }
                    else {   // 5 wide punctuation keys between the function keys
                        val left = side + fn + gap * 2.5f; val right = W - side - fn - gap * 2.5f
                        val w = (right - left - (inner - 1) * gap) / inner
                        for (i in 0 until inner) frames.add(rect(left + i * (w + gap), w))
                    }
                    frames.add(rect(W - side - fn, fn))
                }
                else -> {
                    // 123 and Return share one width, a letter and a half with its gaps, a little wider than Shift and
                    // delete; the comma and the point have a letter's. So the space bar is centred (betty2310), except
                    // in emoji search, where VI/EN sits beside 123.
                    val fn = lerp(45.5f, 50.17f); val wide = 1.5f * (key + gap)
                    val language = row[1] == KeyKind.Language
                    val comma = side + wide + gap + (if (language) fn + gap else 0f)
                    val space = comma + key + gap
                    val end = W - side - wide
                    frames.add(rect(side, wide))
                    if (language) frames.add(rect(side + wide + gap, fn))
                    frames.add(rect(comma, key))
                    val point = end - gap - key
                    frames.add(rect(space, point - gap - space))
                    frames.add(rect(point, key))
                    frames.add(rect(end, wide))
                }
            }
        }
        layoutBar()
        barJumps = true   // new keys or a new width: nothing to move from
        letterKeys.clear()
        val letters = ArrayList<Byte>(); val rects = ArrayList<Float>()
        for ((i, k) in keys.withIndex()) {
            if (i >= frames.size) break
            val f = frames[i]
            k.frame.set(f.left * d, f.top * d, f.right * d, f.bottom * d)
            val kind = k.kind
            if (layer == Layer.LETTERS && kind is KeyKind.Char && kind.c.length == 1 && kind.c[0].isLetter() && kind.c[0].code < 128) {
                letters.add(kind.c[0].code.toByte())
                rects.addAll(listOf(f.left, f.top, f.width(), f.height()))
                letterKeys[kind.c[0]] = k
            }
        }
        keyRects = KeyRects(letters.toByteArray(), rects.toFloatArray())
        tapKeys = keys.map { k -> k.kind to RectF(k.frame.left / d, k.frame.top / d, k.frame.right / d, k.frame.bottom / d) }
    }
    private var tapKeys: List<Pair<KeyKind, RectF>> = emptyList()

    /** The top bar: the first and last icon sit at the letters' edges and the others at even steps between them. The paste
     *  chip is two steps wide. With words to go back to, the button that does it is the last icon. */
    private fun layoutBar() {
        if (width <= 0 || !barVisible) return
        val W = width / d; val side = keyMargin; val gap = 6f; val y = diagH(compact) + itemTop
        fun Key.place(left: Float, right: Float) = frame.set(left * d, y * d, right * d, (y + ITEM_H) * d)
        val first = side + TOOL_W / 2; val last = W - first
        val chip = side + TOOL_W + gap
        val icons = keys.count { isTool(it.kind) && it.kind != KeyKind.Paste } + (if (switchShown) 1 else 0)
        val step = if (recentClip == null) (last - first) / icons else (W - side - TOOL_W - gap - chip) / (icons + 1)
        var x = last - (icons - 1) * step
        for (k in keys) when {
            k.kind == KeyKind.Language -> k.place(first - TOOL_W / 2, first + TOOL_W / 2)
            k.kind == KeyKind.Tools -> k.place(last - TOOL_W / 2, last + TOOL_W / 2)
            k.kind == KeyKind.Paste -> k.place(chip, chip + 2 * step)
            isTool(k.kind) -> { k.place(x - TOOL_W / 2, x + TOOL_W / 2); x += step }
        }
    }

    // The switch between words and tools. The tools come out of the button and go back into it, while its arrow turns
    // over. A change in the middle goes on from what is on the screen.
    private val barChange = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 240
        interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        addUpdateListener { barTime = it.animatedValue as Float; invalidate() }
    }
    private var barTime = 1f
    private var barJumps = true
    private val wordsAlpha = Glide(fades = true); private val switchOpen = Glide()

    /** Starts the change when what the bar shows is no longer what it was last drawn with. */
    private fun followBar() {
        if (!barVisible) return
        val button = keys.first { it.kind == KeyKind.Tools }.frame.centerX()
        val now = ArrayList<Pair<Glide, Float>>()
        for (k in keys) if (inBar(k.kind)) {
            val gone = hidden(k)
            now.add(k.x to if (gone) button else k.frame.centerX()); now.add(k.alpha to if (gone) 0f else 1f)
        }
        now.add(wordsAlpha to if (wordsShown) 1f else 0f)
        now.add(switchOpen to if (switchShown && toolsForced) 1f else 0f)
        if (!barJumps && now.all { (g, to) -> g.to == to }) return
        val jump = barJumps || !animates || !ValueAnimator.areAnimatorsEnabled()
        val t = barTime
        for ((g, to) in now) { g.from = if (jump) to else g.at(t); g.to = to }
        barJumps = false
        if (jump) { barChange.cancel(); barTime = 1f } else { barTime = 0f; barChange.start() }
    }

    val sideInset get() = keyMargin * d
    /** The strip between the language and the button, for words or login chips (px). */
    private fun barRect(): RectF {
        val barY = diagH(compact) + itemTop + ITEM_H / 2 - (BAR_H - 4) / 2; val end = (keyMargin + TOOL_W + 4) * d
        return RectF(end, barY * d, width - end, (barY + BAR_H - 4) * d)
    }

    /** Where the autofill chips go: the top bar (px, in this view); null when the bar is not shown
     *  (number pad, emoji search). */
    fun autofillArea(): RectF? = if (barVisible) barRect() else null

    /** Tests (debug builds): every shown key's name and centre on the screen, in px. */
    fun keyMap(): String {
        val at = IntArray(2); getLocationOnScreen(at)
        return keys.filterNot { hidden(it) }.joinToString(";") { k ->
            val name = when (val kind = k.kind) { is KeyKind.Char -> kind.c; is KeyKind.Layer -> "layer"; else -> kind.javaClass.simpleName.lowercase() }
            "$name=${(at[0] + k.frame.centerX()).toInt()},${(at[1] + k.frame.centerY()).toInt()}"
        } + (if (!wordsShown) "" else { val b = barRect()
            (0 until minOf(columns, suggestions.size)).joinToString("") { ";cell$it=${(at[0] + (cellX(it) + cellX(it + 1)) / 2).toInt()},${(at[1] + b.centerY()).toInt()}" } })
    }

    // MARK: drawing

    /** What the keys sit on: the panel, or the darker rim around the floating panel. The same colour is drawn
     *  under the system navigation bar (VikeyIME draws edge to edge), so the keyboard and the bar below it are one surface. */
    val background get() = if (panelOn) colors.rim else panel
    /** One colour, darker than every key on it. */
    val panel get() = colors.panel
    /** The background is see-through over a blur of the app behind (VikeyIME turns it on where Android blurs behind
     *  windows: Android 12 and later, not in power saving), like Raycast's keyboard (betty2310). */
    var frosted = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** What the keyboard's window draws behind the keys and panels. */
    val surface get() = if (frosted) (background and 0xFFFFFF) or ((if (panelOn) 0x8C else if (dark) 0xB8 else 0xC2) shl 24) else background
    /** Over the rim: together they let less through on the panel (82%) than on the rim (55%). */
    val panelSurface get() = if (!panelOn) Color.TRANSPARENT else if (frosted) (panel and 0xFFFFFF) or (0x99 shl 24) else panel
    private val fg get() = colors.text

    override fun onDraw(c: Canvas) {
        val W = width.toFloat()
        followBar()
        if (barVisible) drawBar(c)
        diagnostics?.let { if (searchTop == null) {
            text.color = colors.secondary; text.typeface = Typeface.MONOSPACE; text.textSize = 11 * d
            val lines = it.split("\n")
            for ((i, l) in lines.withIndex()) c.drawText(l, W / 2, (12 + i * 14) * d, text)
        } }
        val r = KEY_R * d
        for (k in keys) {
            if (inBar(k.kind)) { drawTool(c, k); continue }
            var (bg, tint) = when {
                k.kind == KeyKind.Return && returnIsDone -> colors.done to colors.onFill
                k.kind == KeyKind.Return && returnIsBlue -> colors.fill to colors.onFill
                k.kind == KeyKind.Return -> colors.enter to colors.onEnter
                isFunction(k) -> colors.function to colors.onFunction
                else -> colors.key to fg
            }
            if (cursorMode) bg = colors.cursorKey
            if (k.pressed) bg = colors.pressed(bg, tint)
            drawKeyFill(c, k.frame, r, bg)
            drawLabel(c, k, tint)
        }
        popupKey?.let { drawPopup(c, it) }
        alternatesFor?.let { drawAlternates(c) }
    }

    /** One of the top bar's keys, on its way in or out: only an icon, but the newest copy is a chip. */
    private fun drawTool(c: Canvas, k: Key) {
        val a = k.alpha.at(barTime)
        if (a <= 0.01f) return
        val r = KEY_R * d; val save = c.save()
        c.translate(k.x.at(barTime) - k.frame.centerX(), 0f)
        if (a < 1) {
            val s = 0.6f + 0.4f * a; c.scale(s, s, k.frame.centerX(), k.frame.centerY())
            c.saveLayerAlpha(k.frame.left - 2 * d, k.frame.top - 2 * d, k.frame.right + 2 * d, k.frame.bottom + 3 * d, (255 * a).toInt())   // with the chip's shadow
        }
        if (k.kind == KeyKind.Paste) {
            drawKeyFill(c, k.frame, r, if (k.pressed) colors.pressed(colors.key, fg) else colors.key)
            drawLabel(c, k, fg)
        } else {
            if (k.pressed) { fill.color = colors.pressedTool; c.drawRoundRect(k.frame, r, r, fill) }
            drawLabel(c, k, colors.onTool)
        }
        c.restoreToCount(save)
    }

    /** The keys around the letters: shift, delete, 123, the language, and the comma or point beside the space bar. */
    private fun isFunction(k: Key) = when (k.kind) {
        KeyKind.Space -> false
        is KeyKind.Char -> layer != Layer.NUMPAD && besideSpace(k)
        else -> true
    }
    private fun besideSpace(k: Key) = k.frame.top >= (keys.firstOrNull { it.kind == KeyKind.Space }?.frame?.top ?: Float.MAX_VALUE)

    /** A key or chip: its fill over a soft shadow, and in dark mode a hairline of light along the top edge, so it
     *  stands a little off the panel without blur (the reference). */
    private fun drawKeyFill(c: Canvas, frame: RectF, rr: Float, bg: Int) {
        fill.color = bg
        fill.setShadowLayer(1.5f * d, 0f, d, if (dark) Color.argb(85, 0, 0, 0) else Color.argb(52, 0, 0, 0))
        c.drawRoundRect(frame, rr, rr, fill); fill.clearShadowLayer()
        if (!dark) return
        fill.color = Color.argb(20, 255, 255, 255); c.drawRoundRect(frame.left, frame.top - 0.5f * d, frame.right, frame.bottom - 0.5f * d, rr, rr, fill)
        fill.color = bg; c.drawRoundRect(frame, rr, rr, fill)
    }

    private fun label(kind: KeyKind): Pair<String?, Int?> = when (kind) {
        is KeyKind.Char -> (if (shift != Shift.OFF && layer == Layer.LETTERS && kind.c.length == 1) kind.c.uppercase() else kind.c) to null
        KeyKind.Shift -> null to (if (shift == Shift.LOCKED) R.drawable.ic_capslock else if (shift == Shift.ON) R.drawable.ic_shift_fill else R.drawable.ic_shift)
        KeyKind.Backspace -> null to R.drawable.ic_delete
        KeyKind.Space -> null to null
        KeyKind.Return -> null to (if (returnIsDone) R.drawable.ic_check else returnIcon)
        KeyKind.Globe -> null to R.drawable.ic_globe
        KeyKind.Emoji -> null to R.drawable.ic_emoji
        KeyKind.Language -> null to null   // drawLanguage draws it
        KeyKind.Clipboard -> null to R.drawable.ic_clipboard
        KeyKind.Phrases -> null to R.drawable.ic_phrases
        KeyKind.Tools -> null to null      // and drawSwitch this
        KeyKind.Paste -> (recentClip ?: "") to null
        is KeyKind.Layer -> (when (kind.l) { Layer.LETTERS -> "ABC"; Layer.NUMBERS, Layer.NUMPAD -> "123"; Layer.SYMBOLS -> "#+=" }) to null
    }

    /** A stroke of the two icons that move, [w] thick on each side of its line: a rounded bar, like the keys. A stroked
     *  path comes out jagged where the renderer has no smoothing for paths (the emulator's software GL). */
    private fun bar(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, w: Float) {
        c.save(); c.rotate(Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat(), x1, y1)
        c.drawRoundRect(x1 - w, y1 - w, x1 + hypot(x2 - x1, y2 - y1) + w, y1 + w, w, w, iconPaint)
        c.restore()
    }

    /** The language key, a letter on a rounded tile like Material's font_download: solid with the V cut out for
     *  Vietnamese, outlined around an E for English (Material's filled and outlined states). Drawn on the 24 × 24 grid of
     *  the other icons: the tile on Material's 18-unit square keyline, the lines 1.6 thick.
     *  [m0] runs from 0 (Vietnamese) to 1 (English). The tile opens into the outline first; then the V's arms swing into
     *  the E's spine and foot, and the top and middle bars grow out of the spine. */
    private fun drawLanguage(c: Canvas, cx: Float, cy: Float, m0: Float, color: Int) {
        fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
        val m = max(0f, (m0 - 0.12f) / 0.88f)
        val closed = 1 - (m0 / 0.3f).coerceIn(0f, 1f)
        val hole = if (closed == 1f) 0f else 7.4f - 1.6f * closed * closed   // never smaller than the letter: it would cut through its strokes
        val px = mix(12f, 9.3f, m); val py = 16.2f   // where the two arms meet
        val a = Math.toRadians(mix(-115.5f, -90f, m).toDouble()); val al = mix(9.3f, 8.4f, m)
        val b = Math.toRadians(mix(-64.5f, 0f, m).toDouble()); val bl = mix(9.3f, 5.6f, m)
        val ax = px + al * cos(a).toFloat(); val ay = py + al * sin(a).toFloat()
        val w = mix(0.9f, 0.8f, m)   // half a stroke; cut out of the solid tile it looks thinner
        val size = toolIcon; val left = cx.toInt() - size / 2f; val top = cy.toInt() - size / 2f   // on whole pixels, like the other icons
        val layer = c.saveLayer(left, top, left + size, top + size, null)
        c.translate(left, top); c.scale(size / 24f, size / 24f)
        val p = iconPaint
        p.color = color
        c.drawRoundRect(3f, 3f, 21f, 21f, 3.2f, 3.2f, p)
        if (hole > 0) { p.xfermode = clearMode; c.drawRoundRect(12 - hole, 12 - hole, 12 + hole, 12 + hole, 1.6f, 1.6f, p) }
        fun strokes() {
            bar(c, px, py, ax, ay, w); bar(c, px, py, px + bl * cos(b).toFloat(), py + bl * sin(b).toFloat(), w)
            bar(c, ax, ay, ax + 5.6f * m, ay, w)
            bar(c, (px + ax) / 2, (py + ay) / 2, (px + ax) / 2 + 4.6f * m, (py + ay) / 2, w)
        }
        if (closed > 0) { p.xfermode = cutMode; strokes() }   // cut out of what is left of the solid tile
        p.xfermode = null
        if (hole > 0) {   // and drawn inside the hole
            if (closed > 0) c.clipRect(12 - hole, 12 - hole, 12 + hole, 12 + hole)
            strokes()
        }
        c.restoreToCount(layer)
    }

    /** The button between words and tools: an arrow the way the tools come out of it, ‹, that turns over to › as [m] goes
     *  from 0 to 1, the way they go back. */
    private fun drawSwitch(c: Canvas, cx: Float, cy: Float, m: Float, color: Int) {
        val size = toolIcon
        c.save(); c.translate(cx.toInt() - size / 2f, cy.toInt() - size / 2f); c.scale(size / 24f, size / 24f)
        iconPaint.color = color
        val tip = 8.6f + 6.8f * m; val end = 24 - tip
        bar(c, tip, 12f, end, 5.2f, 0.95f); bar(c, tip, 12f, end, 18.8f, 0.95f)
        c.restore()
    }

    private fun drawLabel(c: Canvas, k: Key, tint: Int) {
        if (k.kind == KeyKind.Tools) return drawSwitch(c, k.frame.centerX(), k.frame.centerY(), switchOpen.at(barTime), tint)
        if (k.kind == KeyKind.Language) {
            val to = if (languageShort == "VI") 0f else 1f
            if (!languageChange.isRunning) return drawLanguage(c, k.frame.centerX(), k.frame.centerY(), to, tint)
            val time = (languageChange.currentPlayTime.toFloat() / languageChange.duration).coerceIn(0f, 1f)
            val glow = sin(Math.PI * time.pow(0.4f)).toFloat()   // the accent, strongest early, while the strokes swing
            return drawLanguage(c, k.frame.centerX(), k.frame.centerY(), 1 - to + (2 * to - 1) * languageChange.animatedFraction,
                androidx.core.graphics.ColorUtils.blendARGB(tint, colors.accent, glow))
        }
        var (t, ic) = label(k.kind)
        if (cursorMode && k.kind is KeyKind.Char) t = ""   // the system keyboard blanks the keys in cursor mode
        if (ic != null) {
            val dr = icon(ic)
            val sz = when {
                isTool(k.kind) -> toolIcon
                else -> (19 * d * 1.25f).toInt()
            }
            val cx = k.frame.centerX().toInt(); val cy = k.frame.centerY().toInt()
            dr.setBounds(cx - sz / 2, cy - sz / 2, cx + sz / 2, cy + sz / 2)
            dr.setTint(tint)
            dr.draw(c)
            return
        }
        if (t.isNullOrEmpty()) return
        text.color = tint
        when (val kind = k.kind) {
            is KeyKind.Char -> { text.typeface = Typeface.DEFAULT; text.textSize = (if (kind.c.length > 1) 16f else if (layer == Layer.NUMPAD) 26f else if (layer == Layer.LETTERS) 23f else 22f) * d }
            KeyKind.Paste -> {   // one line of the copy, shortened to the chip
                text.typeface = Typeface.DEFAULT; text.textSize = 14 * d; text.color = fg
                var line = t.replace(Regex("\\s+"), " ").trim()
                val maxW = k.frame.width() - 20 * d
                if (text.measureText(line) > maxW) { while (line.isNotEmpty() && text.measureText("$line…") > maxW) line = line.dropLast(1); line += "…" }
                t = line
            }
            else -> { text.typeface = Typeface.DEFAULT; text.textSize = 16 * d }
        }
        var y = k.frame.centerY() - (text.descent() + text.ascent()) / 2 - d
        // , and . beside the space bar: on the baseline they sat at the key's bottom edge; centre their ink, a little low
        if (k.kind is KeyKind.Char && (t == "," || t == ".") && besideSpace(k)) {
            text.getTextBounds(t, 0, 1, inkBounds)
            y = k.frame.centerY() + 3 * d - inkBounds.exactCenterY()
        }
        c.drawText(t, k.frame.centerX(), y, text)
    }

    private fun drawBar(c: Canvas) {
        val a = wordsAlpha.at(barTime)   // the tools are keys: drawn with the others
        if (a <= 0.01f) return
        val b = barRect()
        val save = c.save()
        if (a < 1) { c.saveLayerAlpha(b.left - 16 * d, b.top, b.right, b.bottom, (255 * a).toInt()); c.translate(-12 * d * (1 - a), 0f) }
        val n = columns
        val items = strip
        for (i in 0 until n) {
            val it = items.getOrNull(i) ?: continue
            // the outer cells end where the keys do
            tmp.set(cellX(i) + (if (i == 0) 0f else 3 * d), b.top + 2 * d, cellX(i + 1) - (if (i == n - 1) 0f else 3 * d), b.bottom - 2 * d)
            if (it.kind == Suggestion.Kind.UNDO) tmp.right = cellX(n)   // the x is inside the chip
            if (it.kind == Suggestion.Kind.CLOSE) {
                val sz = (16 * d).toInt(); val x = ((cellX(i) + cellX(i + 1)) / 2).toInt() - sz / 2; val y = tmp.centerY().toInt() - sz / 2
                icon(R.drawable.ic_close).apply { setTint(colors.onTool); setBounds(x, y, x + sz, y + sz); draw(c) }
                continue
            }
            if (it.kind == Suggestion.Kind.PHRASE || it.kind == Suggestion.Kind.UNDO || it.answer != null) { drawChip(c, it); continue }
            if (it.highlighted) drawKeyFill(c, tmp, KEY_R * d, colors.key)
            text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = (if (it.kind == Suggestion.Kind.EMAIL) 15f else 17f) * d
            var s = if (it.quoted) "“${it.text}”" else it.text
            val room = tmp.width() - 8 * d
            text.textSize *= (room / text.measureText(s)).coerceIn(14f / 17, 1f)   // a long word gets a little smaller before it is cut
            while (text.measureText(s) > room && s.length > 3) s = s.substring(0, s.length / 2 - 1) + "…" + s.substring(s.length / 2 + 1)
            c.drawText(s, tmp.centerX(), tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
        fill.color = (fg and 0xFFFFFF) or (0x2E shl 24)   // 0.18, no line next to a highlighted cell, like the system strip
        for (i in 0 until n - 1) {
            fun boxed(s: Suggestion?) = s?.highlighted == true || s?.kind == Suggestion.Kind.PHRASE
            val hidden = items.size < 2 || boxed(items.getOrNull(i)) || boxed(items.getOrNull(i + 1))
            if (!hidden) c.drawRect(cellX(i + 1) - 0.5f * d, b.top + b.height() * 0.28f, cellX(i + 1) + 0.5f * d, b.top + b.height() * 0.72f, fill)
        }
        c.restoreToCount(save)
    }

    /** Outlined chips need a tap, unlike the highlighted correction accepted with Space. */
    private fun drawChip(c: Canvas, item: Suggestion) {
        tmp.inset(0.75f * d, 0.75f * d)   // half the outline
        val r = (KEY_R - 0.75f) * d
        fill.color = colors.raised; c.drawRoundRect(tmp, r, r, fill)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 1.5f * d; fill.color = colors.accent
        c.drawRoundRect(tmp, r, r, fill); fill.style = Paint.Style.FILL
        val sz = (16 * d).toInt(); val x = (tmp.left + 10 * d).toInt(); val cy = tmp.centerY().toInt()
        val answer = item.answer
        icon(if (answer != null) R.drawable.ic_calculate else if (item.kind == Suggestion.Kind.UNDO) R.drawable.ic_undo else R.drawable.ic_phrases).apply { setTint(colors.accent); setBounds(x, cy - sz / 2, x + sz, cy + sz / 2); draw(c) }
        var left = x + sz + 6 * d; val right = (if (item.kind == Suggestion.Kind.UNDO) cellX(1) else tmp.right) - 10 * d
        var maxW = right - left
        if (answer != null && answer.detail.isNotEmpty()) {
            text.color = colors.accent; text.typeface = Typeface.DEFAULT; text.textSize = 13 * d; text.textAlign = Paint.Align.RIGHT
            c.drawText(answer.detail, right, tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
            maxW -= text.measureText(answer.detail) + 8 * d
        }
        text.color = fg; text.textAlign = Paint.Align.LEFT
        if (item.kind == Suggestion.Kind.UNDO) {   // "Undo", then what comes back
            text.typeface = Typeface.DEFAULT_BOLD; text.textSize = 15 * d
            val undo = context.getString(R.string.undo)
            c.drawText(undo, left, tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
            val w = text.measureText(undo) + 8 * d
            left += w; maxW -= w; text.color = colors.secondary
        }
        val s = if (answer != null) {
            // Never ellipsize a price: the last digits and the currency matter.
            text.typeface = Typeface.DEFAULT_BOLD; text.textSize = 17 * d
            text.textSize *= (maxW / text.measureText(answer.text)).coerceIn(0f, 1f)
            answer.text
        } else {
            text.typeface = Typeface.DEFAULT; text.textSize = 15 * d
            var s = (if (item.kind == Suggestion.Kind.UNDO) item.text.take(200) else PhraseBook.fill(item.text).first).replace(Regex("\\s+"), " ").trim()
            text.textSize *= (maxW / text.measureText(s)).coerceIn(13f / 15, 1f)   // like a long word
            if (text.measureText(s) > maxW) { while (s.isNotEmpty() && text.measureText("$s…") > maxW) s = s.dropLast(1); s = s.trimEnd() + "…" }
            s
        }
        c.drawText(s, left, tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        text.typeface = Typeface.DEFAULT
        text.textAlign = Paint.Align.CENTER
    }

    /** The balloon above a pressed letter: the key itself grows upward into a wider bubble. */
    private fun drawPopup(c: Canvas, key: Key) {
        val k = key.frame
        val extra = 13 * d; val bubbleH = 54 * d
        val bubble = RectF(k.left - extra, k.top - bubbleH + 6 * d, k.right + extra, k.top + 6 * d)
        if (bubble.left < d) bubble.offset(d - bubble.left, 0f)
        if (bubble.right > width - d) bubble.offset(width - d - bubble.right, 0f)
        val label = label(key.kind).first ?: return
        fill.color = colors.raised
        fill.setShadowLayer(3 * d, 0f, d, Color.argb(71, 0, 0, 0))
        if (bubble.top < 0) {
            // no room above (top row, no strip): a widened key that grows to the top edge
            tmp.set(bubble.left, 0f, bubble.right, k.bottom)
            c.drawRoundRect(tmp, 10 * d, 10 * d, fill); fill.clearShadowLayer()
            text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = 30 * d
            c.drawText(label, tmp.centerX(), tmp.top + tmp.height() * 0.35f - (text.descent() + text.ascent()) / 2, text)
            return
        }
        val r = 10 * d; val rk = 8.5f * d; val neck = k.top + 4 * d
        path.reset()
        path.moveTo(bubble.left + r, bubble.top)
        path.lineTo(bubble.right - r, bubble.top)
        path.quadTo(bubble.right, bubble.top, bubble.right, bubble.top + r)
        path.lineTo(bubble.right, bubble.bottom - 10 * d)
        path.cubicTo(bubble.right, bubble.bottom, k.right, neck, k.right, neck + 8 * d)
        path.lineTo(k.right, k.bottom - rk)
        path.quadTo(k.right, k.bottom, k.right - rk, k.bottom)
        path.lineTo(k.left + rk, k.bottom)
        path.quadTo(k.left, k.bottom, k.left, k.bottom - rk)
        path.lineTo(k.left, neck + 8 * d)
        path.cubicTo(k.left, neck, bubble.left, bubble.bottom, bubble.left, bubble.bottom - 10 * d)
        path.lineTo(bubble.left, bubble.top + r)
        path.quadTo(bubble.left, bubble.top, bubble.left + r, bubble.top)
        path.close()
        c.drawPath(path, fill); fill.clearShadowLayer()
        text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = 38 * d
        c.drawText(label, bubble.centerX(), bubble.top + (bubble.height() - 8 * d) / 2 + 2 * d - (text.descent() + text.ascent()) / 2, text)
    }

    private fun drawAlternates(c: Canvas) {
        fill.color = colors.raised
        fill.setShadowLayer(4 * d, 0f, d, Color.argb(71, 0, 0, 0))
        c.drawRoundRect(alternatesRect, 10 * d, 10 * d, fill); fill.clearShadowLayer()
        val w = 34 * d
        for ((i, s) in alternates.withIndex()) {
            tmp.set(alternatesRect.left + 4 * d + i * w, alternatesRect.top, alternatesRect.left + 4 * d + (i + 1) * w, alternatesRect.bottom)
            if (i == alternateIndex) { fill.color = colors.fill; tmp.inset(d, 5 * d); c.drawRoundRect(tmp, 7 * d, 7 * d, fill); tmp.inset(-d, -5 * d) }
            text.color = if (i == alternateIndex) colors.onFill else fg; text.typeface = Typeface.DEFAULT; text.textSize = (if (s.length > 2) 16f else 24f) * d
            c.drawText(s, tmp.centerX(), tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    // MARK: touches

    private fun capAt(x: Float, y: Float): Key? {
        for (k in keys) { if (hidden(k)) continue; tmp.set(k.frame); tmp.inset(-3 * d, -5.5f * d); if (tmp.contains(x, y)) return k }
        // the strip is not a key: a tap on it must never type the letter below. Between the icons, the nearest one takes it
        val b = barRect()
        if (barVisible && y < b.bottom) {
            if (!toolsShown && x in b.left..b.right) return null
            return keys.filter { inBar(it.kind) && !hidden(it) }.minByOrNull { max(it.frame.left - x, x - it.frame.right) }
        }
        var best: Key? = null; var bestD = Float.MAX_VALUE
        for (k in keys) {
            if (inBar(k.kind)) continue
            tmp.set(k.frame); tmp.inset(-3 * d, -5.5f * d)
            val dx = max(max(tmp.left - x, 0f), x - tmp.right); val dy = max(max(tmp.top - y, 0f), y - tmp.bottom)
            val dist = dx * dx + dy * dy
            if (dist < bestD) { bestD = dist; best = k }
        }
        return if (bestD < (44 * d) * (44 * d)) best else null   // edges and gaps belong to the nearest key, like the system keyboard
    }

    /** The key a touch at (x, y) px types: the key under it (edges and gaps: the nearest); mid-word, the key the sentence
     *  makes likely (TapModel, D65/D66); just above the space bar after a finished word, space; near a letter's border
     *  the letter most likely next (fat-finger). null: no key. */
    private fun keyAt(x: Float, y: Float): Key? {
        val c = capAt(x, y) ?: return null
        val k = c.kind
        if (layer == Layer.LETTERS && tapModelOn && TapModel.competes(k)) letterOdds?.invoke()?.let { (odds, vi) ->
            if (odds.size == 27) {
                val i = TapModel.pick(x / d, y / d, tapKeys, odds, if (vi) TapModel.vietnamese else TapModel.english)
                if (i >= 0) return keys[i]
            }
        }
        // between the bottom letters and the space bar, after a finished word that no word goes on with this letter:
        // space, as on Apple's keyboard (Tony: "thank you" came out "thanknyou")
        if (layer == Layer.LETTERS && k is KeyKind.Char && k.c.length == 1 && y > c.frame.bottom) {
            val sp = keys.firstOrNull { it.kind == KeyKind.Space }
            if (sp != null && y < sp.frame.top && x >= sp.frame.left && x <= sp.frame.right && wordEnds?.invoke(k.c) == true) return sp
        }
        // only on a letter key: a symbol is never swapped for a letter (Tony: . gave n)
        if (k is KeyKind.Char && k.c.length == 1 && k.c[0].isLetter() && layer == Layer.LETTERS && !keyRects.isEmpty) wordContext?.invoke()?.let { (prefix, vi) ->
            Driver.pickLetter(x / d, y / d, prefix.lowercase(), vi, keyRects)?.let { pc -> letterKeys[pc]?.let { return it } }
        }
        return c
    }

    private fun press(k: Key, late: Boolean = false) {
        k.pressed = true
        if (late) { Diag.late++; return }
        feedback.press(k.kind)
    }
    private fun release(k: Key) { k.pressed = false }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex; began(e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
            }
            MotionEvent.ACTION_MOVE -> { val i = e.findPointerIndex(pointerId); if (i >= 0) moved(e.getX(i), e.getY(i)) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                if (e.getPointerId(i) == barPointer) barUp(e.getX(i), e.getY(i))
                else if (e.getPointerId(i) == pointerId) touchKey?.let { finish(it) } ?: reset()
            }
            MotionEvent.ACTION_CANCEL -> { touchKey?.let { release(it) }; cancelBar(); reset() }
        }
        invalidate()
        return true
    }

    private fun began(id: Int, x: Float, y: Float, eventTime: Long) {
        Diag.touches++
        Diag.touchStart = SystemClock.uptimeMillis()
        Diag.delayMs = max(Diag.delayMs, (Diag.touchStart - eventTime).toDouble())
        if (wordsShown && barRect().contains(x, y) && touchKey == null) {   // the strip: picks on lift, like a UIButton
            if (eventTime < barSettles || wordsAlpha.at(barTime) < 0.5f) return   // a tap is for what can be seen
            val i = barCell(x)
            if (i < suggestions.size) {
                barPointer = id; barTarget = i
                if (suggestions[i].kind == Suggestion.Kind.EMAIL) {   // held: forget the address, and the lift picks nothing
                    val r = Runnable { if (barTarget == i) { cancelBar(); listener?.keyboardHoldSuggestion(i); feedback.play(KeyHaptics.Feel.LONG_PRESS) } }
                    barHold = r; handler.postDelayed(r, 600)
                }
            }
            return
        }
        // a new touch while another is down: the earlier key is typed now (fast two-thumb typing). First, as it may
        // change the layer (a symbol after a slide off 123 goes back to ABC): the new touch is on those keys
        touchKey?.let { finish(it) }
        val k = keyAt(x, y) ?: return
        val kind = k.kind
        if (inBar(kind) && (eventTime < barSettles || k.alpha.at(barTime) < 0.5f)) return
        pointerId = id; touchKey = k; touchStartX = x; touchStartY = y; lastX = x; lastY = y; slideFromLayer = false
        press(k, late = SystemClock.uptimeMillis() - eventTime > 50)
        when (kind) {
            is KeyKind.Char -> {
                if (compactWidth && layer != Layer.NUMPAD) popupKey = k
                startHold(450) { showAlternates(k) }
            }
            KeyKind.Backspace -> {
                listener?.keyboardDidTap(KeyKind.Backspace)
                deleting = true; deleteDown = SystemClock.uptimeMillis(); lettersRepeated = 0; wordsRepeated = 0
                linePaused = false; slideRefused = false; edgeWay = 0
                startHold(HeldDelete.REPEATS_AFTER) { repeatDelete() }
            }
            KeyKind.Space -> startHold(400) { enterCursorMode() }
            KeyKind.Shift -> listener?.keyboardDidTap(KeyKind.Shift)
            KeyKind.Globe -> startHold(500) { listener?.keyboardGlobeHold(); touchKey?.let { release(it) }; reset() }
            is KeyKind.Layer -> {
                // the system keyboard switches on touch-down and lets you slide onto a symbol
                listener?.keyboardDidTap(kind)
                slideFromLayer = true
                capAt(x, y)?.let { nc -> touchKey = nc; nc.pressed = true }
            }
            else -> {}
        }
    }

    private var barPointer = -1; private var barTarget = -1   // the cell touched, or -1
    /** Three cells for words; addresses and quick phrases are long, so they get one or two wide cells. */
    private val columns get() = when {
        strip.firstOrNull()?.answer != null -> 1
        strip.firstOrNull()?.kind == Suggestion.Kind.UNDO -> 2
        strip.firstOrNull()?.kind == Suggestion.Kind.EMAIL -> strip.size.coerceIn(1, 2)
        strip.any { it.kind == Suggestion.Kind.PHRASE } -> strip.size.coerceIn(1, 2)
        else -> 3
    }
    /** Where cell i starts (px; i = columns is the strip's end). Equal cells, but next to a quick phrase the typed word
     *  gets 2/7: it is short, and the phrase (an address, a phone number) needs the width to be read. */
    private fun cellX(i: Int): Float {
        val b = barRect(); val n = columns
        if (i == 1 && strip.firstOrNull()?.kind == Suggestion.Kind.UNDO) return b.right - CLOSE_W * d
        val f = if (n == 2 && strip.getOrNull(1)?.kind == Suggestion.Kind.PHRASE) (if (i <= 0) 0f else if (i == 1) 2f / 7 else 1f) else i.toFloat() / n
        return b.left + b.width() * f
    }
    private fun barCell(x: Float): Int = (0 until columns).firstOrNull { x < cellX(it + 1) } ?: (columns - 1)
    private var barHold: Runnable? = null
    private fun cancelBar() { barPointer = -1; barTarget = -1; barHold?.let { handler.removeCallbacks(it) }; barHold = null }
    /** Lift on the strip: pick the cell the finger went down on if it is still over it (sliding off cancels). */
    private fun barUp(x: Float, y: Float) {
        val i = barTarget; cancelBar()
        val b = barRect(); b.inset(0f, -8 * d)
        if (i >= 0 && b.contains(x, y) && barCell(x) == i && i < suggestions.size) {
            if (suggestions[i].kind == Suggestion.Kind.CLOSE) settleBar()   // what comes up under the finger is not for a second tap
            listener?.keyboardPickSuggestion(i)
        }
    }

    private fun moved(x: Float, y: Float) {
        val dx = x - lastX; val dy = y - lastY
        lastX = x; lastY = y
        val current = touchKey ?: return
        if (cursorMode) { moveCursor(x, y, dx, dy); return }
        if (deleting) { slideDelete(x, y); return }
        if (alternatesFor != null) {
            val i = (((x - alternatesRect.left - 4 * d) / (34 * d)).toInt()).coerceIn(0, alternates.size - 1)
            if (i != alternateIndex) { alternateIndex = i; feedback.play(KeyHaptics.Feel.SELECT) }
            return
        }
        val k = current.kind
        if (k == KeyKind.Backspace || k == KeyKind.Shift) return
        if (!slideFromLayer && hypot(x - touchStartX, y - touchStartY) <= 14 * d) return   // a tap wobbles
        if (inBar(k)) {   // a swipe off a top bar icon does nothing, like one off a word
            tmp.set(current.frame); tmp.inset(-8 * d, -8 * d)
            if (!tmp.contains(x, y)) { release(current); reset() }
            return
        }
        val c = capAt(x, y) ?: return
        if (c === current) return
        tmp.set(c.frame); tmp.inset(2 * d, 2 * d)
        if (!tmp.contains(x, y)) return
        val nk = c.kind
        if (nk == KeyKind.Globe || nk == KeyKind.Language || nk == KeyKind.Backspace || nk == KeyKind.Shift) return
        release(current)
        touchKey = c; c.pressed = true
        cancelHold()
        popupKey = if (nk is KeyKind.Char && compactWidth && layer != Layer.NUMPAD) c else null
        if (nk is KeyKind.Char) startHold(450) { showAlternates(c) }
    }

    /** The touch that owns a key ended (or a newer touch began): type that key. */
    private fun finish(k: Key) {
        Diag.touchUp = SystemClock.uptimeMillis()
        cancelHold()
        release(k)
        popupKey = null
        val wasSlide = slideFromLayer
        if (cursorMode) {
            cursorMode = false
            listener?.keyboardCursorModeEnded()
        } else if (alternatesFor != null) {
            alternates.getOrNull(alternateIndex)?.let { listener?.keyboardInsertAlternate(it) }
            alternatesFor = null
        } else when (val kind = k.kind) {
            KeyKind.Backspace -> endDelete(lifted = true)
            KeyKind.Shift, is KeyKind.Layer -> {}   // handled on touch-down
            KeyKind.Tools -> { toolsForced = !toolsForced; settleBar() }
            else -> {
                toolsForced = false
                lastTapPoint = touchStartX / d to touchStartY / d
                listener?.keyboardDidTap(kind)
                if (wasSlide && kind is KeyKind.Char) listener?.keyboardDidTap(KeyKind.Layer(Layer.LETTERS))
            }
        }
        reset()
    }

    /** A fresh start when the keyboard appears: no key held (a touch cut off when it last went away must not hold on), and
     *  words where there are any. */
    fun resetTouches() {
        toolsForced = false
        touchKey?.let { release(it) }
        cancelBar()
        reset()
        invalidate()
    }

    private fun reset() {
        cancelHold()
        pointerId = -1; touchKey = null; slideFromLayer = false
        popupKey = null; alternatesFor = null
        if (cursorMode) { cursorMode = false; listener?.keyboardCursorModeEnded() }
        endDelete(lifted = false)
    }

    private fun startHold(ms: Long, f: () -> Unit) { cancelHold(); val r = Runnable { hold = null; f(); invalidate() }; hold = r; handler.postDelayed(r, ms) }
    private fun cancelHold() { hold?.let { handler.removeCallbacks(it) }; hold = null }

    /** Delete held: takes a letter or a word and sets the wait for the next one. */
    private fun repeatDelete() {
        val l = listener ?: return
        if (!linePaused && l.keyboardAtLineStart()) { linePaused = true; startHold(HeldDelete.LINE_PAUSE) { repeatDelete() }; return }
        linePaused = false
        val word = SystemClock.uptimeMillis() - deleteDown >= HeldDelete.WORDS_AFTER && l.keyboardDeletesWords()
        // the first word is felt: from here on a tick is a word
        if (l.keyboardDeleteRepeat(word)) feedback.play(if (word && wordsRepeated == 0) KeyHaptics.Feel.LONG_PRESS else KeyHaptics.Feel.REPEAT)
        startHold(if (word) HeldDelete.wordGap(wordsRepeated++) else HeldDelete.letterGap(lettersRepeated++)) { repeatDelete() }
    }

    /** Delete held and the finger slides: it takes over from the timer and picks words, as it moves the cursor from the
     *  space bar. To the left they are highlighted, back to the right they are let go, and further right the words that
     *  the hold took come back. The lift deletes what is highlighted. */
    private fun slideDelete(x: Float, y: Float) {
        val s = wordSlide ?: run {
            val left = touchStartX - x
            val slop = (if (left > 0) 16 else 12) * d   // a tap wobbles 14 dp; from Delete to the right edge is only about 30
            if (slideRefused || abs(left) < slop || abs(left) < abs(touchStartY - y) || (left < 0 && lettersRepeated + wordsRepeated == 0)) return
            val (words, back) = listener?.keyboardDeleteSlideBegan() ?: run { slideRefused = true; return }
            cancelHold()
            // the first word comes with the slide itself, the next ones a step apart
            val step = 24 * width / 402f
            WordSlide(words, back, if (left > 0) touchStartX - slop + step else touchStartX + slop - step, step).also { wordSlide = it }
        }
        if (s.move(x)) slid(s)
        // at an edge the words go on, until the finger turns back
        val edge = if (x < 24 * d) 1 else if (x > width - 15 * d && s.n < 0) -1 else 0
        if (edge != edgeWay) { edgeWay = edge; edgeX = x; cancelHold() }
        edgeX = if (edge > 0) min(edgeX, x) else max(edgeX, x)
        if (edge == 0 || abs(x - edgeX) >= 5 * d) cancelHold() else if (hold == null) restAtEdge(s, edge)
    }
    private fun restAtEdge(s: WordSlide, way: Int) {
        startHold(if (way > 0) HeldDelete.EDGE_GAP else HeldDelete.BACK_GAP) { if (s.further(way)) { slid(s); restAtEdge(s, way) } }
    }
    private fun slid(s: WordSlide) { listener?.keyboardDeleteSlide(s.n); feedback.play(KeyHaptics.Feel.CURSOR_LINE) }

    private fun endDelete(lifted: Boolean) {
        if (!deleting) return
        deleting = false
        if (wordSlide != null || wordsRepeated > 0) toolsForced = false   // the bar offers to undo it
        wordSlide = null
        listener?.keyboardDeleteEnded(lifted)
    }

    private fun enterCursorMode() {
        cursorMode = true
        cursorAnchorX = lastX; cursorAnchorY = lastY
        cursorDirX = 0f; cursorDirY = 0f
        popupKey = null
        feedback.play(KeyHaptics.Feel.LONG_PRESS)
    }

    /** Space held: the finger moves the cursor, sideways by characters and up or down by lines. While the finger goes
     *  mostly one way, the other way's drift is dropped: a sideways slide (a thumb moves in an arc) never jumps a
     *  line, and a slide up or down stays in its column. A diagonal moves both ways. */
    private fun moveCursor(x: Float, y: Float, dx: Float, dy: Float) {
        cursorDirX = cursorDirX * 0.75f + dx; cursorDirY = cursorDirY * 0.75f + dy   // the last few moves, so one jittery move doesn't decide
        if (abs(cursorDirX) > 2 * abs(cursorDirY)) cursorAnchorY += dy
        else if (abs(cursorDirY) > 2 * abs(cursorDirX)) cursorAnchorX += dx
        val stepX = 9 * width / 402f    // 9 dp per character at 402 dp, like iOS (9 pt)
        val stepY = 18 * width / 402f   // about a text line; the space bar has only about 48 dp below it
        val n = ((x - cursorAnchorX) / stepX).toInt()
        if (n != 0) { if (listener?.keyboardMoveCursor(n) == true) feedback.play(KeyHaptics.Feel.CURSOR); cursorAnchorX += n * stepX }
        val lines = ((y - cursorAnchorY) / stepY).toInt()
        if (lines != 0) { if (listener?.keyboardMoveCursorLine(lines) == true) feedback.play(KeyHaptics.Feel.CURSOR_LINE); cursorAnchorY += lines * stepY }
    }

    private fun showAlternates(k: Key) {
        val kind = k.kind as? KeyKind.Char ?: return
        // the phone pad's + holds * and # (tone dialing), as iOS's phone pad has them
        val list = (if (layer == Layer.NUMPAD && kind.c == "+") listOf("+", "*", "#") else alternateTable[kind.c]) ?: return
        val upper = shift != Shift.OFF && layer == Layer.LETTERS
        popupKey = null
        alternates = list.map { if (upper) it.uppercase() else it }
        val w = 34 * d; val h = 46 * d
        val total = alternates.size * w + 8 * d
        var x = k.frame.left - 4 * d
        // the point, near the right edge: its choices go leftwards, so that the point itself stays under the finger
        val leftwards = besideSpace(k) && x + total > width - 2 * d
        if (leftwards) { alternates = alternates.reversed(); x = k.frame.right + 4 * d - total }
        alternateIndex = if (leftwards) alternates.lastIndex else 0
        if (x + total > width - 2 * d) x = width - 2 * d - total
        x = max(2 * d, x)
        alternatesRect.set(x, max(0f, k.frame.top - h - 6 * d), x + total, max(0f, k.frame.top - h - 6 * d) + h)
        alternatesFor = k
        feedback.play(KeyHaptics.Feel.LONG_PRESS)
    }
}
