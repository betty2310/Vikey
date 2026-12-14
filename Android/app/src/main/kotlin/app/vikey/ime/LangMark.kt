package app.vikey.ime

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The top bar's corner: a two-way switch, 🇻🇳 on the left and 🇬🇧 on the right, with a thumb under the language in use
 * (betty2310 picked it over a pill that grew into "Tiếng Việt" and ran under the clipboard pill). The switch keeps one
 * size, so it never covers the tools. The language that is off shows as a grey flag. When the keyboard comes up, the
 * mark first opens as [Vi] Vikey with the letters springing in, then folds into the switch; the tools wait for it
 * (toolsAlpha). Purely visual: KeyboardView routes taps on the corner to the language key under it. Drawn on the
 * keyboard's canvas; the animations are functions of the time since they started (UIKit's springs, approximated).
 */
class LangMark(private val view: View, private val d: Float) {
    var dark = false
    /** The switch's track: the colour of the top bar's pills. */
    var keyFill = Color.WHITE
    var vietnamese = true; private set

    private enum class Mode { REST, INTRO, SWITCH }
    private var mode = Mode.REST
    private var start = 0L
    private var pressedAt = 0L
    /** Where the thumb was when the switch started (0 under VI, 1 under EN): a second tap mid-way starts from there. */
    private var switchFrom = 0f

    private val brand get() = if (dark) Color.rgb(140, 135, 255) else Color.rgb(79, 70, 229)
    private val indigo = Color.rgb(79, 70, 229)
    private val ink get() = if (dark) Color.WHITE else Color.BLACK
    private val quiet get() = if (dark) Color.rgb(170, 170, 176) else Color.rgb(60, 60, 67)
    private val thumbFill get() = if (dark) Color.rgb(52, 52, 57) else Color.WHITE

    private fun font(weight: Int) = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, weight, false) else Typeface.DEFAULT_BOLD
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = font(700) }
    private val flagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font(700) }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = font(900); color = Color.WHITE }
    private val layerPaint = Paint()
    private val saturation = ColorMatrix()
    private val word = "Vikey"
    private val r = RectF()

    /** Flags where the emoji font has them (every phone from Android 8 does); VI and EN otherwise. */
    val flags by lazy { flagPaint.hasGlyph(VI_FLAG) && flagPaint.hasGlyph(EN_FLAG) }
    /** The language's mark: its flag, or VI / EN. */
    fun code(vi: Boolean) = if (flags) (if (vi) VI_FLAG else EN_FLAG) else (if (vi) "VI" else "EN")

    val animating get() = mode != Mode.REST || SystemClock.uptimeMillis() - pressedAt < 330

    /** The top bar's tools and words while the mark opens: hidden, then fading in as it folds into the switch. */
    val toolsAlpha: Float get() {
        if (mode != Mode.INTRO) return 1f
        val tc = (SystemClock.uptimeMillis() - start) / 1000.0 - COLLAPSE
        return if (tc <= 0) 0f else easeOut(tc, 0.3, 0.35).toFloat()
    }

    fun setLanguage(vi: Boolean, animated: Boolean) {
        if (vi == vietnamese) return
        val from = position(SystemClock.uptimeMillis())
        vietnamese = vi
        if (!animated || mode == Mode.INTRO) { if (mode != Mode.INTRO) mode = Mode.REST; view.invalidate(); return }
        switchFrom = from; mode = Mode.SWITCH; start = SystemClock.uptimeMillis()
        view.postInvalidateOnAnimation()
    }

    /** A finger on the corner: the switch dims a little, like a key being pressed. */
    fun pressed() { if (mode == Mode.INTRO) return; pressedAt = SystemClock.uptimeMillis(); view.postInvalidateOnAnimation() }

    /** The keyboard came up: the mark has its moment, then becomes the language switch. */
    fun playIntro() { mode = Mode.INTRO; start = SystemClock.uptimeMillis(); view.postInvalidateOnAnimation() }

    // MARK: timing (seconds)

    /** A UIKit-style spring from 0 to 1 over `dur` with this damping ratio (overshoots below 1). */
    private fun spring(t: Double, delay: Double, dur: Double, damping: Double): Double {
        val x = t - delay
        if (x <= 0) return 0.0
        if (x >= dur) return 1.0
        val w0 = 4.6 / (damping * dur)
        val wd = w0 * sqrt(1 - damping * damping)
        return 1 - exp(-damping * w0 * x) * (cos(wd * x) + damping * w0 / wd * sin(wd * x))
    }
    private fun easeIn(t: Double, delay: Double, dur: Double): Double { val x = ((t - delay) / dur).coerceIn(0.0, 1.0); return x * x }
    private fun easeOut(t: Double, delay: Double, dur: Double): Double { val x = ((t - delay) / dur).coerceIn(0.0, 1.0); return 1 - (1 - x) * (1 - x) }
    private fun linear(t: Double, delay: Double, dur: Double) = ((t - delay) / dur).coerceIn(0.0, 1.0)
    private fun mix(a: Float, b: Float, p: Double) = (a + (b - a) * p).toFloat()

    /** The thumb: 0 under VI, 1 under EN, a little past either end while it springs. */
    private fun position(now: Long): Float {
        val target = if (vietnamese) 0f else 1f
        if (mode != Mode.SWITCH) return target
        return mix(switchFrom, target, spring((now - start) / 1000.0, 0.0, SWITCH_SECONDS, 0.72))
    }

    /** Draws the switch in the rect at (x0, y0), w × h px. */
    fun draw(c: Canvas, x0: Float, y0: Float, w: Float, h: Float) {
        val now = SystemClock.uptimeMillis()
        val t = (now - start) / 1000.0
        if (mode == Mode.INTRO && t >= INTRO_SECONDS) mode = Mode.REST
        if (mode == Mode.SWITCH && t >= SWITCH_SECONDS) mode = Mode.REST
        label.textSize = 15 * d; flagPaint.textSize = 19 * d; letterPaint.textSize = 16.5f * d; tilePaint.textSize = 10.5f * d
        if (mode == Mode.INTRO) drawIntro(c, x0, y0, w, h, t)
        else {
            val pressed = (now - pressedAt) / 1000.0
            val alpha = if (pressed < 0.08) mix(1f, 0.6f, pressed / 0.08) else if (pressed < 0.33) mix(0.6f, 1f, easeOut(pressed, 0.08, 0.25)) else 1f
            val layer = if (alpha < 1f) c.saveLayerAlpha(x0, y0, x0 + w, y0 + h, (255 * alpha).toInt()) else -1
            drawSwitch(c, x0, y0, w, h, position(now))
            if (layer >= 0) c.restoreToCount(layer)
        }
        if (animating) view.postInvalidateOnAnimation()
    }

    private fun drawSwitch(c: Canvas, x0: Float, y0: Float, w: Float, h: Float, pos: Float) {
        r.set(x0, y0, x0 + w, y0 + h)
        fill.color = keyFill; c.drawRoundRect(r, h / 2, h / 2, fill)
        // the thumb: stretches a little on its way across, like a drop of water
        val inset = 3 * d; val half = (w - 2 * inset) / 2; val th = h - 2 * inset
        val q = pos.coerceIn(0f, 1f)
        val tw = half * (1 + 0.14f * 4 * q * (1 - q))
        val cx = x0 + inset + half / 2 + pos * half
        r.set(cx - tw / 2, y0 + inset, cx + tw / 2, y0 + inset + th)
        r.offset(((x0 + inset) - r.left).coerceAtLeast(0f) - (r.right - (x0 + w - inset)).coerceAtLeast(0f), 0f)
        if (!dark) { fill.color = Color.argb(30, 0, 0, 0); r.offset(0f, 0.75f * d); c.drawRoundRect(r, th / 2, th / 2, fill); r.offset(0f, -0.75f * d) }
        fill.color = thumbFill; c.drawRoundRect(r, th / 2, th / 2, fill)
        // the flags: the one in use in colour, the other grey and faded
        for (i in 0..1) {
            val on = (1 - abs(pos - i)).coerceIn(0f, 1f)
            val lx = x0 + inset + half / 2 + i * half; val cy = y0 + h / 2
            if (flags) {
                val layer = if (on < 1f) {
                    saturation.setSaturation(on); layerPaint.colorFilter = ColorMatrixColorFilter(saturation)
                    layerPaint.alpha = (255 * (0.45f + 0.55f * on)).toInt()
                    c.saveLayer(lx - half / 2, y0, lx + half / 2, y0 + h, layerPaint)
                } else -1
                c.drawText(code(i == 0), lx, cy - (flagPaint.descent() + flagPaint.ascent()) / 2, flagPaint)
                if (layer >= 0) c.restoreToCount(layer)
            } else {
                label.color = blend(quiet, brand, on)
                c.drawText(code(i == 0), lx, cy - 0.5f * d - (label.descent() + label.ascent()) / 2, label)
            }
        }
    }

    private fun blend(a: Int, b: Int, p: Float) = Color.rgb(
        mix(Color.red(a).toFloat(), Color.red(b).toFloat(), p.toDouble()).toInt(),
        mix(Color.green(a).toFloat(), Color.green(b).toFloat(), p.toDouble()).toInt(),
        mix(Color.blue(a).toFloat(), Color.blue(b).toFloat(), p.toDouble()).toInt())

    private fun capsule(c: Canvas, x: Float, y: Float, w: Float, h: Float) {
        r.set(x, y, x + w, y + h)
        fill.color = keyFill; c.drawRoundRect(r, h / 2, h / 2, fill)
    }

    private fun drawIntro(c: Canvas, x0: Float, y0: Float, sw: Float, H: Float, t: Double) {
        val tileS = 21 * d
        val widths = word.map { letterPaint.measureText(it.toString()) }
        val wide = 12 * d + tileS + 7 * d + widths.sum() + 14 * d
        val tc = t - COLLAPSE
        // the capsule: springs out from the switch to the wide mark, then back
        val out = spring(t, 0.0, 0.6, 0.72)
        var capW = mix(sw, wide, out)
        val capScale = mix(0.6f, 1f, out)
        val capAlpha = min(1.0, out * 1.6).toFloat()
        if (tc > 0) capW = mix(wide, sw, spring(tc, 0.12, 0.5, 0.75))
        r.set(x0, y0, x0 + capW, y0 + H)
        val cx = r.centerX(); val cy = r.centerY()
        c.save(); c.scale(capScale, capScale, cx, cy)
        val layer = if (capAlpha < 1f) c.saveLayerAlpha(r, (255 * capAlpha).toInt()) else -1
        capsule(c, x0, y0, capW, H)
        // the tile: pops in turning, spins out in the collapse
        val tileP = spring(t, 0.08, 0.55, 0.55)
        var tileAlpha = 1.0; var tileRot = -60.0 * (1 - tileP); var tileScale = 0.01 + 0.99 * tileP
        if (tc > 0) { val q = easeIn(tc, 0.05, 0.3); tileAlpha = 1 - q; tileScale = 1 - 0.8 * q; tileRot = 90.0 * q }
        if (tileAlpha > 0) {
            r.set(x0 + 12 * d, y0 + (H - tileS) / 2, x0 + 12 * d + tileS, y0 + (H + tileS) / 2)
            c.save(); c.rotate(tileRot.toFloat(), r.centerX(), r.centerY()); c.scale(tileScale.toFloat(), tileScale.toFloat(), r.centerX(), r.centerY())
            fill.color = indigo; fill.alpha = (255 * tileAlpha).toInt(); c.drawRoundRect(r, 6 * d, 6 * d, fill)
            tilePaint.alpha = (255 * tileAlpha).toInt()
            c.drawText("Vi", r.centerX(), r.centerY() - (tilePaint.descent() + tilePaint.ascent()) / 2, tilePaint)
            c.restore()
        }
        // the letters: rise one after another; "key" drops away right to left, "Vi" settles over the switch's VI side
        var x = x0 + 12 * d + tileS + 7 * d
        val viW = widths[0] + widths[1]
        var vx = x0 + 3 * d + (sw - 6 * d) / 4 - viW / 2
        val switchIn = if (tc > 0.3) linear(tc, 0.3, 0.25) else 0.0
        for ((i, ch) in word.withIndex()) {
            val p = spring(t, 0.16 + i * 0.045, 0.5, 0.6)
            var alpha = min(1.0, p * 1.4); var dy = 10 * d * (1 - p); var scale = 1.0; var lx = x
            var color = if (i >= 2) brand else ink
            if (tc > 0) {
                if (i >= 2) { val q = easeIn(tc, (4 - i) * 0.04, 0.28); alpha = 1 - q; dy = (9 * d * q).toDouble(); scale = 1 - 0.3 * q }
                else { lx = mix(x, vx, spring(tc, 0.12, 0.5, 0.75)); color = brand; alpha = 1 - switchIn }
            }
            if (alpha > 0) {
                letterPaint.color = color; letterPaint.alpha = (255 * alpha.coerceIn(0.0, 1.0)).toInt()
                val baseY = y0 + H / 2 - (letterPaint.descent() + letterPaint.ascent()) / 2
                c.save(); c.scale(scale.toFloat(), scale.toFloat(), lx + widths[i] / 2, y0 + H / 2)
                c.drawText(ch.toString(), lx, baseY + dy.toFloat(), letterPaint)
                c.restore()
            }
            x += widths[i]
            if (i < 2) vx += widths[i]
        }
        if (layer >= 0) c.restoreToCount(layer)
        c.restore()
        // the switch fades in where the capsule folded
        if (switchIn > 0) {
            val l = c.saveLayerAlpha(x0, y0, x0 + sw, y0 + H, (255 * switchIn).toInt())
            drawSwitch(c, x0, y0, sw, H, if (vietnamese) 0f else 1f)
            c.restoreToCount(l)
        }
    }

    companion object {
        const val VI_FLAG = "\uD83C\uDDFB\uD83C\uDDF3"   // 🇻🇳
        const val EN_FLAG = "\uD83C\uDDEC\uD83C\uDDE7"   // 🇬🇧 (betty2310 picked the UK flag)
        /** When the opening folds into the switch. */
        private const val COLLAPSE = 1.45
        private const val SWITCH_SECONDS = 0.5
        /** Tests and renders: how long the opening lasts. */
        const val INTRO_SECONDS = 2.2
    }
}
