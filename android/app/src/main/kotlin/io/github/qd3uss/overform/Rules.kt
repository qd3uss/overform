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
        // "1 200 ₽" or an arrow says nothing about the button: its name in the markup may.
        if (label.none(Char::isLetter)) hint?.let { first(named, it) ?: first(button, bare(it.plain())) }?.let { return it }
        if (label.isEmpty()) return null
        val all = label.plain().split(" · ")
        val parts = if (all.size <= 3 && label.length <= 60) all else all.take(1)
        for (p in parts) first(button, bare(p))?.let { return it }
        return if (all.size == 1 && yes.containsMatchIn(bare(all[0]))) first(about, around.plain()) ?: if (guarded) "allow" else null else null
    }

    /** Only words matter: an emoji or an arrow in front must not hide them. */
    private fun bare(part: String) = part.replace(FRONT, "").take(48)

    companion object {
        private val FRONT = Regex("^[^\\p{L}\\p{N}]+")

        /** What "Yes" is about. A short screen is usually a dialog, so all of it counts; on a long one, only what stands next to the button. */
        fun near(text: String, label: String): String {
            if (text.length < 1600) return text
            // The whole word: "Да" is not in "Дата".
            val what = label.take(30)
            fun whole(at: Int) = text.getOrNull(at - 1)?.isLetterOrDigit() != true && text.getOrNull(at + what.length)?.isLetterOrDigit() != true
            var i = text.lastIndexOf(what, ignoreCase = true)
            while (i > 0 && label.length <= 30 && !whole(i)) i = text.lastIndexOf(what, i - 1, ignoreCase = true)
            return if (i < 0) text.takeLast(600) else text.substring(maxOf(0, i - 500), minOf(text.length, i + 200))
        }

        /** Whether the button is still the one the person was shown. One without a caption is known by its name in the markup. */
        fun same(shown: String, shownHint: String?, real: String, realHint: String?) = shown.plain() == real.plain() && (shown.isNotEmpty() || shownHint == realHint)
    }

    /** Enter in this field will send the text to another person. */
    fun submit(field: String) = field.plain().let { chat.containsMatchIn(it.take(60)) && !search.containsMatchIn(it) }
}
