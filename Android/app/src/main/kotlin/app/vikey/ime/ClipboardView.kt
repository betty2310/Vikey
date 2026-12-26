package app.vikey.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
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
 * it, a long press shows Delete. Clipboard history (like Gboard's): copied text and images, pinned copies first, then
 * the others, newest first, two to a row; a tap pastes, a long press shows Pin and Delete. The Clipboard header shows
 * how much of the 10 MB (text) and the 30 MB (images) the history uses.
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
        fun imagePaste(image: ClipboardImages.Image)
        fun imagePin(image: ClipboardImages.Image, pinned: Boolean)
        fun imageDelete(image: ClipboardImages.Image)
    }

    enum class Tab { PHRASES, CLIPBOARD }

    companion object {
        /** Cards drawn at most: the history can hold many thousand small copies. */
        const val SHOWN = 200
        private const val HEADER_H = 48f
        /** Thumbnails, decoded off the main thread and kept for the next opening (about 12 MB at most). */
        private val thumbs = object : android.util.LruCache<String, android.graphics.Bitmap>(12 * 1024 * 1024) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
        }
        private val decoder = java.util.concurrent.Executors.newSingleThreadExecutor()
    }

    var listener: Listener? = null
    var colors = KeyboardColors.of(ctx, false)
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
    private var images: List<ClipboardImages.Image> = emptyList()
    /** Where an image's private copy is (VikeyIME's ClipboardImages). */
    var imageFile: (ClipboardImages.Image) -> java.io.File = { java.io.File(it.name) }
    /** False: the field takes no images, so their cards are dimmed and a note says why. */
    var imagesTaken = true
        set(v) { if (field != v) { field = v; render() } }
    private val imageCardViews = ArrayList<Pair<String, View>>()
    /** The image cards on screen (debug builds' live checks). */
    fun imageCards(): List<Pair<String, View>> = imageCardViews
    private var bytes = 0L
    private var phrases: List<Phrase> = emptyList()
    var tab = Tab.CLIPBOARD
        set(v) { if (field != v) { field = v; openCard = null; scroll.scrollTo(0, 0); render() } }

    private val fg get() = colors.text
    private val secondary get() = colors.secondary
    private val card get() = colors.key   // the keys' fill on the panel
    private val brand get() = colors.accent

    init {
        orientation = VERTICAL
        val header = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // the header takes the top bar's place: the padding centres its row where the bar's icons are
        val side = KeyboardView.keyMargin - KeyboardView.panelInset; val itemH = Math.round(KeyboardView.ITEM_H * d)
        val top = 2 * (KeyboardView.itemTop - KeyboardView.panelInset + KeyboardView.ITEM_H / 2) - HEADER_H
        header.setPadding(Math.round(side * d), Math.round(maxOf(0f, top) * d), Math.round((side + 4) * d), 0)
        back.setImageResource(R.drawable.ic_chevron_left)
        back.setPadding(0, (7 * d).toInt(), 0, (7 * d).toInt())
        back.setOnClickListener { listener?.clipClose() }
        for ((t, which) in listOf(phrasesTab to Tab.PHRASES, clipTab to Tab.CLIPBOARD)) {
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); t.gravity = Gravity.CENTER
            t.setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
            t.setOnClickListener { tab = which }
        }
        usage.gravity = Gravity.END or Gravity.CENTER_VERTICAL; usage.maxLines = 2   // text, then images: smaller where they would not fit beside the tabs
        val most = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics).toInt()
        usage.setAutoSizeTextTypeUniformWithConfiguration((8 * d).toInt(), most, 1, TypedValue.COMPLEX_UNIT_PX)
        newPhrase.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); newPhrase.typeface = Typeface.DEFAULT_BOLD
        newPhrase.setPadding((8 * d).toInt(), (8 * d).toInt(), 0, (8 * d).toInt()); newPhrase.setOnClickListener { listener?.phraseNew() }
        header.addView(back, LayoutParams((KeyboardView.TOOL_W * d).toInt(), itemH))
        header.addView(phrasesTab, LayoutParams(LayoutParams.WRAP_CONTENT, itemH).apply { marginStart = (6 * d).toInt() })
        header.addView(clipTab, LayoutParams(LayoutParams.WRAP_CONTENT, itemH).apply { marginStart = (2 * d).toInt() })
        header.addView(usage, LayoutParams(0, itemH, 1f).apply { marginStart = (6 * d).toInt() })
        header.addView(newPhrase)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, (HEADER_H * d).toInt()))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        list.setPadding((6 * d).toInt(), 0, (6 * d).toInt(), (6 * d).toInt())
    }

    fun show(entries: List<ClipboardHistory.Entry>, bytes: Long, images: List<ClipboardImages.Image>) {
        shown = entries; this.bytes = bytes; this.images = images
        val open = openCard
        if (open != null && !open.startsWith("\u0000") && entries.none { it.text == open } && images.none { "\u0001" + it.name == open }) openCard = null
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
        for ((t, which) in listOf(phrasesTab to Tab.PHRASES, clipTab to Tab.CLIPBOARD)) {
            val on = tab == which
            t.text = str(if (which == Tab.PHRASES) R.string.phrases_title else R.string.clip_title)
            t.setTextColor(if (on) colors.onSelected else secondary); t.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            t.background = if (on) rounded(colors.selected, KeyboardView.KEY_R) else null
        }
        usage.setTextColor(secondary)
        newPhrase.setTextColor(brand); newPhrase.text = str(R.string.phrases_new_short)
        newPhrase.visibility = if (tab == Tab.PHRASES) View.VISIBLE else View.GONE
        usage.text = if (tab != Tab.CLIPBOARD) "" else str(R.string.clip_usage).format(shown.size, size(bytes), "%.0f MB".format(ClipboardHistory.MAX_BYTES / 1048576.0)) +
            (if (images.isEmpty()) "" else "\n" + str(if (images.size == 1) R.string.clip_image_usage_one else R.string.clip_image_usage).format(images.size, size(images.sumOf { it.bytes }), "%.0f MB".format(ClipboardImages.MAX_BYTES / 1048576.0)))
        back.setColorFilter(colors.onTool)
        back.background = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_pressed), rounded(colors.pressedTool, KeyboardView.KEY_R)) }
        list.removeAllViews(); imageCardViews.clear()
        if (tab == Tab.PHRASES) {
            if (phrases.isEmpty()) { empty(R.string.phrases_empty); return }
            for ((i, p) in phrases.withIndex()) list.addView(phraseView(i, p), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt()) })
            return
        }
        if (shown.isEmpty() && images.isEmpty()) { empty(R.string.clip_empty); return }
        if (!imagesTaken && images.isNotEmpty()) list.addView(TextView(context).apply {
            text = str(R.string.clip_image_note); setTextColor(secondary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding((10 * d).toInt(), (2 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // text and images in one list, newest first, the pinned ones on top
        val all = shown.map { Triple(it.pinned, it.time, it as Any) } + images.map { Triple(it.pinned, it.time, it as Any) }
        val ordered = all.sortedWith(compareBy<Triple<Boolean, Long, Any>> { !it.first }.thenByDescending { it.second }).map { it.third }.take(SHOWN)
        for (row in ordered.chunked(2)) {
            val line = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (e in row) line.addView(if (e is ClipboardImages.Image) imageCardView(e) else cardView(e as ClipboardHistory.Entry), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt()) })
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
        gravity = Gravity.CENTER; background = rounded(colors.panel, 8f)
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
            background = rounded(colors.panel, 6f)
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
            addView(action(str(R.string.clip_delete), colors.error) { listener?.phraseDelete(p) }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        box.setOnClickListener { if (openCard != null) { openCard = null; render() } else listener?.phraseInsert(p) }
        box.setOnLongClickListener { openCard = if (openCard == key) null else key; render(); true }
        return box
    }

    /** A copied image: its thumbnail, cropped to the card. A tap pastes it; a long press shows Pin and Delete. */
    private fun imageCardView(e: ClipboardImages.Image): View {
        val key = "\u0001" + e.name
        val box = LinearLayout(context).apply {
            orientation = VERTICAL; background = rounded(card, 12f)
            setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
            contentDescription = str(R.string.clip_image)
            alpha = if (imagesTaken) 1f else 0.45f
        }
        val top = FrameLayout(context)
        val thumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(colors.panel, 9f); clipToOutline = true
        }
        top.addView(thumb, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (96 * d).toInt()))
        val cached = thumbs.get(e.name)
        if (cached != null) thumb.setImageBitmap(cached) else {
            val file = imageFile(e)
            decoder.execute {
                val bmp = decodeThumb(file) ?: return@execute
                thumbs.put(e.name, bmp)
                thumb.post { thumb.setImageBitmap(bmp) }
            }
        }
        if (e.pinned) top.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_pin); setColorFilter(brand); background = rounded(card, 10f)
            setPadding((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
        }, FrameLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt(), Gravity.END or Gravity.TOP).apply { setMargins(0, (4 * d).toInt(), (4 * d).toInt(), 0) })
        box.addView(top)
        if (openCard == key) {
            val actions = LinearLayout(context).apply { orientation = HORIZONTAL; setPadding((4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt(), (2 * d).toInt()) }
            actions.addView(action(str(if (e.pinned) R.string.clip_unpin else R.string.clip_pin), brand) { listener?.imagePin(e, !e.pinned) },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * d).toInt() })
            actions.addView(action(str(R.string.clip_delete), colors.error) { listener?.imageDelete(e) },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            box.addView(actions)
            box.alpha = 1f   // its actions work in any field
            // a card low in the panel would open its buttons below the edge: scroll them into view
            box.post { box.requestRectangleOnScreen(android.graphics.Rect(0, 0, box.width, box.height), false) }
        }
        box.setOnClickListener { if (openCard != null) { openCard = null; render() } else listener?.imagePaste(e) }
        box.setOnLongClickListener { openCard = if (openCard == key) null else key; render(); true }
        imageCardViews.add(e.name to box)
        return box
    }

    /** About 512 px on the long side: enough for a card, a small part of a screenshot's memory. */
    private fun decodeThumb(file: java.io.File): android.graphics.Bitmap? = try {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.path, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 512) sample *= 2
        android.graphics.BitmapFactory.decodeFile(file.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) { null }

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
            actions.addView(action(str(R.string.clip_delete), colors.error) { listener?.clipDelete(e.text) },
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
