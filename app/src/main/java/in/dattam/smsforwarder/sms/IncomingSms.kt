package `in`.dattam.smsforwarder.sms

import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager

/** One received SMS (multi-part messages joined), as both SMS receivers see it. */
data class IncomingSms(
    val sender: String,
    val body: String,
    val sentTs: Long,
    /** 1 or 2, or 0 when the receiving slot could not be detected. */
    val slot: Int,
    /** Subscription id from the broadcast, or -1 when absent. */
    val subscriptionId: Int,
    val serviceCenter: String?,
    val protocol: Int,
) {
    companion object {
        private const val TAG = "IncomingSms"
        private val SUBSCRIPTION_KEYS = listOf("subscription", "android.telephony.extra.SUBSCRIPTION_INDEX")

        fun from(context: Context, intent: Intent): IncomingSms? {
            val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return null
            if (messages.isEmpty()) return null
            val first = messages[0]
            val sender = first.originatingAddress ?: return null
            val slotRaw = SimSlotDetector.detect(context, intent)
            val extras = intent.extras
            val subId = SUBSCRIPTION_KEYS.firstNotNullOfOrNull { key ->
                extras?.takeIf { it.containsKey(key) }?.getInt(key, -1)?.takeIf { it >= 0 }
            } ?: -1
            return IncomingSms(
                sender = sender,
                body = messages.joinToString("") { it.displayMessageBody.orEmpty() },
                sentTs = first.timestampMillis,
                slot = if (slotRaw < 0) 0 else slotRaw + 1,
                subscriptionId = subId,
                serviceCenter = first.serviceCenterAddress,
                protocol = first.protocolIdentifier,
            )
        }

        /**
         * Expedited so the dispatch runs at once (OTPs are time-sensitive); falls back to a
         * normal request when the device is out of expedited quota.
         */
        fun enqueueDispatch(context: Context, sms: IncomingSms, providerUri: String?) {
            try {
                val data = Data.Builder()
                    .putString(SmsDispatchWorker.KEY_SENDER, sms.sender)
                    .putString(SmsDispatchWorker.KEY_BODY, sms.body)
                    .putInt(SmsDispatchWorker.KEY_SLOT, sms.slot)
                    .putLong(SmsDispatchWorker.KEY_SENT_TS, sms.sentTs)
                    .putLong(SmsDispatchWorker.KEY_RECV_TS, System.currentTimeMillis())
                    .putString(SmsDispatchWorker.KEY_PROVIDER_URI, providerUri)
                    .build()
                val req = OneTimeWorkRequestBuilder<SmsDispatchWorker>()
                    .addTag(SmsDispatchWorker.TAG_DISPATCH)
                    .setInputData(data)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()
                WorkManager.getInstance(context).enqueue(req)
            } catch (t: Throwable) {
                // Data.Builder throws past WorkManager's 10 KB cap (very long multi-part SMS).
                Log.e(TAG, "failed to enqueue dispatch for ${sms.sender}", t)
            }
        }
    }
}
