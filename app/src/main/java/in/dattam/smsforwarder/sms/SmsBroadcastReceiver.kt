package `in`.dattam.smsforwarder.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log

/**
 * Very thin SMS receiver. Its only job is to parse the PDUs and enqueue a
 * SmsDispatchWorker; all DB work, rule matching and webhook delivery happen in
 * the worker. This keeps the receiver well under the ~10 s BroadcastReceiver
 * deadline even on a cold-started process.
 *
 * While this app is the default SMS app, SmsDeliverReceiver handles every SMS
 * (it has to store it first), so this receiver steps aside to avoid a second dispatch.
 */
class SmsBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (DefaultSmsApp.isDefault(context)) return
        val sms = IncomingSms.from(context, intent) ?: return
        Log.i(TAG, "RECEIVED from=${sms.sender} slot=${sms.slot} bodyLen=${sms.body.length}")
        IncomingSms.enqueueDispatch(context, sms, providerUri = null)
    }

    companion object { private const val TAG = "SmsReceiver" }
}
