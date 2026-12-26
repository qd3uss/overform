package io.github.qd3uss.overform

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Process

/** Installed apps of the personal profile. The work profile and the secure folder are left alone. */
class Apps(private val ctx: Context) {
    class App(val name: String, val pkg: String, val closed: Boolean)

    /** Closed apps that the person named themselves in the current task. */
    @Volatile var allowed: Set<String> = emptySet()
    @Volatile private var cache: List<App> = emptyList()
    @Volatile private var readAt = 0L

    fun all(): List<App> {
        val now = System.currentTimeMillis()
        if (cache.isEmpty() || now - readAt > 60_000) {
            val la = ctx.getSystemService(LauncherApps::class.java)
            cache = la.getActivityList(null, Process.myUserHandle())
                .filter { it.applicationInfo.packageName != ctx.packageName }
                .map { App(it.label.toString().flat(), it.applicationInfo.packageName, private(it.applicationInfo.packageName, it.label.toString())) }
                .distinctBy { it.pkg + it.name }.sortedBy { it.name.lowercase() }
            readAt = now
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
        return all().filter { it.closed && (named(it.name, said) || request.plain().contains(it.name.plain()) && it.name.length > 4) }.map { it.pkg }.toSet()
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

    private fun private(pkg: String, label: String): Boolean {
        val p = pkg.lowercase()
        return PRIVATE.any { p.contains(it) } || PRIVATE_NAMES.containsMatchIn(label.lowercase())
    }

    private companion object {
        val PRIVATE = listOf(
            "bank", "tinkoff", "sber", "alfabank", "vtb", "raiffeisen", "gosuslugi", "rostel", "authenticator", "bitwarden", "keepass", "1password",
            "lastpass", "dashlane", "ru.yandex.key", "wallet", "samsung.android.spay", "wbpayclient", "crypto", "metamask", "trustwallet", "binance", "bybit",
            "samsungpass", "samsung.android.authfw", "proton.android.pass", "authy", "aegis", "mirpay", "yoo.money", "yandex.money", "fns.lkfl",
            // SMS holds sign-in codes. Ask by the app's name to have the messages read, and it will open.
            "samsung.android.messaging", "apps.messaging", "securefolder", "zenmoney", "investor", "investing", "knox",
        )
        val PLAIN = setOf("ключ", "альфа", "карта", "деньги", "пароли", "пароль", "код")
        val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
        val COMMON = setOf("яндекс", "yandex", "google", "samsung", "онлайн", "online", "мобильный", "приложение", "банк", "bank", "for", "для", "app", "mobile", "кошелек", "wallet", "pay")
        val PRIVATE_NAMES = Regex("банк|bank|т-банк|госуслуг|пароли|passwords?|кошел[её]к|wallet|аутентификатор|authenticator")
    }
}

fun String.plain() = lowercase().replace('ё', 'е').replace(Regex("[«»“”„\"'`]"), "").flat()
