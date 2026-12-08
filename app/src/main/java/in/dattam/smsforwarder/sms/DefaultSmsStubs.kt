package `in`.dattam.smsforwarder.sms

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.widget.Toast

/*
 * Android only offers an app as the default SMS app if it declares an MMS receiver, a compose
 * screen and a quick-reply service. This app only forwards incoming SMS, so these do the minimum.
 */

/** MMS is not downloaded or stored while this app is the default SMS app. */
class MmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.w("MmsDeliver", "MMS received and not stored: this app does not handle MMS")
    }
}

/** Composing is not supported; explains that and closes. */
class ComposeSmsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Toast.makeText(this, "SMS Forwarder cannot send messages", Toast.LENGTH_LONG).show()
        finish()
    }
}

/** "Reply with a message" to an incoming call is not supported. */
class RespondViaMessageService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
