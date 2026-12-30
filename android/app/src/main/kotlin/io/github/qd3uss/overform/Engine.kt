package io.github.qd3uss.overform

import android.content.Context
import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

enum class Why { TOUCH, SCREEN_OFF, CALL, TROUBLE, RESTART, SERVICE }

/** What the person sees right now. One state at a time. */
sealed interface Face {
    data object None : Face
    data object Compose : Face
    data class Work(val title: String, val goal: String, val at: Int, val of: Int, val micro: String, val since: Long, val online: Boolean = true) : Face
    /** talk: the person came to say something, so we listen at once. typing: the keyboard was open, now it writes to us. */
    data class Pause(val why: Why, val title: String, val goal: String, val note: String = "", val talk: Boolean = false, val typing: Boolean = false) : Face
    /**
     * The person stepped in to help: the screen is theirs, the agent waits nearby and will go on by itself.
     * hushed: still deciding whether this is help or a stop. low: the ribbon is at the bottom, so as not to cover the place of the touch.
     * ask: the request the person is carrying out now. until: when we go on (uptime), 0: wait with no limit.
     */
    data class Together(val title: String, val goal: String, val low: Boolean, val ask: Hand? = null, val hushed: Boolean = false, val until: Long = 0, val span: Long = 0, val note: String = "", val typing: Boolean = false, val closed: Boolean = false) : Face
    data class Question(val id: String, val text: String, val options: List<String>) : Face
    data class Confirm(val id: String, val text: String, val app: String, val what: String, val body: String, /** The button has no caption. What the markup calls it, or an empty string. */ val nameless: String? = null) : Face
    data class Hand(val id: String, val text: String) : Face
    data class Over(val id: String, val request: String, val outcome: Outcome) : Face
}

/** Runs the task on the phone: takes commands, carries them out, shows the screen to the server. Can stop by itself, without the network. */
class Engine(private val ctx: App) {
    val face = MutableStateFlow<Face>(Face.None)
    /** Every action of the agent: the frame responds to it. */
    val beat = MutableStateFlow(0)
    /** Live dictation text. */
    val heard = MutableStateFlow(Heard("", "", false))
    data class Heard(val id: String, val text: String, val final: Boolean, val error: Boolean = false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val prefs = ctx.getSharedPreferences("engine", Context.MODE_PRIVATE)
    private val link get() = ctx.link

    @Volatile var taskId: String? = prefs.getString("task", null); private set
    private var request = prefs.getString("request", "") ?: ""
    private var epoch = prefs.getInt("epoch", 0)
    private var lastN = 0
    private var started = false
    private var title = ""; private var goal = ""; private var at = 0; private var of = 0
    private var spent = 0L; private var since = 0L
    private var homePkg = ""
    private var queue = ArrayDeque<JSONObject>()
    private var worker: Job? = null
    private var results = ArrayList<JSONObject>()
    /** The screen captured before our card appeared: needed for "reply to him" and "what is this". */
    private var under: Shot? = null

    private val svc get() = AgentService.live
    val busy get() = face.value.let { it !is Face.None && it !is Face.Compose && it !is Face.Over }

    init {
        link.onMessage = { m -> scope.launch { on(m) } }
        link.onReady = { scope.launch { reconnected() } }
        scope.launch {
            link.online.collect { up -> alter { it.copy(online = up, micro = if (up) it.micro else ctx.getString(R.string.status_offline)) } }
        }
    }

    /** Change the working view only if the agent is really still working: a touch could have come at this very moment. */
    private fun alter(f: (Face.Work) -> Face.Work) = face.update { if (it is Face.Work) f(it) else it }

    // ——— From the person ———

    /** A notification was opened: show what it is about, not a new task. */
    fun show() = scope.launch {
        val f = face.value
        if (f is Face.None || f is Face.Compose) { summon(); return@launch }
        if (f !is Face.Work && f !is Face.Together) { face.value = Face.None; delay(30); face.value = f }
    }

    /** The icon was tapped. */
    fun summon() = scope.launch {
        val s = svc ?: return@launch
        when (face.value) {
            is Face.Work, is Face.Together -> talk()
            is Face.Pause, is Face.Question, is Face.Confirm, is Face.Hand -> { val f = face.value; face.value = Face.None; delay(30); face.value = f }
            else -> { face.value = Face.Compose; link.open() }
        }
        if (face.value is Face.Compose) {
            under = null
            // A screen its app hides from screenshots is not for the plan either.
            under = runCatching { val u = s.eyes.read(); val (b, secure) = s.eyes.picture(u); b?.recycle(); if (secure && u.pkg !in ctx.apps.allowed) u.veiled() else u }.getOrNull()
        }
    }

    /** What the server remembers about the person. null: it has not answered yet. */
    val known = MutableStateFlow<List<String>?>(null)
    fun known(drop: String? = null) = scope.launch {
        link.open()
        if (withTimeoutOrNull(8000) { link.online.first { it } } == null) return@launch
        link.send(msg("prefs").apply { drop?.let { put("drop", it) } })
        if (!busy) link.release()
    }

    fun dismiss() = scope.launch {
        if (busy) return@launch
        face.value = Face.None; under = null
        link.release()
    }

    fun draft(text: String) = scope.launch { plan(text) }
    private fun plan(text: String) {
        // The plan needs what was under the card: "reply to him" makes no sense without the screen.
        val u = under?.takeIf { it.blocked == null && !ctx.apps.isClosed(it.pkg) }
        link.send(msg("draft").put("text", text).apply { u?.let { put("screen", JSONObject().put("app", it.app).put("title", it.title).put("text", it.text.take(1500))) } })
    }

    /** Left unsaid: the card was closed by accident, the text may still be useful. */
    var unsent = ""; private set
    private var unsentAt = 0L
    fun keep(text: String) { unsent = text; unsentAt = SystemClock.elapsedRealtime() }
    fun takeUnsent(): String = unsent.takeIf { SystemClock.elapsedRealtime() - unsentAt < 600_000 }.orEmpty().also { unsent = "" }

    fun begin(text: String) = scope.launch {
        val s = svc ?: return@launch
        val since = SystemClock.uptimeMillis()
        val id = UUID.randomUUID().toString().take(12)
        taskId = id; request = text.trim(); epoch = 0; lastN = 0; started = false; unheard = null
        prefs.edit().putString("task", id).putString("request", request).putInt("epoch", 0).apply()
        title = ctx.getString(R.string.thinking); goal = ""; at = 0; of = 0; spent = 0
        allow(request, afresh = true)
        homePkg = under?.pkg.orEmpty()
        s.hands.forget()
        resetWork()
        toWork()
        link.open()
        if (!online(id)) return@launch
        val m = msg("start").put("id", id).put("text", request).put("now", clock())
        // The plan starts right away, while we capture the screen: the card is already gone, and what was under it could have come to life.
        plan(request); under = null
        s.settle.quiet(300, 80, since)
        observe(s)?.let { m.put("screen", it) }
        if (taskId == id && face.value is Face.Work) { opening = m; link.send(m.put("epoch", epoch)) }
    }

    /** Wait for the connection. The task could have been stopped meanwhile: then stay silent. */
    private suspend fun online(id: String): Boolean {
        if (withTimeoutOrNull(8000) { link.online.first { it } } != null) { joined = true; return taskId == id && face.value is Face.Work }
        if (taskId == id && face.value is Face.Work) stopFor(Why.TROUBLE, ctx.getString(R.string.trouble_no_server))
        return false
    }
    /** The first connection has already happened: only after it does a new connection mean there was a break. */
    private var joined = false
    /** A request the server has not answered yet: it has to be repeated after a break. */
    private var opening: JSONObject? = null

    /** did: what the person did themselves while the agent waited. null: they simply stopped it. */
    fun resume(say: String? = null, did: List<String>? = null) = scope.launch {
        val id = taskId ?: return@launch
        if (svc == null) return@launch
        if (say != null) allow(say)
        epoch++; prefs.edit().putInt("epoch", epoch).apply()
        if (started) say(say, did)
        resetWork(); toWork(); link.open()
        if (!online(id)) return@launch
        // The task has not really started yet: just start it over together with the correction.
        if (!started) { begin(listOfNotNull(request, say).joinToString(". ")); return@launch }
        link.send((unheard ?: msg("resume").put("id", id)).put("epoch", epoch))
    }

    /** What the person said or did and the server has not confirmed yet. A dead connection takes messages silently, so it is repeated until the server answers in the current count. The name keeps it from being heard twice. */
    private var unheard: JSONObject? = null
    private fun say(say: String?, done: List<String>?) {
        if (say == null && done == null) return
        val old = unheard
        val m = if (old != null) old else msg("resume").put("id", taskId)
        // The previous words are still on their way: both go together.
        val key = if (m.getString("t") == "more") "text" else "say"
        say?.let { m.put(key, listOf(m.optString(key), it).filter { x -> x.isNotEmpty() }.joinToString(". ")) }
        if (key == "say") done?.let { m.put("did", JSONArray(m.strings("did") + it)) }
        unheard = m.put("mid", UUID.randomUUID().toString().take(8))
        did.clear()
    }

    /** A closed app that the person named stays open until the end of the task, even if we are restarted. */
    private fun allow(text: String, afresh: Boolean = false) {
        val was = if (afresh) emptySet() else ctx.apps.allowed + prefs.getStringSet("allowed", emptySet()).orEmpty()
        ctx.apps.allowed = was + ctx.apps.named(text)
        prefs.edit().putStringSet("allowed", ctx.apps.allowed).apply()
    }

    fun answer(ask: String, text: String) = scope.launch {
        val id = taskId ?: return@launch
        allow(text)
        resetWork(); toWork(); link.open()
        // The connection could have gone to sleep while the person was thinking: without it the answer would be lost silently.
        if (!online(id)) return@launch
        link.send(msg("answer").put("id", taskId).put("epoch", epoch).put("ask", ask).put("text", text))
    }

    fun more(id: String, text: String) = scope.launch {
        taskId = id; epoch++; started = true
        allow(text, afresh = true)
        prefs.edit().putString("task", id).putInt("epoch", epoch).apply()
        val m = msg("more").put("id", id).put("text", text).put("mid", UUID.randomUUID().toString().take(8)); unheard = m
        spent = 0; resetWork(); toWork(); link.open()
        if (!online(id)) return@launch
        link.send(m.put("epoch", epoch))
    }

    fun cancel() = scope.launch {
        halt()
        val id = taskId
        // The server will show what has been collected: that is worth waiting a couple of seconds for the connection.
        if (id != null && started && !link.online.value) { link.open(); withTimeoutOrNull(3000) { link.online.first { it } } }
        val told = id != null && started && link.send(msg("cancel").put("id", id))
        if (!told) { closeTask(); face.value = Face.None; link.release(); return@launch }
        // The outcome will come at once. If the connection broke at that moment, close the card anyway: the person said "enough".
        delay(6000)
        if (taskId == id && face.value !is Face.Work && face.value !is Face.Over) { closeTask(); face.value = Face.None; link.release() }
    }

    // ——— Stopping ———

    // Working together: the person touched the screen, the agent stepped aside and waits nearby.

    @Volatile private var acts = 0
    @Volatile private var lastAct = 0L
    private val did = ArrayList<String>()
    private var coop: Job? = null
    /** The screen as it was at the moment of the touch. */
    private var looked: kotlinx.coroutines.Deferred<Shot?>? = null
    /** The finger came down on the island: this is for the agent, not for the app under it. */
    @Volatile private var called = false

    /** A finger is on the screen. The agent's hands are already stopped. passed: the touch reached the app by itself. agent: it is on our island. */
    fun taken(low: Boolean, passed: Boolean, agent: Boolean = false) {
        svc?.hands?.go = false
        val was = face.getAndUpdate { f -> if (f is Face.Work) Face.Together(f.title, f.goal, low, hushed = !passed) else f }
        if (was !is Face.Work) return
        called = agent
        worker?.cancel(); dog?.cancel()
        spent += SystemClock.elapsedRealtime() - since
        acts = if (passed) 1 else 0; lastAct = SystemClock.uptimeMillis()
        looked = if (passed || agent) null else scope.async(Dispatchers.Default) { runCatching { svc?.eyes?.read() }.getOrNull() }
        Buzz.stop(ctx)
        scope.launch {
            did.clear()
            epoch++; prefs.edit().putInt("epoch", epoch).apply()
            queue.clear(); results.clear()
            link.send(msg("pause").put("id", taskId).put("epoch", epoch))
            if (passed) attend()
        }
    }

    /** The finger is up. Decide what it was, and pass the touch to the app if the person is helping. */
    fun handed(t: Trace) = scope.launch {
        val s = svc ?: return@launch
        if ((face.value as? Face.Together)?.hushed != true) return@launch
        val shot = withTimeoutOrNull(900) { looked?.await() }
        val x = t.x.toInt(); val y = t.y.toInt()
        fun Shot.under() = els.filter { it.kind != "list" && it.box.contains(x, y) }.minByOrNull { it.box.width() * it.box.height() }
        val el = shot?.under()
        // The agent has just pressed something, or a new window opened: the person could have been aiming at the previous screen.
        val fresh = t.at - s.hands.acted in 0..600 || t.at - s.settle.jumped in 0..350
        val moved = fresh && s.hands.shot.let { it == null || shot == null || it.hash != shot.hash && (el == null || it.under()?.let { b -> b.label == el.label && b.kind == el.kind } != true) }
        val swipe = t.far(24 * ctx.resources.displayMetrics.density)
        // A game, a map, a closed app: there is no list of elements and nothing to guess from.
        val live = shot == null || shot.blocked != null || shot.els.size < 3 || el != null && el.kind != "text" && el.kind != "img"
        val was = s.hands.shot?.let { b -> b.els.size < 3 || b.under()?.let { it.kind != "text" && it.kind != "img" } == true } == true
        val v = Coop.verdict(live, el != null && shot != null && s.hands.risk(el, shot) != null, moved, t.messy, swipe, was, called)
        android.util.Log.i("overform", "help $v ${el?.kind} moved=$moved ${t.ms}ms")
        val name = el?.let { it.label.ifEmpty { it.hint.orEmpty() } }.orEmpty().take(40)
        when (v) {
            Coop.Verdict.AGAIN -> { reveal(ctx.getString(R.string.together_screen_moved)); return@launch }
            Coop.Verdict.STOP -> return@launch interrupt(Why.TOUCH)
            Coop.Verdict.TALK -> return@launch talk()
            Coop.Verdict.MIND -> { reveal(ctx.getString(R.string.together_tap_again, name)); return@launch }
            else -> {}
        }
        // The person is heading for an input field: they need the keyboard right away.
        if (el?.kind == "input") s.guard.keyboard(true)
        if (v == Coop.Verdict.PASS) reveal("")
        val sent = SystemClock.uptimeMillis()
        val ok = s.guard.replay(t, swipe)
        if (!ok) { reveal(ctx.getString(R.string.together_touch_lost)); return@launch }
        if (v == Coop.Verdict.TRY) {
            // Events alone prove nothing: a blinking cursor sends them too. The app answered if the screen itself is different.
            val answered = withTimeoutOrNull(700) {
                while (s.settle.stillSince(sent)) delay(30)
                while (kotlinx.coroutines.withContext(Dispatchers.Default) { s.eyes.read() }.hash == shot?.hash) delay(120)
            } != null
            if (!answered) return@launch interrupt(Why.TOUCH)
            reveal("")
        }
        if (el != null && !swipe) s.hands.taught(el)
        if (shot != null && shot.blocked == null) Coop.note(did, if (swipe) "scrolled" else if (el == null) "pressed a place without a name at @${x * 1000 / s.eyes.screen.width()},${y * 1000 / s.eyes.screen.height()}" else "pressed \"${el.label.ifEmpty { "#" + el.hint.orEmpty() }}\"")
        acts = maxOf(acts, 1); lastAct = SystemClock.uptimeMillis()
    }

    /** Show the "Your turn" ribbon and start the countdown. */
    private fun reveal(note: String) {
        lastAct = SystemClock.uptimeMillis()
        face.update { if (it is Face.Together) it.copy(hushed = false, note = note) else it }
        attend()
    }

    /** Wait nearby. While the person is busy, stay out of the way: each of their touches restarts the countdown. */
    private fun attend() {
        coop?.cancel()
        coop = scope.launch {
            while (true) {
                val s = svc ?: return@launch
                val f = face.value as? Face.Together ?: return@launch
                val typing = s.eyes.keyboardOpen; val closed = kotlinx.coroutines.withContext(Dispatchers.Default) { s.eyes.shut() }
                val span = Coop.patience(acts, f.ask != null, typing, closed)
                val until = if (span == 0L) 0 else lastAct + span; val now = SystemClock.uptimeMillis()
                face.update { if (it is Face.Together) it.copy(until = until, span = span, typing = typing, closed = closed) else it }
                // The page is still loading after the touch: give it a little time, but not forever.
                if (until in 1..now && (s.settle.stillSince(now - 350) || now - until > 2500)) { goOn(); return@launch }
                delay(if (f.ask != null && acts == 0) 600 else 200)
            }
        }
    }

    /** The agent goes on: by itself when the countdown ends, or because it was asked to. */
    fun goOn() = scope.launch {
        val f = face.value as? Face.Together ?: return@launch
        coop?.cancel()
        if (f.ask != null) answer(f.ask.id, "") else resume(null, did.toList())
    }

    /** The request is understood: the card folds into a ribbon and the screen is free. */
    fun engage() = scope.launch { (face.value as? Face.Hand)?.let { acts = 0; join(it) } }
    private fun join(h: Face.Hand) { did.clear(); lastAct = SystemClock.uptimeMillis(); face.value = Face.Together(title, goal, false, h); attend() }

    /** The ribbon is in the way: move it to the other edge. */
    fun flip() = face.update { if (it is Face.Together) it.copy(low = !it.low) else it }

    /** The person touched the screen outside our windows: the touch is already in the app. */
    fun touched() {
        svc?.guard?.keyboard(true)
        when (val f = face.value) {
            is Face.Together -> { val now = SystemClock.uptimeMillis(); if (!f.hushed && now - lastAct > 250) { acts++; lastAct = now; if (f.note.isNotEmpty()) face.update { if (it is Face.Together) it.copy(note = "") else it } } }
            is Face.Hand -> scope.launch { if (face.value === f) { acts = 1; join(f) } }
            else -> {}
        }
    }

    /** What the app reported while the screen is the person's. They carry out a request without witnesses: there may be passwords and codes. */
    fun saw(e: android.view.accessibility.AccessibilityEvent) {
        val f = face.value as? Face.Together ?: return
        if (f.hushed || acts == 0) return
        val now = SystemClock.uptimeMillis()
        when (e.eventType) {
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED -> { if (now - lastAct in 250..1500) lastAct = now; return }
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> if (!f.typing) return
        }
        lastAct = now
        val pkg = e.packageName?.toString() ?: return
        if (f.ask != null || f.closed || e.isPassword || ctx.apps.isClosed(pkg)) return
        val what = if (e.eventType == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED) (e.contentDescription ?: e.text.joinToString(" ")).toString().flat().take(60).let { if (it.isEmpty()) "" else "pressed \"$it\"" } else "typed text into a field"
        scope.launch { if (face.value is Face.Together) Coop.note(did, what) }
    }

    /** The person wants to tell the agent something. */
    fun talk() = interrupt(Why.TOUCH, true)

    /** Instantly and without the server. May be called from any thread. */
    fun interrupt(why: Why, talk: Boolean = false) {
        // The kill switch comes first: a command already being carried out will not get as far as pressing.
        svc?.hands?.go = false
        val was = face.getAndUpdate { f ->
            if (f is Face.Together && f.ask != null) f.ask
            else if (f is Face.Work || f is Face.Together) Face.Pause(why, if (f is Face.Work) f.title else title, if (f is Face.Work) f.goal else goal, when (why) {
                Why.SCREEN_OFF -> ctx.getString(R.string.pause_screen_off)
                Why.CALL -> ctx.getString(R.string.pause_call)
                Why.SERVICE -> ctx.getString(R.string.pause_service_off)
                Why.TROUBLE -> ctx.getString(R.string.pause_app_hung)
                else -> ""
            }, talk, why == Why.TOUCH && f is Face.Together && f.typing) else f
        }
        if (was !is Face.Work && was !is Face.Together) return
        // Called without a touch, from the icon: the guard still holds the screen and would swallow the first tap on the card.
        svc?.guard?.let { if (it.armed) it.drop() else it.keyboard(true) }
        coop?.cancel()
        if (why == Why.SCREEN_OFF) { val h = (was as? Face.Together)?.ask; if (h != null) ctx.notes.asked(h.text) else ctx.notes.paused(title) }
        // The agent was already standing still and the server knows it: only the card has changed.
        if (was is Face.Together) { if (why == Why.SERVICE) ctx.notes.lost(); link.release(); return }
        worker?.cancel()
        spent += SystemClock.elapsedRealtime() - since
        Buzz.stop(ctx)
        // Our screen went away together with the service: only a notification can tell about it.
        if (why == Why.SERVICE) ctx.notes.lost()
        scope.launch {
            did.clear()
            epoch++; prefs.edit().putInt("epoch", epoch).apply()
            queue.clear(); results.clear()
            link.send(msg("pause").put("id", taskId).put("epoch", epoch))
            link.release()
        }
    }

    /** The answer to the pause card. What the person had done by hand before it is not forgotten. */
    fun carryOn(say: String?) = scope.launch { resume(say, did.toList().ifEmpty { null }) }

    /** The screen went dark while something is waiting for the person: call them with a notification, they are no longer looking at the screen. */
    fun dark() {
        when (val f = face.value) {
            is Face.Work, is Face.Together -> interrupt(Why.SCREEN_OFF)
            is Face.Question -> ctx.notes.asked(f.text)
            is Face.Confirm -> ctx.notes.asked(f.text)
            is Face.Hand -> ctx.notes.asked(f.text)
            is Face.Pause -> if (f.why == Why.TROUBLE) ctx.notes.paused(f.note.ifEmpty { f.title })
            is Face.Over -> ctx.notes.over(f.outcome)
            else -> {}
        }
    }

    private fun stopFor(why: Why, note: String) {
        halt()
        spent += SystemClock.elapsedRealtime() - since
        face.value = Face.Pause(why, title, goal, note)
        Buzz.stop(ctx)
        link.release()
    }

    private fun halt() { svc?.hands?.go = false; dog?.cancel(); coop?.cancel(); worker?.cancel(); queue.clear(); results.clear(); svc?.guard?.drop() }

    fun serviceReady(s: AgentService) = scope.launch {
        if ((face.value as? Face.Pause)?.why == Why.SERVICE) face.value = (face.value as Face.Pause).copy(why = Why.RESTART, note = ctx.getString(R.string.pause_access_back))
        else if (taskId != null && face.value is Face.None) {
            ctx.apps.allowed = prefs.getStringSet("allowed", emptySet()).orEmpty()
            started = true; title = request.take(40); face.value = Face.Pause(Why.RESTART, title, "", ctx.getString(R.string.pause_restarted)) }
    }

    fun serviceGone() = interrupt(Why.SERVICE)

    fun micro(text: String) { alter { it.copy(micro = text) } }

    // ——— From the server ———

    private suspend fun on(m: JSONObject) {
        if (m.optString("t") == "heard") { heard.value = Heard(m.getString("id"), m.getString("text"), m.getBoolean("final"), m.optBoolean("error")); return }
        if (m.optString("t") == "prefs") { known.value = m.strings("list"); return }
        if (m.optString("id") != taskId) return
        when (m.getString("t")) {
            "live" -> {
                title = m.getString("title"); goal = m.optString("goal"); at = m.optInt("at"); of = m.optInt("of")
                if (!m.optBoolean("early")) { started = true; opening = null }
                heardAt = SystemClock.elapsedRealtime()
                alter { it.copy(title = title, goal = goal, at = at, of = of) }
            }
            "do", "go", "look" -> if (m.getInt("epoch") == epoch && face.value is Face.Work) { unheard = null; heardAt = SystemClock.elapsedRealtime(); queue.addLast(m); work() }
            "enough" -> if (m.getInt("epoch") == epoch && m.getInt("n") == reading) svc?.hands?.enough = true
            "ask" -> ask(m)
            "over" -> { unheard = null; over(Outcome.of(m.getJSONObject("outcome"))) }
            "trouble" -> if (face.value is Face.Work) stopFor(Why.TROUBLE, m.getString("text"))
            // The server does not remember this task: let go of the screen, the request stays in the input field.
            "lost" -> { halt(); keep(request); closeTask(); face.value = Face.None; link.release() }
        }
    }

    private suspend fun ask(m: JSONObject) {
        // Came after the stop: we will show it when the person continues.
        if (face.value !is Face.Work) return
        halt()
        unheard = null
        spent += SystemClock.elapsedRealtime() - since
        // While the person thinks, the connection may rest: the answer opens it again.
        link.release()
        val id = m.getString("ask"); val text = m.getString("text")
        when (m.getString("kind")) {
            "question" -> face.value = Face.Question(id, text, m.strings("options"))
            "confirm" -> {
                // The model says what it wants to press, the card shows what is really there: the caption and the whole text of the fields.
                val act = m.optJSONObject("act")
                val real = act?.let { a -> kotlinx.coroutines.withContext(Dispatchers.Default) { runCatching { svc?.hands?.promise(a) }.getOrNull() } }
                val card = Face.Confirm(id, text, m.optString("app"), real?.label ?: m.optString("what"),
                        if (act?.optString("op") == "type") m.optString("body") else real?.typed ?: m.optString("body"), nameless = if (real?.label?.isEmpty() == true) real.hint.orEmpty() else null)
                // Stopped while we were looking.
                if (face.getAndUpdate { if (it is Face.Work) card else it } !is Face.Work) return
            }
            // A request to do something by hand: a narrow ribbon rather than a card, which would cover exactly what has to be tapped.
            else -> { acts = 0; join(Face.Hand(id, text)) }
        }
        Buzz.ask(ctx)
        ctx.notes.asked(text)
    }

    private suspend fun over(o: Outcome) {
        // The person stopped the agent before the outcome arrived: the screen is theirs now, we switch nothing ourselves.
        val mine = face.value is Face.Work
        halt()
        val id = taskId ?: return
        if (o.status != "stopped" || o.details.isNotEmpty() || o.changes.isNotEmpty() || o.tables.isNotEmpty()) {
            ctx.history.add(Entry(id, System.currentTimeMillis(), request, o))
            // A question: go back to where the person started. An action: stay, the screen is the proof.
            if (mine && o.changes.isEmpty() && o.good && homePkg.isNotEmpty()) goHome()
            face.value = Face.Over(id, request, o)
            if (o.good) Buzz.done(ctx) else Buzz.ask(ctx)
            ctx.notes.over(o)
        } else face.value = Face.None
        closeTask()
        link.release()
    }

    private suspend fun goHome() {
        val s = svc ?: return
        if (s.eyes.taskWindows().firstOrNull()?.root?.packageName == homePkg) return
        val a = ctx.apps.all().firstOrNull { it.pkg == homePkg }
        if (a != null) ctx.apps.launch(a) else s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        delay(250)
    }

    /** The apps named for this task are closed again. */
    private fun closeTask() { taskId = null; unheard = null; ctx.apps.allowed = emptySet(); prefs.edit().remove("task").remove("allowed").apply() }

    private fun reconnected() {
        val id = taskId ?: return
        if (!joined || face.value !is Face.Work) return
        // Unfinished commands are not repeated: the server will ask to see the screen again.
        resetWork()
        epoch++; prefs.edit().putInt("epoch", epoch).apply()
        // The request may not have got through: repeat it with the same id, the server will not start a second task.
        val o = opening
        if (!started) { if (o != null) link.send(o.put("epoch", epoch)); return }
        link.send((unheard ?: msg("resume").put("id", id)).put("epoch", epoch))
    }

    private var heardAt = 0L
    private var dog: Job? = null
    /** The server is silent and the hands are idle: first remind it of ourselves, then call the person. */
    private fun watch() {
        dog?.cancel()
        heardAt = SystemClock.elapsedRealtime()
        dog = scope.launch {
            var asked = false
            while (true) {
                delay(5000)
                if (worker?.isActive == true || !link.online.value) { heardAt = SystemClock.elapsedRealtime(); continue }
                if (SystemClock.elapsedRealtime() - heardAt < 100_000) continue
                if (asked) { stopFor(Why.TROUBLE, ctx.getString(R.string.trouble_server_silent)); return@launch }
                asked = true; heardAt = SystemClock.elapsedRealtime(); reconnected()
            }
        }
    }

    // ——— Carrying out ———

    private fun toWork() {
        joined = link.online.value
        since = SystemClock.elapsedRealtime()
        // The guard first, then the work: a touch in between must not go unnoticed.
        val safe = svc?.guard?.arm() == true
        svc?.hands?.go = safe
        face.value = Face.Work(title, goal, at, of, "", since - spent, link.online.value)
        ctx.notes.clear()
        Buzz.go(ctx)
        if (!safe) return stopFor(Why.TROUBLE, ctx.getString(R.string.trouble_guard))
        if (svc?.guard?.armed != true) return interrupt(Why.TOUCH)
        watch()
    }

    private fun resetWork() { worker?.cancel(); queue.clear(); results.clear(); broken = false }
    /** A command failed: the rest from the same model reply were meant for a different screen. */
    private var broken = false

    private fun work() {
        val old = worker
        if (old?.isActive == true) return
        worker = scope.launch {
            // A cancelled command may still be finishing: we do not want two pairs of hands at once.
            old?.join()
            val s = svc ?: return@launch
            while (isActive) {
                val m = queue.removeFirstOrNull() ?: break
                if (m.getString("t") == "do") {
                    val n = m.getInt("n")
                    if (n <= lastN) continue
                    lastN = n
                    val act = m.getJSONObject("act").put("n", n)
                    if (broken) { results += Did(false, "skipped, because the previous command failed").json(n); continue }
                    micro(describe(act))
                    beat.value++
                    val t = SystemClock.uptimeMillis()
                    s.hands.hurry = queue.firstOrNull()?.let { it.getString("t") == "do" && it.getJSONObject("act").getString("op") in listOf("tap", "type") } == true
                    val ep = epoch
                    s.hands.onPage = { i, img, rows -> if (ep == epoch) link.send(msg("page").put("id", taskId).put("epoch", ep).put("n", n).put("i", i).put("img", img).put("rows", JSONArray(rows))) }
                    reading = n
                    val did = try { kotlinx.coroutines.withContext(Dispatchers.Default) { s.hands.run(act) } }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { android.util.Log.e("overform", "command $n", e); Did(false, "the phone failed to do it: ${e.javaClass.simpleName}. Look at the screen afresh") }
                    android.util.Log.i("overform", "$n ${act.optString("op")} ${did.ok} ${did.note} ${SystemClock.uptimeMillis() - t}ms")
                    results += did.json(n)
                    if (!did.ok) broken = true
                } else {
                    broken = false
                    val scr = try { kotlinx.coroutines.withContext(Dispatchers.Default) { observe(s) } ?: continue }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { android.util.Log.e("overform", "screen capture", e); worker = null; stopFor(Why.TROUBLE, ctx.getString(R.string.trouble_screen)); return@launch }
                    if (!isActive) return@launch
                    val r = JSONArray(results); results.clear()
                    link.send(msg("turn").put("id", taskId).put("epoch", epoch).put("results", r).put("screen", scr))
                    micro(ctx.getString(R.string.act_looking))
                }
            }
        }
    }

    /** Number of the command being carried out now. */
    private var reading = 0

    private var mute = ""
    private suspend fun observe(s: AgentService): JSONObject? {
        val t = SystemClock.uptimeMillis()
        var shot = s.eyes.fresh()
        // Games and maps always have an empty list: wait for it once, not on every step.
        fun wait() = if (shot.loading) 4000 else if (shot.els.size < 3 && (shot.pkg.isEmpty() || "${shot.pkg}${shot.title}" != mute)) 1500 else 0
        while (shot.blocked == null && SystemClock.uptimeMillis() - t < wait()) { delay(200); shot = s.eyes.read() }
        // A transitional frame with no window is not an "empty app": it must not be remembered.
        if (shot.els.size < 3 && shot.pkg.isNotEmpty()) mute = "${shot.pkg}${shot.title}"
        val t1 = SystemClock.uptimeMillis()
        val (pic, secure) = s.eyes.picture(shot)
        val t2 = SystemClock.uptimeMillis()
        s.hands.shot = shot
        val veiled = secure && shot.pkg !in ctx.apps.allowed
        s.hands.cleared = if (veiled) null else shot.where
        val img = pic?.let { b -> s.eyes.encode(b, 440, 60).also { b.recycle() } }
        android.util.Log.i("overform", "screen ${shot.app}/${shot.title} els=${shot.els.size} chars=${shot.text.length} read=${t1 - t} pic=${t2 - t1} enc=${SystemClock.uptimeMillis() - t2} img=${img?.length}")
        return JSONObject().put("v", shot.v).put("app", shot.app).put("pkg", shot.pkg).put("title", shot.title).put("text", if (veiled) "" else shot.text).put("hash", shot.hash)
            .put("kb", shot.keyboard).put("loading", shot.loading).put("now", clock()).apply {
                (shot.blocked ?: if (secure) "secure" else null)?.let { put("blocked", it) }
                img?.let { put("img", it) }
            }
    }

    private fun describe(a: JSONObject): String {
        val label = a.optString("label").substringBefore(" · ").let { if (it.length > 28) it.take(27) + "…" else it }
        return when (a.getString("op")) {
            "open" -> ctx.getString(R.string.act_open, a.getString("app"))
            "link" -> ctx.getString(R.string.act_link)
            "tap" -> if (label.isEmpty() || label.startsWith("#") || label == "?") ctx.getString(R.string.act_tap) else ctx.getString(R.string.act_tap_named, label)
            "hold" -> ctx.getString(R.string.act_hold)
            "type" -> ctx.getString(R.string.act_type, a.getString("text").take(24))
            "scroll" -> ctx.getString(R.string.act_scroll)
            "read" -> ctx.getString(R.string.act_read)
            "look" -> ctx.getString(R.string.act_look)
            "wait" -> ctx.getString(R.string.act_wait)
            "back" -> ctx.getString(R.string.act_back)
            "home" -> ctx.getString(R.string.act_home)
            else -> ""
        }
    }

    private fun msg(t: String) = JSONObject().put("t", t)
}
