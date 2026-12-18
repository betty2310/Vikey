package app.vikey.ime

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
import androidx.core.content.ContextCompat
import app.vikey.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** What a key does. */
sealed class KeyKind {
    data class Char(val c: String) : KeyKind()     // inserts this (letters stored lowercase; a longer string types every character)
    object Shift : KeyKind(); object Backspace : KeyKind(); object Space : KeyKind(); object Return : KeyKind()
    object Globe : KeyKind(); object Language : KeyKind(); object Emoji : KeyKind()
    object Clipboard : KeyKind()   // opens the clipboard history
    object Phrases : KeyKind()     // opens the quick phrases (the same panel, its other tab)
    object Paste : KeyKind()       // the chip with the newest copy
    object Tools : KeyKind()       // the grid at the end of the suggestions: the tools come back
    data class Layer(val l: KeyboardView.Layer) : KeyKind()
}

/** One cell of the suggestion strip: a word for the one being typed, or a next word after a space. */
data class Suggestion(val text: String, val quoted: Boolean = false, val highlighted: Boolean = false, val kind: Kind = Kind.WORD) {
    enum class Kind { WORD, NEXT, EMAIL, PHRASE }   // EMAIL: a saved address (EmailBook), held to forget it; PHRASE: a quick phrase whose shortcut was typed
}

/**
 * The iOS 26.5 system keyboard, measured on iOS (iPhone 17 Pro 402 pt, Pro Max 440 pt) and copied in dp: key 43 tall
 * (45 on Pro Max-size phones), rows 54 apart (56), 6 gaps, the side margin and the gaps fixed, the function keys
 * growing with the width, a 44 strip on top with the VI/EN element in its corner. One canvas, handling its own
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
        fun keyboardBackspaceRepeat(count: Int)
        /** Whether the cursor moved (it stops at the text's start and end). */
        fun keyboardMoveCursor(by: Int): Boolean
        fun keyboardMoveCursorLine(by: Int): Boolean   // by < 0: up
        fun keyboardCursorModeEnded()
        fun keyboardPickSuggestion(index: Int)
        fun keyboardGlobeHold()
        fun keyboardHoldSuggestion(index: Int)
    }

    var listener: Listener? = null
    var layer: Layer = Layer.LETTERS
        set(v) { if (field != v) { field = v; rebuild() } }
    var shift: Shift = Shift.OFF
        set(v) { if (field != v) { field = v; invalidate() } }
    var dark = false
        set(v) { if (field != v) { field = v; mark.dark = v; nudge.dark = v; mark.keyFill = fnColor; invalidate() } }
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
    /** Emoji search: Return is a green checkmark ("done searching"), like the system keyboard (Tony). */
    var returnIsDone = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var languageShort = "VI"
        set(v) { if (field != v) { field = v; mark.setLanguage(v == "VI", animatesLanguage); invalidate() } }
    /** Off while the keyboard comes up (the saved language is set, not switched to), on once it's shown. */
    var animatesLanguage = false
    var returnTitle: String? = null      // null: the return arrow
        set(v) { if (field != v) { field = v; invalidate() } }
    var returnIsBlue = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var diagnostics: String? = null
        set(v) { field = v; invalidate() }
    var suggestions: List<Suggestion> = emptyList()
        set(v) {
            if (field == v) return
            field = v
            // words coming in: the nudge goes at once (its fold isn't drawn under them), and a finger on it no longer acts
            if (v.isNotEmpty() && nudge.visible) { nudge.hideNow(); if (barTarget < -1) cancelBar() }
            invalidate()
        }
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
    /** A nudge's button (true) or its ✕ (false). */
    var onNudge: ((Nudges.Kind, Boolean) -> Unit)? = null
    /** The newest copy while it is fresh: a chip in the top bar pastes it, as on Gboard. */
    var recentClip: String? = null
        set(v) { if (field != v) { field = v; rebuild() } }
    /** The grid at the end of the suggestions was tapped: the top bar shows the tools until the next key. */
    private var toolsForced = false

    companion object {
        const val BAR_H = 44f
        const val PILL_H = 38f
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
        /** The language switch in the corner: 🇻🇳 and 🇬🇧 side by side (dp). */
        const val LANG_TOP_W = 84f
        /** The grid at the end of the suggestions (dp). */
        const val GRID_W = 40f
        /** The corner element's opening plays at most once every 10 minutes (Tony). */
        var markIntroEvery = 600.0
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
            // the top bar is always there: it holds the suggestions or the tools (VI/EN, clipboard, emoji, globe)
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
            "." to listOf(".", "?", "!", "…"), "," to listOf(",", ";", ":"), "-" to listOf("-", "–", "—", "•"), "'" to listOf("'", "’", "‘", "`"), "\"" to listOf("\"", "“", "”", "„", "«", "»"),
            "!" to listOf("!", "¡"), "?" to listOf("?", "¿"), "$" to listOf("$", "₫", "€", "£", "¥", "₩", "¢"), "0" to listOf("0", "°"), "&" to listOf("&", "§"),
            "/" to listOf("/", "\\"), "%" to listOf("%", "‰"),
        )
    }

    private class Key(val kind: KeyKind) { val frame = RectF(); var pressed = false }
    private var keys: List<Key> = emptyList()
    private val letterKeys = HashMap<Char, Key>()
    private val d = resources.displayMetrics.density
    private val compact get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && resources.configuration.smallestScreenWidthDp < 600
    private val compactWidth get() = resources.configuration.screenWidthDp < 600
    /** The top bar: VI/EN in its corner (Tony picked the pill), then the suggestions or the tools. Not on the number
     *  pad, nor under the emoji search (VI/EN then sits in the bottom row). */
    private val barVisible get() = searchTop == null && layer != Layer.NUMPAD
    private fun isTool(k: KeyKind) = k == KeyKind.Clipboard || k == KeyKind.Phrases || k == KeyKind.Emoji || k == KeyKind.Globe || k == KeyKind.Paste
    /** The tools show when the bar has no words (or the grid brought them back) and no nudge. */
    /** A password manager's logins (Android's inline autofill) fill the top bar right of VI/EN: VikeyIME lays their
     *  chips over it, so the bar draws nothing there and takes no touches. */
    var autofillShown = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val toolsShown get() = barVisible && !autofillShown && !nudge.visible && (suggestions.isEmpty() || toolsForced)
    private val gridShown get() = barVisible && !autofillShown && suggestions.isNotEmpty() && !toolsForced
    private fun hidden(k: Key) = (isTool(k.kind) && !toolsShown) || (k.kind == KeyKind.Tools && !gridShown)
    val mark = LangMark(this, d)
    val nudge = NudgeView(this, ctx, d)

    // touches
    private var pointerId = -1                 // the touch that owns the current key
    private var touchKey: Key? = null
    private var touchStartX = 0f; private var touchStartY = 0f
    private var slideFromLayer = false
    private val handler = Handler(Looper.getMainLooper())
    private var hold: Runnable? = null
    private var repeatCount = 0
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
    private val path = Path()
    private val icons = HashMap<Int, Drawable>()
    /** iOS .semibold (600); Roboto has it from Android 9, medium before. */
    private val semibold: Typeface = if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private var lastX = 0f; private var lastY = 0f

    init { mark.keyFill = fnColor; rebuild() }

    private fun icon(id: Int): Drawable = icons.getOrPut(id) { ContextCompat.getDrawable(context, id)!!.mutate() }

    // MARK: layout

    private fun rowKinds(): List<List<KeyKind>> {
        fun chars(s: String) = s.map { KeyKind.Char(it.toString()) as KeyKind }
        // like Gboard and Raycast: punctuation on each side of the space bar (emoji, globe and VI/EN are in the top bar).
        // Email fields get @, web fields (Android's address bars also take searches) get /.
        // Upstream's D77 (2026-12-17) gives email and web fields the usual row; this fork keeps @ and / there: its
        // emoji key is in the top bar, so the row loses nothing, and . is beside the space bar in every field.
        val left = when {
            layer == Layer.LETTERS && fieldType == Field.EMAIL -> "@"
            layer == Layer.LETTERS && fieldType == Field.URL -> "/"
            else -> ","
        }
        val bottom = listOfNotNull(
            if (layer == Layer.LETTERS) KeyKind.Layer(Layer.NUMBERS) else KeyKind.Layer(Layer.LETTERS),
            if (barVisible) null else KeyKind.Language,
            KeyKind.Char(left), KeyKind.Space, KeyKind.Char("."), KeyKind.Return,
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

    /** The top bar's keys: VI/EN in the corner, the tools (a chip with the newest copy, clipboard, phrases, emoji, globe), and
     *  the grid that brings the tools back while words show. */
    private fun topKinds(): List<KeyKind> = if (!barVisible) emptyList() else
        listOfNotNull(KeyKind.Language, if (recentClip != null) KeyKind.Paste else null, KeyKind.Clipboard, KeyKind.Phrases, KeyKind.Emoji,
            if (showsGlobe) KeyKind.Globe else null, KeyKind.Tools)

    private fun rebuild() {
        keys = (rowKinds().flatten() + topKinds()).map { Key(it) }
        touchKey = null; popupKey = null; alternatesFor = null
        layoutKeys()
        invalidate()
        (parent as? View)?.invalidate()   // the window's panel rounds its top corners after the top bar (none on the number pad)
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
                else -> {   // 123 , space . return: the space bar takes what the others leave
                    // 123 and return share one width, so the space bar sits in the middle under the thumbs (betty2310:
                    // a wide return alone pushed it to the left, away from a right thumb), as on Gboard
                    // , and . are as wide as a letter key (betty2310): the space bar gets the room they gave up
                    val small = key; val edge = (lerp(43.33f, 48f) + lerp(93f, 102.33f)) / 2
                    var x = side
                    val afterSpace = row.count { it is KeyKind.Char } - row.takeWhile { it != KeyKind.Space }.count { it is KeyKind.Char }
                    for (kind in row) when (kind) {
                        KeyKind.Space -> { val w = W - side - edge - gap - x - afterSpace * (small + gap); frames.add(rect(x, w)); x += w + gap }
                        KeyKind.Return -> frames.add(rect(W - side - edge, edge))
                        is KeyKind.Layer -> { frames.add(rect(x, edge)); x += edge + gap }
                        else -> { frames.add(rect(x, small)); x += small + gap }
                    }
                }
            }
        }
        // the top bar: VI/EN inset the side margin from the top and the left, so it's concentric with the keyboard's
        // corner; the tools share the rest as pills (the chip with a copy twice as wide), the grid sits at the end
        val tops = topKinds()
        if (tops.isNotEmpty()) {
            val y = dh + side; val toolsX = side + LANG_TOP_W + gap
            val shares = tops.sumOf { k -> if (k == KeyKind.Paste) 2.0 else if (isTool(k)) 1.0 else 0.0 }.toFloat()
            val unit = (W - side - toolsX - (tops.count { isTool(it) } - 1) * gap) / shares
            var x = toolsX
            for (k in tops) when {
                k == KeyKind.Language -> frames.add(RectF(side, y, side + LANG_TOP_W, y + PILL_H))
                k == KeyKind.Tools -> frames.add(RectF(W - side - GRID_W, y, W - side, y + PILL_H))
                else -> { val w = unit * (if (k == KeyKind.Paste) 2 else 1); frames.add(RectF(x, y, x + w, y + PILL_H)); x += w + gap }
            }
        }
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

    val sideInset get() = keyMargin * d
    /** The strip: right of the corner element, centred on it, and left of the grid while words show (px). */
    private fun barRect(): RectF {
        val dh = diagH(compact); val side = keyMargin
        val barX = side + LANG_TOP_W + 6
        val barY = dh + side + PILL_H / 2 - (BAR_H - 4) / 2
        val right = side + (if (gridShown) GRID_W + 4 else 0f)
        return RectF(barX * d, barY * d, width - right * d, (barY + BAR_H - 4) * d)
    }

    /** The keyboard is up: the mark plays its opening, at most once every 10 minutes (Tony: opening the keyboard many
     *  times in a row, switching apps, must not replay it). Saved, since Android may end the keyboard's process. */
    fun playMarkIntro() {
        if (!barVisible || autofillShown) return
        val p = Settings.prefs(context); val now = System.currentTimeMillis()
        if (now - p.getLong("markIntroLastMs", 0L) < markIntroEvery * 1000) return
        p.edit().putLong("markIntroLastMs", now).apply()
        mark.playIntro()
    }

    /** A nudge on the empty strip, opening as the corner mark does. False when it can't show (words in the strip, no strip). */
    fun showNudge(k: Nudges.Kind): Boolean {
        if (suggestions.isNotEmpty() || !barVisible || width == 0 || !isShown) return false   // isShown: not under the emoji keyboard
        nudge.show(k); invalidate(); return true
    }
    val nudgeShown get() = nudge.visible

    /** Where the autofill chips go: the top bar right of VI/EN (px, in this view); null when the bar is not shown
     *  (number pad, emoji search). */
    fun autofillArea(): RectF? = if (barVisible) barRect() else null

    /** Tests (debug builds): every shown key's name and centre on the screen, in px. */
    fun keyMap(): String {
        val at = IntArray(2); getLocationOnScreen(at)
        return keys.filterNot { hidden(it) }.joinToString(";") { k ->
            val name = when (val kind = k.kind) { is KeyKind.Char -> kind.c; is KeyKind.Layer -> "layer"; else -> kind.javaClass.simpleName.lowercase() }
            "$name=${(at[0] + k.frame.centerX()).toInt()},${(at[1] + k.frame.centerY()).toInt()}"
        } + (if (!gridShown) "" else { val b = barRect()
            (0 until minOf(columns, suggestions.size)).joinToString("") { ";cell$it=${(at[0] + (cellX(it) + cellX(it + 1)) / 2).toInt()},${(at[1] + b.centerY()).toInt()}" } })
    }

    // MARK: drawing

    /** The rim around the keys' panel: near-black (dark) or grey (light). The same colour is drawn under the system
     *  navigation bar (VikeyIME draws edge to edge), so the keyboard and the bar below it are one surface. */
    val background get() = if (panelOn) (if (dark) Color.rgb(8, 8, 10) else Color.rgb(205, 208, 215)) else (if (dark) Color.rgb(12, 12, 14) else Color.rgb(236, 237, 241))
    /** The rounded panel the keys sit on, inside that rim: lighter than it, like Raycast's. */
    val panel get() = if (dark) Color.rgb(36, 36, 40) else Color.rgb(236, 237, 241)
    /** The panel's top corners: concentric with the top bar's pills, or with the keys when there is no top bar (dp). */
    val panelTopRadius get() = (if (barVisible) PILL_H / 2 else KEY_R) + keyMargin - panelInset
    /** The background is see-through over a blur of the app behind (VikeyIME turns it on where Android blurs behind
     *  windows: Android 12 and later, not in power saving), like Raycast's keyboard (betty2310). */
    var frosted = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** What the keyboard's window draws behind the keys and panels. */
    val surface get() = if (frosted) (background and 0xFFFFFF) or ((if (panelOn) 0x8C else if (dark) 0xB8 else 0xC2) shl 24) else background
    /** Over the rim: together they let less through on the panel (82%) than on the rim (55%). */
    val panelSurface get() = if (!panelOn) Color.TRANSPARENT else if (frosted) (panel and 0xFFFFFF) or (0x99 shl 24) else panel
    private val brand get() = if (dark) Color.rgb(158, 153, 255) else Color.rgb(79, 69, 229)
    /** Filled marks with white on them (the Go key, the chosen accent): Vikey's indigo in both themes. */
    private val indigo = Color.rgb(79, 70, 229)
    // the keys stand out from the background (betty2310: "more float"): lighter in dark mode, with a soft shadow
    private val keyColor get() = if (dark) Color.rgb(48, 48, 53) else Color.WHITE
    /** Shift, delete, 123, , . return, and the top bar's pills: quieter than the letters. */
    private val fnColor get() = if (dark) (if (panelOn) Color.rgb(12, 12, 14) else Color.rgb(32, 32, 36)) else Color.rgb(211, 214, 221)   // panel: below it, like Raycast's
    private val fnText get() = if (dark) Color.rgb(178, 178, 184) else Color.rgb(60, 60, 67)
    private val pressedColor get() = if (dark) Color.rgb(78, 78, 84) else Color.rgb(190, 194, 203)
    private val raisedColor get() = if (dark) Color.rgb(66, 66, 72) else Color.WHITE   // popups, the strip's highlighted cell
    private val fg get() = if (dark) Color.WHITE else Color.BLACK
    private val secondary get() = if (dark) Color.argb(153, 255, 255, 255) else Color.argb(153, 60, 60, 67)
    private fun isLetterKey(k: KeyKind) = k is KeyKind.Char && k.c.length == 1 && k.c[0].isLetterOrDigit()

    override fun onDraw(c: Canvas) {
        val W = width.toFloat()
        mark.keyFill = fnColor
        if (barVisible) {
            val a = mark.toolsAlpha
            val l = if (a < 1f) c.saveLayerAlpha(0f, 0f, width.toFloat(), barRect().bottom, (255 * a).toInt()) else -1
            drawBar(c)
            if (l >= 0) c.restoreToCount(l)
        }
        diagnostics?.let { if (searchTop == null) {
            text.color = secondary; text.typeface = Typeface.MONOSPACE; text.textSize = 11 * d
            val lines = it.split("\n")
            for ((i, l) in lines.withIndex()) c.drawText(l, W / 2, (12 + i * 14) * d, text)
        } }
        val r = KEY_R * d
        for (k in keys) {
            if (hidden(k)) continue
            if (k.kind == KeyKind.Language && barVisible) {   // the corner element draws it (it dims on touch); the key stays a tap area
                mark.draw(c, k.frame.left, k.frame.top, k.frame.width(), k.frame.height())
                continue
            }
            val toolsLayer = if ((isTool(k.kind) || k.kind == KeyKind.Tools) && mark.toolsAlpha < 1f)
                c.saveLayerAlpha(k.frame.left - d, k.frame.top - d, k.frame.right + d, k.frame.bottom + 2 * d, (255 * mark.toolsAlpha).toInt()) else -1
            val top = isTool(k.kind) || k.kind == KeyKind.Tools
            val letter = layer == Layer.NUMPAD || isLetterKey(k.kind) || k.kind == KeyKind.Space || (layer != Layer.LETTERS && k.kind is KeyKind.Char)
            var bg = if (letter) keyColor else fnColor; var tint = if (letter) fg else fnText
            if (k.kind == KeyKind.Return && returnIsBlue) { bg = indigo; tint = Color.WHITE }
            if (k.kind == KeyKind.Return && returnIsDone) { bg = if (dark) Color.rgb(48, 209, 88) else Color.rgb(52, 199, 89); tint = Color.WHITE }
            if (k.kind == KeyKind.Language) tint = brand
            if (k.kind == KeyKind.Tools) { bg = Color.TRANSPARENT; tint = fg }
            if (cursorMode && !top) bg = if (dark) Color.rgb(30, 30, 33) else Color.rgb(228, 229, 233)
            if (k.pressed) bg = pressedColor
            val rr = if (top) k.frame.height() / 2 else r   // the top bar's tools are pills
            if (bg != Color.TRANSPARENT) {
                // a soft shadow under the key, so it floats over the background
                fill.color = bg
                fill.setShadowLayer((if (dark) 2.5f else 1.5f) * d, 0f, (if (dark) 1.5f else 1f) * d, if (dark) Color.argb(150, 0, 0, 0) else Color.argb(56, 0, 0, 0))
                c.drawRoundRect(k.frame, rr, rr, fill); fill.clearShadowLayer()
                if (dark) {   // a hairline of light on the top edge, like Raycast's keys
                    fill.color = Color.argb(if (letter) 30 else 18, 255, 255, 255)
                    tmp.set(k.frame); tmp.offset(0f, -0.75f * d); c.drawRoundRect(tmp, rr, rr, fill)
                }
            }
            fill.color = bg; c.drawRoundRect(k.frame, rr, rr, fill)
            drawLabel(c, k, tint)
            if (toolsLayer >= 0) c.restoreToCount(toolsLayer)
        }
        popupKey?.let { drawPopup(c, it) }
        alternatesFor?.let { drawAlternates(c) }
    }

    private fun label(kind: KeyKind): Pair<String?, Int?> = when (kind) {
        is KeyKind.Char -> (if (shift != Shift.OFF && layer == Layer.LETTERS && kind.c.length == 1) kind.c.uppercase() else kind.c) to null
        KeyKind.Shift -> null to (if (shift == Shift.LOCKED) R.drawable.ic_capslock else if (shift == Shift.ON) R.drawable.ic_shift_fill else R.drawable.ic_shift)
        KeyKind.Backspace -> null to R.drawable.ic_delete
        KeyKind.Space -> null to null   // blank, like Raycast and Gboard: the top bar's VI/EN shows the language
        KeyKind.Return -> if (returnIsDone) null to R.drawable.ic_check else if (returnTitle == null) null to R.drawable.ic_return else returnTitle to null
        KeyKind.Globe -> null to R.drawable.ic_globe
        KeyKind.Emoji -> null to R.drawable.ic_emoji
        KeyKind.Language -> mark.code(languageShort == "VI") to null   // the bottom row under the emoji search: the same flag
        KeyKind.Clipboard -> null to R.drawable.ic_clipboard
        KeyKind.Phrases -> null to R.drawable.ic_phrases
        KeyKind.Tools -> null to R.drawable.ic_grid
        KeyKind.Paste -> (recentClip ?: "") to null
        is KeyKind.Layer -> (when (kind.l) { Layer.LETTERS -> "ABC"; Layer.NUMBERS, Layer.NUMPAD -> "123"; Layer.SYMBOLS -> "#+=" }) to null
    }

    private fun drawLabel(c: Canvas, k: Key, tint: Int) {
        var (t, ic) = label(k.kind)
        if (cursorMode && k.kind is KeyKind.Char) t = ""   // the system keyboard blanks the keys in cursor mode
        if (ic != null) {
            val dr = icon(ic); dr.setTint(tint)
            val sz = (19 * d * (if (isTool(k.kind) || k.kind == KeyKind.Tools) 1.1f else 1.25f)).toInt()
            val cx = k.frame.centerX().toInt(); val cy = k.frame.centerY().toInt()
            dr.setBounds(cx - sz / 2, cy - sz / 2, cx + sz / 2, cy + sz / 2); dr.draw(c)
            return
        }
        if (t.isNullOrEmpty()) return
        text.color = tint
        when (val kind = k.kind) {
            is KeyKind.Char -> { text.typeface = Typeface.DEFAULT; text.textSize = (if (kind.c.length > 1) 16f else if (layer == Layer.NUMPAD) 26f else if (layer == Layer.LETTERS) 23f else 22f) * d }
            KeyKind.Language -> { text.typeface = semibold; text.textSize = 16 * d }
            KeyKind.Paste -> {   // one line of the copy, shortened to the chip
                text.typeface = Typeface.DEFAULT; text.textSize = 14 * d; text.color = fg
                var line = t.replace(Regex("\\s+"), " ").trim()
                val maxW = k.frame.width() - 20 * d
                if (text.measureText(line) > maxW) { while (line.isNotEmpty() && text.measureText("$line…") > maxW) line = line.dropLast(1); line += "…" }
                t = line
            }
            KeyKind.Return -> { text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text.textSize = 16 * d }
            else -> { text.typeface = Typeface.DEFAULT; text.textSize = 16 * d }
        }
        var y = k.frame.centerY() - (text.descent() + text.ascent()) / 2 - d
        // , and . beside the space bar: on the baseline they sat at the key's bottom edge; centre their ink, a little low
        if (k.kind is KeyKind.Char && (t == "," || t == ".") && k.frame.top >= (keys.firstOrNull { it.kind == KeyKind.Space }?.frame?.top ?: Float.MAX_VALUE)) {
            text.getTextBounds(t, 0, 1, inkBounds)
            y = k.frame.centerY() + 3 * d - inkBounds.exactCenterY()
        }
        c.drawText(t, k.frame.centerX(), y, text)
    }

    private fun drawBar(c: Canvas) {
        val b = barRect()
        if (autofillShown) return
        if (nudge.visible && suggestions.isEmpty()) { tmp.set(b); tmp.inset(2 * d, 2 * d); nudge.draw(c, tmp); return }
        if (toolsShown) return   // the tools are keys: drawn with the others
        val n = columns
        val items = suggestions
        for (i in 0 until n) {
            val it = items.getOrNull(i) ?: continue
            tmp.set(cellX(i) + 2 * d, b.top + 2 * d, cellX(i + 1) - 2 * d, b.bottom - 2 * d)
            if (it.kind == Suggestion.Kind.PHRASE) { drawPhraseChip(c, it.text); continue }
            if (it.highlighted) { fill.color = raisedColor; c.drawRoundRect(tmp, 8 * d, 8 * d, fill) }
            text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = (if (it.kind == Suggestion.Kind.EMAIL) 15f else 17f) * d
            var s = if (it.quoted) "“${it.text}”" else it.text
            while (text.measureText(s) > tmp.width() - 8 * d && s.length > 3) s = s.substring(0, s.length / 2 - 1) + "…" + s.substring(s.length / 2 + 1)
            c.drawText(s, tmp.centerX(), tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
        fill.color = (fg and 0xFFFFFF) or (0x2E shl 24)   // 0.18, no line next to a highlighted cell, like the system strip
        for (i in 0 until n - 1) {
            fun boxed(s: Suggestion?) = s?.highlighted == true || s?.kind == Suggestion.Kind.PHRASE
            val hidden = items.size < 2 || boxed(items.getOrNull(i)) || boxed(items.getOrNull(i + 1))
            if (!hidden) c.drawRect(cellX(i + 1) - 0.5f * d, b.top + b.height() * 0.28f, cellX(i + 1) + 0.5f * d, b.top + b.height() * 0.72f, fill)
        }
    }

    /** A quick phrase in the strip cell `tmp`: an outlined pill with the phrase icon and the start of the text, so it
     *  never reads as the highlighted auto-correct (what Space puts in): this one only goes in on a tap. */
    private fun drawPhraseChip(c: Canvas, phrase: String) {
        tmp.inset(0f, 1 * d)
        val r = tmp.height() / 2
        fill.color = raisedColor; c.drawRoundRect(tmp, r, r, fill)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 1.5f * d; fill.color = brand
        c.drawRoundRect(tmp, r, r, fill); fill.style = Paint.Style.FILL
        val sz = (16 * d).toInt(); val x = (tmp.left + 10 * d).toInt(); val cy = tmp.centerY().toInt()
        icon(R.drawable.ic_phrases).apply { setTint(brand); setBounds(x, cy - sz / 2, x + sz, cy + sz / 2); draw(c) }
        text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = 15 * d; text.textAlign = Paint.Align.LEFT
        val left = x + sz + 6 * d; val maxW = tmp.right - 10 * d - left
        var s = PhraseBook.fill(phrase).first.replace(Regex("\\s+"), " ").trim()
        if (text.measureText(s) > maxW) { while (s.isNotEmpty() && text.measureText("$s…") > maxW) s = s.dropLast(1); s = s.trimEnd() + "…" }
        c.drawText(s, left, tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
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
        fill.color = raisedColor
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
        fill.color = raisedColor
        fill.setShadowLayer(4 * d, 0f, d, Color.argb(71, 0, 0, 0))
        c.drawRoundRect(alternatesRect, 10 * d, 10 * d, fill); fill.clearShadowLayer()
        val w = 34 * d
        for ((i, s) in alternates.withIndex()) {
            tmp.set(alternatesRect.left + 4 * d + i * w, alternatesRect.top, alternatesRect.left + 4 * d + (i + 1) * w, alternatesRect.bottom)
            if (i == alternateIndex) { fill.color = indigo; tmp.inset(d, 5 * d); c.drawRoundRect(tmp, 7 * d, 7 * d, fill); tmp.inset(-d, -5 * d) }
            text.color = if (i == alternateIndex) Color.WHITE else fg; text.typeface = Typeface.DEFAULT; text.textSize = (if (s.length > 2) 16f else 24f) * d
            c.drawText(s, tmp.centerX(), tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    // MARK: touches

    private fun capAt(x: Float, y: Float): Key? {
        for (k in keys) { if (hidden(k)) continue; tmp.set(k.frame); tmp.inset(-3 * d, -5.5f * d); if (tmp.contains(x, y)) return k }
        // the strip is not a key: a tap on an empty strip must never type the letter below
        if (barVisible && y < barRect().bottom) return null
        var best: Key? = null; var bestD = Float.MAX_VALUE
        for (k in keys) {
            if (hidden(k) || isTool(k.kind) || k.kind == KeyKind.Tools || (k.kind == KeyKind.Language && barVisible)) continue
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
        if (k.kind == KeyKind.Language && barVisible) mark.pressed()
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
                else if (e.getPointerId(i) == pointerId) touchKey?.let { finish(it) } ?: run { pointerId = -1 }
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
        if (barVisible && !toolsShown && !autofillShown && barRect().contains(x, y) && touchKey == null) {   // the strip: picks on lift, like a UIButton
            if (nudge.interactive && suggestions.isEmpty()) {
                barTarget = when { nudge.closeRect.contains(x, y) -> -2; nudge.buttonRect.contains(x, y) -> -3; else -> -1 }
                if (barTarget == -3) nudge.press(true)
                if (barTarget != -1) barPointer = id
            } else if (suggestions.isNotEmpty()) {
                val i = barCell(x)
                if (i < suggestions.size) {
                    barPointer = id; barTarget = i
                    if (suggestions[i].kind == Suggestion.Kind.EMAIL) {   // held: forget the address, and the lift picks nothing
                        val r = Runnable { if (barTarget == i) { cancelBar(); listener?.keyboardHoldSuggestion(i); feedback.play(KeyHaptics.Feel.LONG_PRESS) } }
                        barHold = r; handler.postDelayed(r, 600)
                    }
                }
            }
            return
        }
        // a new touch while another is down: the earlier key is typed now (fast two-thumb typing). First, as it may
        // change the layer (a symbol after a slide off 123 goes back to ABC): the new touch is on those keys
        touchKey?.let { finish(it) }
        val k = keyAt(x, y) ?: return
        val kind = k.kind
        pointerId = id; touchKey = k; touchStartX = x; touchStartY = y; lastX = x; lastY = y; slideFromLayer = false
        press(k, late = SystemClock.uptimeMillis() - eventTime > 50)
        when (kind) {
            is KeyKind.Char -> {
                if (compactWidth && layer != Layer.NUMPAD) popupKey = k
                startHold(450) { showAlternates(k) }
            }
            KeyKind.Backspace -> { listener?.keyboardDidTap(KeyKind.Backspace); repeatCount = 0; startHold(450) { startRepeat() } }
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

    private var barPointer = -1; private var barTarget = -1   // a cell, or -2 the nudge's ✕, -3 its button
    /** Three cells for words; addresses and quick phrases are long, so they get one or two wide cells. */
    private val columns get() = when {
        suggestions.firstOrNull()?.kind == Suggestion.Kind.EMAIL -> suggestions.size.coerceIn(1, 2)
        suggestions.any { it.kind == Suggestion.Kind.PHRASE } -> suggestions.size.coerceIn(1, 2)
        else -> 3
    }
    /** Where cell i starts (px; i = columns is the strip's end). Equal cells, but next to a quick phrase the typed word
     *  gets 2/7: it is short, and the phrase (an address, a phone number) needs the width to be read. */
    private fun cellX(i: Int): Float {
        val b = barRect(); val n = columns
        val f = if (n == 2 && suggestions.getOrNull(1)?.kind == Suggestion.Kind.PHRASE) (if (i <= 0) 0f else if (i == 1) 2f / 7 else 1f) else i.toFloat() / n
        return b.left + b.width() * f
    }
    private fun barCell(x: Float): Int = (0 until columns).firstOrNull { x < cellX(it + 1) } ?: (columns - 1)
    private var barHold: Runnable? = null
    private fun cancelBar() { barPointer = -1; barTarget = -1; nudge.press(false); barHold?.let { handler.removeCallbacks(it) }; barHold = null }
    /** Lift on the strip: pick the cell the finger went down on if it is still over it (sliding off cancels). */
    private fun barUp(x: Float, y: Float) {
        val i = barTarget; cancelBar()
        val b = barRect(); b.inset(0f, -8 * d)
        when {
            // the ✕ or the button, if that nudge is still there to take it: recorded now, the fold is only the look
            i == -2 && nudge.interactive && nudge.closeRect.contains(x, y) -> { onNudge?.invoke(nudge.kind, false); nudge.fold() }
            i == -3 && nudge.interactive && nudge.buttonRect.contains(x, y) -> { onNudge?.invoke(nudge.kind, true); nudge.fold() }
            i >= 0 && b.contains(x, y) && barCell(x) == i && i < suggestions.size -> listener?.keyboardPickSuggestion(i)
        }
    }

    private fun moved(x: Float, y: Float) {
        val dx = x - lastX; val dy = y - lastY
        lastX = x; lastY = y
        val current = touchKey ?: return
        if (cursorMode) { moveCursor(x, y, dx, dy); return }
        if (alternatesFor != null) {
            val i = (((x - alternatesRect.left - 4 * d) / (34 * d)).toInt()).coerceIn(0, alternates.size - 1)
            if (i != alternateIndex) { alternateIndex = i; feedback.play(KeyHaptics.Feel.SELECT) }
            return
        }
        val k = current.kind
        if (k == KeyKind.Backspace || k == KeyKind.Shift) return
        if (!slideFromLayer && hypot(x - touchStartX, y - touchStartY) <= 14 * d) return   // a tap wobbles
        val c = capAt(x, y) ?: return
        if (c === current) return
        tmp.set(c.frame); tmp.inset(2 * d, 2 * d)
        if (!tmp.contains(x, y)) return
        val nk = c.kind
        if (nk == KeyKind.Globe || nk == KeyKind.Backspace || nk == KeyKind.Shift) return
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
            KeyKind.Backspace, KeyKind.Shift, is KeyKind.Layer -> {}   // handled on touch-down
            KeyKind.Tools -> { toolsForced = true; invalidate() }
            else -> {
                toolsForced = false
                lastTapPoint = touchStartX / d to touchStartY / d
                listener?.keyboardDidTap(kind)
                if (wasSlide && kind is KeyKind.Char) listener?.keyboardDidTap(KeyKind.Layer(Layer.LETTERS))
            }
        }
        reset()
    }

    /** A fresh start when the keyboard appears: no key held (a touch cut off when it last went away must not hold on). */
    fun resetTouches() {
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
    }

    private fun startHold(ms: Long, f: () -> Unit) { cancelHold(); val r = Runnable { hold = null; f(); invalidate() }; hold = r; handler.postDelayed(r, ms) }
    private fun cancelHold() { hold?.let { handler.removeCallbacks(it) }; hold = null }

    private fun startRepeat() {
        val r = object : Runnable { override fun run() { repeatCount++; listener?.keyboardBackspaceRepeat(repeatCount); feedback.play(KeyHaptics.Feel.REPEAT); handler.postDelayed(this, 90) } }
        hold = r; handler.postDelayed(r, 90)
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
        alternateIndex = 0
        val w = 34 * d; val h = 46 * d
        val total = alternates.size * w + 8 * d
        var x = k.frame.left - 4 * d
        if (x + total > width - 2 * d) x = width - 2 * d - total
        x = max(2 * d, x)
        alternatesRect.set(x, max(0f, k.frame.top - h - 6 * d), x + total, max(0f, k.frame.top - h - 6 * d) + h)
        alternatesFor = k
        feedback.play(KeyHaptics.Feel.LONG_PRESS)
    }
}
