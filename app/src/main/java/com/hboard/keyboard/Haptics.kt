package com.hboard.keyboard

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * Low-latency haptics tuned for typing.
 *
 * Every effect is pre-built once (no allocation on the touch path) and fired on ACTION_DOWN.
 * On phones with a modern actuator (Pixel, Galaxy S, most 2021+ flagships) we use Android's
 * haptic *primitives* — very short, crisp "clicks" and "ticks" designed for UI — scaled by the
 * user's intensity. Older phones fall back to predefined effects, then to a tuned one-shot pulse.
 */
class Haptics(context: Context, private val prefs: Prefs) {

    enum class Kind { KEY, FUNCTION, SPACE, DELETE, ENTER, RELEASE, TICK, LONG_PRESS, GESTURE }

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    } catch (_: Exception) { null }

    private val hasVibrator = vibrator?.hasVibrator() == true

    /** True when this phone supports the crisp haptic primitives (best quality). */
    val supportsPrimitives: Boolean = Build.VERSION.SDK_INT >= 30 && hasVibrator && try {
        vibrator!!.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK, VibrationEffect.Composition.PRIMITIVE_TICK)
    } catch (_: Throwable) { false }

    private val touchAttrs: Any? = when {
        Build.VERSION.SDK_INT >= 33 -> VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
        else -> AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    }

    private var cacheSig = ""
    private val effects = HashMap<Kind, VibrationEffect?>()

    fun describe(): String = when {
        !hasVibrator -> "Este aparelho não tem motor de vibração"
        supportsPrimitives -> "Motor háptico moderno detectado: usando cliques de alta precisão"
        Build.VERSION.SDK_INT >= 29 -> "Usando efeitos de toque do Android"
        else -> "Usando pulsos curtos calibrados"
    }

    private fun rebuild() {
        val sig = "${prefs.hapticMode}|${prefs.hapticStrength}|${prefs.vibrationMs}"
        if (sig == cacheSig) return
        cacheSig = sig
        effects.clear()
        if (!hasVibrator) return
        val s = (prefs.hapticStrength / 100f).coerceIn(0.05f, 1f)
        for (k in Kind.values()) effects[k] = build(k, s)
    }

    private fun build(k: Kind, s: Float): VibrationEffect? {
        if (supportsPrimitives && Build.VERSION.SDK_INT >= 30) {
            fun comp(prim: Int, scale: Float) = VibrationEffect.startComposition().addPrimitive(prim, scale.coerceIn(0f, 1f)).compose()
            val lowTick = if (Build.VERSION.SDK_INT >= 31 && vibrator!!.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK))
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK else VibrationEffect.Composition.PRIMITIVE_TICK
            return when (k) {
                Kind.KEY -> comp(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f * s + 0.1f)
                Kind.FUNCTION -> comp(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.7f * s + 0.1f)
                Kind.SPACE -> comp(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.75f * s + 0.1f)
                Kind.DELETE -> comp(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.65f * s + 0.1f)
                Kind.ENTER -> VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, (0.85f * s + 0.1f).coerceAtMost(1f)).compose()
                Kind.RELEASE -> comp(lowTick, 0.35f * s + 0.05f)
                Kind.TICK -> comp(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f * s + 0.1f)
                Kind.GESTURE -> comp(lowTick, 0.45f * s + 0.05f)
                Kind.LONG_PRESS -> VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, (0.9f * s + 0.1f).coerceAtMost(1f))
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f * s, 40).compose()
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            return when (k) {
                Kind.KEY, Kind.DELETE -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                Kind.FUNCTION, Kind.SPACE, Kind.ENTER -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                Kind.RELEASE, Kind.TICK, Kind.GESTURE -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                Kind.LONG_PRESS -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            }.let { base ->
                // Predefined effects ignore strength; for low strengths use a short pulse instead.
                if (s < 0.35f) pulse(k, s) else base
            }
        }
        return pulse(k, s)
    }

    private fun pulse(k: Kind, s: Float): VibrationEffect {
        val base = prefs.vibrationMs.coerceIn(3, 40).toLong()
        val ms = when (k) {
            Kind.TICK, Kind.RELEASE, Kind.GESTURE -> (base * 0.5f).toLong().coerceAtLeast(2)
            Kind.LONG_PRESS -> base * 2
            Kind.SPACE, Kind.ENTER, Kind.FUNCTION -> (base * 1.2f).toLong()
            else -> base
        }
        val amp = (s * when (k) { Kind.TICK, Kind.RELEASE, Kind.GESTURE -> 160f; Kind.LONG_PRESS -> 255f; else -> 220f }).toInt().coerceIn(1, 255)
        return if (vibrator?.hasAmplitudeControl() == true) VibrationEffect.createOneShot(ms, amp) else VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
    }

    /** Fire feedback for [kind]. [view] is used for the "system" mode (OEM-tuned keyboard haptics). */
    fun perform(view: View?, kind: Kind) {
        if (!prefs.vibration) return
        if (kind == Kind.RELEASE && !prefs.hapticRelease) return
        if ((kind == Kind.TICK || kind == Kind.GESTURE) && !prefs.hapticTicks) return
        if (prefs.hapticMode == "system" && view != null) {
            val c = when (kind) {
                Kind.RELEASE -> if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_RELEASE else return
                Kind.TICK, Kind.GESTURE -> if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.TEXT_HANDLE_MOVE else HapticFeedbackConstants.CLOCK_TICK
                Kind.LONG_PRESS -> HapticFeedbackConstants.LONG_PRESS
                else -> if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
            }
            @Suppress("DEPRECATION")
            view.performHapticFeedback(c, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING or HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
            return
        }
        rebuild()
        val v = vibrator ?: return
        val e = effects[kind] ?: return
        try {
            if (Build.VERSION.SDK_INT >= 33) v.vibrate(e, touchAttrs as VibrationAttributes)
            else @Suppress("DEPRECATION") v.vibrate(e, touchAttrs as AudioAttributes)
        } catch (_: Exception) {}
    }
}
