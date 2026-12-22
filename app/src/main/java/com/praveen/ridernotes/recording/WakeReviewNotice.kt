package com.praveen.ridernotes.recording

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.text.DateFormat
import java.util.Date

/** Each action carries one immutable event id. It never launches the app,
 * changes audio focus or touches the hands-free foreground notification. */
internal object WakeReviewNotice {
    private const val CHANNEL = "rider_wake_review_v1"
    private const val NOTICE = 17230
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)
    fun allowed(context: Context): Boolean = runCatching {
        val manager = manager(context) ?: return false
        manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun post(context: Context, id: String, utc: Long, command: String?) {
        val manager = manager(context) ?: return
        if (!allowed(context)) return
        val channel = NotificationChannel(CHANNEL, "Wake reviews", NotificationManager.IMPORTANCE_LOW)
        channel.setSound(null, null)
        channel.enableVibration(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_SECRET
        manager.createNotificationChannel(channel)
        val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(utc))
        fun choice(label: WakeLabel, text: String): Notification.Action {
            val intent = Intent(context, WakeReviewReceiver::class.java)
                .setData(Uri.Builder().scheme("rider-wake").authority("review").appendPath(id).appendPath(label.name).build())
            val pending = PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Action.Builder(android.R.drawable.ic_menu_edit, text, pending).build()
        }
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Did you mean to wake Rider Notes?")
            .setContentText(time + " · " + (command?.take(52) ?: "No command") + " · Swipe to review later")
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setWhen(utc).setOnlyAlertOnce(true).setLocalOnly(true)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            .addAction(choice(WakeLabel.TP, "Yes · TP")).addAction(choice(WakeLabel.FP, "No · FP"))
        // Android limits visible notifications. Older questions stay available in Wake log.
        manager.activeNotifications.filter { it.id == NOTICE && it.notification.channelId == CHANNEL }
            .sortedByDescending { it.postTime }.drop(5).forEach { manager.cancel(it.tag, it.id) }
        manager.notify(id, NOTICE, builder.build())
    }

    fun dismiss(context: Context, id: String) {
        runCatching { manager(context)?.cancel(id, NOTICE) }
    }
    fun dismissAll(context: Context) {
        runCatching {
            val manager = manager(context) ?: return
            manager.activeNotifications.filter { it.id == NOTICE && it.notification.channelId == CHANNEL }
                .forEach { manager.cancel(it.tag, it.id) }
        }
    }
}

class WakeReviewReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme != "rider-wake" || uri.authority != "review" || uri.pathSegments.size != 2) return
        val id = uri.pathSegments[0].takeIf { WakeLogFiles.validId(it) } ?: return
        val label = when (uri.pathSegments[1]) {
            "TP" -> WakeLabel.TP
            "FP" -> WakeLabel.FP
            else -> return
        }
        val app = context.applicationContext
        val pending = goAsync()
        WakeLogQueue.submit {
            try {
                WakeLogQueue.rate(app, id) { old ->
                    // A stale notification must not undo a later detailed review.
                    if (old.label == WakeLabel.PENDING) old.copy(label = label) else old
                }
            } finally { pending.finish() }
        }
    }
}
