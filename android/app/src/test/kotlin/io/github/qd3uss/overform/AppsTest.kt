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

    @Test fun `ordinary apps are open`() {
        for (p in listOf("org.telegram.messenger", "com.google.android.gm", "ru.ozon.app.android", "com.sec.android.app.popupcalculator", "com.spotify.music", "com.google.android.apps.maps"))
            assertFalse(p, Apps.private(p, ""))
    }
}
