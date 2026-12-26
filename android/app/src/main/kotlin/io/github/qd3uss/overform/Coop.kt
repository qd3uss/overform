package io.github.qd3uss.overform

import kotlin.math.hypot

/** One touch by the person, from press to release. */
class Trace(val at: Long, val x: Float, val y: Float) {
    class Dot(val x: Float, val y: Float, val t: Long)
    val dots = ArrayList<Dot>().apply { add(Dot(x, y, 0)) }
    /** A second finger or a break: such a touch cannot be repeated. */
    var messy = false
    fun add(x: Float, y: Float, t: Long) { if (dots.size < 400) dots += Dot(x, y, t - at) }
    val ms get() = dots.last().t
    fun far(slop: Float) = dots.any { hypot(it.x - x, it.y - y) > slop }
}

/**
 * Working together. The person touched the screen while the agent was driving: are they helping or stopping it?
 * Only decisions here, without the phone, so ordinary tests can check them.
 */
object Coop {
    /** PASS: helping, the touch goes to the app. TRY: nothing pressable is seen under the finger, so we try: if the app does not respond, it was meant as a stop. AGAIN: the screen changed right under the finger. STOP: aimed at an empty spot, so it is a stop. MIND: the button is irreversible, one accidental touch is not enough. TALK: the agent itself was touched, so the person has something to say to it. */
    enum class Verdict { PASS, TRY, AGAIN, STOP, MIND, TALK }

    /** live: there is something to press under the finger. was: there was on the previous screen, if it has only just changed (moved). */
    fun verdict(live: Boolean, danger: Boolean, moved: Boolean, messy: Boolean, swipe: Boolean, was: Boolean = live, agent: Boolean = false) = when {
        agent -> Verdict.TALK
        messy -> Verdict.AGAIN
        // Scrolling is harmless on a new screen too.
        swipe -> Verdict.PASS
        moved && !live && !was -> Verdict.STOP
        moved -> Verdict.AGAIN
        danger -> Verdict.MIND
        live -> Verdict.PASS
        else -> Verdict.TRY
    }

    /** How long to wait after the last touch before going on by ourselves. The longer the person is busy, the more patient we are. 0: wait until they finish. */
    fun patience(acts: Int, asked: Boolean, typing: Boolean, closed: Boolean): Long = when {
        closed || asked && acts == 0 -> 0
        typing -> 8000
        else -> (if (asked) 5000L else 3000L) + 600L * (acts - 1).coerceIn(0, 4)
    }

    /** Add to the list of what the person did: no repeats and no longer than the model needs. */
    fun note(did: MutableList<String>, what: String) {
        val w = what.trim().take(70)
        if (w.isEmpty() || did.size >= 10) return
        val last = did.lastOrNull()
        if (last != null && (last.contains(w) || w.contains(last))) { if (w.length < last.length) did[did.size - 1] = w; return }
        did += w
    }
}
