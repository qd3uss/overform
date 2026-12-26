package io.github.qd3uss.overform

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK
import android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
import android.os.VibrationEffect.Composition.PRIMITIVE_THUD
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK
import android.os.Vibrator

/** The language of vibration: every event can be told by touch. */
object Buzz {
    fun tick(c: Context) = play(c, 10) { addPrimitive(PRIMITIVE_LOW_TICK, 0.5f) }
    fun go(c: Context) = play(c, 25) { addPrimitive(PRIMITIVE_QUICK_RISE, 0.45f).addPrimitive(PRIMITIVE_TICK, 0.7f) }
    fun stop(c: Context) = play(c, 60) { addPrimitive(PRIMITIVE_THUD, 0.9f) }
    fun ask(c: Context) = play(c, 40) { addPrimitive(PRIMITIVE_CLICK, 0.8f).addPrimitive(PRIMITIVE_CLICK, 0.8f, 110) }
    fun goal(c: Context) = play(c, 20) { addPrimitive(PRIMITIVE_TICK, 0.8f).addPrimitive(PRIMITIVE_CLICK, 0.6f, 50) }
    fun done(c: Context) = play(c, 80) { addPrimitive(PRIMITIVE_TICK, 0.5f).addPrimitive(PRIMITIVE_TICK, 0.7f, 70).addPrimitive(PRIMITIVE_QUICK_RISE, 0.7f, 50).addPrimitive(PRIMITIVE_CLICK, 1f, 20) }

    private fun play(c: Context, plain: Long, f: VibrationEffect.Composition.() -> Unit) {
        val v = c.getSystemService(Vibrator::class.java) ?: return
        val rich = v.areAllPrimitivesSupported(PRIMITIVE_CLICK, PRIMITIVE_TICK, PRIMITIVE_QUICK_RISE, PRIMITIVE_THUD, PRIMITIVE_LOW_TICK)
        val e = if (rich) VibrationEffect.startComposition().apply(f).compose() else VibrationEffect.createOneShot(plain, VibrationEffect.DEFAULT_AMPLITUDE)
        runCatching { v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY)) }
    }
}
