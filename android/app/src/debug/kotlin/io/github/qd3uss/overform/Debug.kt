package io.github.qd3uss.overform

import android.content.ContentProvider
import android.content.ContentValues
import android.net.LocalServerSocket
import android.net.Uri
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Debug build only: control from a computer over adb forward. Lets in only shell and root. */
class Debug : ContentProvider() {
    override fun onCreate(): Boolean {
        val app = App.get(context!!)
        thread(name = "debug", isDaemon = true) {
            val srv = LocalServerSocket("overform")
            while (true) {
                val s = srv.accept()
                if (s.peerCredentials.uid !in listOf(0, 2000)) { s.close(); continue }
                thread(isDaemon = true) {
                    runCatching {
                        val out = s.outputStream.bufferedWriter()
                        s.inputStream.bufferedReader().forEachLine { l ->
                            val r = runCatching { run(app, JSONObject(l)) }.getOrElse { JSONObject().put("error", it.toString()) }
                            out.write(r.toString() + "\n"); out.flush()
                        }
                    }
                    s.close()
                }
            }
        }
        return true
    }

    private val prefs by lazy { context!!.getSharedPreferences("debug", android.content.Context.MODE_PRIVATE) }
    /** The task started from the computer. Someone else's, that is the person's own task, is not touched from here: neither by a card nor by a press. */
    private var own: String? get() = prefs.getString("own", null); set(v) { prefs.edit().putString("own", v).commit() }
    private val quiet = setOf("face", "heard", "url")

    private fun run(app: App, m: JSONObject): JSONObject = runBlocking {
        val e = app.engine; val s = AgentService.live
        if (e.taskId != null && e.taskId != own && m.getString("op") !in quiet && !m.optBoolean("force")) return@runBlocking JSONObject().put("error", "the person's own task is running").put("face", e.face.value::class.simpleName)
        when (m.getString("op")) {
            "url" -> { app.link.url = m.getString("url"); app.link.release(); JSONObject().put("ok", true) }
            "summon" -> { e.summon(); JSONObject().put("ok", true) }
            "begin" -> { val was = e.taskId; e.begin(m.getString("text")); for (i in 0 until 40) { if (e.taskId != was) break; kotlinx.coroutines.delay(10) }; own = e.taskId; JSONObject().put("ok", true) }
            "resume" -> { e.resume(m.optString("say").ifEmpty { null }); JSONObject().put("ok", true) }
            "cancel" -> { e.cancel(); JSONObject().put("ok", true) }
            "answer" -> { val f = e.face.value; e.answer(when (f) { is Face.Question -> f.id; is Face.Confirm -> f.id; is Face.Hand -> f.id; else -> "" }, m.getString("text")); JSONObject().put("ok", true) }
            "more" -> { val f = e.face.value as Face.Over; own = f.id; e.more(f.id, m.getString("text")); JSONObject().put("ok", true) }
            "touch" -> { s!!.guard.touched(false); JSONObject().put("ok", true) }
            "dark" -> { s!!.hands.go = false; s.guard.drop(); e.dark(); JSONObject().put("ok", true) }
            "dismiss" -> { e.dismiss(); JSONObject().put("ok", true) }
            "face" -> JSONObject().put("face", when (val f = e.face.value) { is Face.Over -> "Over " + f.outcome.json(); else -> f.toString() }).put("task", e.taskId).put("mine", e.taskId == null || e.taskId == own).put("armed", s?.guard?.armed).put("online", app.link.online.value)
            "act" -> { s!!.hands.go = true; val shot = s!!.hands.shot ?: s.eyes.read().also { s.hands.shot = it }; val t = System.nanoTime(); s.hands.run(m.getJSONObject("act")).json(0).put("ms", (System.nanoTime() - t) / 1000000).put("v", shot.v) }
            "tree" -> {
                val out = StringBuilder()
                fun go(n: android.view.accessibility.AccessibilityNodeInfo, d: Int) {
                    if (d > 40 || out.length > 60_000) return
                    val b = android.graphics.Rect().also(n::getBoundsInScreen)
                    out.append(" ".repeat(d)).append(n.className?.toString()?.substringAfterLast('.')).append(' ').append(b.toShortString()).append(if (n.isVisibleToUser) "" else " HIDDEN").append(if (n.isClickable) " click" else "").append(if (n.isScrollable) " scroll" else "").append(if (n.isAccessibilityDataSensitive) " SENSITIVE" else "").append(" kids=${n.childCount}").append(" ${(n.text ?: n.contentDescription)?.toString()?.take(30).orEmpty()}\n")
                    for (i in 0 until n.childCount) { val c = n.getChild(i); if (c == null) out.append(" ".repeat(d + 1)).append("NULL child $i\n") else go(c, d + 1) }
                }
                s!!.eyes.taskWindows().forEach { w -> out.append("window ${w.type} focused=${w.isFocused} ${w.title}\n"); w.root?.let { go(it, 1) } ?: out.append(" NO ROOT\n") }
                JSONObject().put("ok", true).put("text", out.toString())
            }
            "lists" -> JSONObject().put("lists", org.json.JSONArray(s!!.eyes.read().els.filter { it.kind == "list" }.map { l -> "${l.id} ${l.node.className} ${l.box} ${l.node.collectionInfo?.rowCount}x${l.node.collectionInfo?.columnCount} " + l.node.actionList.joinToString { a -> a.toString().substringAfter("ACTION_").substringBefore(" ") } }))
            "jump" -> { val n = s!!.eyes.read().el(m.getInt("id"))!!.node; val t = System.nanoTime()
                val ok = n.performAction(android.R.id.accessibilityActionScrollToPosition, android.os.Bundle().apply { putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, m.getInt("row")); putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, 0) })
                JSONObject().put("ok", ok).put("ms", (System.nanoTime() - t) / 1000000) }
            "tape" -> { Mic.tape = m.optString("pcm").ifEmpty { null }?.let { android.util.Base64.decode(it, 0) }; JSONObject().put("ok", true) }
            "heard" -> JSONObject().put("heard", e.heard.value.let { it.text + if (it.final) " ■" else "" })
            "home" -> { app.startActivity(android.content.Intent(app, HomeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", m.optString("page"))); JSONObject().put("ok", true) }
            "arm" -> { if (m.getBoolean("on")) s!!.guard.arm() else s!!.guard.drop(); JSONObject().put("ok", true) }
            "fake" -> { e.face.value = fake(m.getString("face")); JSONObject().put("ok", true) }
            "screen" -> {
                val t0 = System.nanoTime(); val shot = s!!.eyes.read(); val t1 = System.nanoTime()
                s.hands.shot = shot
                val (b, sec) = s.eyes.picture(shot); val t2 = System.nanoTime()
                val img = b?.let { s.eyes.encode(it, m.optInt("width", 540), m.optInt("q", 62)) }; val t3 = System.nanoTime()
                JSONObject().put("app", shot.app).put("pkg", shot.pkg).put("title", shot.title).put("text", shot.text).put("hash", shot.hash).put("kb", shot.keyboard).put("loading", shot.loading).put("blocked", shot.blocked ?: if (sec) "secure" else null)
                    .put("img", img).put("now", clock()).put("v", shot.v).put("t", "read ${(t1 - t0) / 1000000} pic ${(t2 - t1) / 1000000} enc ${(t3 - t2) / 1000000}")
            }
            else -> JSONObject().put("error", "op?")
        }
    }

    /** Samples follow the phone's language, everything in them is made up. */
    private fun say(en: String, ru: String) = if (java.util.Locale.getDefault().language == "ru") ru else en

    private fun fake(n: String): Face = when (n) {
        "work" -> Face.Work(say("Shampoo order date", "Дата заказа шампуня"), say("Orders in Amazon", "Заказы в Ozon"), 2, 4, say("Tapping “Orders”", "Нажимаю «Заказы»"), android.os.SystemClock.elapsedRealtime() - 84_000)
        "pause" -> Face.Pause(Why.TOUCH, say("Shampoo order date", "Дата заказа шампуня"), say("Find the last shampoo order in Amazon", "Найти последний заказ шампуня в Ozon"))
        "talk", "type" -> Face.Pause(Why.TOUCH, say("Shampoo order date", "Дата заказа шампуня"), say("Find the last shampoo order in Amazon", "Найти последний заказ шампуня в Ozon"), talk = true, typing = n == "type")
        "together" -> Face.Together(say("Shampoo order date", "Дата заказа шампуня"), say("Find the last shampoo order", "Найти последний заказ шампуня"), false, until = android.os.SystemClock.uptimeMillis() + 3000, span = 4000)
        "mind" -> Face.Together(say("Shampoo order date", "Дата заказа шампуня"), say("Find the last shampoo order", "Найти последний заказ шампуня"), true, until = android.os.SystemClock.uptimeMillis() + 3000, span = 4000, note = say("“Place order”: tap again if you really mean it", "«Оформить заказ»: нажми ещё раз, если это правда нужно"))
        "asked" -> Face.Together(say("Shampoo order date", "Дата заказа шампуня"), say("Find the last shampoo order", "Найти последний заказ шампуня"), false, Face.Hand("h", say("Tap the Work account yourself, it won’t respond to me", "Нажми сам на аккаунт Рабочий, у меня он не нажимается")))
        "question" -> Face.Question("q", say("You have two favourite routes. Which one should I use for the timetable?", "В избранном два маршрута. По какому собрать расписание?"), listOf(say("Fernhill → Central Station", "Речной порт → Южный вокзал"), say("Westbrook → North Station", "Сосновка → Западный вокзал"), say("Both", "По обоим")))
        "confirm" -> Face.Confirm("c", say("Send a message to Tom Baker in Telegram", "Отправить сообщение Диме Орлову в Telegram"), "Telegram", say("Send", "Отправить"), say("I’ll be there at seven, let’s meet by the station", "Буду в семь, встретимся у метро"))
        "hand" -> Face.Hand("h", say("I need the SMS code to sign in to Amazon", "Нужен код из СМС, чтобы войти в Ozon"))
        "over" -> Face.Over("o", say("when did I last order shampoo", "какого числа я последний раз заказывал шампунь"), Outcome("done", say("14 November, Amazon", "14 ноября, Ozon"), listOf(say("Head & Shoulders shampoo, 400 ml, \$7.49", "Шампунь Head & Shoulders, 400 мл, 389 ₽"), say("Picked up on 17 November", "Получен 17 ноября в пункте выдачи")),
            listOf(Table(say("Other shampoo orders", "Другие заказы шампуня"), "", listOf(say("14 November | Amazon | \$7.49", "14 ноября | Ozon | 389 ₽"), say("2 August | Walmart | \$7.98", "2 августа | Wildberries | 412 ₽"), say("19 May | Amazon | \$6.99", "19 мая | Ozon | 365 ₽")))), emptyList(), say("Checked orders in Amazon and Walmart back to 1 May", "Проверил заказы в Ozon и Wildberries до 1 мая"), 23, 74, 0.02))
        "week" -> Face.Over("o", say("put together the train timetable for the week", "собери расписание электричек на неделю"), Outcome("done", say("Fernhill → Oakbridge, 7 days", "Речной порт → Сосновка, 7 дней"), listOf(say("First at 04:38, last at 23:41", "Первая в 04:38, последняя в 23:41"), say("Fewer trains on 1 January", "1 января поезда идут реже")),
            List(7) { d -> val day = java.time.LocalDate.now().plusDays(d.toLong()); Table("${listOf(say("Monday", "Понедельник"), say("Tuesday", "Вторник"), say("Wednesday", "Среда"), say("Thursday", "Четверг"), say("Friday", "Пятница"), say("Saturday", "Суббота"), say("Sunday", "Воскресенье"))[day.dayOfWeek.value - 1]}, ${day.dayOfMonth}.${day.monthValue}", if (d == 4) say("the list was not read to the end", "список прочитан не до конца") else "",
                List(34 - d) { i -> val t = 278 + i * 34; say("%02d:%02d | %02d:%02d | 31 min | %s", "%02d:%02d | %02d:%02d | 31 мин | %s").format(t / 60 % 24, t % 60, (t + 31) / 60 % 24, (t + 31) % 60, listOf(say("Westbrook", "Полянка"), say("Millfield", "Озёрная"), say("Express, Fernhill (formerly Fernhill Junction)", "Иволга, Лесная (бывш. Поляна)"))[i % 3]) }, listOf(say("Departure", "Отправление"), say("Arrival", "Прибытие"), say("Travel time", "В пути"), say("From", "Откуда идёт")), day) }, emptyList(), say("Trains app, the lists for every day were read to the end", "Электрички Туту, списки за все дни прочитаны до конца"), 23, 142, 0.03))
        "partial" -> Face.Over("o", say("timetable", "расписание"), Outcome("partial", say("No timetable for 2 January", "Нет расписания на 2 января"), listOf(say("The other six days are complete", "Остальные шесть дней собраны полностью")),
            listOf(Table(say("Saturday, 26 December", "Суббота, 26 декабря"), "", List(62) { say("%02d:%02d | %02d:%02d | 42 min", "%02d:%02d | %02d:%02d | 42 мин").format(5 + it / 4, it % 4 * 15, 5 + it / 4, it % 4 * 15 + 12) }), Table(say("Sunday, 27 December", "Воскресенье, 27 декабря"), say("the list was not read to the end", "список прочитан не до конца"), listOf("05:10 | 05:52", "05:40 | 06:22"))), listOf(say("The direction in the app is switched to “To the city”", "Направление в приложении переключено на «В Москву»")), say("Read the lists in the Trains app", "Прочитал списки в «Туту Электрички»"), 61, 312, 0.05))
        else -> Face.None
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(u: Uri) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
