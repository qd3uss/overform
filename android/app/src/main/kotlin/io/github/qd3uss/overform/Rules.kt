package io.github.qd3uss.overform

import org.json.JSONObject

/**
 * Signs of irreversible buttons. There is one list, it lives on the server and arrives on connection.
 * The server checks what the model named, the phone checks what it is really about to press.
 */
class Rules(private val o: JSONObject) {
    private fun list(k: String) = o.getJSONArray(k).let { a -> List(a.length()) { i -> a.getJSONArray(i).let { it.getString(0) to Regex(it.getString(1), RegexOption.IGNORE_CASE) } } }
    private val button = list("button"); private val named = list("named"); private val about = list("about")
    private val yes = Regex(o.getString("yes"), RegexOption.IGNORE_CASE)
    private val chat = Regex(o.getString("chat"), RegexOption.IGNORE_CASE); private val search = Regex(o.getString("search"), RegexOption.IGNORE_CASE)

    private fun first(l: List<Pair<String, Regex>>, s: String) = l.firstOrNull { it.second.containsMatchIn(s) }?.first

    /** label: the element's caption, hint: its name in the markup if there is no caption, around: the text of the window with the question. guarded: a sign-in, accounts or permissions window, where any "yes" allows something. */
    fun press(label: String, hint: String?, around: String, guarded: Boolean = false): String? {
        if (label.isEmpty()) return hint?.let { first(named, it) }
        val all = label.plain().split(" · ")
        val parts = if (all.size <= 3 && label.length <= 60) all else all.take(1)
        for (p in parts) if (p.isNotEmpty() && p.length <= 48) first(button, p)?.let { return it }
        return if (all.size == 1 && yes.containsMatchIn(all[0])) first(about, around.plain()) ?: if (guarded) "allow" else null else null
    }

    /** Enter in this field will send the text to another person. */
    fun submit(field: String) = field.plain().let { chat.containsMatchIn(it.take(60)) && !search.containsMatchIn(it) }
}
