package io.github.qd3uss.overform

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** The server's own list and the server's own cases: safety.json is written by its tests. */
class RulesTest {
    private val o = JSONObject(javaClass.getResource("/safety.json")!!.readText())
    private val rules = Rules(o.getJSONObject("rules"))
    private fun press(label: String, around: String = "") = rules.press(label, null, around)

    @Test fun `the phone and the server agree on every case`() {
        val cases = o.getJSONArray("cases")
        assertTrue(cases.length() > 30)
        for (i in 0 until cases.length()) cases.getJSONArray(i).let { c: JSONArray -> assertEquals(c.getString(0), if (c.isNull(2)) null else c.getString(2), press(c.getString(0), c.getString(1))) }
    }

    @Test fun `a button without a caption is judged by its name in the markup`() { assertEquals("send", rules.press("", "btn_send", "")); assertNull(rules.press("", "resend_hint", "")) }
    @Test fun `a caption without words is judged by the markup too`() { assertEquals("pay", rules.press("1 200 ₽", "btn_pay", "")); assertEquals("send", rules.press("→", "Отправить", "")); assertNull(rules.press("28", "day_28", "")) }
    @Test fun `the button is found by its whole word`() = assertEquals("lose", press("Да", Rules.near("1 text Удалить аккаунт безвозвратно?\n2 btn Да\n${"строка о другом\n".repeat(150)}9 text Дата обновления", "Да")))
    @Test fun `any yes in a protected window is a permission`() = assertEquals("allow", rules.press("OK", null, "", guarded = true))
    @Test fun `enter in a chat sends, in a search it does not`() { assertTrue(rules.submit("Message")); assertFalse(rules.submit("Search messages")) }

    @Test fun `on a long screen only the words next to the button count`() {
        val filler = "Paragraph about nothing\n".repeat(100)
        assertEquals("pay", press("Confirm", Rules.near("${filler}A charge of $40 will be made\n2 btn Confirm", "Confirm")))
        assertNull(press("Confirm", Rules.near("A charge of $40 will be made\n${filler}2 btn Confirm", "Confirm")))
    }

    @Test fun `only the approved button is pressed`() {
        assertTrue(Rules.same("Оплатить · 100 ₽", null, "Оплатить · 100 ₽", null))
        assertFalse(Rules.same("Order · 350 ₽", null, "Order · 690 ₽", null))
        assertFalse(Rules.same("Save draft", null, "", "send"))
        assertFalse(Rules.same("", "save", "", "send"))
        assertTrue(Rules.same("", "send", "", "send"))
    }
}
