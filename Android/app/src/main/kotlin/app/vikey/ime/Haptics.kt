package app.vikey.ime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK
import android.os.Vibrator
import android.os.VibratorManager

/** Key feedback: a short, crisp vibration and an optional key sound.
 *
 *  The vibration plays on the vibrator as touch feedback (USAGE_TOUCH), so the phone's touch vibration switch, its
 *  System strength and Do Not Disturb apply to it, as they do to Gboard. Not View.performHapticFeedback(KEYBOARD_TAP):
 *  One UI may tie it to the Samsung Keyboard's own switch. Not a bare vibrate(effect): its usage is "unknown", which
 *  Android scales by the Media vibration strength. */
class KeyHaptics(ctx: Context) {
    /** What a vibration is for. Each has its own feel, as on One UI: function keys differ from letters. */
    enum class Feel { KEY, FUNCTION_KEY, LONG_PRESS, REPEAT, SELECT, CURSOR, CURSOR_LINE }

    /** Settings.OFF … Settings.STRONG. */
    var strength = Settings.MEDIUM
        set(v) { if (field != v) { field = v; effects.clear() } }
    var sound = false

    private val vibrator: Vibrator? = (if (Build.VERSION.SDK_INT >= 31)
        (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.takeIf { it.hasVibrator() }
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    /** The phone maker's tuned primitives: they stop sharply (no ringing), and they take a scale for the strength. */
    val primitives = Build.VERSION.SDK_INT >= 31 && vibrator?.areAllPrimitivesSupported(PRIMITIVE_CLICK, PRIMITIVE_TICK, PRIMITIVE_LOW_TICK) == true
    /** The motor can play a set strength (Strong's pulse then runs at [STRONG_AMPLITUDE], not the phone's default). */
    val amplitudeControl = vibrator?.hasAmplitudeControl() == true
    private val effects = HashMap<Feel, VibrationEffect?>()
    private var last = 0L

    fun play(feel: Feel) {
        val v = vibrator ?: return
        if (strength == Settings.OFF) return
        val t = SystemClock.uptimeMillis()
        if (t - last < (if (feel == Feel.CURSOR) 30 else 40)) return   // two in a row would blur into one buzz
        val e = if (effects.containsKey(feel)) effects[feel] else effect(feel).also { effects[feel] = it }
        if (e == null) return
        last = t; Diag.haptics++
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        else @Suppress("DEPRECATION") v.vibrate(e, sonification)   // Android maps sonification to touch
    }

    /** A key going down: its vibration and its sound. */
    fun press(kind: KeyKind) {
        play(if (kind is KeyKind.Char) Feel.KEY else Feel.FUNCTION_KEY)
        click(kind)
    }

    /** The key sound when it is on and the phone rings aloud, with its own sound for space, delete and return (as
     *  AOSP's keyboard). The volume form plays even with the phone's Touch sounds off: Vikey has its own switch. */
    fun click(kind: KeyKind? = null) {
        val a = audio ?: return
        if (!sound || a.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        a.playSoundEffect(when (kind) {
            KeyKind.Space -> AudioManager.FX_KEYPRESS_SPACEBAR
            KeyKind.Backspace -> AudioManager.FX_KEYPRESS_DELETE
            KeyKind.Return -> AudioManager.FX_KEYPRESS_RETURN
            else -> AudioManager.FX_KEYPRESS_STANDARD
        }, -1f)
    }

    /** null: this feel plays nothing on this phone (a light tick from a motor without tuned effects is a buzz). */
    private fun effect(feel: Feel): VibrationEffect? {
        val s = strength.coerceIn(Settings.LIGHT, Settings.STRONG)
        val key = floatArrayOf(0.5f, 0.75f, 1f)[s - 1]
        val function = minOf(key + 0.25f, 1f)
        // Strong: a short pulse, as Gboard plays with its own strength set. On Betty's Samsung the click primitive at
        // 1.0 felt weaker than Gboard, and a 20 ms pulse at full power felt too strong; 14 ms at 60% is between them.
        if (s == Settings.STRONG) when (feel) {
            Feel.KEY -> return pulse(14)
            Feel.FUNCTION_KEY -> return pulse(16)
            Feel.LONG_PRESS -> return pulse(20)
            else -> {}   // the light ticks stay ticks: a pulse per cursor step would buzz
        }
        if (primitives) return VibrationEffect.startComposition().apply {
            when (feel) {
                Feel.KEY -> addPrimitive(PRIMITIVE_CLICK, key)
                Feel.FUNCTION_KEY -> addPrimitive(PRIMITIVE_CLICK, function)
                Feel.LONG_PRESS -> { addPrimitive(PRIMITIVE_CLICK, function); addPrimitive(PRIMITIVE_TICK, 0.5f, 40) }   // a "thunk"
                Feel.REPEAT -> addPrimitive(PRIMITIVE_TICK, key)
                Feel.SELECT -> addPrimitive(PRIMITIVE_LOW_TICK, 0.4f)
                Feel.CURSOR -> addPrimitive(PRIMITIVE_LOW_TICK, 0.3f)
                Feel.CURSOR_LINE -> addPrimitive(PRIMITIVE_TICK, 0.6f)
            }
        }.compose()
        if (Build.VERSION.SDK_INT >= 29) return VibrationEffect.createPredefined(when (feel) {
            Feel.KEY -> intArrayOf(VibrationEffect.EFFECT_TICK, VibrationEffect.EFFECT_CLICK, VibrationEffect.EFFECT_HEAVY_CLICK)[s - 1]
            Feel.FUNCTION_KEY -> if (s == Settings.LIGHT) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_HEAVY_CLICK
            Feel.LONG_PRESS -> VibrationEffect.EFFECT_HEAVY_CLICK
            Feel.REPEAT, Feel.CURSOR_LINE -> VibrationEffect.EFFECT_TICK
            Feel.SELECT -> if (s == Settings.LIGHT) return null else VibrationEffect.EFFECT_TICK
            Feel.CURSOR -> return null
        })
        // Android 8 and 9: no tuned effects, so a short pulse for the keys only
        val ms = when (feel) {
            Feel.KEY, Feel.REPEAT -> 8L + 4 * s
            Feel.FUNCTION_KEY, Feel.LONG_PRESS -> 12L + 4 * s
            else -> return null
        }
        return VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
    }

    private fun pulse(ms: Long) = VibrationEffect.createOneShot(ms, if (amplitudeControl) STRONG_AMPLITUDE else VibrationEffect.DEFAULT_AMPLITUDE)

    private companion object {
        const val STRONG_AMPLITUDE = 153   // 60% of 255
        val sonification: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    }
}
