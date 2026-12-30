package io.github.qd3uss.overform

import org.junit.Assert.*
import org.junit.Test

class AppsTest {
    @Test fun `money, passwords and codes are closed`() {
        for (p in listOf("com.chase.sig.android", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash", "com.revolut.revolut", "co.uk.getmondo", "com.transferwise.android", "com.wf.wellsfargomobile",
            "com.coinbase.android", "com.robinhood.android", "com.nordpass.android.app.password.manager", "com.okta.android.auth", "com.duosecurity.duomobile", "com.x8bit.bitwarden", "com.azure.authenticator"))
            assertTrue(p, Apps.private(p, ""))
        assertTrue(Apps.private("com.example.x", "My Bank"))
    }

    private val sms = "com.samsung.android.messaging"

    @Test fun `talking about messages does not open the app with sign-in codes`() {
        for (r in listOf("find the message from Ann in WhatsApp", "send messages to Ann in Telegram")) assertFalse(r, Apps.spoken(r, "Messages", sms))
        for (r in listOf("отправь сообщение Ане в телеграме", "прочитай последние сообщения в вотсапе")) assertFalse(r, Apps.spoken(r, "Сообщения", sms))
        assertFalse(Apps.spoken("найди кошелёк на озоне", "Кошелёк", "com.samsung.android.spay"))
        for (r in listOf("open the Messages app and find the code", "find the SMS from the bank")) assertTrue(r, Apps.spoken(r, "Messages", sms))
        for (r in listOf("найди код в смс", "открой приложение «Сообщения»")) assertTrue(r, Apps.spoken(r, "Сообщения", sms))
    }

    @Test fun `a closed app opens only by its own name`() {
        for ((r, name) in listOf("show my last purchases" to "Chase", "add it to my wish list" to "Wise", "find my boarding pass in Gmail" to "Samsung Pass", "what is on Yandex Market" to "Yandex Bank", "pay with cash" to "Cash App", "зайди в банк" to "Т-Банк")) assertFalse(r, Apps.spoken(r, name, "x"))
        for ((r, name) in listOf("how much is on my PayPal" to "PayPal", "открой сбербанк" to "Сбербанк Онлайн", "сколько денег в т-банке, открой т-банк" to "Т-Банк", "check the balance in Cash App" to "Cash App", "open Samsung Pass" to "Samsung Pass", "зайди в госуслугах в профиль" to "Госуслуги")) assertTrue(r, Apps.spoken(r, name, "x"))
    }

    @Test fun `ordinary apps are open`() {
        for (p in listOf("org.telegram.messenger", "com.google.android.gm", "ru.ozon.app.android", "com.sec.android.app.popupcalculator", "com.spotify.music", "com.google.android.apps.maps"))
            assertFalse(p, Apps.private(p, ""))
    }
}
