package io.github.qd3uss.overform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager

/** Notifications are needed only when nobody is looking at the screen: a question, a pause, done. */
class Notes(private val ctx: Context) {
    private val nm = ctx.getSystemService(NotificationManager::class.java).apply {
        createNotificationChannel(NotificationChannel("ask", ctx.getString(R.string.channel_questions), NotificationManager.IMPORTANCE_HIGH))
        createNotificationChannel(NotificationChannel("done", ctx.getString(R.string.channel_results), NotificationManager.IMPORTANCE_DEFAULT))
    }
    private val dark get() = !ctx.getSystemService(PowerManager::class.java).isInteractive

    fun asked(text: String) = post("ask", ctx.getString(R.string.note_needs_answer), text)
    fun paused(title: String) = post("ask", ctx.getString(R.string.note_paused), title)
    fun over(o: Outcome) = post("done", o.headline, o.details.firstOrNull().orEmpty())
    fun lost() = post("ask", ctx.getString(R.string.note_agent_stopped), ctx.getString(R.string.note_agent_stopped_why), always = true)
    fun clear() = nm.cancel(1)

    private fun post(channel: String, title: String, text: String, always: Boolean = false) {
        if (!dark && !always) return
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).putExtra("show", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(1, Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_mark).setColor(0xFFFF6B1A.toInt()).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
    }
}
