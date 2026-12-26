package io.github.qd3uss.overform

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * One transparent full-screen window that holds the whole interface on top of other apps: the frame, the island, the cards.
 * A folded card takes touches only on itself, an unfolded one also catches the first touch outside it.
 */
class Stage(private val svc: AgentService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val engine = App.get(svc).engine
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())

    val marks = mutableStateOf<Mark?>(null)
    class Mark(val box: Rect, val n: Int)
    private var count = 0

    /** A tap outside the card. */
    val outside = mutableStateOf(0)
    val back = mutableStateOf(0)

    private var root: Root? = null
    private var typing = false
    /** The person is typing or dictating into the card: it must not be folded. */
    @Volatile var draft = false
    private var card = Rect()
    /** Where the agent's own island is. It does not take touches: the guard gets them first and has to know that this one was for the agent. */
    @Volatile var island = Rect()
    /** An unfolded card: a touch outside only puts it away and does not press what is under it. */
    private var modal = false

    private val lp = LayoutParams(
        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, BASE or LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        title = svc.getString(R.string.app_name)
        softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        windowAnimations = 0
    }

    init {
        scope.launch {
            engine.face.collect { f ->
                if (f is Face.None) { hold(false); main.postDelayed(gone, 420) } else { main.removeCallbacks(gone); show() }
                if (f is Face.Work) hold(false)
                flags()
            }
        }
    }
    private val gone = Runnable { if (engine.face.value is Face.None) hide() }

    fun mark(b: Rect) = main.post { marks.value = Mark(b, ++count) }

    private fun show() {
        if (root != null) return
        root = Root(svc).also { r ->
            r.owner.start()
            r.addView(ComposeView(svc).apply { setContent { Scene(this@Stage, engine) } })
            wm.addView(r, lp)
        }
    }

    private fun hide() { root?.let { it.owner.stop(); runCatching { wm.removeViewImmediate(it) } }; root = null; card = Rect() }
    fun close() { hide(); scope.cancel() }

    /** The card reports where it is: the rest of the screen stays live. */
    fun region(r: Rect, whole: Boolean = false) {
        if (r == card && whole == modal) return
        card = r; modal = whole
        flags()
        root?.let { v -> v.post { v.touchable() } }
    }

    /** The input field asks for the keyboard: the window takes focus for that time. */
    fun hold(on: Boolean) { if (typing != on) { typing = on; flags() } }

    private fun flags() {
        val f = engine.face.value
        var x = BASE
        if (f is Face.Work || f is Face.None || card.isEmpty) x = x or LayoutParams.FLAG_NOT_TOUCHABLE
        if (typing || f is Face.Compose || f is Face.Over) x = x and LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        if (f is Face.Work || f is Face.Together && f.until > 0) x = x or LayoutParams.FLAG_KEEP_SCREEN_ON
        // The screen is the person's: the system tells us that they are tapping, but not what or where.
        if (f is Face.Together || f is Face.Hand) x = x or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        if (x == lp.flags) return
        lp.flags = x
        root?.let { runCatching { wm.updateViewLayout(it, lp) } }
    }

    private inner class Root(c: Context) : FrameLayout(c) {
        private var missed = false
        /** The keyboard, the notification shade and the navigation buttons always stay with the person. */
        fun touchable() {
            val i = rootWindowInsets
            val area = if (!modal || i == null || card.isEmpty) Rect(card) else {
                val below = maxOf(i.getInsets(WindowInsets.Type.ime()).bottom, i.getInsets(WindowInsets.Type.tappableElement()).bottom)
                Rect(0, i.getInsets(WindowInsets.Type.statusBars()).top, width, height - below).apply { union(card) }
            }
            rootSurfaceControl?.setTouchableRegion(Region(area))
        }
        override fun onApplyWindowInsets(i: WindowInsets): WindowInsets { post { touchable() }; return super.onApplyWindowInsets(i) }
        val owner = Owner()
        private val onBack = OnBackInvokedCallback { back.value++ }
        init { setViewTreeLifecycleOwner(owner); setViewTreeSavedStateRegistryOwner(owner); clipChildren = false }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, onBack)
            touchable()
        }
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { engine.touched(); return true }
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { missed = modal && !card.contains(e.x.toInt(), e.y.toInt()); if (missed) outside.value++ }
            if (missed) return true
            return super.dispatchTouchEvent(e)
        }
    }

    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val reg = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = reg
        override val savedStateRegistry get() = saved.savedStateRegistry
        fun start() { saved.performRestore(null); reg.currentState = Lifecycle.State.RESUMED }
        fun stop() { reg.currentState = Lifecycle.State.DESTROYED }
    }

    private companion object {
        const val BASE = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_HARDWARE_ACCELERATED
    }
}
