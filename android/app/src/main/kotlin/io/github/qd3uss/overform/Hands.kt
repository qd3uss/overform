package io.github.qd3uss.overform

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.inputmethod.EditorInfo
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** The result of one command. The model reads note, so it is in English and to the point. */
class Did(val ok: Boolean, val note: String, val changed: Boolean? = null, val rows: List<String>? = null, val top: Boolean = false, val end: Boolean = false, val crop: String? = null, val pages: Int = 0, val bare: Int = 0, val pressed: Boolean? = null, val head: String = "", val was: Int = 0) {
    fun json(n: Int): JSONObject = JSONObject().put("n", n).put("ok", ok).put("note", note).apply {
        changed?.let { put("changed", it) }
        pressed?.let { put("pressed", it) }
        rows?.let { put("rows", JSONArray(it)).put("top", top).put("end", end).put("bare", bare) }
        crop?.let { put("crop", it) }
        if (head.isNotEmpty()) put("head", head)
        if (pages > 0) put("pages", pages)
        if (was > 0) put("was", was)
    }
}

private val SCROLLS = setOf(AccessibilityAction.ACTION_SCROLL_UP.id, AccessibilityAction.ACTION_SCROLL_DOWN.id, AccessibilityAction.ACTION_SCROLL_LEFT.id, AccessibilityAction.ACTION_SCROLL_RIGHT.id, AccessibilityAction.ACTION_SCROLL_FORWARD.id, AccessibilityAction.ACTION_SCROLL_BACKWARD.id)

/** The hands. They press the elements themselves, without touches: that way a person's finger can always be told from the agent. */
class Hands(private val svc: AgentService, private val eyes: Eyes, private val apps: Apps) {
    /** The screen the model had in mind when it came up with the command. */
    @Volatile var shot: Shot? = null
    var onTouch: (Rect) -> Unit = {}
    /** Another command follows right after this one: no need to study the screen for long, the next one will check its own target. */
    @Volatile var hurry = false

    private class Miss(message: String, val absent: Boolean = false, /** Nobody knows whether the press went out. */ val unsure: Boolean = false) : Exception(message)
    private var ended = 0L
    /** The command comes right after the previous one, the model has not seen the screen in between. */
    private var chained = false

    /** The kill switch. The person touched the screen: no action goes out after that, even if a command is already being carried out. */
    @Volatile var go = false
    private val rules get() = App.get(svc).rules
    /** When the agent last did something to the screen. */
    @Volatile var acted = 0L; private set
    private suspend fun gate() { currentCoroutineContext().ensureActive(); if (!go) throw CancellationException("stopped"); eyes.stale(); acted = SystemClock.uptimeMillis() }

    /** Without the rules everything is a risk: a press must not get through because they are missing. */
    private fun risk(label: String, hint: String?, s: Shot): String? = (rules ?: return "the safety rules have not arrived").press(label, hint, Rules.near(s.text, label), s.guarded)
    /** What pressing this element threatens. null: nothing irreversible. */
    fun risk(el: El, s: Shot) = risk(el.label, el.hint, s)

    /** What the card shows: the real caption of the target, its name in the markup and the whole text of the fields. */
    class Shown(val label: String, val hint: String?, val typed: String)
    /** What the person is agreeing to. Only this is pressed. */
    @Volatile private var promised: Shown? = null
    /** Find the target of an action that waits for consent. null: there is no such target, and nothing will be pressed. */
    fun promise(act: JSONObject): Shown? {
        promised = null; chained = false
        val at = act.optJSONObject("at") ?: return null
        val now = eyes.read()
        if (now.blocked != null) return null
        val aim = try { aim(at) } catch (_: Miss) { return null }
        return named(aim, now)?.let { (label, hint) -> Shown(label, hint, now.typed.joinToString("\n")) }.also { promised = it }
    }
    /** The caption of the target on this very capture and not the one it had when it was found. */
    private fun named(aim: Aim, s: Shot): Pair<String, String?>? = if (aim.node == null) aim.label to aim.hint else s.els.firstOrNull { it.node == aim.node }?.let { it.label to it.hint }

    /** Nothing is pressed, typed or scrolled where the agent may not look. */
    private fun inside(s: Shot) { if (s.blocked != null || eyes.closed()) throw Miss("this app is closed to you, nothing was done here. Leave it with back or home, or use hand if the task needs it") }

    /** The last screen that was looked at and is not hidden from screenshots by its app. The text of a hidden one is not for the agent either, unless the person named the app. */
    @Volatile var cleared: String? = null
    private fun veiled(secure: Boolean) = secure && eyes.fresh().pkg !in apps.allowed
    private suspend fun veiled(): Boolean { val (b, secure) = eyes.picture(eyes.frame()); b?.recycle(); return veiled(secure) }
    private fun sealed(): Nothing = throw Miss("the app forbids screenshots of this screen, so it is hidden from you. Leave it, or use hand if the task needs it")

    /** The person pressed by hand what would not press for the agent: so this button obeys only a finger. */
    fun taught(el: El) { if (el.label.isNotEmpty() && pressedInVain?.contains("|${el.label}|") == true) shot?.let { deaf += "${it.pkg}|${el.label}" } }

    suspend fun run(a: JSONObject): Did = try {
        chained = SystemClock.uptimeMillis() - ended < 200
        val max = when (a.getString("op")) { "read" -> 100_000L; "scroll" -> 60_000L; "wait" -> 25_000L; else -> 20_000L }
        withTimeoutOrNull(max) { act(a) } ?: Did(false, "the phone did not answer in ${max / 1000} s, look at the screen again")
    } catch (e: Miss) { Did(false, e.message!!, pressed = if (a.optBoolean("sure") && !e.unsure) false else null) } finally { ended = SystemClock.uptimeMillis() }

    private suspend fun act(a: JSONObject): Did = when (a.getString("op")) {
            "open" -> open(a.getString("app"))
            "link" -> link(a.getString("url"))
            "tap" -> press(a, false)
            "hold" -> press(a, true)
            "type" -> type(a)
            "scroll" -> scroll(a)
            "back" -> back()
            "home" -> { gate(); svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); after(null, "home screen") }
            "wait" -> wait(a)
            "read" -> readAll(a)
            "look" -> look(a)
            else -> Did(false, "unknown command")
        }

    // ——— The target ———

    private class Aim(val node: AccessibilityNodeInfo?, val box: Rect, val label: String, val hint: String? = null)

    private fun aim(at: JSONObject): Aim {
        if (at.has("x")) {
            val s = eyes.screen
            val x = (at.getDouble("x") * s.width() / 1000).toInt().coerceIn(1, s.width() - 2)
            val y = (at.getDouble("y") * s.height() / 1000).toInt().coerceIn(1, s.height() - 2)
            // A point with no name is more dangerous than a button: find out what lies under it.
            val under = eyes.fresh().els.filter { it.kind != "list" && it.box.contains(x, y) }.minByOrNull { it.box.width() * it.box.height() }
            return Aim(null, Rect(x, y, x + 1, y + 1), under?.label.orEmpty(), under?.hint)
        }
        if (at.has("id")) {
            val el = shot?.el(at.getInt("id")) ?: throw Miss("no element ${at.getInt("id")} on that screen")
            if (el.node.refresh() && el.node.isVisibleToUser && eyes.sig(el.node) == el.sig && eyes.same(el)) return Aim(el.node, el.node.box(), el.label, el.hint)
            // The element was redrawn: look for the same one on a fresh screen, but only if there is just one.
            val same = eyes.read().els.filter { it.kind == el.kind && it.label == el.label && (it.label.isNotEmpty() || it.hint != null && it.hint == el.hint) }
            // There were several such captions and one is left: no telling whether it is the right one.
            if (el.label.length <= 3 && shot!!.els.count { it.label == el.label && it.kind == el.kind } != same.size) throw Miss("the screen has moved and \"${el.label}\" may be another one now, look again")
            return same.singleOrNull()?.let { Aim(it.node, it.box, it.label, it.hint) } ?: throw Miss("element \"${el.label}\" is gone, the screen has changed")
        }
        val q = at.getString("text").plain()
        val els = eyes.fresh().els
        val hit = els.filter { it.label.plain() == q }.ifEmpty { els.filter { it.label.plain().startsWith(q) } }.ifEmpty { els.filter { it.label.plain().contains(q) } }
        val live = hit.filter { it.kind != "text" }.ifEmpty { hit }
        val by = at.optJSONObject("near")
        // The caption was taken from the picture and is not in the list, but a place was named. Trust the place only if the model saw exactly this screen.
        if (live.isEmpty() && by != null && !chained && shot?.hash == eyes.fresh().hash) return aim(by)
        return when {
            live.isEmpty() -> throw Miss("nothing labelled \"${at.getString("text")}\" on the screen", absent = true)
            live.size > 1 -> {
                val s = eyes.screen; val near = at.optJSONObject("near")
                fun spot(b: Rect) = b.centerX() * 1000 / s.width() to b.centerY() * 1000 / s.height()
                if (near == null) throw Miss("${live.size} elements match \"${at.getString("text")}\": ${live.take(6).joinToString { e -> spot(e.box).let { "@${it.first},${it.second}" } }}. Look at the screen which one you need, then tap \"${at.getString("text")}\" @x,y")
                live.minBy { e -> val (x, y) = spot(e.box); kotlin.math.hypot((x - near.getDouble("x")), (y - near.getDouble("y")) * 2) }.let { Aim(it.node, it.box, it.label, it.hint) }
            }
            else -> live[0].let { Aim(it.node, it.box, it.label, it.hint) }
        }
    }

    private fun AccessibilityNodeInfo.box() = Rect().also(::getBoundsInScreen)

    /** Lists already read. The phone remembers their rows in order and so knows by itself where everything is. */
    private class Known(val n: Int, val pkg: String, val rows: List<String>, val pics: Boolean) {
        val place = HashMap<String, Int>().apply { rows.forEachIndexed { i, r -> put(r, if (r in this) -1 else i) } }
    }
    private val past = ArrayDeque<Known>()
    fun forget() = past.clear()

    /** Which of the lists already read is on the screen now and which of its rows are visible. Repeated bits like "Rate item" are not a clue. */
    private fun known(list: AccessibilityNodeInfo): Pair<Known, List<Int>>? {
        if (past.isEmpty()) return null
        val pkg = list.packageName?.toString(); val here = eyes.rows(list).rows.map { it.text }.filter { it.length > 5 }
        return past.reversed().filter { it.pkg == pkg }.map { p -> p to here.mapNotNull { p.place[it]?.takeIf { i -> i >= 0 } } }.filter { it.second.size >= 2 }.maxByOrNull { it.second.size }
    }

    /** Which way to scroll to a row of a list already read. null: it has no such row, or the list is a different one. */
    private fun way(list: AccessibilityNodeInfo, q: String): Pair<String, Int>? {
        val (p, seen) = known(list) ?: return null
        val same = p.rows.indices.filter { p.rows[it].plain().contains(q) }
        return if (same.isEmpty()) null else (if (same[0] < seen.sorted()[seen.size / 2]) "up" else "down") to same.size
    }

    /** Asked to press a row of a list already read, but it is off the screen: get to it ourselves. If there are several such rows, the choice is not ours. */
    private suspend fun reach(at: JSONObject): Boolean {
        val q = at.optString("text").plain().ifEmpty { return false }
        if (past.isEmpty() || eyes.fresh().els.any { it.label.plain().contains(q) }) return false
        val list = scrollable(null, listOf("up", "down")) ?: return false
        val (dir, same) = way(list, q) ?: return false
        if (same > 1) throw Miss("nothing labelled \"${at.getString("text")}\" on the screen now, and the list you have read has $same such rows: get to the right one with scroll $dir until \"other words of the same entry\"")
        svc.micro(svc.getString(R.string.act_back_to_row))
        return scroll(JSONObject().put("dir", dir).put("until", at.getString("text"))).ok
    }

    // ——— Commands ———

    private suspend fun open(name: String): Did {
        val app = apps.find(name) ?: return Did(false, "app \"$name\" is not installed")
        if (apps.isClosed(app.pkg)) return Did(false, "${app.name} is a private app, the agent may not open it. Use hand if the task needs it")
        gate()
        if (!apps.launch(app)) return Did(false, "could not start ${app.name}")
        val t = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t < 5000) {
            delay(60)
            if (eyes.taskWindows().any { it.root?.packageName == app.pkg }) return after(null, "${app.name} is open", 250)
        }
        return Did(false, "${app.name} did not come to the front in 5 s")
    }

    private suspend fun link(url: String): Did {
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (svc.packageManager.resolveActivity(i, 0)?.activityInfo?.packageName?.let(apps::isClosed) == true) return Did(false, "this address opens a private app, the agent may not go there. Use hand if the task needs it", pressed = false)
        gate()
        if (runCatching { svc.startActivity(i) }.isFailure) return Did(false, "nothing on the phone opens this address")
        delay(500)
        return after(null, "address opened", 600)
    }

    /** The screen and the place of a press the app did not respond to. */
    private var pressedInVain: String? = null
    /** Buttons that obey only a finger: they are the same for the neighbouring products. */
    private val deaf = HashSet<String>()
    /** What was pressed just now. */
    private var tapped: String? = null

    /** The second command of a batch comes before the new screen is fully drawn (the calendar has opened but has no dates yet): wait a little for the target. */
    private suspend fun seek(at: JSONObject): Aim {
        val till = SystemClock.uptimeMillis() + if (chained) 1500 else 0
        while (true) try { return aim(at) } catch (e: Miss) {
            if (!e.absent || SystemClock.uptimeMillis() >= till) throw e
            delay(100)
        }
    }

    private suspend fun press(a: JSONObject, long: Boolean): Did {
        val sure = a.optBoolean("sure")
        val seen = shot
        val at = a.getJSONObject("at")
        inside(if (sure) eyes.read() else eyes.fresh())
        val aim = try { aim(at) } catch (e: Miss) { if (sure) throw e; if (reach(at)) aim(at) else seek(at) }
        val before = if (sure) eyes.read() else eyes.fresh()
        if (sure) { if (seen == null || seen.place != before.place) throw Miss("the screen or the text in the fields has changed since the user approved this, nothing was pressed; check it and ask again")
            // The person agreed to what the card said, so exactly that is pressed: the price in the caption could have changed since.
            val now = named(if (aim.node == null) aim(at) else aim, before); val p = promised; promised = null
            if (now == null || p == null || !Rules.same(p.label, p.hint, now.first, now.second)) throw Miss("NOT PRESSED: the user approved \"${(p?.label ?: a.optString("label")).take(80)}\", but now it says \"${now?.first.orEmpty().take(80)}\". Ask again with commit. If the caption keeps changing by itself, use hand") }
        else if (before.guarded && aim.node == null && aim.label.isEmpty() && aim.hint == null) throw Miss("NOT PRESSED: this window asks about accounts or permissions, and there is no named element at that point. Tap an element from the list, or use hand")
        else risk(aim.label, aim.hint, before)?.let { throw Miss("NOT PRESSED: \"${aim.label.ifEmpty { aim.hint }}\" looks irreversible ($it). If the task needs it, use commit with this element and a text for the user") }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var n = aim.node
        // The caption often lies inside the button: climb to the nearest pressable parent, but not to the whole screen.
        val whole = eyes.screen.let { it.width() * it.height() }
        while (n != null && !(if (long) n.isLongClickable else n.isClickable)) n = n.parent?.takeIf { it.box().let { b -> b.width() * b.height() < whole * 0.45 } }
        gate()
        onTouch(aim.box)
        val t = SystemClock.uptimeMillis()
        android.util.Log.i("overform", "press ${a.optInt("n")}")
        // The button took the command but kept silent, and is asked for again on the same screen: now press with a finger, like a person.
        val spot = "${before.where}|${aim.label}|${aim.box.toShortString()}"
        // A long press is done with a finger: many lists show their actions only once the finger is up.
        val button = "${before.pkg}|${aim.label}"
        val again = pressedInVain == spot
        val pressed = if (long || !sure && (again || button in deaf)) false else n?.performAction(action) == true
        // What was confirmed is pressed once: the app could have taken the press even if it did not respond.
        if (!pressed && (long || !(sure && n != null))) finger(aim.box.centerX().toFloat(), aim.box.centerY().toFloat(), if (long) 650 else 25)
        val d = after(before, "", since = t)
        tapped = at.toString()
        pressedInVain = if (d.changed == false && pressed) spot else null
        if (again && d.changed == true && aim.label.isNotEmpty()) deaf += button
        if (sure) return Did(true, "pressed once, ${d.note}. Whether it worked must be seen on the screen", d.changed, pressed = true)
        if (d.changed == false) {
            return Did(true, "pressed, but nothing changed" + if (pressed) ". If it should have, send the same tap once more: it will be pressed another way" else "", false)
        }
        // The point is picked from the picture by eye: tell what we hit.
        if (aim.node == null) return Did(true, (if (aim.label.isEmpty()) "there is no named element at that point" else "that point is \"${aim.label.take(60)}\"") + ", ${d.note}", d.changed)
        return d
    }

    private suspend fun type(a: JSONObject): Did {
        val text = a.getString("text")
        val sure = a.optBoolean("sure"); val seen = shot
        val before = if (sure) eyes.read() else eyes.fresh()
        inside(before)
        val at = a.getJSONObject("at")
        // "Tap search and type": after the tap a real field opened in place of the button, and the cursor is already in it.
        // Or the field was cleared with the cross and now has a hint instead of text: it is the same field.
        val field = (if (at.has("id")) seen?.el(at.getInt("id")) else seen?.els?.singleOrNull { it.kind == "input" && it.label == at.optString("text") })?.takeIf { it.kind == "input" }?.node?.viewIdResourceName
        val aim = try { if (chained && field != null) aim(at) else seek(at) } catch (e: Miss) { if (sure || !chained || tapped != at.toString() && field == null) throw e; focusedField()?.takeIf { tapped == at.toString() || it.viewIdResourceName == field }?.let { Aim(it, it.box(), at.optString("text").ifEmpty { seen?.el(at.optInt("id"))?.label.orEmpty() }, it.hintText?.toString()) } ?: throw e }
        if (sure && (seen == null || seen.place != before.place)) throw Miss("the screen has changed since the user approved this, nothing was sent; check it and ask again")
        if (!sure && a.optBoolean("enter") && rules?.submit(aim.label.ifEmpty { aim.hint.orEmpty() }) != false) throw Miss("NOT SENT: enter in \"${aim.label}\" sends the text to another person. Type without enter, then use commit on the send button")
        var n = aim.node
        gate()
        onTouch(aim.box)
        if (n == null || !n.isEditable) {
            // The "field" turned out to be a button that opens the real field. That is a press, and the same rules apply to it.
            risk(aim.label, aim.hint, before)?.let { throw Miss("NOT PRESSED: \"${aim.label.ifEmpty { aim.hint }}\" is a button that looks irreversible ($it), not a field") }
            if (n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) finger(aim.box.centerX().toFloat(), aim.box.centerY().toFloat(), 25)
            svc.settle.quiet(1500)
            n = focusedField() ?: eyes.read().els.filter { it.kind == "input" }.singleOrNull()?.node ?: return Did(false, "this is not a text field and no field opened after pressing it", true)
            if (eyes.closed()) throw Miss("a closed app has opened, nothing was typed")
        }
        if (n.secret) return Did(false, "this is a password field, use hand")
        gate()
        if (!n.isFocused) {
            val t = SystemClock.uptimeMillis(); val id = n.viewIdResourceName
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS); n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(80)
            // After a press a search bar with an old query is often replaced by another one, and the old one will not take text any more.
            if (!n.refresh() || !n.isFocused || !svc.settle.stillSince(t)) { svc.settle.quiet(700, 120, t); focusedField()?.takeIf { it != n && (it.viewIdResourceName == id || !n!!.refresh()) }?.let { n = it } }
        }
        val was = n!!.text?.toString().orEmpty()
        suspend fun put(f: AccessibilityNodeInfo) {
            f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
            delay(60)
            if (holds(f, text)) return
            // The field did not take the whole text: type through the keyboard connection.
            val c = svc.inputMethod?.currentInputConnection ?: return
            gate()
            c.performContextMenuAction(android.R.id.selectAll)
            c.commitText(text, 1, null)
            delay(120)
        }
        put(n!!)
        if (!holds(focusedField() ?: n!!, text)) { delay(250); gate(); focusedField()?.takeIf { !it.secret }?.let { n = it; put(it) } }
        val real = (focusedField() ?: n!!).also { it.refresh() }
        val now = if (real.isShowingHintText) "" else real.text?.toString().orEmpty()
        val exact = holds(real, text)
        if (!exact && (now == was || text.any(Char::isDigit) && now.none(Char::isDigit)))
            return Did(false, "the field did not accept this text and shows \"${now.take(60)}\". A symbol in it may be not allowed here: use the same symbols as on the keys of this screen, for example × instead of *", true, pressed = if (sure) false else null)
        if (a.optBoolean("enter")) {
            if (!exact) return Did(false, "the field shows \"${now.take(80)}\" instead of the text, not submitted", true, pressed = if (sure) false else null)
            // The field may be called just "Aa": its own keyboard button tells what Enter does.
            if (!sure && svc.inputMethod?.currentInputEditorInfo?.let { it.imeOptions and EditorInfo.IME_MASK_ACTION } == EditorInfo.IME_ACTION_SEND) return Did(false, "typed, but NOT SENT: enter in this field sends the text to another person. Use commit on the send button", true)
            gate()
            val went = real.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
            // What was confirmed is sent once: the app could have taken Enter and kept silent.
            if (!went && !sure) svc.inputMethod?.currentInputConnection?.performEditorAction(EditorInfo.IME_ACTION_SEARCH)
            svc.settle.quiet(1500, 250)
            return after(before, "typed and submitted").let { if (sure) Did(true, it.note, it.changed, pressed = true) else it }
        }
        svc.settle.quiet(700, 120)
        return if (exact) Did(true, if (now.flat() == text.flat()) "typed, the field shows it" else "typed, the field shows it its own way: \"${now.take(80)}\"", true) else Did(false, "the field shows \"${now.take(80)}\" instead of the text", true)
    }

    private fun holds(n: AccessibilityNodeInfo, text: String): Boolean {
        n.refresh()
        val now = if (n.isShowingHintText) "" else n.text?.toString().orEmpty()
        // Phone and date masks add spaces and brackets, that is not an error.
        fun core(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        if (now.flat() == text.flat() || core(now).isNotEmpty() && core(now) == core(text)) return true
        // A field may show numbers its own way: "987.654 Multiply 4.321" instead of "987654×4321".
        fun digits(s: String) = s.filter(Char::isDigit)
        return text.none(Char::isLetter) && digits(text).isNotEmpty() && digits(now) == digits(text)
    }

    private fun focusedField(): AccessibilityNodeInfo? = svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    private suspend fun back(): Did {
        val before = eyes.fresh()
        gate()
        val t = SystemClock.uptimeMillis()
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        val d = after(before, "went back", since = t)
        return if (before.keyboard && !eyes.keyboardOpen) Did(true, "only the keyboard was hidden, the screen is the same", true) else d
    }

    private fun area(b: Rect) = b.width().toLong() * b.height()
    /** A list inside a scrollable page with a header: the rows are in the list, not in the page. */
    private fun inner(all: List<El>, node: AccessibilityNodeInfo, box: Rect): AccessibilityNodeInfo {
        var n = node; var b = box
        while (true) all.filter { area(it.box) < area(b) && b.contains(it.box) && area(it.box) * 5 >= area(b) * 2 }.maxByOrNull { area(it.box) }.let { if (it == null) return n; n = it.node; b = it.box }
    }

    private fun scrollable(at: JSONObject?, dirs: List<String>): AccessibilityNodeInfo? {
        if (at != null && !at.has("x")) {
            var n = aim(at).node
            while (n != null) { if (eyes.canScroll(n)) break; n = n.parent }
            if (n != null) return inner(eyes.read().els.filter { it.kind == "list" && eyes.directions(it.node).any { d -> d in dirs } }, n, n.box())
        }
        val all = eyes.read().els.filter { it.kind == "list" && eyes.directions(it.node).any { d -> d in dirs } }
        return all.maxByOrNull { area(it.box) }?.let { inner(all, it.node, it.box) }
    }

    /** One page in a direction. true: the list moved. */
    private suspend fun page(list: AccessibilityNodeInfo?, dir: String, calm: Long = 170, glide: Long = 0): Boolean {
        val before = lines(list)
        return turn(list, dir, calm, glide) != before
    }

    private fun lines(list: AccessibilityNodeInfo?) = list?.let { eyes.rows(it) } ?: Page(listOf(Row(eyes.read().hash, 0, 0)), 0, 0)

    /** Turn the page and return the new rows: walking the tree is expensive, so nothing is read twice. */
    private suspend fun turn(list: AccessibilityNodeInfo?, dir: String, calm: Long, glide: Long): Page {
        val exact = when (dir) { "down" -> AccessibilityAction.ACTION_SCROLL_DOWN; "up" -> AccessibilityAction.ACTION_SCROLL_UP; "left" -> AccessibilityAction.ACTION_SCROLL_LEFT; else -> AccessibilityAction.ACTION_SCROLL_RIGHT }
        val plain = if (dir == "down" || dir == "right") AccessibilityAction.ACTION_SCROLL_FORWARD else AccessibilityAction.ACTION_SCROLL_BACKWARD
        var went = false
        gate()
        val t = SystemClock.uptimeMillis()
        if (list != null) {
            val a = list.actionList
            went = if (exact in a) list.performAction(exact.id) else if (plain in a) list.performAction(plain.id) else false
        }
        // The list can scroll by itself, but not this way: this is the edge, no point in swiping at it with a finger.
        if (!went && list != null) { val a = list.actionList; if (exact !in a && plain !in a && a.any { it.id in SCROLLS }) return lines(list) }
        if (!went) {
            val b = list?.box() ?: eyes.screen
            swipe(Rect(b).apply { if (!intersect(eyes.screen)) set(eyes.screen) }, dir)
        }
        // RecyclerView slows down smoothly: in a quarter of a second it has covered nine tenths, and neighbouring pages overlap a little.
        if (glide > 0 && went && list?.className?.endsWith("RecyclerView") == true) delay(glide) else svc.settle.quiet(1200, calm, t)
        list?.refresh()
        return lines(list)
    }

    private fun opposite(d: String) = when (d) { "down" -> "up"; "up" -> "down"; "left" -> "right"; else -> "left" }

    /** Quickly to the very edge. true: got there. */
    private suspend fun edge(list: AccessibilityNodeInfo?, dir: String): Boolean {
        for (k in 0 until 60) {
            if (list != null && dir !in eyes.directions(list)) { delay(250); list.refresh(); if (dir !in eyes.directions(list)) return true }
            if (!page(list, dir, 60, 170)) { delay(400); if (!page(list, dir)) return true }
        }
        return false
    }

    /** The same, but without looking at the rows: tell the list "next" as often as it can keep up. */
    private suspend fun rush(list: AccessibilityNodeInfo, dir: String, max: Int = 60): Boolean {
        rushed = 0
        val jump = AccessibilityAction.ACTION_SCROLL_TO_POSITION
        val exact = if (dir == "up") AccessibilityAction.ACTION_SCROLL_UP else AccessibilityAction.ACTION_SCROLL_DOWN
        val plain = if (dir == "up") AccessibilityAction.ACTION_SCROLL_BACKWARD else AccessibilityAction.ACTION_SCROLL_FORWARD
        for (k in 0 until max) {
            if (!list.refresh()) return false
            // At the edge from the very start: nothing to wait for.
            if (dir !in eyes.directions(list)) { if (k == 0) return true; delay(160); if (!list.refresh()) return false; if (dir !in eyes.directions(list)) return true }
            gate()
            rushed++
            val a = list.actionList
            // Many lists can jump to the first row at once, without paging.
            if (k == 0 && dir == "up" && jump in a) {
                list.performAction(jump.id, Bundle().apply { putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, 0); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, 0) })
                delay(90)
                continue
            }
            if (!list.performAction(if (exact in a) exact.id else plain.id)) return edge(list, dir)
            delay(130)
        }
        list.refresh()
        return dir !in eyes.directions(list)
    }

    /** The list lies in a page with a collapsing header: the list itself is already at the top, while the date and filters are still hidden. */
    private suspend fun lift(list: AccessibilityNodeInfo): Boolean {
        var p = list.parent
        while (p != null) {
            for (k in 0 until 8) {
                if (!p.refresh() || !eyes.canScroll(p) || "up" !in eyes.directions(p)) break
                gate()
                val a = p.actionList
                if (!p.performAction((if (AccessibilityAction.ACTION_SCROLL_UP in a) AccessibilityAction.ACTION_SCROLL_UP else AccessibilityAction.ACTION_SCROLL_BACKWARD).id)) break
                rushed++; delay(110)
            }
            p = p.parent
        }
        return true
    }

    /** How many times the list had to be pushed during the last rewind. 0: it was already at the edge. */
    private var rushed = 0
    /** Lists that load more from the network: their end is real only if nothing has come for a long while. */
    private val paged = HashMap<String, Boolean>()

    private suspend fun scroll(a: JSONObject): Did {
        inside(eyes.fresh())
        val until = a.optString("until").plain().ifEmpty { null }
        val asked = a.getString("dir"); val side = asked == "left" || asked == "right"
        val list = scrollable(a.optJSONObject("at"), if (until == null || side) listOf(asked) else listOf("up", "down"))
        // The list has been read and we know exactly where this row is: correct a direction that was named from memory.
        val dir = if (until == null || side || list == null || until == "end" || until == "start") asked else way(list, until)?.first ?: asked
        if (until != null) {
            if (until == "end" || until == "start") {
                val there = edge(list, dir)
                return after(null, if (there) "this is the ${if (dir == "down") "end" else "start"} of the list" else "went 60 screens $dir, the edge is still further")
            }
            suspend fun seen() = eyes.read().els.any { it.label.plain().contains(until) }
            if (seen()) return Did(true, "\"${a.getString("until")}\" is already on this screen, nothing was scrolled", false)
            var k = 0
            var cur = lines(list)
            while (k < FAR) {
                k++
                // The list's rows were already read while paging, the whole screen is walked only now and then: the target may be outside the list too.
                val now = turn(list, dir, 60, 170); val moved = now != cur; cur = now
                if (now.rows.any { it.text.plain().contains(until) } || (list == null || !moved || k % 4 == 0) && seen()) {
                    svc.settle.quiet(900)
                    // The row could have slid off the edge while we were slowing down: go back a page.
                    if (!seen()) page(list, opposite(dir))
                    return after(null, "\"${a.getString("until")}\" is on the screen")
                }
                if (!moved) { delay(500); if (!page(list, dir)) break }
            }
            return Did(false, if (k >= FAR) "went $FAR screens $dir, \"${a.getString("until")}\" did not appear yet and the list goes on. Is it really in this list?" else "went to the end $dir, \"${a.getString("until")}\" did not appear", true)
        }
        val moved = page(list, dir)
        return if (moved) after(null, "scrolled $dir") else Did(true, "did not move: this is already the ${if (dir == "down" || dir == "right") "end" else "start"}", false)
    }

    /** Where the page pictures go during reading: the server works through them while the list is still scrolling. */
    @Volatile var onPage: (Int, String, List<String>) -> Unit = { _, _, _ -> }
    /** The server has already found what it needs: no point in scrolling further. */
    @Volatile var enough = false

    /** Read the whole list: first back to the start, then to the end, stitching pages by their overlap. */
    private suspend fun readAll(a: JSONObject): Did {
        val dir = a.getString("dir"); val max = a.optInt("max", 16)
        val until = a.optString("until").plain().ifEmpty { null }
        enough = false
        // Reading right after a press: the new list may not have loaded yet.
        val t0 = SystemClock.uptimeMillis()
        while (eyes.fresh().loading && SystemClock.uptimeMillis() - t0 < 5000) delay(200)
        inside(eyes.fresh())
        // After a press nobody has looked yet whether this screen may be seen.
        if (eyes.fresh().where != cleared) { if (veiled()) sealed(); cleared = eyes.fresh().where }
        val list = scrollable(a.optJSONObject("at"), listOf("down", "up")) ?: run {
            val rows = eyes.fresh().els.filter { it.label.isNotEmpty() }.map { it.label }
            return Did(true, "nothing scrolls here, these are all visible lines", rows = rows, top = true, end = true)
        }
        if (dir == "both" && until == null && !a.optBoolean("again")) known(list)?.let { (p, seen) ->
            val here = eyes.rows(list).rows.map { it.text }.filter { t -> t.length > 5 && t.any(Char::isDigit) }.toSet()
            if (p.pics && seen.size >= 3 && here.count { it in p.place } * 5 >= here.size * 4) return Did(true, "already read", changed = false, was = p.n)
        }
        // Looking for the closest to the edge: we must start from the very edge, wherever the list is now.
        val first = a.optBoolean("first")
        val edged = first && run { svc.micro(svc.getString(R.string.act_to_list_start)); rush(list, opposite(if (dir == "up") "up" else "down")).also { if (rushed > 0) svc.settle.quiet(1200, 120) } }
        // First to the start, then read in one direction: that way each row comes up once.
        val both = dir == "both" && !first
        val start = if (both) { svc.micro(svc.getString(R.string.act_to_list_start)); rush(list, "up", 40).also { if (rushed > 0) svc.settle.quiet(700, 120) } } else edged && dir != "up"
        list.refresh()
        val main = if (dir == "up") "up" else "down"
        val shown = eyes.rows(list); val tape = Tape(main == "down").apply { add(shown) }
        val shelf = Shelf(shown); var goods = false
        if (BuildConfig.DEBUG) android.util.Log.i("overform", "first ${shown.top}-${shown.bottom} plain=${shelf.plain} ${shown.rows.joinToString(" | ") { "${it.top}-${it.bottom} ${it.tile} ${it.text.take(24)}" }}")
        val atTop = "up" !in eyes.directions(list); val atEnd = "down" !in eyes.directions(list) || edged && dir == "up"
        var pages = 0; var top = false; var end = false; var found = false; var full = false; var gone = false
        val panel = controls(); val head = head()
        var bare = 0; var sent = 0; var seen = 0
        var pics: Boolean? = if (a.optBoolean("pictures")) true else null
        val held = ArrayList<Pair<String, List<String>>>()
        // Short rows but many pictures: the product is named only in the picture. Decide by the first pages.
        suspend fun snap(page: Page) {
            val now = page.rows.map { it.text }
            if (pics == false) return
            // The rows tell everything themselves: no pictures needed.
            // "Product image · Rating: 1 star" is in every row and says nothing about the product.
            val parts = tape.rows.map { it.split(" · ").toSet() }; val often = HashMap<String, Int>().apply { parts.forEach { p -> p.forEach { merge(it, 1, Int::plus) } } }
            fun own(p: Set<String>) = p.filter { (often[it] ?: 0) * 3 <= parts.size || parts.size <= 3 }
            // Nameless products of the shop window below the list are not part of it.
            val poor = { r: Row -> !(r.tile && shelf.plain) && own(r.text.split(" · ").toSet()).let { p -> p.sumOf { it.length + 3 } < 70 && p.none { it.length >= 40 } } }
            val long = parts.map { p -> own(p).sumOf { it.length + 3 } }.sorted().let { it.getOrElse(it.size / 2) { 0 } }
            if (pics == null && tape.size > 3 && long >= 60 && eyes.bare(list, page.rows, poor) == 0) { pics = false; held.clear(); return }
            var (b, secure) = eyes.picture(eyes.frame())
            if (veiled(secure)) sealed()
            if (secure) { pics = false; held.clear(); return }
            if (b == null) { delay(350); b = eyes.picture(eyes.frame()).first }
            // A page without a picture is not hidden: the server must know that nobody has looked at it.
            val img = b?.let { eyes.encode(it, 480, 58).also { _ -> b.recycle() } }.orEmpty()
            held += img to now
            if (pics == null) bare += eyes.bare(list, page.rows, poor).also { if (BuildConfig.DEBUG) android.util.Log.i("overform", "bare $it long $long poor ${page.rows.filter(poor).joinToString(" | ") { r -> r.text.take(50) }}") }
            seen++
            if (pics == null) {
                pics = if (bare >= 3 && long < 60) true else if (seen >= 3) false else null
            }
            if (pics == true) { held.forEach { (i, r) -> onPage(sent++, i, r) }; held.clear() } else if (pics == false) held.clear()
        }
        fun hit(l: Page) = until != null && l.rows.any { it.text.plain().contains(until) }
        suspend fun go(d: String): Boolean {
            var still = 0; var k = 0; var last = shown
            if (d != "down" || !shelf.only(last)) snap(last)
            while (k < max) {
                if (enough) return false
                svc.micro(svc.getString(R.string.act_read_count, tape.size))
                val t1 = SystemClock.uptimeMillis()
                val now = turn(list, d, 110, if (pics == false) 240 else 420); k++; pages++
                val moved = now != last; last = now
                val t2 = SystemClock.uptimeMillis()
                if (moved && (d != "down" || !shelf.only(now))) snap(now)
                if (!list.refresh()) { gone = true; return false }
                val grew = tape.add(now)
                if (BuildConfig.DEBUG) android.util.Log.i("overform", "page $k turn=${t2 - t1} snap=${SystemClock.uptimeMillis() - t2} rows=${now.rows.size} tiles=${now.rows.count { it.tile }} size=${tape.size}")
                if (hit(now)) { found = true; return false }
                if (d == "down" && until == null && moved && shelf.see(now, tape.size)) { goods = true; return true }
                if (!moved && !grew) {
                    // The end is not accepted at once: older entries often load from the network. The first check of a list takes long, after that we remember what it is like.
                    if (++still >= 2) return true
                    if (d in eyes.directions(list)) { delay(800); if (!list.refresh()) { gone = true; return false }; continue }
                    val name = "${list.packageName}|${list.viewIdResourceName}"; val size = list.collectionInfo?.rowCount
                    val wait = when (paged[name]) { true -> 2500L; false -> 350L; null -> 1500L }
                    val from = SystemClock.uptimeMillis()
                    var more = false
                    while (SystemClock.uptimeMillis() - from < (if (eyes.fresh().loading) 6000L else wait)) {
                        delay(120); if (!list.refresh()) { gone = true; return false }
                        if (d in eyes.directions(list) || list.collectionInfo?.rowCount != size) { more = true; break }
                    }
                    if (more) { paged[name] = true; still = 0 } else { paged.putIfAbsent(name, false); if (d !in eyes.directions(list)) return true }
                } else still = 0
            }
            full = true
            return false
        }
        if (hit(shown)) found = true
        if (dir == "up" && !found) top = go("up")
        if (dir != "up" && !found) end = go("down")
        if (dir != "up") top = atTop || start
        if (dir == "up") end = atEnd
        // A short list with photos: there was no time to decide whether pictures are needed, yet it has some with no captions.
        if (pics == null && bare > 0 && held.isNotEmpty()) held.forEach { (i, r) -> onPage(sent++, i, r) }
        held.clear()
        val rows = if (goods) tape.rows.take(shelf.from) else tape.rows
        if (!gone) { if (past.size == 8) past.removeFirst(); past += Known(a.optInt("n"), list.packageName?.toString().orEmpty(), rows, sent > 0 && main == "down") }
        val note = buildString {
            append("$pages pages")
            if (found) append(", stopped at \"$until\"") else if (until != null) append(", \"$until\" never appeared")
            if (enough) append(", stopped early because the answer was found")
            if (full) append(", stopped after $max screens, there is more")
            if (goods) append(", the list is over after these rows: below it is a shop window or a feed in tiles, it was not read. If you need that too, use read down")
            if (gone) append(", the screen replaced the list while it was being read: read it again")
        }.let {
            // Everything is read: go back to the start, that is usually where the date picker, the filters and the way to the next one are.
            if (end && top && !found && !enough && main == "down" && pages > 1 && away(panel)) {
                svc.micro(svc.getString(R.string.act_back_to_list_start))
                val back = rush(list, "up") && lift(list)
                if (rushed > 0) svc.settle.quiet(700, 120)
                if (back) "$it, the list is back at its start" else it
            } else it
        }
        return Did(true, note, rows = rows, top = top, end = end, pages = sent, bare = bare, head = head)
    }

    /** Switches and fields that are on the screen only once: date picker, filter, search. Buttons inside list rows do not count. */
    private fun controls(): Set<String> {
        val els = eyes.fresh().els; val rows = els.filter { it.kind == "item" }
        return els.filter { e -> e.kind !in setOf("item", "text", "img", "list") && e.label.isNotEmpty() && rows.none { it.box.contains(e.box.centerX(), e.box.centerY()) } }
            .groupingBy { it.label }.eachCount().filterValues { it == 1 }.keys
    }
    /** What is written around the list: the date, the selected tab, the route. It shows what the list is really about. */
    private fun head(): String {
        val out = ArrayList<String>(); var inside = -1
        for (l in eyes.fresh().text.lines()) {
            val depth = l.length - l.trimStart().length; val p = l.trim().split(' ', limit = 3)
            if (inside in 0 until depth) continue
            inside = -1
            if (p.size < 3 || p[1] == "list") continue
            if (p[1] == "item") { if (!l.contains("(selected")) { inside = depth; continue } }
            val s = p[2].replace(Regex(" @\\d+,\\d+"), "")
            if (s.startsWith("#") || s.startsWith("?")) continue
            out += s.take(60)
            if (out.size == 12) break
        }
        return out.joinToString(" | ").take(300)
    }
    private fun away(panel: Set<String>) = controls().let { now -> panel.any { it !in now } }

    private suspend fun wait(a: JSONObject): Did {
        val ms = a.getLong("ms"); val t = SystemClock.uptimeMillis()
        val text = a.optString("text").plain().ifEmpty { null } ?: run {
            // A request to wait is almost always about loading: content appeared and settled, so we have waited long enough.
            val was = eyes.read(); var last = was.hash
            while (SystemClock.uptimeMillis() - t < ms) {
                delay(280)
                val now = eyes.read()
                // Shimmering placeholders send events endlessly, so look at the content itself: the same thing twice.
                if (!now.loading && now.hash == last && now.hash != was.hash && now.els.size > was.els.size + 3) return Did(true, "the screen has loaded")
                // The screen is full and has long been still: nothing to wait for on it.
                if (!now.loading && now.els.size > 12 && SystemClock.uptimeMillis() - t > 1500 && svc.settle.stillSince(SystemClock.uptimeMillis() - 1200)) return Did(true, "nothing has changed for a while, the screen is not loading")
                last = now.hash
            }
            return Did(true, "waited ${ms / 1000.0} s")
        }
        // Waiting for what is already on the screen makes no sense: so they are waiting for "Loading…" to go away.
        val was = eyes.read(); val away = was.text.plain().contains(text)
        while (SystemClock.uptimeMillis() - t < ms) {
            if (away) delay(180)
            if (eyes.read().text.plain().contains(text) != away) return Did(true, if (away) "it was on the screen and is gone now" else "it appeared")
            if (!away) {
                // The screen loaded long ago and these words are not on it: nothing more to wait for, let the model look for itself.
                val now = eyes.fresh()
                if (SystemClock.uptimeMillis() - t > 1500 && !now.loading && now.hash != was.hash && now.els.size > was.els.size + 3 && svc.settle.stillSince(SystemClock.uptimeMillis() - 500))
                    return Did(true, "the screen has loaded, but there is no \"${a.optString("text")}\" on it: look at what is there")
                delay(180)
            }
        }
        if (away) return Did(false, "it is still on the screen after ${ms / 1000} s")
        return Did(false, "\"$text\" did not appear in ${ms / 1000} s")
    }

    private suspend fun look(a: JSONObject): Did {
        val aim = aim(a.getJSONObject("at"))
        val img = eyes.closeUp(eyes.read(), aim.box) ?: return Did(false, "this screen cannot be photographed")
        return Did(true, "picture attached", crop = img)
    }

    // ——— The agent's finger: only when the element cannot be pressed ———

    private suspend fun finger(x: Float, y: Float, ms: Long) = gesture(Path().apply { moveTo(x, y) }, ms)

    private suspend fun swipe(b: Rect, dir: String) {
        val s = eyes.screen
        // The edges are home to system gestures and the side panel handle.
        val l = maxOf(b.left, s.width() / 6); val r = minOf(b.right, s.width() * 5 / 6)
        val t = maxOf(b.top + b.height() / 5, s.height() / 12); val d = minOf(b.bottom - b.height() / 5, s.height() * 9 / 10)
        val cx = ((l + r) / 2).toFloat(); val cy = ((t + d) / 2).toFloat()
        val p = Path()
        when (dir) {
            "down" -> { p.moveTo(cx, d.toFloat()); p.lineTo(cx, t.toFloat()) }
            "up" -> { p.moveTo(cx, t.toFloat()); p.lineTo(cx, d.toFloat()) }
            "right" -> { p.moveTo(r.toFloat(), cy); p.lineTo(l.toFloat(), cy) }
            else -> { p.moveTo(l.toFloat(), cy); p.lineTo(r.toFloat(), cy) }
        }
        gesture(p, 320)
    }

    /** How many screens we scroll blindly before showing the model where we are. */
    private val FAR = 10
    private var torn = false
    private suspend fun gesture(p: Path, ms: Long) = withContext(Dispatchers.Main) {
        svc.guard.passing {
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
            gate()
            if (eyes.closed()) throw Miss("a closed app is in front, nothing was done")
            var began = SystemClock.uptimeMillis()
            suspend fun play() = withTimeoutOrNull(ms + 2500) { suspendCancellableCoroutine<Boolean> { c ->
                began = SystemClock.uptimeMillis()
                val sent = svc.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
                    override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
                }, null)
                if (!sent && c.isActive) c.resume(true)
            } } ?: true
            // The gesture is cancelled by a person's finger. It must not be repeated over the finger.
            if (!play()) { if (SystemClock.uptimeMillis() - began > 60) svc.guard.touched(passed = true) else torn = true }
        }
        if (torn) {
            torn = false
            // A cancel in the first moments also happens by itself. The guard is back in place: if this is a finger, it will see it.
            delay(250); gate()
            throw Miss("the system cancelled this gesture, probably nothing was pressed: look at the screen and repeat it if needed", unsure = true)
        }
    }

    // ——— After the action ———

    private val restless = HashSet<String>()
    private suspend fun after(before: Shot?, note: String, least: Long = 0, since: Long = SystemClock.uptimeMillis()): Did {
        if (least > 0) delay(least)
        if (hurry && before != null) {
            svc.settle.quiet(600, 70, since)
            return Did(true, "done", eyes.fresh().hash != before.hash)
        }
        // Clips and clocks in a shop window move forever: on such a screen we do not wait for quiet, just check whether it has changed.
        val busy = before != null && before.where in restless
        val calm = svc.settle.quiet(if (busy) 600 else 1500, since = since)
        if (before == null) return Did(true, note, true)
        var now = eyes.fresh()
        if (now.hash == before.hash) {
            if (!calm) restless += before.where
            // A shop answers "add to cart" and "add to favourites" from the network: give it a second and a half to two, but leave as soon as it responds.
            do { delay(300); if (calm) svc.settle.quiet(600); now = eyes.read() } while (now.hash == before.hash && SystemClock.uptimeMillis() - since < 1500)
        }
        val changed = now.hash != before.hash
        val what = when {
            !changed -> "nothing changed"
            now.pkg != before.pkg -> "now in ${now.app}"
            now.title != before.title && now.title.isNotEmpty() -> "opened \"${now.title}\""
            else -> "the screen changed"
        }
        return Did(true, listOf(note, what).filter { it.isNotEmpty() }.joinToString(", "), changed)
    }
}
