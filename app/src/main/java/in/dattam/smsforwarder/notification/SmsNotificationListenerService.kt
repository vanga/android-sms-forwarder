package `in`.dattam.smsforwarder.notification

import android.app.Notification
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import `in`.dattam.smsforwarder.data.AppDatabase
import `in`.dattam.smsforwarder.data.EventLog
import `in`.dattam.smsforwarder.data.ForwardingRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Listens for notifications posted by the device's default SMS app and, for messages
 * matching a rule with [ForwardingRule.suppressNotification] enabled, triggers the SMS
 * app's "Mark as read" notification action (when available) and dismisses the notification.
 */
class SmsNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var suppressingRules: List<ForwardingRule> = emptyList()

    private val handledLock = Any()
    private val recentlyHandled = LinkedHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        serviceScope.launch {
            AppDatabase.get(applicationContext)
                .ruleDao()
                .observeSuppressingEnabled()
                .collect { rules -> suppressingRules = rules }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationSuppressionTracker.setSweepCallback {
            serviceScope.launch { sweepActiveNotifications() }
        }
        serviceScope.launch { sweepActiveNotifications() }
    }

    override fun onListenerDisconnected() {
        NotificationSuppressionTracker.setSweepCallback(null)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        NotificationSuppressionTracker.setSweepCallback(null)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        handleNotification(sbn)
    }

    private fun sweepActiveNotifications() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        for (sbn in active) {
            handleNotification(sbn)
        }
    }

    private fun handleNotification(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        if (sbn.isOngoing) return
        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (!isDefaultSmsNotification(sbn)) return

        val dedupeKey = "${sbn.key}@${sbn.postTime}"
        if (wasRecentlyHandled(dedupeKey)) return

        val (senders, bodies) = extractContent(notification)
        val match = NotificationSuppressionTracker.matchNotification(
            postTime = sbn.postTime,
            senderCandidates = senders,
            bodyCandidates = bodies,
            suppressingRules = suppressingRules,
        ) ?: return

        if (!markHandled(dedupeKey)) return

        val markedRead = triggerMarkAsRead(notification)
        runCatching { cancelNotification(sbn.key) }
            .onFailure { Log.w(TAG, "cancelNotification failed for ${sbn.key}", it) }

        val detail = if (markedRead) "marked read & dismissed" else "dismissed (no mark-as-read action)"
        Log.i(TAG, "SUPPRESSED rule='${match.ruleName}' sender='${match.sender}' ($detail)")

        serviceScope.launch {
            runCatching {
                AppDatabase.get(applicationContext).eventLogDao().log(
                    EventLog(
                        stage = "SUPPRESSED",
                        sender = match.sender,
                        bodyPreview = match.bodyPreview,
                        ruleId = match.ruleId,
                        ruleName = match.ruleName,
                        detail = detail,
                    )
                )
            }
        }
    }

    private fun isDefaultSmsNotification(sbn: StatusBarNotification): Boolean {
        val defaultSmsPkg = runCatching {
            Telephony.Sms.getDefaultSmsPackage(applicationContext)
        }.getOrNull()
        if (!defaultSmsPkg.isNullOrBlank()) {
            return sbn.packageName == defaultSmsPkg
        }
        return sbn.notification?.category == Notification.CATEGORY_MESSAGE
    }

    private fun extractContent(notification: Notification): Pair<List<String>, List<String>> {
        val senders = mutableListOf<String>()
        val bodies = mutableListOf<String>()

        runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull()?.let { style ->
            style.conversationTitle?.toString()?.takeIf { it.isNotBlank() }?.let(senders::add)
            val messages = style.messages
            messages.lastOrNull()?.let { latest ->
                latest.person?.name?.toString()?.takeIf { it.isNotBlank() }?.let(senders::add)
                latest.text?.toString()?.takeIf { it.isNotBlank() }?.let(bodies::add)
            }
            if (messages.size > 1) {
                val combined = messages.mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
                    .joinToString("\n")
                if (combined.isNotBlank()) bodies.add(combined)
            }
        }

        val extras = notification.extras
        if (extras != null) {
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }
                ?.let(senders::add)
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
                ?.takeIf { it.isNotBlank() }
                ?.let(senders::add)
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?.takeIf { it.isNotBlank() }
                ?.let(bodies::add)
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.takeIf { it.isNotBlank() }
                ?.let(bodies::add)
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
                ?.takeIf { it.isNotEmpty() }
                ?.let { lines ->
                    bodies.add(lines.last())
                    if (lines.size > 1) bodies.add(lines.joinToString("\n"))
                }
        }

        return senders.distinct() to bodies.distinct()
    }

    private fun triggerMarkAsRead(notification: Notification): Boolean {
        val primaryActions = buildList {
            val count = NotificationCompat.getActionCount(notification)
            for (i in 0 until count) {
                NotificationCompat.getAction(notification, i)?.let(::add)
            }
        }
        val wearableActions = runCatching {
            NotificationCompat.WearableExtender(notification).actions
        }.getOrDefault(emptyList())

        val action = findMarkAsReadAction(primaryActions)
            ?: findMarkAsReadAction(wearableActions)
            ?: return false

        val intent = action.actionIntent ?: return false
        return runCatching {
            intent.send()
            true
        }.onFailure {
            Log.w(TAG, "mark-as-read PendingIntent failed", it)
        }.getOrDefault(false)
    }

    private fun findMarkAsReadAction(actions: List<NotificationCompat.Action>): NotificationCompat.Action? {
        val nonReplyActions = actions.filter { it.remoteInputs.isNullOrEmpty() && it.actionIntent != null }
        nonReplyActions.firstOrNull {
            it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ
        }?.let { return it }

        return nonReplyActions.firstOrNull { action ->
            val title = action.title?.toString()?.trim()?.lowercase().orEmpty()
            title == "mark as read" ||
                title == "mark read" ||
                (title.contains("mark") && title.contains("read"))
        }
    }

    private fun wasRecentlyHandled(key: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(handledLock) {
            pruneHandledLocked(now)
            return recentlyHandled.containsKey(key)
        }
    }

    private fun markHandled(key: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(handledLock) {
            pruneHandledLocked(now)
            if (recentlyHandled.containsKey(key)) return false
            recentlyHandled[key] = now
            return true
        }
    }

    private fun pruneHandledLocked(now: Long) {
        val iter = recentlyHandled.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value > HANDLED_TTL_MS || recentlyHandled.size > MAX_HANDLED) {
                iter.remove()
            }
        }
    }

    companion object {
        private const val TAG = "SmsNotifListener"
        private const val HANDLED_TTL_MS = 60_000L
        private const val MAX_HANDLED = 64
    }
}
