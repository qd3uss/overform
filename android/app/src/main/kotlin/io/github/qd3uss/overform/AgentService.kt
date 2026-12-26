package io.github.qd3uss.overform

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.delay

/** Accessibility service: eyes, hands, the touch guard and the windows on top of other apps. */
class AgentService : AccessibilityService() {
    lateinit var apps: Apps private set
    lateinit var eyes: Eyes private set
    lateinit var hands: Hands private set
    lateinit var guard: Guard private set
    lateinit var stage: Stage private set
    val settle = Settle()

    override fun onServiceConnected() {
        apps = App.get(this).apps
        eyes = Eyes(this, apps)
        hands = Hands(this, eyes, apps)
        guard = Guard(this)
        stage = Stage(this)
        hands.onTouch = { stage.mark(it) }
        registerReceiver(sleep, IntentFilter(Intent.ACTION_SCREEN_OFF))
        getSystemService(AudioManager::class.java).addOnModeChangedListener(mainExecutor, ringing)
        live = this
        App.get(this).engine.serviceReady(this)
    }

    /** Both the guard and the eyes change the service settings: only one at a time, or one would overwrite the other. */
    @Synchronized fun tune(f: android.accessibilityservice.AccessibilityServiceInfo.() -> Unit) { serviceInfo = serviceInfo.apply(f) }

    fun micro(text: String) = App.get(this).engine.micro(text)

    override fun onMotionEvent(e: MotionEvent) = guard.onMotion(e)

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.packageName == packageName) return
        settle.tick()
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> settle.jump()
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED -> App.get(this).engine.saw(e)
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean { shutdown(); return super.onUnbind(intent) }
    override fun onDestroy() { shutdown(); super.onDestroy() }

    private fun shutdown() {
        if (live !== this) return
        live = null
        runCatching { unregisterReceiver(sleep) }
        runCatching { getSystemService(AudioManager::class.java).removeOnModeChangedListener(ringing) }
        hands.go = false
        guard.close()
        eyes.close()
        stage.close()
        App.get(this).engine.serviceGone()
    }

    private val sleep = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { hands.go = false; guard.drop(); App.get(c).engine.dark() }
    }

    /** Phone call: let go of the screen at once, so that "Answer" works on the first try. */
    private val ringing = AudioManager.OnModeChangedListener { m ->
        if (m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL) { guard.drop(); App.get(this).engine.interrupt(Why.CALL) }
    }

    companion object { @Volatile var live: AgentService? = null; private set }
}

/** Notices when the screen has stopped changing. */
class Settle {
    @Volatile private var last = 0L
    fun tick() { last = SystemClock.uptimeMillis() }
    /** When a new window or page last opened. */
    @Volatile var jumped = 0L; private set
    fun jump() { jumped = SystemClock.uptimeMillis() }

    /** The screen has not changed since that moment: what was read then is still true. */
    fun stillSince(t: Long) = last < t

    /** Wait briefly for the first change, then for quiet. An endless animation holds us no longer than max. since: when the action began, the response to it could have come before we started waiting. */
    /** @return false: quiet never came, something on the screen keeps moving. */
    suspend fun quiet(max: Long, calm: Long = 170, since: Long = SystemClock.uptimeMillis()): Boolean {
        val t = SystemClock.uptimeMillis()
        while (last < since && SystemClock.uptimeMillis() - since < 260) delay(15)
        if (last < since) return true
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now - last >= calm) return true
            if (now - t >= max) return false
            delay(20)
        }
    }
}

/**
 * Touch guard. The system gives us touchscreen events before any window or gesture gets them,
 * so the person's first touch stops the agent first, and only then do we decide whether to pass it to the app.
 */
class Guard(private val svc: AgentService) {
    @Volatile var armed = false; private set
    @Volatile private var pass = false
    private var swallowing = false
    private var trace: Trace? = null
    private val main = Handler(Looper.getMainLooper())
    private val dog = Handler(HandlerThread("guard-dog").apply { start() }.looper)
    @Volatile private var beat = 0L

    /** false: the system did not hand over touches, and working unattended is not allowed. */
    fun arm(): Boolean {
        if (armed) return true
        armed = true; swallowing = false; pass = false; trace = null
        if (set(true).isFailure) { armed = false; return false }
        keyboard(false)
        beat = SystemClock.uptimeMillis()
        main.post(pulse); dog.postDelayed(watch, 1000)
        return true
    }

    fun close() { drop(); dog.looper.quitSafely() }

    /** The agent puts text straight into the field, and the keyboard would cover half the screen. The person gets it back together with control. */
    fun keyboard(on: Boolean) { runCatching { svc.softKeyboardController.showMode = if (on) AccessibilityService.SHOW_MODE_AUTO else AccessibilityService.SHOW_MODE_HIDDEN } }

    fun drop() { keyboard(true); release() }

    /** Touches go to the app again. The keyboard is left alone: it would pop up right under the finger. */
    private fun release() {
        if (!armed && !swallowing) return
        armed = false; swallowing = false
        main.removeCallbacks(pulse); dog.removeCallbacks(watch)
        set(false)
    }

    /** During a real gesture by the agent touches bypass the guard, or it would catch itself. */
    suspend fun <T> passing(block: suspend () -> T): T {
        if (!armed) return block()
        try {
            pass = true; set(false)
            delay(45) // The system does not rebuild the filter instantly; without the pause it would cancel our own gesture.
            return block()
        } finally { pass = false; if (armed) set(true) }
    }

    fun onMotion(e: MotionEvent) {
        if (pass) return
        if (armed && e.actionMasked == MotionEvent.ACTION_DOWN) { swallowing = true; trace = Trace(SystemClock.uptimeMillis(), e.x, e.y); touched(passed = false) }
        val t = trace ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> t.add(e.x, e.y, SystemClock.uptimeMillis())
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> t.messy = true
        }
        // Give the screen back once the finger is up, or the app would get the tail of the touch.
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) lifted()
    }

    private fun lifted() { val t = trace; trace = null; release(); if (t != null) App.get(svc).engine.handed(t) }

    /** Repeat the person's touch in the app: the guard no longer catches it. */
    suspend fun replay(t: Trace, swipe: Boolean): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        delay(45)
        val p = android.graphics.Path().apply { moveTo(t.x.coerceAtLeast(0f), t.y.coerceAtLeast(0f)); if (swipe) t.dots.drop(1).forEach { lineTo(it.x.coerceAtLeast(0f), it.y.coerceAtLeast(0f)) } }
        val ms = if (swipe) t.ms.coerceIn(60, 1500) else if (t.ms > 400) t.ms.coerceAtMost(1500) + 150 else 40
        val g = android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, ms)).build()
        kotlinx.coroutines.withTimeoutOrNull(ms + 1500) { kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { c ->
            val sent = svc.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: android.accessibilityservice.GestureDescription?) { if (c.isActive) c.resumeWith(Result.success(true)) }
                override fun onCancelled(d: android.accessibilityservice.GestureDescription?) { if (c.isActive) c.resumeWith(Result.success(false)) }
            }, null)
            if (!sent && c.isActive) c.resumeWith(Result.success(false))
        } } ?: false
    }

    fun touched(passed: Boolean) {
        if (!armed) return
        svc.hands.go = false
        android.util.Log.i("overform", "touch, passed=$passed")
        armed = false
        main.removeCallbacks(pulse); dog.removeCallbacks(watch)
        if (passed) set(false)
        // A glitch may mean the finger never "lifts": after two seconds the screen is free in any case.
        val mine = trace
        main.postDelayed({ if (!armed) { swallowing = false; set(false); if (mine != null && trace === mine) { mine.messy = true; lifted() } } }, 2000)
        App.get(svc).engine.taken(trace?.let { it.y < svc.eyes.screen.height() * 0.35f } == true, passed, trace?.let { svc.stage.island.contains(it.x.toInt(), it.y.toInt()) } == true)
    }

    private fun set(on: Boolean) = runCatching {
        svc.tune { motionEventSources = if (on) InputDevice.SOURCE_TOUCHSCREEN else 0 }
    }

    private val pulse = object : Runnable { override fun run() { beat = SystemClock.uptimeMillis(); if (armed) main.postDelayed(this, 400) } }

    /** The app has hung: give the screen back to the person from another thread. */
    private val watch = object : Runnable {
        override fun run() {
            if (!armed) return
            if (SystemClock.uptimeMillis() - beat > 2500) { svc.hands.go = false; armed = false; keyboard(true); set(false); App.get(svc).engine.interrupt(Why.TROUBLE); return }
            dog.postDelayed(this, 1000)
        }
    }
}
