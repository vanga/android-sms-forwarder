package `in`.dattam.smsforwarder.sms

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log

/**
 * Receives SMS_DELIVER, which Android sends only to the default SMS app. As the default app,
 * this app must store the message itself, or it is never saved. It stores every SMS in the
 * inbox, then dispatches it with the stored row's URI so a rule can delete it once forwarded.
 */
class SmsDeliverReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val sms = IncomingSms.from(context, intent) ?: return
        val providerUri = store(context, sms)
        Log.i(TAG, "DELIVERED from=${sms.sender} slot=${sms.slot} stored=${providerUri != null}")
        IncomingSms.enqueueDispatch(context, sms, providerUri)
    }

    private fun store(context: Context, sms: IncomingSms): String? {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, sms.sender)
            put(Telephony.Sms.BODY, sms.body)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
            put(Telephony.Sms.DATE_SENT, sms.sentTs)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            put(Telephony.Sms.PROTOCOL, sms.protocol)
            sms.serviceCenter?.let { put(Telephony.Sms.SERVICE_CENTER, it) }
            if (sms.subscriptionId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, sms.subscriptionId)
        }
        return runCatching {
            // Store as content://sms/<id>: the provider deletes by that form, not inbox/<id>.
            context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
                ?.let { ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, ContentUris.parseId(it)) }
                ?.toString()
        }.onFailure {
            Log.e(TAG, "storing SMS from ${sms.sender} failed", it)
        }.getOrNull()
    }

    companion object { private const val TAG = "SmsDeliver" }
}
