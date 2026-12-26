package io.github.qd3uss.overform

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.delay

/** Identical tables in a row, by day or by shop, are one board with tabs. The days have started over: that is another board, for example "the way back". */
fun boards(all: List<Table>): List<List<Table>> {
    val out = ArrayList<ArrayList<Table>>()
    for (t in all) {
        val last = out.lastOrNull()
        if (last != null && t.columns.isNotEmpty() && last[0].columns == t.columns && (t.date == null || last.none { it.date == t.date })) last += t else out += arrayListOf(t)
    }
    // One day in the row has no date: it is clear from its neighbours.
    for (g in out) for (i in 1 until g.size - 1) { val a = g[i - 1].date; if (g[i].date == null && a != null && g[i + 1].date == a.plusDays(2)) g[i] = g[i].let { Table(it.title, it.note, it.rows, it.columns, a.plusDays(1)) } }
    return out
}

/** Minutes since midnight from the first column. Time went backwards: it is already the night of the next day. null: the column is not about time. */
fun times(rows: List<List<String>>): List<Int>? {
    val re = Regex("(\\d{1,2}):(\\d{2})")
    var add = 0; var last = -1; var odd = 0
    return rows.map { r ->
        // One unparsed row must not cost a whole day its next departure.
        val m = re.matchEntire(r[0].trim()) ?: run { if (++odd > rows.size / 10) return null; return@map maxOf(last, 0) }
        var t = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt() + add
        if (t < last - 180) { add += 1440; t += 1440 }
        last = t; t
    }.takeIf { it.size > 1 }
}

@Composable private fun week(d: LocalDate) = stringArrayResource(R.array.week_days)[d.dayOfWeek.value - 1]

@Composable
fun BoardView(tables: List<Table>) {
    val today = remember { LocalDate.now() }
    var at by remember { mutableIntStateOf(tables.indexOfFirst { it.date == today }.coerceAtLeast(0)) }
    val days = tables.all { it.date != null }
    Column(Modifier.padding(top = 16.dp).fillMaxWidth()) {
        if (days && tables.size <= 7) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(5.dp)) {
            tables.forEachIndexed { i, t -> Day(t.date!!, i == at, t.date == today, Modifier.weight(1f, tables.size > 4)) { at = i } }
        } else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            tables.forEachIndexed { i, t -> if (days) Day(t.date!!, i == at, t.date == today, Modifier) { at = i } else Tab(t.title, i == at) { at = i } }
        }
        AnimatedContent(
            at, Modifier.padding(top = 8.dp),
            transitionSpec = {
                val d = if (targetState > initialState) 1 else -1
                (fadeIn(tween(160)) + slideInHorizontally(spring(0.9f, 600f)) { d * it / 6 }) togetherWith (fadeOut(tween(90)) + slideOutHorizontally(tween(140)) { -d * it / 8 }) using SizeTransform(false) { _, _ -> spring(0.9f, 500f) }
            }, label = "board",
        ) { i ->
            val t = tables[i]
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Ink.raised).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(t.title, Type.button, Modifier.weight(1f), lines = 2)
                    Words("${t.rows.size}", Type.digits, color = Ink.faint)
                }
                if (t.note.isNotEmpty()) Words(t.note, Type.small, Modifier.padding(bottom = 4.dp), Ink.warn)
                Grid(t, today)
            }
        }
    }
}

@Composable
private fun Day(d: LocalDate, on: Boolean, now: Boolean, modifier: Modifier, pick: () -> Unit) {
    val bg by animateColorAsState(if (on) Ink.text else Ink.raised, label = "day")
    val rest = d.dayOfWeek.value > 5
    Column(modifier.press(label = "${week(d)} ${d.dayOfMonth}", onClick = pick).clip(RoundedCornerShape(16.dp)).background(bg).widthIn(min = 42.dp).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Words(week(d), Type.small.copy(fontSize = 12.sp, lineHeight = 15.sp), color = if (on) Color(0xFF5B5D64) else if (rest) Ink.warn else Ink.faint)
        Words("${d.dayOfMonth}", Type.button.copy(fontSize = 17.sp, lineHeight = 21.sp, fontFeatureSettings = "tnum"), color = if (on) Ink.card else Ink.text)
        Box(Modifier.padding(top = 2.dp).size(4.dp).clip(CircleShape).background(if (now) (if (on) Ink.card else Ink.text) else Color.Transparent))
    }
}

@Composable
private fun Tab(title: String, on: Boolean, pick: () -> Unit) {
    val bg by animateColorAsState(if (on) Ink.text else Ink.raised, label = "tab")
    Box(Modifier.press(onClick = pick).clip(RoundedCornerShape(16.dp)).background(bg).heightIn(min = 44.dp).padding(horizontal = 15.dp), Alignment.Center) { Words(title, Type.small.copy(fontSize = 14.sp), color = if (on) Ink.card else Ink.text, lines = 1) }
}

/** Rows with columns. Short values stand side by side, long ones go to a second line. */
@Composable
fun Grid(t: Table, today: LocalDate = LocalDate.now()) {
    val cells = remember(t) { t.rows.map { it.split(" | ") } }
    if (t.columns.isEmpty()) {
        Column { cells.take(LIMIT).forEach { c -> Line(); Words(c.joinToString(" · "), Type.body.copy(fontSize = 15.sp, lineHeight = 20.sp), Modifier.padding(vertical = 9.dp), Ink.soft) }; Rest(t) }
        return
    }
    val full = remember(t) { cells.filter { it.size == t.columns.size } }
    val wide = remember(t) { t.columns.indices.map { i -> i > 0 && full.count { it[i].length > 13 } > full.size / 4 } }
    val row = t.columns.indices.filter { !wide[it] }
    val clock = remember(t) { times(cells) }
    var now by remember { mutableIntStateOf(LocalTime.now().let { it.hour * 60 + it.minute }) }
    LaunchedEffect(t) { while (true) { delay(20_000); now = LocalTime.now().let { it.hour * 60 + it.minute } } }
    // Today: what has passed is folded, the nearest comes first.
    val next = if (clock != null && t.date == today) clock.indexOfFirst { it >= now } else -1
    var past by remember(t) { mutableStateOf(false) }

    Column(Modifier.animateContentSize(spring(0.9f, 500f))) {
        if (row.size > 1) Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp), Arrangement.spacedBy(10.dp)) {
            row.forEachIndexed { k, i -> Words(t.columns[i], Type.small.copy(fontSize = 12.sp, textAlign = side(k, row.size)), Modifier.weight(1f), Ink.faint, 1) }
        }
        if (next > 1) {
            Line()
            Row(Modifier.fillMaxWidth().press { past = !past }.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(if (past) stringResource(R.string.table_past_hide) else stringResource(R.string.table_past_show, next), Type.small, Modifier.weight(1f), Ink.faint)
                Glyph(Sign.DOWN, Ink.faint, 18.dp, modifier = Modifier.graphicsLayer { rotationZ = if (past) 180f else 0f })
            }
        }
        cells.take(LIMIT).forEachIndexed { n, c ->
            val gone = next > 1 && n < next
            if (gone && !past) return@forEachIndexed
            val near = n == next
            if (!near && n != next + 1 || next < 0) Line()
            if (c.size != t.columns.size) { Words(c.joinToString(" · "), Type.body.copy(fontSize = 15.sp, lineHeight = 20.sp), Modifier.padding(vertical = 9.dp), Ink.soft); return@forEachIndexed }
            Column(
                if (near) Modifier.graphicsLayer { clip = false }.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.line).padding(horizontal = 10.dp, vertical = 9.dp)
                else Modifier.fillMaxWidth().padding(vertical = 9.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    row.forEachIndexed { k, i ->
                        val s = if (k == 0) Type.button.copy(fontSize = 17.sp, lineHeight = 22.sp) else Type.body.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
                        Words(c[i].ifBlank { "–" }, s.copy(fontFeatureSettings = if (':' in c[i]) "tnum" else null, textAlign = side(k, row.size)), Modifier.weight(1f), if (gone) Ink.faint else if (k == 0) Ink.text else Ink.soft, 3)
                    }
                }
                val under = t.columns.indices.filter { wide[it] && c[it].isNotBlank() }.joinToString(" · ") { c[it] }
                if (under.isNotEmpty()) Words(under, Type.small, Modifier.padding(top = 2.dp), Ink.faint, 2)
                if (near) Words(wait(clock!![n] - now), Type.small, Modifier.padding(top = 2.dp), Ink.good)
            }
        }
        Rest(t)
    }
}

private const val LIMIT = 200
private fun side(k: Int, n: Int) = if (k == n - 1 && n > 1) TextAlign.End else TextAlign.Start
@Composable private fun wait(m: Int) = when { m <= 0 -> stringResource(R.string.wait_now); m < 60 -> stringResource(R.string.wait_min, m); m % 60 == 0 -> stringResource(R.string.wait_hours, m / 60); else -> stringResource(R.string.wait_hours_min, m / 60, m % 60) }

@Composable private fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
@Composable private fun Rest(t: Table) { if (t.rows.size > LIMIT) Words(stringResource(R.string.table_rest, t.rows.size - LIMIT), Type.small, Modifier.padding(top = 6.dp), Ink.faint) else Spacer(Modifier.height(4.dp)) }

/** A single table: the header unfolds the rows. */
@Composable
fun TableView(t: Table, openFirst: Boolean) {
    var open by remember { mutableStateOf(openFirst) }
    val turn by animateFloatAsState(if (open) 180f else 0f, spring(0.7f, 500f), label = "turn")
    Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Ink.raised).animateContentSize(spring(0.85f, 420f))) {
        Row(Modifier.fillMaxWidth().press { open = !open }.heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Words(t.title, Type.button, lines = 2); if (t.note.isNotEmpty()) Words(t.note, Type.small, color = Ink.warn) }
            Words("${t.rows.size}", Type.digits, color = Ink.faint, modifier = Modifier.padding(horizontal = 10.dp))
            Glyph(Sign.DOWN, Ink.faint, 20.dp, modifier = Modifier.graphicsLayer { rotationZ = turn })
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) { Grid(t) }
    }
}
