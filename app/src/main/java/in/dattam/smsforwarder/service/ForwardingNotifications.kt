package `in`.dattam.smsforwarder.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import `in`.dattam.smsforwarder.R

/** The one low-importance channel shared by the foreground service and pre-Android 12 dispatch. */
object ForwardingNotifications {
    fun ensureChannel(context: Context): String {
        val manager = context.getSystemService(NotificationManager::class.java)
        val id = context.getString(R.string.channel_id)
        if (manager.getNotificationChannel(id) == null) {
            manager.createNotificationChannel(
                NotificationChannel(id, context.getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
            )
        }
        return id
    }
}
