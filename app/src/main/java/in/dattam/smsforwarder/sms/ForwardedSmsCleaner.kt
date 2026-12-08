package `in`.dattam.smsforwarder.sms

import android.content.Context
import android.net.Uri
import android.util.Log
import `in`.dattam.smsforwarder.data.AppDatabase
import `in`.dattam.smsforwarder.data.EventLog
import `in`.dattam.smsforwarder.data.WebhookDelivery

/**
 * Deletes a forwarded SMS from the phone's message store once it is safe to: every rule that
 * matched it has posted, and at least one of those rules asks for deletion. A failed or skipped
 * delivery keeps the message, so nothing is lost that the server did not receive.
 */
object ForwardedSmsCleaner {
    private const val TAG = "ForwardedSmsCleaner"

    /** [sender] and [bodyPreview] label the event: posted delivery rows no longer hold them. */
    suspend fun cleanUpIfDone(
        context: Context,
        db: AppDatabase,
        smsKey: String,
        sender: String,
        bodyPreview: String,
    ) {
        val deliveries = db.webhookDeliveryDao().bySmsKey(smsKey)
        if (deliveries.isEmpty() || deliveries.any { it.state != WebhookDelivery.STATE_POSTED }) return
        val uri = deliveries.firstNotNullOfOrNull { it.providerUri } ?: return
        val rules = deliveries.mapNotNull { db.ruleDao().byId(it.ruleId) }
        val deleting = rules.firstOrNull { it.deleteAfterForward } ?: return

        val detail = if (!DefaultSmsApp.isDefault(context)) {
            "kept: no longer the default SMS app"
        } else {
            runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) }
                .fold(
                    onSuccess = { rows -> if (rows > 0) "deleted from phone" else return },
                    onFailure = {
                        Log.e(TAG, "delete $uri failed", it)
                        "kept: delete failed (${it.message})"
                    },
                )
        }
        db.eventLogDao().log(
            EventLog(
                stage = if (detail.startsWith("deleted")) "DELETED" else "SKIPPED",
                sender = sender,
                bodyPreview = bodyPreview,
                ruleId = deleting.id,
                ruleName = deleting.name,
                detail = detail,
            )
        )
    }
}
