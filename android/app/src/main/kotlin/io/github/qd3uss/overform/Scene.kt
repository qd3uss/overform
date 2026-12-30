package io.github.qd3uss.overform

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Everything shown on top of other apps. */
@Composable
fun Scene(stage: Stage, engine: Engine) {
    val face by engine.face.collectAsState()
    Box(Modifier.fillMaxSize()) {
        Frame(face is Face.Work, engine)
        stage.marks.value?.let { key(it.n) { Touch(it) } }
        Box(Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(top = 6.dp)) {
            var last by remember { mutableStateOf<Face.Work?>(null) }
            (face as? Face.Work)?.let { last = it }
            AnimatedVisibility(
                face is Face.Work,
                enter = fadeIn(tween(160)) + scaleIn(spring(0.68f, 420f), 0.7f) + slideInVertically(spring(0.75f, 420f)) { -it },
                exit = fadeOut(tween(140)) + scaleOut(tween(160), 0.85f) + slideOutVertically(tween(180)) { -it / 2 },
            ) { last?.let { Island(it, stage, engine) } }
        }
        val with = (face as? Face.Together)?.takeIf { !it.hushed }
        var lent by remember { mutableStateOf<Face.Together?>(null) }
        with?.let { lent = it }
        for (low in listOf(false, true)) Box(
            Modifier.align(if (low) Alignment.BottomCenter else Alignment.TopCenter)
                .windowInsetsPadding(if (low) WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom) else WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(horizontal = 14.dp, vertical = if (low) 12.dp else 6.dp),
        ) {
            val sign = if (low) 1 else -1
            AnimatedVisibility(
                with?.low == low,
                enter = fadeIn(tween(140)) + scaleIn(spring(0.7f, 460f), 0.8f) + slideInVertically(spring(0.75f, 460f)) { sign * it },
                exit = fadeOut(tween(120)) + scaleOut(tween(150), 0.9f) + slideOutVertically(tween(170)) { sign * it / 2 },
            ) { lent?.let { Ribbon(it, low, stage, engine) } }
        }
        Box(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom)).padding(horizontal = 10.dp, vertical = 10.dp),
            Alignment.BottomCenter,
        ) { Cards(stage, engine, face) }
    }
}

// ——— The agent at work ———

/** The frame: the agent is driving the phone. It flashes on every action and calms down while the agent thinks. */
@Composable
private fun Frame(on: Boolean, engine: Engine) {
    val beat by engine.beat.collectAsState()
    val glow = remember { Animatable(0f) }
    val show by animateFloatAsState(if (on) 1f else 0f, tween(if (on) 420 else 180), label = "frame")
    LaunchedEffect(beat) { if (beat > 0) { glow.animateTo(1f, tween(90)); glow.animateTo(0f, tween(900, easing = FastOutSlowInEasing)) } }
    if (show == 0f) return
    val view = LocalView.current
    val r = remember(view) { view.rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: 90f }
    Canvas(Modifier.fillMaxSize()) {
        val w = (2.5f + 2.5f * glow.value).dp.toPx() * show
        drawRoundRect(Ink.signal.copy(alpha = (0.55f + 0.45f * glow.value) * show), Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(r), style = Stroke(w))
    }
}

/** What exactly was pressed: a frame lands on the element and melts away. */
@Composable
private fun Touch(m: Stage.Mark) {
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { t.animateTo(1f, tween(620, easing = FastOutSlowInEasing)) }
    if (t.value >= 1f) return
    Canvas(Modifier.fillMaxSize()) {
        val grow = (1f - minOf(t.value * 3f, 1f)) * 14.dp.toPx() + 4.dp.toPx()
        val a = if (t.value < 0.45f) 1f else 1f - (t.value - 0.45f) / 0.55f
        val min = 40.dp.toPx()
        val w = maxOf(m.box.width().toFloat(), min) + grow * 2; val h = maxOf(m.box.height().toFloat(), min) + grow * 2
        val o = Offset(m.box.exactCenterX() - w / 2, m.box.exactCenterY() - h / 2)
        val r = CornerRadius(minOf(h / 2, 18.dp.toPx()))
        drawRoundRect(Ink.signal.copy(alpha = 0.16f * a), o, Size(w, h), r)
        drawRoundRect(Ink.signal.copy(alpha = a), o, Size(w, h), r, style = Stroke(2.5.dp.toPx()))
    }
}

@Composable
private fun Island(f: Face.Work, stage: Stage, engine: Engine) {
    val ctx = LocalContext.current
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { now = SystemClock.elapsedRealtime(); delay(500) } }
    var seen by remember { mutableIntStateOf(f.at) }
    LaunchedEffect(f.at) { if (f.at > seen && seen > 0) Buzz.goal(ctx); seen = f.at }
    val spare = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
    Row(
        Modifier.onGloballyPositioned { c -> val b = c.boundsInWindow(); stage.island = android.graphics.Rect(b.left.toInt() - spare, b.top.toInt() - spare, b.right.toInt() + spare, b.bottom.toInt() + spare) }
            .widthIn(max = 340.dp).clip(RoundedCornerShape(26.dp)).background(Ink.card).animateContentSize(spring(0.8f, 500f)).padding(start = 12.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
        Arrangement.spacedBy(11.dp), Alignment.CenterVertically,
    ) {
        Ring(f, engine)
        Column(Modifier.weight(1f, false)) {
            Words(f.goal.ifEmpty { f.title }, Type.small.copy(fontSize = 14.sp, lineHeight = 18.sp), color = Ink.text, lines = 1)
            AnimatedContent(f.micro, transitionSpec = { (fadeIn(tween(160)) + slideInVertically(tween(200)) { it / 2 }) togetherWith (fadeOut(tween(100)) + slideOutVertically(tween(160)) { -it / 2 }) using SizeTransform(false) }, label = "micro") {
                if (it.isNotEmpty()) Words(it, Type.small.copy(fontSize = 12.sp, lineHeight = 16.sp), color = if (f.online) Ink.faint else Ink.warn, lines = 1)
            }
        }
        val s = ((now - f.since) / 1000).coerceAtLeast(0)
        Words("%d:%02d".format(s / 60, s % 60), Type.digits, color = Ink.faint)
        // A sign that it can be touched and told something.
        Glyph(Sign.TALK, Ink.soft, 17.dp, weight = 1.9f)
    }
}

/** The screen is the person's, the agent waits nearby. The ring shows when it will go on by itself. */
@Composable
private fun Ribbon(f: Face.Together, low: Boolean, stage: Stage, engine: Engine) {
    val left = remember { Animatable(1f) }
    LaunchedEffect(f.until, f.span) {
        val rest = f.until - SystemClock.uptimeMillis()
        if (f.until == 0L || f.span == 0L) left.animateTo(1f, tween(200))
        else if (rest > 0) { left.animateTo((rest.toFloat() / f.span).coerceIn(0f, 1f), tween(120)); left.animateTo(0f, tween((rest - 120).coerceAtLeast(1).toInt(), easing = LinearEasing)) }
    }
    val title = f.ask?.text ?: stringResource(R.string.together_title)
    val sub = when {
        f.note.isNotEmpty() -> f.note
        f.closed -> stringResource(R.string.together_closed)
        f.typing -> stringResource(R.string.together_typing)
        f.until == 0L -> stringResource(R.string.together_asked)
        else -> stringResource(R.string.together_soon)
    }
    val shape = RoundedCornerShape(30.dp)
    Row(
        Modifier.onGloballyPositioned { c ->
            // A ribbon on its way out no longer takes up its place.
            if ((engine.face.value as? Face.Together)?.low == low) { val b = c.boundsInWindow(); stage.region(android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())) }
        }.widthIn(max = 380.dp).clip(shape).background(Ink.card).border(1.dp, Ink.line, shape)
            .pointerInput(low) { detectVerticalDragGestures { _, d -> if (if (low) d < -6 else d > 6) engine.flip() } }
            .animateContentSize(spring(0.85f, 600f)).padding(6.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.press(label = stringResource(R.string.together_go_on)) { engine.goOn() }.size(48.dp), Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(3.dp)) {
                val w = 3.dp.toPx(); val s = Size(size.width - w, size.height - w); val o = Offset(w / 2, w / 2)
                drawArc(Ink.line, 0f, 360f, false, o, s, style = Stroke(w))
                if (f.until > 0) drawArc(Ink.signal, -90f, 360f * left.value, false, o, s, style = Stroke(w, cap = StrokeCap.Round))
            }
            Glyph(Sign.PLAY, Ink.signal, 20.dp, weight = 2.2f)
        }
        Column(Modifier.weight(1f, false)) {
            Words(title, Type.button.copy(fontSize = 15.sp, lineHeight = 19.sp), lines = if (f.ask != null) 3 else 1)
            Words(sub, Type.small, color = if (f.note.isNotEmpty()) Ink.warn else Ink.soft, lines = 2)
        }
        // While we ask to do something or to tap again, the words need the room; the pause card has the same line to write in.
        if (f.ask == null && f.note.isEmpty()) Box(Modifier.press { engine.talk() }.clip(RoundedCornerShape(24.dp)).background(Ink.raised).height(48.dp).padding(horizontal = 14.dp), Alignment.Center) {
            Words(stringResource(R.string.together_tell), Type.button.copy(fontSize = 14.sp, lineHeight = 18.sp), color = Ink.text, lines = 1)
        }
        Round(Sign.PAUSE, stringResource(R.string.together_stop), size = 48.dp) { engine.interrupt(Why.TOUCH) }
    }
}

/** The ring of goals: one segment for each. Finished ones are filled, the current one breathes. */
@Composable
private fun Ring(f: Face.Work, engine: Engine) {
    val breath by rememberInfiniteTransition(label = "ring").animateFloat(0.35f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val n = f.of
    val done by animateFloatAsState((f.at - 1).coerceAtLeast(0).toFloat(), spring(0.6f, 260f), label = "done")
    Box(Modifier.size(26.dp), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 3.dp.toPx(); val s = Size(size.width - w, size.height - w); val o = Offset(w / 2, w / 2)
            if (n <= 1) {
                drawCircle(Ink.signal.copy(alpha = 0.25f), (size.width - w) / 2, style = Stroke(w))
                drawCircle(Ink.signal.copy(alpha = breath), 4.5.dp.toPx())
                return@Canvas
            }
            val gap = if (n > 8) 12f else 20f; val step = 360f / n
            for (i in 0 until n) {
                val a = (done - i).coerceIn(0f, 1f)
                drawArc(Ink.line, -90f + i * step + gap / 2, step - gap, false, o, s, style = Stroke(w, cap = StrokeCap.Round))
                if (a > 0.01f) drawArc(Ink.signal, -90f + i * step + gap / 2, (step - gap) * a, false, o, s, style = Stroke(w, cap = StrokeCap.Round))
                else if (i == f.at - 1) drawArc(Ink.signal.copy(alpha = breath), -90f + i * step + gap / 2, step - gap, false, o, s, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        if (n > 1) Words("${f.at}", Type.digits.copy(fontSize = 11.sp, lineHeight = 12.sp), color = Ink.text)
    }
}

// ——— Cards ———

@Composable
private fun Cards(stage: Stage, engine: Engine, face: Face) {
    var folded by remember { mutableStateOf(false) }
    val foldable = face is Face.Pause || face is Face.Hand || face is Face.Question || face is Face.Confirm
    LaunchedEffect(face) { folded = false; if (face is Face.Pause || face is Face.Hand) { do delay(120_000) while (stage.draft); folded = true } }
    LaunchedEffect(stage) {
        launch { androidx.compose.runtime.snapshotFlow { stage.outside.value + stage.back.value }.drop(1).collect {
            when (engine.face.value) {
                is Face.Compose, is Face.Over -> engine.dismiss()
                is Face.Pause, is Face.Hand, is Face.Question, is Face.Confirm -> { folded = true; stage.hold(false) }
                else -> {}
            }
        } }
    }
    val shown: Any = if (foldable && folded) "pill" else face
    AnimatedContent(
        shown, Modifier.fillMaxSize(),
        transitionSpec = {
            (fadeIn(tween(140)) + slideInVertically(spring(0.8f, 420f)) { it / 3 }) togetherWith (fadeOut(tween(110)) + slideOutVertically(tween(170)) { it / 4 }) using SizeTransform(false) { _, _ -> tween(0) }
        },
        contentAlignment = Alignment.BottomCenter, label = "cards",
        contentKey = { when (it) { is Face.None, is Face.Work -> "none"; is Face.Together -> "together"; is Face.Question -> it.id; is Face.Confirm -> it.id; is Face.Hand -> it.id; is Face -> it::class; else -> it } },
    ) { f ->
        Box(Modifier.fillMaxSize(), if (f == "pill") Alignment.BottomEnd else Alignment.BottomCenter) {
            val place = Modifier.onGloballyPositioned { c ->
                // A card on its way out no longer takes up its place.
                if (f == shown) { val b = c.boundsInWindow(); stage.region(android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()), f != "pill" && f !is Face.Hand) }
            }
            when (f) {
                is Face.Compose -> Sheet(place) { Composer(stage, engine) }
                is Face.Pause -> Sheet(place) { Pause(f, stage, engine) }
                is Face.Question -> Sheet(place) { Question(f, stage, engine) }
                is Face.Confirm -> Sheet(place) { Confirm(f, stage, engine) }
                is Face.Hand -> Sheet(place) { Hand(f, stage, engine) }
                is Face.Over -> Sheet(place) { Over(f.id, f.outcome, stage, engine) }
                "pill" -> Box(Modifier.padding(bottom = 90.dp).then(place)) { Pill(face) { folded = false } }
                // The ribbon reports its place on the screen by itself.
                is Face.Together -> {}
                // On its way out it must not take the place of the card that replaces it.
                else -> androidx.compose.runtime.SideEffect { if (shown is Face.None || shown is Face.Work) stage.region(android.graphics.Rect()) }
            }
        }
    }
}

@Composable
private fun Sheet(modifier: Modifier, content: @Composable () -> Unit) =
    Box(modifier.widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(34.dp)).background(Ink.card).border(1.dp, Ink.line, RoundedCornerShape(34.dp))) { content() }

@Composable
private fun Pill(f: Face, onClick: () -> Unit) = Row(
    Modifier.press(onClick = onClick).clip(RoundedCornerShape(24.dp)).background(Ink.card).heightIn(min = 48.dp).padding(horizontal = 16.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Box(Modifier.size(9.dp).clip(CircleShape).background(Ink.signal))
    Words(if (f is Face.Question || f is Face.Confirm) stringResource(R.string.pill_answer) else stringResource(R.string.pill_continue), Type.button.copy(fontSize = 15.sp))
}

// ——— Entering a task ———

@Composable
private fun Composer(stage: Stage, engine: Engine) {
    val ctx = LocalContext.current
    val dict = remember { Dictation(ctx) }
    var text by remember { mutableStateOf(engine.takeUnsent().let { TextFieldValue(it, TextRange(it.length)) }) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listening by dict.on.collectAsState()
    val last by engine.heard.collectAsState()
    val deaf = last.error && last.id == dict.id
    Speech(dict, text.text) { text = TextFieldValue(it, TextRange(it.length)) }
    LaunchedEffect(Unit) { if (text.text.isEmpty()) dict.start() }
    DisposableEffect(Unit) { onDispose { dict.cancel(); if (!sending) engine.keep(text.text.trim()) } }
    // The plan is being prepared while the person is still talking. Nothing is pressed on the phone before sending.
    LaunchedEffect(text.text) { if (text.text.length > 7) { delay(900); engine.draft(text.text.trim()) } }

    fun send() {
        if (sending) return
        sending = true
        scope.launch {
            val before = text.text
            dict.finish()?.let { said -> arrived(said) { text.text } }
            val t = text.text.ifBlank { before }.trim()
            if (t.isNotEmpty()) engine.begin(t) else sending = false
        }
    }

    Column(Modifier.padding(start = 22.dp, end = 14.dp, top = 20.dp, bottom = 14.dp)) {
        Box(Modifier.fillMaxWidth().padding(end = 8.dp)) {
            if (text.text.isEmpty()) Words(if (listening) stringResource(R.string.compose_listening) else if (deaf) stringResource(R.string.compose_not_heard) else stringResource(R.string.compose_hint), Type.title.copy(fontSize = 22.sp, lineHeight = 29.sp), color = Ink.faint)
            BasicTextField(
                text, { if (it.text != text.text) dict.cancel(); text = it },
                Modifier.fillMaxWidth().heightIn(max = 260.dp).onFocusChanged { if (it.isFocused) scope.launch { dict.finish() } },
                textStyle = Type.title.copy(fontSize = 22.sp, lineHeight = 29.sp), cursorBrush = cursor,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
        }
        val recent = remember { App.get(ctx).history.all().distinctBy { it.request.plain() }.take(3) }
        AnimatedVisibility(text.text.isEmpty() && recent.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically(spring(0.9f, 600f)) + fadeOut()) {
            Column(Modifier.padding(top = 14.dp, end = 8.dp), Arrangement.spacedBy(2.dp)) {
                recent.forEach { e ->
                    Row(Modifier.fillMaxWidth().press { dict.cancel(); text = TextFieldValue(e.request, TextRange(e.request.length)) }.heightIn(min = 44.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Glyph(Sign.CLOCK, Ink.faint, 18.dp, weight = 1.8f)
                        Words(e.request, Type.body.copy(fontSize = 15.sp), color = Ink.soft, lines = 1)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Round(Sign.CLOCK, stringResource(R.string.compose_past_tasks)) { ctx.startActivity(Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); engine.dismiss() }
            Box(Modifier.weight(1f).height(48.dp), Alignment.Center) { if (listening) Wave(dict) }
            Round(Sign.MIC, if (listening) stringResource(R.string.mic_off) else stringResource(R.string.mic_on), bg = if (listening) Ink.line else Ink.raised, fg = if (listening) Ink.signal else Ink.text) {
                if (listening) scope.launch { dict.finish() } else dict.start()
            }
            Round(Sign.SEND, stringResource(R.string.compose_start), bg = if (text.text.isBlank() && !listening) Ink.raised else Ink.signal, fg = if (text.text.isBlank() && !listening) Ink.faint else Ink.onSignal, size = 60.dp, enabled = (text.text.isNotBlank() || listening) && !sending) { send() }
        }
    }
}

/** The final text reaches the field on the next frame, and frames can be late: wait for the words themselves. */
private suspend fun arrived(said: String, field: () -> String) { withTimeoutOrNull(600) { while (!field().trim().endsWith(said.trim())) delay(15) } }

/** Join the dictation with what has already been typed by hand. */
@Composable
private fun Speech(dict: Dictation, current: String, put: (String) -> Unit) {
    val on by dict.on.collectAsState()
    var base by remember { mutableStateOf("") }
    var mine by remember { mutableStateOf("") }
    LaunchedEffect(on) { if (on) { base = current.trim(); mine = dict.id } }
    val engine = App.get(LocalContext.current).engine
    LaunchedEffect(mine) { if (mine.isNotEmpty()) engine.heard.collect { h ->
        if (h.id != mine || dict.id != mine) return@collect
        if (h.text.isNotEmpty()) put(listOf(base, h.text).filter { it.isNotEmpty() }.joinToString(" "))
        // The server stopped listening by itself: the wave must not pretend that you are still being heard.
        if (h.final) dict.stop()
    } }
}

/** A live wave: it shows that the phone hears you and not something else. */
@Composable
private fun Wave(dict: Dictation) {
    val bars = remember { mutableStateListOf<Float>().apply { repeat(26) { add(0f) } } }
    LaunchedEffect(Unit) { while (true) { bars.removeAt(0); bars.add(dict.level.value); delay(70) } }
    Canvas(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 6.dp)) {
        val step = size.width / bars.size; val w = 3.dp.toPx()
        bars.forEachIndexed { i, v ->
            val h = maxOf(w, size.height * minOf(1f, v * 1.5f))
            drawLine(Ink.signal.copy(alpha = 0.35f + 0.65f * i / bars.size), Offset(step * (i + 0.5f), (size.height - h) / 2 + w / 2), Offset(step * (i + 0.5f), (size.height + h) / 2 - w / 2), w, StrokeCap.Round)
        }
    }
}

/** How the line begins: waits to be touched, listens at once, or takes over the keyboard that is already open. */
private enum class Start { NONE, VOICE, KEYS }

/** What has been said or typed so far. The buttons next to the line send it too, so they wait for the last words like the line itself does. */
private class Draft {
    var text by mutableStateOf("")
    var finish: suspend () -> Unit = {}
    private var busy = false
    /** null: a press has already been taken. */
    suspend fun take(): String? { if (busy) return null; busy = true; try { finish(); return text.trim() } finally { busy = false } }
}

/** The "say or type" line: a correction on pause, an answer of your own, a follow-up to the result. */
@Composable
private fun Say(hint: String, stage: Stage, draft: Draft = remember { Draft() }, start: Start = Start.NONE, onSend: (String) -> Unit) {
    val ctx = LocalContext.current
    val dict = remember { Dictation(ctx) }
    val listening by dict.on.collectAsState()
    var text by remember { mutableStateOf(TextFieldValue("")) }
    val focus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    val kb = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    Speech(dict, text.text) { text = TextFieldValue(it, TextRange(it.length)); draft.text = it }
    LaunchedEffect(Unit) { when (start) { Start.VOICE -> dict.start(); Start.KEYS -> { delay(60); runCatching { focus.requestFocus() } } else -> {} } }
    LaunchedEffect(text.text, listening) { stage.draft = text.text.isNotBlank() || listening }
    DisposableEffect(Unit) { onDispose { dict.cancel(); stage.hold(false); stage.draft = false } }
    draft.finish = { dict.finish()?.let { said -> arrived(said) { text.text } } }
    fun send() { scope.launch { val t = draft.take().orEmpty(); if (t.isNotEmpty()) { fm.clearFocus(); stage.hold(false); onSend(t) } } }

    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Ink.raised).padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).heightIn(min = 44.dp), Alignment.CenterStart) {
            if (listening && text.text.isEmpty()) Wave(dict)
            else if (text.text.isEmpty()) Words(hint, Type.body, color = Ink.faint, lines = 1)
            BasicTextField(
                text, { if (it.text != text.text) dict.cancel(); text = it; draft.text = it.text },
                Modifier.fillMaxWidth().heightIn(max = 120.dp).focusRequester(focus).onFocusChanged { if (it.isFocused) { scope.launch { dict.finish() }; stage.hold(true); scope.launch { delay(90); kb?.show() } } },
                textStyle = Type.body, cursorBrush = cursor,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
            )
        }
        if (text.text.isBlank() || listening) Round(Sign.MIC, stringResource(R.string.mic_on), bg = Color.Transparent, fg = if (listening) Ink.signal else Ink.soft, size = 44.dp) { if (listening) scope.launch { dict.finish() } else dict.start() }
        if (text.text.isNotBlank()) Round(Sign.SEND, stringResource(R.string.send), bg = Ink.signal, fg = Ink.onSignal, size = 44.dp) { send() }
    }
}

// ——— Pause, question, confirmation ———

/** The card appeared under the finger: for the first moments its buttons do not listen. */
@Composable
private fun armed(ms: Long = 350): Boolean {
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(ms); on = true }
    return on
}

/** The title and the cross: the task can be ended from any question. */
@Composable
private fun Head(engine: Engine, content: @Composable () -> Unit) = Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp), Arrangement.spacedBy(8.dp)) {
    Column(Modifier.weight(1f).padding(top = 4.dp)) { content() }
    Round(Sign.CROSS, stringResource(R.string.finish_task), bg = Color.Transparent, fg = Ink.faint, size = 40.dp) { engine.cancel() }
}

@Composable
private fun Pause(f: Face.Pause, stage: Stage, engine: Engine) {
    val armed = armed()
    val draft = remember { Draft() }
    val scope = rememberCoroutineScope()
    fun goOn() { scope.launch { draft.take()?.let { engine.carryOn(it.ifEmpty { null }) } } }
    Column(Modifier.padding(16.dp)) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp)) {
            Words(stringResource(if (f.talk) R.string.talk_title else R.string.pause_title), Type.big)
            Spacer(Modifier.height(6.dp))
            Words(f.goal.ifEmpty { f.title }, Type.body, color = Ink.soft, lines = 2)
            if (f.note.isNotEmpty()) { Spacer(Modifier.height(4.dp)); Words(f.note, Type.small, color = Ink.warn) }
        }
        // The keyboard of the app under the card is still open: from now on it writes to us, not there.
        val line = @Composable { Say(stringResource(if (f.talk) R.string.talk_hint else R.string.pause_hint), stage, draft, if (f.typing) Start.KEYS else if (f.talk) Start.VOICE else Start.NONE) { engine.carryOn(it) } }
        if (f.talk) {
            Spacer(Modifier.height(18.dp)); line()
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
                Btn(stringResource(R.string.hand_go_on), false, 1.35f, armed) { goOn() }
                Btn(stringResource(R.string.hand_enough), false, enabled = armed) { engine.cancel() }
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp), Arrangement.spacedBy(10.dp)) {
            if (f.why == Why.SERVICE) {
                val ctx = LocalContext.current
                Btn(stringResource(R.string.pause_enable_access), true) { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            } else Btn(stringResource(R.string.pause_yes), true, 1.35f, armed) { goOn() }
            Btn(stringResource(R.string.pause_no), false, enabled = armed) { engine.cancel() }
        }
        line()
    }
}

@Composable
private fun Question(f: Face.Question, stage: Stage, engine: Engine) {
    val armed = armed()
    Column(Modifier.padding(16.dp)) {
        Head(engine) { Words(f.text, Type.title, Modifier.padding(bottom = 18.dp)) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            f.options.forEachIndexed { i, o ->
                Rise(i) { Row(Modifier.fillMaxWidth().press(armed) { engine.answer(f.id, o) }.clip(RoundedCornerShape(20.dp)).background(Ink.raised).heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) { Words(o, Type.button) } }
            }
            Say(if (f.options.isEmpty()) stringResource(R.string.question_answer) else stringResource(R.string.question_own_answer), stage) { engine.answer(f.id, it) }
        }
    }
}

@Composable
private fun Confirm(f: Face.Confirm, stage: Stage, engine: Engine) {
    // The finger could have been on its way to the screen to stop the agent: for the first half second the buttons do not listen.
    val armed = armed(550)
    val draft = remember { Draft() } // Started typing a correction: the previous text can no longer be confirmed by accident.
    Column(Modifier.padding(16.dp)) {
        Head(engine) {
            Words(f.app, Type.small, color = Ink.faint, lines = 1)
            Spacer(Modifier.height(4.dp))
            Words(f.text, Type.title)
            // The button's caption did not fit on ours: show it in full, these are the app's own words.
            if (f.what.length > 18 && f.what.any(Char::isLetter) && !f.what.startsWith("#")) { Spacer(Modifier.height(6.dp)); Words(stringResource(R.string.confirm_will_tap, f.what), Type.small, color = Ink.soft) }
            else if (f.nameless != null) { Spacer(Modifier.height(6.dp)); Words(stringResource(R.string.confirm_no_name) + if (f.nameless.isEmpty()) "" else " (${f.nameless})", Type.small, color = Ink.warn) }
        }
        if (f.body.isNotBlank() && !f.text.contains(f.body.trim())) Box(Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.raised).heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(16.dp)) { Words(f.body) }
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), Arrangement.spacedBy(10.dp)) {
            Btn(f.what.takeIf { it.length in 3..18 && it.any(Char::isLetter) && !it.startsWith("#") } ?: stringResource(R.string.confirm_yes), true, 1.35f, armed && draft.text.isBlank()) { engine.answer(f.id, "yes") }
            Btn(stringResource(R.string.confirm_no), false, enabled = armed) { engine.answer(f.id, "no") }
        }
        Say(stringResource(R.string.confirm_hint), stage, draft) { engine.answer(f.id, it) }
    }
}

@Composable
private fun Hand(f: Face.Hand, stage: Stage, engine: Engine) {
    val draft = remember { Draft() }
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(16.dp)) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp)) {
            Words(stringResource(R.string.hand_title), Type.big)
            Spacer(Modifier.height(6.dp))
            Words(f.text, Type.body, color = Ink.soft)
            Spacer(Modifier.height(4.dp))
            Words(stringResource(R.string.hand_explain), Type.small, color = Ink.faint)
        }
        Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp), Arrangement.spacedBy(10.dp)) {
            if (draft.text.isBlank()) Btn(stringResource(R.string.hand_will_do), true, 1.35f) { engine.engage() } else Btn(stringResource(R.string.hand_go_on), true, 1.35f) { scope.launch { draft.take()?.let { engine.answer(f.id, it) } } }
            Btn(stringResource(R.string.hand_enough), false) { engine.cancel() }
        }
        Say(stringResource(R.string.hand_hint), stage, draft) { engine.answer(f.id, it) }
    }
}

// ——— The result ———

@Composable
private fun Over(id: String, o: Outcome, stage: Stage, engine: Engine) {
    Column(Modifier.heightIn(max = minOf(640, androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 85 / 100).dp)) {
        val scroll = rememberScrollState()
        Box(Modifier.weight(1f, false)) {
            Column(Modifier.verticalScroll(scroll).padding(start = 24.dp, end = 24.dp, top = 24.dp)) { OutcomeView(o) }
            // The edge fades while there is more below: it shows that the card scrolls.
            val more by animateFloatAsState(if (scroll.canScrollForward) 1f else 0f, tween(180), label = "more")
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(36.dp).graphicsLayer { alpha = more }.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Ink.card.copy(alpha = 0f), Ink.card))))
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp), Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { OutcomeActions(o); Round(Sign.CROSS, stringResource(R.string.close), bg = Color.Transparent, fg = Ink.faint, size = 44.dp) { engine.dismiss() } }
            Say(stringResource(R.string.result_more_hint), stage) { engine.more(id, it) }
        }
    }
}

@Composable
fun OutcomeActions(o: Outcome) {
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(if (copied) Sign.CHECK else Sign.COPY, if (copied) stringResource(R.string.result_copied) else stringResource(R.string.result_copy)) {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(ctx.getString(R.string.app_name), o.plain(ctx))); copied = true
        }
        Chip(Sign.SHARE, stringResource(R.string.result_share)) {
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, o.plain(ctx)), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            App.get(ctx).engine.dismiss()
        }
    }
}

@Composable
fun OutcomeView(o: Outcome, animate: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Badge(o.status, animate)
        val s = o.seconds
        Words(
            listOf(when (o.status) { "done" -> stringResource(R.string.result_done); "partial" -> stringResource(R.string.result_partial); "failed" -> stringResource(R.string.result_failed); else -> stringResource(R.string.result_stopped) }, if (s >= 60) stringResource(R.string.duration_min_sec, s / 60, s % 60) else stringResource(R.string.duration_sec, s)).joinToString(" · "),
            Type.small, color = Ink.soft,
        )
    }
    Spacer(Modifier.height(14.dp))
    Rise(1, animate) { Words(o.headline, Type.big) }
    if (o.details.isNotEmpty()) Spacer(Modifier.height(10.dp))
    o.details.forEachIndexed { i, d -> Rise(2 + i, animate) { Words(d, Type.body, Modifier.padding(top = 5.dp), color = Ink.soft) } }
    val groups = remember(o) { boards(o.tables) }
    groups.forEachIndexed { i, g -> Rise(3 + o.details.size + i, animate) { if (g.size > 1) BoardView(g) else TableView(g[0], groups.size == 1 && g[0].rows.size <= 60 || g[0].rows.size <= 8) } }
    if (o.changes.isNotEmpty()) {
        Spacer(Modifier.height(16.dp)); Words(stringResource(R.string.result_changes), Type.small, color = Ink.faint)
        o.changes.forEach { Words(it, Type.body, Modifier.padding(top = 4.dp)) }
    }
    if (o.proof.isNotEmpty()) { Spacer(Modifier.height(14.dp)); Words(o.proof, Type.small, color = Ink.faint) }
}

/** The outcome badge. The check mark draws itself, sparks are only for a real success. */
@Composable
private fun Badge(status: String, animate: Boolean) {
    val c = when (status) { "done" -> Ink.good; "partial" -> Ink.warn; "failed" -> Ink.bad; else -> Ink.faint }
    val sign = when (status) { "done" -> Sign.CHECK; "partial" -> Sign.ALERT; else -> Sign.CROSS }
    val pop = remember { Animatable(if (animate) 0f else 1f) }
    val draw = remember { Animatable(if (animate) 0f else 1f) }
    val burst = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!animate) return@LaunchedEffect
        delay(120)
        launch { pop.animateTo(1f, spring(0.48f, 420f)) }
        launch { delay(110); draw.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
        if (status == "done") launch { delay(150); burst.animateTo(1f, tween(620, easing = FastOutSlowInEasing)) }
    }
    Box(Modifier.size(34.dp).graphicsLayer { clip = false }, Alignment.Center) {
        if (burst.value > 0f && burst.value < 1f) Canvas(Modifier.fillMaxSize()) {
            for (i in 0 until 10) {
                val a = 2 * PI * i / 10; val r0 = size.width * (0.5f + 0.75f * burst.value); val l = 6.dp.toPx() * (1f - burst.value)
                val d = Offset(cos(a).toFloat(), sin(a).toFloat())
                drawLine(c.copy(alpha = 1f - burst.value), center + d * r0, center + d * (r0 + l), 2.5.dp.toPx(), StrokeCap.Round)
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = pop.value; scaleY = pop.value }.clip(CircleShape).background(c), Alignment.Center) { Glyph(sign, Ink.card, 20.dp, draw.value, 2.6f) }
    }
}

/** Lines appear one after another, from the bottom up. */
@Composable
private fun Rise(i: Int, animate: Boolean = true, content: @Composable () -> Unit) {
    val t = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) { if (animate) { delay(45L * i.coerceAtMost(9)); t.animateTo(1f, spring(0.82f, 330f)) } }
    Box(Modifier.graphicsLayer { alpha = t.value.coerceIn(0f, 1f); translationY = (1f - t.value) * 16.dp.toPx() }) { content() }
}
