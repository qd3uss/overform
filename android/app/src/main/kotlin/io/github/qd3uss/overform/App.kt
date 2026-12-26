package io.github.qd3uss.overform

import android.app.Application
import android.content.Context

class App : Application() {
    val apps by lazy { Apps(this) }
    val history by lazy { History(this) }
    val link by lazy { Link(this) }
    val engine by lazy { Engine(this) }
    val notes by lazy { Notes(this) }
    /** What counts as irreversible. Outlives the service: without these rules nothing may be pressed. */
    @Volatile var rules: Rules? = null

    override fun onCreate() { super.onCreate(); apps.warm() }

    companion object { fun get(c: Context) = c.applicationContext as App }
}
