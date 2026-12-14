package app.vikey.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.vikey.R

/**
 * The panel in place of the keys, with two tabs. Phrases (PhraseBook): one to a row, in the user's order; a tap types
 * it, a long press shows Delete. Clipboard history (like Gboard's): pinned copies first, then the others, newest
 * first, two to a row; a tap pastes, a long press shows Pin and Delete. The Clipboard header shows how much of the
 * 10 MB the history uses.
 */
@SuppressLint("ViewConstructor")
class ClipboardView(ctx: Context, private val str: (Int) -> String) : LinearLayout(ctx) {
    interface Listener {
        fun clipPaste(text: String)
        fun clipPin(text: String, pinned: Boolean)
        fun clipDelete(text: String)
        fun clipClose()
        fun phraseInsert(p: Phrase)
        fun phraseDelete(p: Phrase)
        fun phraseNew()
        fun clipSaveAsPhrase(text: String)
    }

    enum class Tab { PHRASES, CLIPBOARD }

    companion object {
        /** Cards drawn at most: the history can hold many thousand small copies. */
        const val SHOWN = 200
    }

    var listener: Listener? = null
    var dark = false
    var panelColor = Color.BLACK
    private val d = resources.displayMetrics.density
    private val phrasesTab = TextView(ctx)
    private val clipTab = TextView(ctx)
    private val usage = TextView(ctx)
    private val newPhrase = TextView(ctx)
    private val back = ImageView(ctx)
    private val list = LinearLayout(ctx).apply { orientation = VERTICAL }
    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(list) }
    /** The card whose actions show: a copy's text, or "\u0000" + a phrase's index. */
    private var openCard: String? = null
    private var shown: List<ClipboardHistory.Entry> = emptyList()
    private var bytes = 0L
    private var phrases: List<Phrase> = emptyList()
    var tab = Tab.CLIPBOARD
        set(v) { if (field != v) { field = v; openCard = null; scroll.scrollTo(0, 0); render() } }

    private val fg get() = if (dark) Color.WHITE else Color.BLACK
    private val secondary get() = if (dark) Color.rgb(150, 150, 158) else Color.rgb(110, 110, 118)
    private val card get() = if (dark) Color.rgb(48, 48, 53) else Color.WHITE
    private val brand get() = if (dark) Color.rgb(158, 153, 255) else Color.rgb(79, 69, 229)

    init {
        orientation = VERTICAL
        val header = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding((6 * d).toInt(), 0, (12 * d).toInt(), 0) }
        back.setImageResource(R.drawable.ic_chevron_left)
        back.setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
        back.setOnClickListener { listener?.clipClose() }
        for ((t, which) in listOf(phrasesTab to Tab.PHRASES, clipTab to Tab.CLIPBOARD)) {
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); t.gravity = Gravity.CENTER
            t.setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            t.setOnClickListener { tab = which }
        }
        usage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        newPhrase.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); newPhrase.typeface = Typeface.DEFAULT_BOLD
        newPhrase.setPadding((8 * d).toInt(), (8 * d).toInt(), 0, (8 * d).toInt()); newPhrase.setOnClickListener { listener?.phraseNew() }
        header.addView(back, LayoutParams((40 * d).toInt(), (40 * d).toInt()))
        header.addView(phrasesTab)
        header.addView(clipTab, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = (2 * d).toInt() })
        header.addView(View(ctx), LayoutParams(0, 1, 1f))
        header.addView(usage)
        header.addView(newPhrase)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, (48 * d).toInt()))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        list.setPadding((6 * d).toInt(), 0, (6 * d).toInt(), (6 * d).toInt())
    }

    fun show(entries: List<ClipboardHistory.Entry>, bytes: Long) {
        shown = entries; this.bytes = bytes
        if (openCard != null && !openCard!!.startsWith("\u0000") && entries.none { it.text == openCard }) openCard = null
        render()
    }

    fun showPhrases(list: List<Phrase>) {
        if (list != phrases && openCard?.startsWith("\u0000") == true) openCard = null
        phrases = list; render()
    }

    fun reset() { openCard = null; scroll.scrollTo(0, 0) }

    private fun empty(id: Int) = list.addView(TextView(context).apply {
        text = str(id); setTextColor(secondary); gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding((24 * d).toInt(), (48 * d).toInt(), (24 * d).toInt(), 0)
    }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

    private fun render() {
        setBackgroundColor(panelColor)
        for ((t, which) in listOf(phrasesTab to Tab.PHRASES, clipTab to Tab.CLIPBOARD)) {
            val on = tab == which
            t.text = str(if (which == Tab.PHRASES) R.string.phrases_title else R.string.clip_title)
            t.setTextColor(if (on) fg else secondary); t.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            t.background = if (on) rounded(card, 16f) else null
        }
        usage.setTextColor(secondary)
        newPhrase.setTextColor(brand); newPhrase.text = str(R.string.phrases_new_short)
        newPhrase.visibility = if (tab == Tab.PHRASES) View.VISIBLE else View.GONE
        usage.text = if (tab == Tab.CLIPBOARD) str(R.string.clip_usage).format(shown.size, size(bytes), "%.0f MB".format(ClipboardHistory.MAX_BYTES / 1048576.0)) else ""
        back.setColorFilter(fg)
        list.removeAllViews()
        if (tab == Tab.PHRASES) {
            if (phrases.isEmpty()) { empty(R.string.phrases_empty); return }
            for ((i, p) in phrases.withIndex()) list.addView(phraseView(i, p), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt()) })
            return
        }
        if (shown.isEmpty()) { empty(R.string.clip_empty); return }
        val ordered = (shown.filter { it.pinned } + shown.filter { !it.pinned }).take(SHOWN)
        for (row in ordered.chunked(2)) {
            val line = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (e in row) line.addView(cardView(e), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt()) })
            if (row.size == 1) line.addView(View(context), LayoutParams(0, 1, 1f).apply { setMargins((3 * d).toInt(), 0, (3 * d).toInt(), 0) })
            list.addView(line)
        }
    }

    /** A short copy is bytes, not "0.0 MB". */
    private fun size(b: Long) = when {
        b < 1024 -> "$b B"
        b < 1048576 -> "%.1f KB".format(b / 1024.0)
        else -> "%.1f MB".format(b / 1048576.0)
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius * d }

    /** A button under a held card (Pin, Delete). */
    private fun action(label: String, color: Int, f: () -> Unit) = TextView(context).apply {
        text = label; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER; background = rounded(if (dark) Color.rgb(32, 32, 36) else Color.rgb(236, 237, 241), 8f)
        setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt()); setOnClickListener { openCard = null; f() }
    }

    /** A phrase: its name (and shortcut) above one line of its text; phrases are long, so one to a row. */
    private fun phraseView(i: Int, p: Phrase): View {
        val key = "\u0000$i"
        val box = LinearLayout(context).apply {
            orientation = VERTICAL; background = rounded(card, 12f)
            setPadding((12 * d).toInt(), (9 * d).toInt(), (12 * d).toInt(), (9 * d).toInt())
        }
        val head = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(context).apply {
            text = p.name; setTextColor(secondary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))   // a long name ends in "…" and never hides the shortcut
        if (p.shortcut.isNotEmpty()) head.addView(TextView(context).apply {
            text = p.shortcut; setTextColor(brand); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); typeface = Typeface.MONOSPACE
            background = rounded(if (dark) Color.rgb(32, 32, 36) else Color.rgb(236, 237, 241), 6f)
            setPadding((6 * d).toInt(), 0, (6 * d).toInt(), 0)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * d).toInt() })
        if (p.name.isNotEmpty() || p.shortcut.isNotEmpty()) box.addView(head)
        box.addView(TextView(context).apply {
            // the placeholders as the user wrote them would read as code: show the text as it goes in, without them
            text = PhraseBook.fill(p.text).first.replace(Regex("\\s+"), " ").trim().take(200)
            setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        if (openCard == key) box.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL; setPadding(0, (8 * d).toInt(), 0, 0)
            addView(action(str(R.string.clip_delete), Color.rgb(235, 87, 87)) { listener?.phraseDelete(p) }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        box.setOnClickListener { if (openCard != null) { openCard = null; render() } else listener?.phraseInsert(p) }
        box.setOnLongClickListener { openCard = if (openCard == key) null else key; render(); true }
        return box
    }

    private fun cardView(e: ClipboardHistory.Entry): View {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL; background = rounded(card, 12f)
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            minimumHeight = (64 * d).toInt()
        }
        val top = FrameLayout(context)
        top.addView(TextView(context).apply {
            text = e.text.take(400); setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            if (e.pinned) setPadding(0, 0, (18 * d).toInt(), 0)
        })
        if (e.pinned) top.addView(ImageView(context).apply { setImageResource(R.drawable.ic_pin); setColorFilter(brand) },
            FrameLayout.LayoutParams((14 * d).toInt(), (14 * d).toInt(), Gravity.END or Gravity.TOP))
        box.addView(top)
        if (openCard == e.text) {
            val actions = LinearLayout(context).apply { orientation = HORIZONTAL; setPadding(0, (8 * d).toInt(), 0, 0) }
            actions.addView(action(str(if (e.pinned) R.string.clip_unpin else R.string.clip_pin), brand) { listener?.clipPin(e.text, !e.pinned) },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * d).toInt() })
            actions.addView(action(str(R.string.clip_delete), Color.rgb(235, 87, 87)) { listener?.clipDelete(e.text) },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            box.addView(actions)
            // its own row: the card is half the panel wide, a third button would cut its words
            box.addView(action(str(R.string.clip_save_phrase), brand) { listener?.clipSaveAsPhrase(e.text) },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * d).toInt() })
        }
        box.setOnClickListener { if (openCard != null) { openCard = null; render() } else listener?.clipPaste(e.text) }
        box.setOnLongClickListener { openCard = if (openCard == e.text) null else e.text; render(); true }
        return box
    }
}
