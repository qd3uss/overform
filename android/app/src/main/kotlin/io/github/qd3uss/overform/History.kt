package io.github.qd3uss.overform

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

class Table(val title: String, val note: String, val rows: List<String>, val columns: List<String> = emptyList(), val date: java.time.LocalDate? = null)
class Outcome(val status: String, val headline: String, val details: List<String>, val tables: List<Table>, val changes: List<String>, val proof: String, val steps: Int, val seconds: Int, val cost: Double) {
    val good get() = status == "done"

    /** The whole result as plain text, for copying and sharing. */
    fun plain(ctx: Context): String = buildString {
        appendLine(headline)
        details.forEach { appendLine(it) }
        for (t in tables) { appendLine(); appendLine(t.title + if (t.note.isEmpty()) "" else " (${t.note})"); t.rows.forEach { appendLine(it.replace(" | ", " · ")) } }
        if (changes.isNotEmpty()) { appendLine(); appendLine(ctx.getString(R.string.result_changes_plain)); changes.forEach { appendLine(it) } }
    }.trim()

    fun json(): JSONObject = JSONObject().put("status", status).put("headline", headline).put("details", JSONArray(details)).put("changes", JSONArray(changes)).put("proof", proof)
        .put("tables", JSONArray(tables.map { JSONObject().put("title", it.title).put("note", it.note).put("rows", JSONArray(it.rows)).put("columns", JSONArray(it.columns)).put("date", it.date?.toString() ?: "") }))
        .put("stats", JSONObject().put("steps", steps).put("seconds", seconds).put("cost", cost))

    companion object {
        fun of(o: JSONObject): Outcome {
            val s = o.optJSONObject("stats") ?: JSONObject()
            return Outcome(o.getString("status"), o.getString("headline"), o.strings("details"),
                o.optJSONArray("tables").objects().map { Table(it.getString("title"), it.optString("note"), it.strings("rows"), it.strings("columns"), runCatching { java.time.LocalDate.parse(it.optString("date")) }.getOrNull()) },
                o.strings("changes"), o.optString("proof"), s.optInt("steps"), s.optInt("seconds"), s.optDouble("cost", 0.0))
        }
    }
}

fun JSONObject.strings(k: String): List<String> = optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
fun JSONArray?.objects(): List<JSONObject> = this?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: emptyList()

class Entry(val id: String, val at: Long, val request: String, val outcome: Outcome)

/** Past tasks. The file is only appended to, the excess is trimmed at startup. */
class History(ctx: Context) {
    private val file = File(ctx.filesDir, "history.jsonl")
    private var list: List<Entry> = runCatching { file.readLines() }.getOrDefault(emptyList()).mapNotNull { l ->
        runCatching { JSONObject(l).let { Entry(it.getString("id"), it.getLong("at"), it.getString("request"), Outcome.of(it.getJSONObject("outcome"))) } }.getOrNull()
    }

    init {
        // A refined task is written twice: the last record is the one that matters.
        val seen = HashSet<String>()
        val raw = list.size
        list = list.asReversed().filter { seen.add(it.id) }.take(150)
        if (raw > 220) file.writeText(list.asReversed().joinToString("") { line(it) })
    }

    @Synchronized fun all(): List<Entry> = list

    @Synchronized fun add(e: Entry) {
        list = listOf(e) + list.filter { it.id != e.id }
        file.appendText(line(e))
    }

    @Synchronized fun remove(id: String) {
        list = list.filter { it.id != id }
        file.writeText(list.asReversed().joinToString("") { line(it) })
    }

    private fun line(e: Entry) = JSONObject().put("id", e.id).put("at", e.at).put("request", e.request).put("outcome", e.outcome.json()).toString() + "\n"
}
