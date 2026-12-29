package io.github.qd3uss.overform

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The icon. Draws nothing itself: shows the card on top of whatever is open, or the setup if there is no access yet. */
class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (AgentService.live != null && Setup.ready(this)) App.get(this).engine.run { if (intent.getBooleanExtra("show", false)) show() else summon() }
        else startActivity(Intent(this, HomeActivity::class.java))
        finish()
    }
}

object Setup {
    class Item(val title: String, val why: String, val ok: Boolean, val must: Boolean, val fix: (Context) -> Intent?, val permission: String? = null)

    fun items(c: Context) = listOf(
        Item(c.getString(R.string.setup_screen), c.getString(R.string.setup_screen_why), AgentService.live != null, true, {
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", ComponentName(it, AgentService::class.java).flattenToString())
        }),
        Item(c.getString(R.string.setup_mic), c.getString(R.string.setup_mic_why), c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == 0, false, { null }, Manifest.permission.RECORD_AUDIO),
        Item(c.getString(R.string.setup_notes), c.getString(R.string.setup_notes_why), c.getSystemService(NotificationManager::class.java).areNotificationsEnabled(), false, { null }, Manifest.permission.POST_NOTIFICATIONS),
        Item(c.getString(R.string.setup_battery), c.getString(R.string.setup_battery_why), c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName), false, {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${it.packageName}"))
        }),
    )
    fun ready(c: Context) = items(c).all { it.ok || !it.must }
}

/** Past tasks and access setup. */
class HomeActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(b)
        setContent { Home(intent.getStringExtra("page").orEmpty()) { finish() } }
    }
}

@Composable
private fun Home(first: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val app = App.get(ctx)
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val setup = remember(tick) { Setup.items(ctx) }
    var page by remember { mutableStateOf(if (Setup.ready(ctx) && first != "setup") "list" else "setup") }
    var entry by remember { mutableStateOf<Entry?>(null) }
    var list by remember(tick) { mutableStateOf(app.history.all()) }
    BackHandler(page != "list" && Setup.ready(ctx)) { page = "list" }

    Box(Modifier.fillMaxSize().background(Ink.card).safeDrawingPadding()) {
        AnimatedContent(page, transitionSpec = {
            val dir = if (targetState == "list") -1 else 1
            (fadeIn() + slideInHorizontally(spring(0.9f, 500f)) { dir * it / 5 }) togetherWith (fadeOut() + slideOutHorizontally(spring(0.9f, 500f)) { -dir * it / 5 })
        }, label = "page") { p ->
            when (p) {
                "setup" -> SetupPage(setup, onBack = { page = "list" }, onDone = { if (Setup.ready(ctx)) { close(); app.engine.summon() } })
                "entry" -> entry?.let { e -> EntryPage(e, { page = "list" }) { app.history.remove(e.id); list = app.history.all(); page = "list" } }
                else -> ListPage(list, setup.any { !it.ok }, { entry = it; page = "entry" }, { page = "setup" }) { close(); app.engine.summon() }
            }
        }
    }
}

@Composable
private fun ListPage(list: List<Entry>, needs: Boolean, open: (Entry) -> Unit, setup: () -> Unit, start: () -> Unit) = Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 28.dp, bottom = 110.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(stringResource(R.string.app_name), Type.big.copy(fontSize = androidx.compose.ui.unit.TextUnit(34f, androidx.compose.ui.unit.TextUnitType.Sp)), Modifier.weight(1f))
                Box(Modifier.press(onClick = setup).clip(RoundedCornerShape(16.dp)).background(Ink.raised).heightIn(min = 44.dp).padding(horizontal = 14.dp), Alignment.Center) {
                    Words(if (needs) stringResource(R.string.home_access_partial) else stringResource(R.string.home_access), Type.small, color = if (needs) Ink.warn else Ink.soft)
                }
            }
        }
        if (list.isEmpty()) item {
            Words(stringResource(R.string.home_empty), Type.body, color = Ink.soft)
            Spacer(Modifier.height(14.dp))
            Words(stringResource(R.string.home_tip), Type.body, color = Ink.faint)
        }
        items(list, key = { it.id }) { e ->
            Row(Modifier.animateItem().fillMaxWidth().press { open(e) }.padding(vertical = 13.dp), Arrangement.spacedBy(14.dp)) {
                Box(Modifier.padding(top = 7.dp).size(9.dp).clip(CircleShape).background(when (e.outcome.status) { "done" -> Ink.good; "partial" -> Ink.warn; "failed" -> Ink.bad; else -> Ink.faint }))
                Column(Modifier.weight(1f)) {
                    // A stopped task has no answer: what matters in it is the request itself.
                    val bare = e.outcome.status == "stopped"
                    Words(if (bare) e.request else e.outcome.headline, Type.button, color = if (bare) Ink.soft else Ink.text, lines = 2)
                    Words(if (bare) stringResource(R.string.result_stopped) else e.request, Type.small, Modifier.padding(top = 3.dp), Ink.faint, 2)
                }
                Words(whenWas(e.at), Type.digits, color = Ink.faint)
            }
        }
    }
    Row(Modifier.align(Alignment.BottomCenter).padding(22.dp)) { Btn(stringResource(R.string.home_new_task), true, onClick = start) }
}

@Composable
private fun EntryPage(e: Entry, back: () -> Unit, remove: () -> Unit) = Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.SpaceBetween) {
        Round(Sign.BACK, stringResource(R.string.back), onClick = back)
        Round(Sign.BIN, stringResource(R.string.history_remove), fg = Ink.soft, onClick = remove)
    }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 10.dp)) {
        Words(e.request, Type.body, color = Ink.faint)
        Spacer(Modifier.height(20.dp))
        OutcomeView(e.outcome, animate = false)
        Spacer(Modifier.height(20.dp))
    }
    Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) { OutcomeActions(e.outcome) }
}

@Composable
private fun SetupPage(items: List<Setup.Item>, onBack: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
    }
    val must = items.filter { it.must }.all { it.ok }
    val engine = App.get(ctx).engine
    val known by engine.known.collectAsState()
    LaunchedEffect(Unit) { engine.known() }
    val closed by produceState<List<String>?>(null) { value = withContext(Dispatchers.IO) { App.get(ctx).apps.all().filter { it.closed }.map { it.name } } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 28.dp)) {
        Words(if (items.all { it.ok }) stringResource(R.string.setup_all_ready) else stringResource(R.string.setup_needs), Type.big)
        Words(stringResource(R.string.setup_explain), Type.body, Modifier.padding(top = 10.dp, bottom = 22.dp), Ink.soft)
        items.forEach { i ->
            Row(
                Modifier.padding(bottom = 10.dp).fillMaxWidth().press(!i.ok) { if (i.permission != null) ask.launch(i.permission) else i.fix(ctx)?.let { runCatching { ctx.startActivity(it) } } }
                    .clip(RoundedCornerShape(24.dp)).background(Ink.raised).padding(18.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) { Words(i.title, Type.button); Words(i.why, Type.small, Modifier.padding(top = 3.dp), Ink.faint) }
                if (i.ok) Box(Modifier.size(30.dp).clip(CircleShape).background(Ink.good), Alignment.Center) { Glyph(Sign.CHECK, Ink.card, 18.dp, weight = 2.6f) }
                else Box(Modifier.clip(RoundedCornerShape(14.dp)).background(Ink.signal).padding(horizontal = 14.dp, vertical = 9.dp)) { Words(stringResource(R.string.setup_enable), Type.small, color = Ink.onSignal) }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn(stringResource(R.string.setup_start), true, enabled = must, onClick = onDone)
            if (must) Btn(stringResource(R.string.setup_history), false, onClick = onBack)
        }
        // Which apps are closed, by name: a bank missing from here is a reason to write to us.
        closed?.let { list ->
            Words(stringResource(R.string.setup_closed), Type.title, Modifier.padding(top = 36.dp, bottom = 6.dp))
            Words(stringResource(if (list.isEmpty()) R.string.setup_closed_none else R.string.setup_closed_why), Type.small, color = Ink.faint)
            if (list.isNotEmpty()) Words(list.joinToString(", "), Type.body, Modifier.padding(top = 10.dp), Ink.soft)
        }
        // The memory is shown in full, and any line can be erased.
        known?.takeIf { it.isNotEmpty() }?.let { list ->
            Words(stringResource(R.string.setup_known), Type.title, Modifier.padding(top = 36.dp, bottom = 10.dp))
            list.forEach { line ->
                Row(Modifier.padding(bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.raised).padding(start = 18.dp, top = 6.dp, bottom = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(line, Type.body, Modifier.weight(1f), Ink.soft)
                    Round(Sign.BIN, stringResource(R.string.setup_forget), fg = Ink.faint, onClick = { engine.known(line) })
                }
            }
        }
    }
}

@Composable
private fun whenWas(at: Long): String {
    val t = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    return when (val d = t.toLocalDate()) {
        LocalDate.now() -> "%02d:%02d".format(t.hour, t.minute)
        LocalDate.now().minusDays(1) -> stringResource(R.string.yesterday)
        else -> d.format(java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), "dMMM")))
    }
}
