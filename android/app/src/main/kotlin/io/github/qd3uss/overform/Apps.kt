package io.github.qd3uss.overform

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.os.Process
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Installed apps of the personal profile. The work profile and the secure folder are left alone. */
class Apps(private val ctx: Context) {
    /** [aka]: the English name, if the phone shows another one. A request in English is about "Calculator", whatever the icon says. */
    class App(val name: String, val pkg: String, val closed: Boolean, val aka: String?)

    /** Closed apps that the person named themselves in the current task. */
    @Volatile var allowed: Set<String> = emptySet()
    @Volatile private var cache: List<App> = emptyList()
    @Volatile private var readAt = 0L
    private val english = ConcurrentHashMap<String, String>()
    private val warming = AtomicBoolean()

    /** Opening the resources of every app takes a second or two, so it is done once, ahead of time and on the side. */
    fun warm() {
        if (Locale.getDefault().language == "en") return
        if (!warming.compareAndSet(false, true)) return
        thread(name = "app names", priority = Thread.MIN_PRIORITY) {
            try { for (a in all()) english.computeIfAbsent(a.pkg) { inEnglish(it) }; readAt = 0 } finally { warming.set(false) }
        }
    }

    private fun inEnglish(pkg: String): String = runCatching {
        val info = ctx.packageManager.getApplicationInfo(pkg, 0)
        val c = Configuration(ctx.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        if (info.labelRes == 0) "" else ctx.createPackageContext(pkg, 0).createConfigurationContext(c).getString(info.labelRes).flat()
    }.getOrDefault("")

    fun all(): List<App> {
        val now = System.currentTimeMillis()
        if (cache.isEmpty() || now - readAt > 60_000) {
            val la = ctx.getSystemService(LauncherApps::class.java)
            cache = la.getActivityList(null, Process.myUserHandle())
                .filter { it.applicationInfo.packageName != ctx.packageName }
                .map { App(it.label.toString().flat(), it.applicationInfo.packageName, private(it.applicationInfo.packageName, it.label.toString()),
                    english[it.applicationInfo.packageName]?.takeIf { e -> e.isNotBlank() && !e.equals(it.label.toString().flat(), true) }) }
                .distinctBy { it.pkg + it.name }.sortedBy { it.name.lowercase() }
            readAt = now
            // An app was installed after the start: its English name is needed too.
            if (cache.any { !english.containsKey(it.pkg) }) warm()
        }
        return cache
    }

    fun name(pkg: String): String = all().firstOrNull { it.pkg == pkg }?.name
        ?: runCatching { ctx.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)

    fun find(name: String): App? {
        val q = name.plain()
        val l = all()
        return l.firstOrNull { it.name.plain() == q || it.pkg == name } ?: l.filter { it.name.plain().startsWith(q) }.minByOrNull { it.name.length }
    }

    fun isClosed(pkg: String) = pkg !in allowed && (all().firstOrNull { it.pkg == pkg }?.closed ?: private(pkg, ""))

    /** Allow only those closed apps whose name is actually spoken in the request. */
    fun named(request: String): Set<String> {
        val said = request.plain().split(NOT_WORD).filter { it.length > 2 }
        return all().filter { a -> a.closed && listOfNotNull(a.name, a.aka).any { named(it, said) || request.plain().contains(it.plain()) && it.length > 4 } }.map { it.pkg }.toSet()
    }

    /** "Yandex Market" does not open Yandex Bank: generic words of a name do not count, and all the telling ones must be spoken. */
    private fun named(name: String, said: List<String>): Boolean {
        val all = name.plain().split(NOT_WORD).filter { it.length > 2 }
        // "T-Bank" and "Yandex Key" are left with one everyday word: it proves nothing, the whole name is needed.
        val own = all.filter { it !in COMMON }
        return own.any { it !in PLAIN } && own.all { w -> said.any { s -> s == w || s.length > 3 && w.length > 3 && (s.startsWith(w.dropLast(1)) && s.length - w.length < 4 || w.startsWith(s)) } }
    }

    fun launch(app: App): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return false
        return runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }.isSuccess
    }

    companion object {
        /** Money, passwords and codes. The list is in the open: the setup page shows which of the installed apps it closes. */
        fun private(pkg: String, label: String): Boolean {
            val p = pkg.lowercase()
            return PRIVATE.any { p.contains(it) } || PRIVATE_NAMES.containsMatchIn(label.lowercase())
        }

        private val PRIVATE = listOf(
            "bank", "tinkoff", "sber", "alfabank", "vtb", "raiffeisen", "gosuslugi", "rostel", "authenticator", "bitwarden", "keepass", "1password",
            "lastpass", "dashlane", "ru.yandex.key", "wallet", "samsung.android.spay", "wbpayclient", "crypto", "metamask", "trustwallet", "binance", "bybit",
            "samsungpass", "samsung.android.authfw", "proton.android.pass", "authy", "aegis", "mirpay", "yoo.money", "yandex.money", "fns.lkfl",
            "com.chase", "paypal", "venmo", "squareup.cash", "revolut", "getmondo", "transferwise", "wellsfargo", "infonow.bofa", "capitalone", "com.citi", "com.usaa", "americanexpress", "zellepay",
            "number26", "klarna", "barclays", "hsbc", "santander", "schwab", "fidelity", "etrade", "coinbase", "robinhood", "kraken", "app.phantom", "ledger.live",
            "nordpass", "enpass", "roboform", "com.okta", "duosecurity", "twofasapp", "freeotp", "ente.auth",
            // SMS holds sign-in codes. Ask by the app's name to have the messages read, and it will open.
            "samsung.android.messaging", "apps.messaging", "securefolder", "zenmoney", "investor", "investing", "knox",
        )
        private val PLAIN = setOf("cash", "ключ", "альфа", "карта", "деньги", "пароли", "пароль", "код")
        private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
        private val COMMON = setOf("яндекс", "yandex", "google", "samsung", "онлайн", "online", "мобильный", "приложение", "банк", "bank", "for", "для", "app", "mobile", "кошелек", "wallet", "pay")
        private val PRIVATE_NAMES = Regex("банк|bank|т-банк|госуслуг|пароли|passwords?|кошел[её]к|wallet|аутентификатор|authenticator")
    }
}

fun String.plain() = lowercase().replace('ё', 'е').replace(Regex("[«»“”„\"'`]"), "").flat()
