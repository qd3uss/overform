package io.github.qd3uss.overform

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.text.InputType
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A password stays a password when the "eye" next to it shows its letters. */
val AccessibilityNodeInfo.secret: Boolean get() = isPassword || inputType.let { t ->
    val kind = t and InputType.TYPE_MASK_VARIATION
    when (t and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> kind == InputType.TYPE_TEXT_VARIATION_PASSWORD || kind == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> kind == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

/** An element the model sees. sig tells a live button from a reused list row. */
class El(val id: Int, val node: AccessibilityNodeInfo, val kind: String, val label: String, val box: Rect, val sig: String, val hint: String? = null)

class Shot(
    val v: Int, val app: String, val pkg: String, val title: String, val text: String, val hash: String,
    val els: List<El>, val keyboard: Boolean, val loading: Boolean, val blocked: String?, val windows: List<Pair<Int, Rect>>,
    /** The app itself marked this window as sensitive: sign-in, accounts, permissions. */
    val guarded: Boolean = false,
    /** What is typed into the fields, whole: the model gets only the beginning of a long text. */
    val typed: List<String> = emptyList(),
) {
    /** The same screen for those who may not see it. */
    fun veiled() = Shot(v, app, pkg, title, "", hash, emptyList(), keyboard, loading, "secure", windows, guarded)
    fun el(id: Int) = els.firstOrNull { it.id == id }
    /** Where we are and what has been typed. The person's consent holds only while this has not changed. */
    val where get() = "$pkg|$title"
    val place by lazy { "$pkg|$title|" + text.lineSequence().filter { INPUT.containsMatchIn(it) }.joinToString("|") { it.trim().substringAfter(' ').replace(" (focused)", "") } + typed.hashCode() }
    private companion object { val INPUT = Regex("^\\s*\\d+ input ") }
}

/** The eyes: capture the list of elements and the picture of the task's windows only. Our own windows and the notification shade stay out of the frame. */
class Eyes(private val svc: AgentService, private val apps: Apps) {
    private val versions = AtomicInteger()
    private val pool = Executors.newFixedThreadPool(2)
    val screen: Rect get() = svc.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds

    fun close() = pool.shutdown()

    // ——— Windows ———

    /** Top to bottom, down to and including the focused window. Everything below it is covered by a dialog. */
    fun taskWindows(): List<AccessibilityWindowInfo> {
        val all = svc.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.sortedByDescending { it.layer }
        val out = ArrayList<AccessibilityWindowInfo>()
        val whole = screen.width() * screen.height()
        for (w in all) {
            val b = Rect().also(w::getBoundsInScreen)
            if (b.isEmpty || w.isInPictureInPictureMode) continue
            out += w
            if (w.isFocused || b.width() * b.height() > whole * 0.85) break
        }
        return out
    }

    /** The screen is not for the agent right now: locked, a closed app, the notification shade or a password field. */
    fun shut(): Boolean {
        if (svc.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return true
        if (svc.windows.any { it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.isFocused }) return true
        if (svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.secret == true) return true
        return taskWindows().firstOrNull()?.root?.packageName?.toString()?.let(apps::isClosed) == true
    }

    /** A closed app is in front right now, whatever was there when the command was given. */
    fun closed(): Boolean = taskWindows().firstOrNull()?.root?.packageName?.toString()?.let(apps::isClosed) == true

    val keyboardOpen: Boolean get() = svc.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && Rect().also(it::getBoundsInScreen).height() > 200 }

    // ——— The list ———

    private class Line(val kind: String, val label: String, val value: String?, val flags: List<String>, val depth: Int, val node: AccessibilityNodeInfo, val box: Rect, val hint: String?, val full: String = "")

    @Volatile private var last: Pair<Long, Shot>? = null
    /** The last screen read, if nothing has changed since: the same screen is not walked twice. */
    fun fresh(): Shot = last?.takeIf { (at, _) -> val now = android.os.SystemClock.uptimeMillis(); svc.settle.stillSince(at) && now - at < 700 || now - ended < 150 }?.second ?: read()
    /** When reading finished. On a heavy screen it takes up to a second, and a second one right after it would tell nothing new. */
    @Volatile private var ended = 0L
    /** We are about to press or scroll: whatever was read before no longer counts. */
    fun stale() { last = null }

    fun read(): Shot { val at = android.os.SystemClock.uptimeMillis(); return scan().also { last = at to it; ended = android.os.SystemClock.uptimeMillis() } }

    /** Wide view: also shows what the app hid from accessibility services. Without it an open Gmail message is empty. */
    @Volatile private var wide = false
    /** Screens where even the wide view gave nothing: games, maps, video. */
    private val barren = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun widen(on: Boolean) {
        if (wide == on) return
        wide = on
        val f = android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        svc.tune { flags = if (on) flags or f else flags and f.inv() }
        svc.clearCache()
    }

    @Synchronized private fun scan(): Shot {
        var s = look()
        if (s.blocked != null || s.pkg.isEmpty()) return s
        // There are enough ordinary elements again: extra ones in the list only get in the way.
        if (wide && open >= 3) { widen(false); s = look() }
        if (wide || s.els.size >= 3 || s.loading || s.where in barren) return s
        widen(true)
        val full = look()
        if (full.els.size > s.els.size) return full
        if (barren.size > 200) barren.clear()
        barren += s.where; widen(false)
        return s
    }
    /** How many lines of the last capture the app shows to services by itself. */
    private var open = 0

    private fun look(): Shot {
        val v = versions.incrementAndGet()
        val wins = taskWindows()
        val roots = wins.mapNotNull { w -> w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID)?.let { w to it } }
        val main = roots.firstOrNull { it.first.isFocused } ?: roots.firstOrNull()
        val pkg = main?.second?.packageName?.toString() ?: ""
        // Only windows whose owner is known and not closed off by the person go into the frame.
        val boxes = roots.filter { (_, r) -> r.packageName?.toString()?.let { !apps.isClosed(it) } == true }.map { (w, _) -> w.id to Rect().also(w::getBoundsInScreen) }
        val locked = svc.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        if (locked) return Shot(v, "", pkg, "", "", "locked", emptyList(), false, false, "locked", boxes)
        if (apps.isClosed(pkg)) return Shot(v, apps.name(pkg), pkg, "", "", "private$pkg", emptyList(), false, false, "private", emptyList())

        val lines = ArrayList<Line>()
        var loading = false
        var guarded = false
        var seen = 0
        var heading: String? = null
        for ((w, root) in roots) {
            val clip = Rect().also(w::getBoundsInScreen)
            if (!clip.intersect(screen)) continue
            if (root.packageName?.toString()?.let(apps::isClosed) == true) continue
            val walk = Walk(clip)
            walk.visit(root, 0)
            lines += walk.lines
            if (wide) seen += walk.lines.count { it.node.isImportantForAccessibility }
            loading = loading || walk.loading
            guarded = guarded || walk.guarded
            heading = heading ?: walk.heading
        }

        open = if (wide) seen else lines.size
        val same = lines.groupingBy { it.label }.eachCount()
        val els = ArrayList<El>(lines.size)
        val sb = StringBuilder()
        val h = StringBuilder()
        val scr = screen
        val ids = numberElements(lines.map { it.label }) { i -> lines[i].let { it.kind !in setOf("text", "img", "list") && "disabled" !in it.flags } }
        for (l in lines) {
            val id = ids[els.size]
            els += El(id, l.node, l.kind, l.label, l.box, sig(l.node), l.hint)
            repeat(minOf(l.depth, 4)) { sb.append(' ') }
            sb.append(id).append(' ').append(l.kind)
            val label = l.label.ifEmpty { l.hint?.let { "#$it" } ?: if (l.kind == "list") "" else "?" }
            if (label.isNotEmpty()) sb.append(' ').append(label)
            if (l.value != null) sb.append(" = \"").append(l.value).append('"')
            if (l.kind != "list" && (l.label.isEmpty() || (l.kind != "text" && (same[l.label] ?: 0) > 1)))
                sb.append(" @").append(l.box.centerX() * 1000 / scr.width()).append(',').append(l.box.centerY() * 1000 / scr.height())
            if (l.flags.isNotEmpty()) sb.append(" (").append(l.flags.joinToString(", ")).append(')')
            sb.append('\n')
            h.append(l.kind).append(l.label).append(l.value ?: "").append(l.flags).append(l.box.top / 40).append('|')
        }
        val name = apps.name(pkg)
        val title = main?.first?.title?.toString()?.takeIf { it.isNotBlank() && it != name && it.length < 60 } ?: heading.orEmpty()
        return Shot(v, name, pkg, title, sb.toString().trimEnd(), "$pkg:${h.toString().hashCode()}", els, keyboardOpen, loading, null, boxes, guarded, lines.map { it.full }.filter { it.isNotBlank() })
    }

    fun sig(n: AccessibilityNodeInfo) = "${n.className}|${n.viewIdResourceName}|${if (n.isEditable) "" else n.text}|${n.contentDescription}"

    /** Is it still the same element: the list row could have been reused for other content. */
    fun same(el: El): Boolean {
        // An icon with no caption has only its place: in a list every row has one like it.
        if (el.label.isEmpty()) return el.kind == "input" || el.kind == "list" || Rect().also(el.node::getBoundsInScreen).let { kotlin.math.abs(it.centerY() - el.box.centerY()) < 30 && kotlin.math.abs(it.centerX() - el.box.centerX()) < 30 }
        if (el.kind == "input" || el.kind == "list" || el.kind == "text" || el.kind == "img") return true
        fun split(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
        val was = split(el.label); if (was.isEmpty()) return true
        val now = split(Walk(screen).labelOf(el.node))
        // "26 December" and "27 December", "delete draft" and "delete account" are different things: in a short caption every word matters.
        // The calendar is still moving: the "28" under the finger is already from another month, though the caption is the same.
        if (was.size <= 3) return was == now && (el.label.length > 3 || Rect().also(el.node::getBoundsInScreen).let { kotlin.math.abs(it.centerY() - el.box.centerY()) <= el.box.height() / 2 })
        // Inside a long card clocks and counters change by themselves, but someone else's card differs more.
        val both = was.count { it in now }
        return both * 5 >= was.size * 4 && both * 5 >= now.size * 4
    }

    private inner class Walk(val clip: Rect) {
        fun labelOf(n: AccessibilityNodeInfo): String { val t = ArrayList<String>(); words(n).takeIf { it.isNotEmpty() }?.let(t::add); collect(n, t, ArrayList()); return join(t) }
        val lines = ArrayList<Line>()
        var loading = false
        var guarded = false
        var heading: String? = null
        private val big = clip.width().toLong() * clip.height() * 45 / 100
        private var budget = 2500

        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (--budget < 0 || !n.isVisibleToUser) return
            if (!guarded && n.isAccessibilityDataSensitive) guarded = true
            val box = Rect().also(n::getBoundsInScreen)
            if (!box.intersect(clip) || box.width() < 6 || box.height() < 6) return
            val cls = n.className?.toString().orEmpty()
            if (cls.endsWith("ProgressBar") && n.rangeInfo == null && !n.isClickable && box.width() > 60) loading = true

            val own = words(n)
            if (heading == null && n.isHeading && own.isNotEmpty()) heading = own.take(60)
            if (n.isEditable) {
                val value = if (n.isShowingHintText) "" else n.text?.toString().orEmpty()
                val name = (n.hintText ?: n.contentDescription ?: n.labeledBy?.text)?.toString().orEmpty().flat()
                lines += Line("input", name, if (n.secret) "•".repeat(minOf(value.length, 8)) else value.flat().let { if (it.length > 300) it.take(300) + "…" else it }, flags(n), depth, n, box, short(n), if (n.secret) "" else value)
                return
            }
            if (canScroll(n)) {
                val dirs = directions(n)
                if (dirs.isNotEmpty() && box.height() > 80) {
                    lines += Line("list", n.contentDescription?.takeUnless { CODE.matches(it) }?.toString()?.flat()?.take(60).orEmpty(), null, listOf("scrolls " + dirs.joinToString("/")), depth, n, box, null)
                    children(n) { visit(it, depth + 1) }
                    return
                }
            }
            val acts = n.isClickable || n.isLongClickable || n.isCheckable
            val area = box.width().toLong() * box.height()
            if (acts && area < big) {
                val texts = ArrayList<String>()
                if (own.isNotEmpty()) texts += own
                val inner = ArrayList<AccessibilityNodeInfo>()
                collect(n, texts, inner)
                val label = join(texts)
                // An empty wrapper around a real button is not needed in the list.
                if (label.isEmpty() && inner.isNotEmpty()) { inner.forEach { visit(it, depth) }; return }
                // A wide backing with no caption and no name: no reason to press it.
                if (label.isEmpty() && box.width() > clip.width() * 0.7 && short(n) == null) return
                lines += Line(kind(n, cls, texts.size), label, null, flags(n), depth, n, box, short(n))
                inner.forEach { visit(it, depth + 1) }
                return
            }
            if (own.isNotEmpty()) lines += Line(if (cls.endsWith("Image") || cls.endsWith("ImageView")) "img" else "text", own.take(400), null, flags(n), depth, n, box, null)
            children(n) { visit(it, depth) }
        }

        /** Captions inside a card, except those that belong to nested buttons and fields. */
        private fun collect(n: AccessibilityNodeInfo, texts: MutableList<String>, inner: MutableList<AccessibilityNodeInfo>) {
            children(n) { c ->
                if (--budget < 0 || !c.isVisibleToUser) return@children
                if (c.isClickable || c.isEditable || c.isCheckable || (canScroll(c) && directions(c).isNotEmpty())) { inner += c; return@children }
                val t = words(c)
                if (t.isNotEmpty() && t !in texts) texts += t
                collect(c, texts, inner)
            }
        }
    }

    private inline fun children(n: AccessibilityNodeInfo, f: (AccessibilityNodeInfo) -> Unit) {
        for (i in 0 until n.childCount) n.getChild(i, AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST)?.let(f)
    }

    private fun words(n: AccessibilityNodeInfo): String {
        if (n.secret) return ""
        val t = n.text?.takeIf { it.isNotBlank() && !TILE.matches(it) }
        val struck = t is Spanned && t.getSpans(0, t.length, StrikethroughSpan::class.java).isNotEmpty()
        val s = (t ?: n.contentDescription?.takeUnless { CODE.matches(it) } ?: "").toString().flat()
        return if (struck && s.isNotEmpty()) "$s [crossed out]" else s
    }

    private fun kind(n: AccessibilityNodeInfo, cls: String, texts: Int) = when {
        cls.endsWith("Switch") || cls.endsWith("ToggleButton") -> "switch"
        cls.endsWith("RadioButton") -> "radio"
        cls.endsWith("CheckBox") || n.isCheckable -> "check"
        cls.contains("Tab") -> "tab"
        cls.endsWith("Button") -> "btn"
        texts > 1 -> "item"
        else -> "btn"
    }

    private fun flags(n: AccessibilityNodeInfo): List<String> = buildList {
        if (n.isCheckable) add(if (n.checked != AccessibilityNodeInfo.CHECKED_STATE_FALSE) "on" else "off")
        // All children inherit the parent's selection: in a selected month every single day counted as "selected".
        if (n.isSelected && n.parent?.isSelected != true) add("selected")
        if (!n.isEnabled) add("disabled")
        if (n.isEditable && n.isFocused) add("focused")
        n.stateDescription?.toString()?.flat()?.takeIf { it.isNotEmpty() && it.length < 40 && !n.isCheckable }?.let { add("state: $it") }
    }

    /** The name from the markup helps to understand a button with no caption. */
    private fun short(n: AccessibilityNodeInfo) = (n.contentDescription?.toString() ?: n.viewIdResourceName?.substringAfterLast('/'))?.takeIf { it.length in 3..32 && !it.contains('=') }

    /** Technical names like _CENTER_BLOCK or tileId=17: a developer left them in the captions, they tell a person nothing. */
    private val TILE = Regex("\\S*[A-Za-z]=-?\\S*")
    private val CODE = Regex("[a-z]+|[A-Za-z0-9-]*[_=.][A-Za-z0-9_=.-]*|[a-z]+(?:[-A-Z0-9][A-Za-z0-9]*)+|.*tileId=.*")

    fun canScroll(n: AccessibilityNodeInfo) = n.isScrollable || n.actionList.any { it == AccessibilityAction.ACTION_SCROLL_FORWARD || it == AccessibilityAction.ACTION_SCROLL_BACKWARD }

    fun directions(n: AccessibilityNodeInfo): List<String> {
        val a = n.actionList
        val d = buildList {
            if (AccessibilityAction.ACTION_SCROLL_UP in a) add("up")
            if (AccessibilityAction.ACTION_SCROLL_DOWN in a) add("down")
            if (AccessibilityAction.ACTION_SCROLL_LEFT in a) add("left")
            if (AccessibilityAction.ACTION_SCROLL_RIGHT in a) add("right")
        }
        if (d.isNotEmpty()) return d
        val row = n.collectionInfo?.let { it.rowCount == 1 && it.columnCount > 1 } ?: (n.className?.contains("Horizontal") == true || n.className?.contains("ViewPager") == true)
        return buildList {
            if (AccessibilityAction.ACTION_SCROLL_BACKWARD in a) add(if (row) "left" else "up")
            if (AccessibilityAction.ACTION_SCROLL_FORWARD in a) add(if (row) "right" else "down")
        }
    }

    /** List rows for reading in full: each card on one line, top to bottom. */
    fun rows(list: AccessibilityNodeInfo): Page {
        val out = ArrayList<Row>(); val spots = ArrayList<Spot>()
        val clip = Rect().also(list::getBoundsInScreen)
        fun text(n: AccessibilityNodeInfo, into: MutableList<String>) {
            if (!n.isVisibleToUser) return
            val w = words(n)
            if (w.isNotEmpty() && w != into.lastOrNull()) into += w
            children(n) { text(it, into) }
        }
        fun level(n: AccessibilityNodeInfo, depth: Int) {
            val lone = n.childCount == 1
            children(n) { c ->
                if (!c.isVisibleToUser) return@children
                val b = Rect().also(c::getBoundsInScreen)
                if (!b.intersect(clip) || b.height() < 4) return@children
                // A wrapper around the whole list is not a row yet: go deeper.
                if (b.height() > clip.height() * 0.8 && c.childCount > 1 && depth < 12 || c.childCount == 1 && b.height() > clip.height() * 0.8 && depth < 12
                    || lone && c.childCount > 1 && !c.isClickable && depth < 12) { level(c, depth + 1); return@children }
                val parts = ArrayList<String>()
                text(c, parts)
                if (parts.isNotEmpty()) { out += Row(parts.joinToString(" · ").take(600), b.top, b.bottom); spots += Spot(b.left, b.top, b.right, b.bottom) }
            }
        }
        level(list, 0)
        val tiles = tiled(spots, clip.width(), clip.height())
        return Page(out.mapIndexed { i, r -> if (tiles[i]) r.copy(tile = true) else r }, clip.top, clip.bottom)
    }

    /** Large pictures with no caption: a product name may be hiding in them. */
    fun bare(list: AccessibilityNodeInfo, rows: List<Row> = emptyList(), poor: (Row) -> Boolean = { true }): Int {
        val at = ArrayList<Int>(); val min = (72 * svc.resources.displayMetrics.density).toInt(); val named = ArrayList<String>()
        fun go(n: AccessibilityNodeInfo) {
            if (!n.isVisibleToUser) return
            if (n.className?.endsWith("ImageView") == true || n.className?.endsWith("Image") == true) {
                val b = Rect().also(n::getBoundsInScreen)
                if (b.width() > min && b.height() > min) { named += words(n); at += b.centerY() }
            }
            children(n) { go(it) }
        }
        go(list)
        // The same caption on every picture ("Product image") is as good as none.
        val same = named.groupingBy { it }.eachCount()
        // The words next to the picture say what it is: no need to look at it.
        return named.indices.count { i -> (named[i].isEmpty() || same[named[i]]!! >= 3) && rows.filter { at[i] in it.top..it.bottom }.let { r -> r.isEmpty() || r.any(poor) } }
    }

    private fun join(t: List<String>) = t.joinToString(" · ").take(400)

    // ——— The picture ———

    /** Sometimes the system does not answer at all: we can work without a picture, but not without an answer. */
    private suspend fun window(id: Int): Result<Bitmap> = withTimeoutOrNull(2000) { grab(id) } ?: Result.failure(Denied(-2))

    private suspend fun grab(id: Int): Result<Bitmap> = suspendCancellableCoroutine { c ->
        val cb = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                val b = hw?.copy(Bitmap.Config.ARGB_8888, false)
                r.hardwareBuffer.close()
                if (c.isActive) c.resume(if (b != null) Result.success(b) else Result.failure(Denied(-1))) else b?.recycle()
            }
            override fun onFailure(code: Int) { if (c.isActive) c.resume(Result.failure(Denied(code))) }
        }
        svc.takeScreenshotOfWindow(id, pool, cb)
    }

    class Denied(val code: Int) : Exception("screenshot $code")

    /** A frame without walking the tree: which windows to capture and whether we may. For list pages whose text has already been read. */
    fun frame(): Shot {
        val roots = taskWindows().mapNotNull { w -> w.root?.let { w to it } }
        val main = roots.firstOrNull { it.first.isFocused } ?: roots.firstOrNull(); val pkg = main?.second?.packageName?.toString() ?: ""
        val locked = svc.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        val open = roots.filter { (_, r) -> r.packageName?.toString()?.let { !apps.isClosed(it) } == true }.map { (w, _) -> w.id to Rect().also(w::getBoundsInScreen) }
        return Shot(0, "", pkg, "", "", "", emptyList(), false, false, if (locked) "locked" else if (apps.isClosed(pkg)) "private" else null, open)
    }

    /** A capture of the task's windows as one frame in screen coordinates. null: capturing is not allowed. */
    suspend fun picture(shot: Shot): Pair<Bitmap?, Boolean> = coroutineScope {
        if (shot.windows.isEmpty() || shot.blocked != null) return@coroutineScope null to false
        var secure = false
        val parts = shot.windows.map { (id, box) ->
            async {
                var r = window(id)
                // The system does not allow more than three captures a second: wait and take a fresh one.
                for (i in 0 until 4) {
                    val e = r.exceptionOrNull() as? Denied ?: break
                    if (e.code != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) break
                    delay(90); r = window(id)
                }
                val code = (r.exceptionOrNull() as? Denied)?.code
                if (Build.VERSION.SDK_INT >= 34 && code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) secure = true
                r.getOrNull()?.let { it to box }
            }
        }.map { it.await() }
        val ok = parts.filterNotNull()
        if (ok.isEmpty()) return@coroutineScope null to secure
        val scr = screen
        if (ok.size == 1 && ok[0].first.width == scr.width() && ok[0].first.height == scr.height()) return@coroutineScope ok[0].first to secure
        val out = Bitmap.createBitmap(scr.width(), scr.height(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        for ((b, box) in ok.reversed()) { c.drawBitmap(b, box.left.toFloat(), box.top.toFloat(), null); b.recycle() }
        out to secure
    }

    fun encode(b: Bitmap, width: Int, quality: Int, crop: Rect? = null): String {
        val src = crop ?: Rect(0, 0, b.width, b.height)
        val w = minOf(width, src.width()); val h = src.height() * w / src.width()
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(b, src, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val out = ByteArrayOutputStream(64 * 1024)
        small.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)
        small.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** A large close-up around an element or a point. */
    suspend fun closeUp(shot: Shot, box: Rect): String? {
        val b = picture(shot).first ?: return null
        val r = Rect(box)
        val padX = maxOf(40, (b.width / 2 - r.width()) / 2); val padY = maxOf(40, (b.height / 4 - r.height()) / 2)
        r.inset(-padX, -padY)
        if (!r.intersect(0, 0, b.width, b.height)) { b.recycle(); return null }
        return encode(b, 900, 80, r).also { b.recycle() }
    }
}

fun String.flat() = replace(Regex("[\\s\\u00a0\\u200b\\ufeff]+"), " ").trim()
