package com.bslab.dshmuscle.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bslab.dshmuscle.ui.PhoneConfirmPanel
import com.bslab.dshmuscle.ui.SavedLookTheme

/**
 * The AI wants to press something that moves money, deletes or changes permissions on this phone.
 * No answer within 30 seconds counts as "no" (enforced by [PhoneControlBridge], not here), and
 * neither a tap outside nor the back gesture is taken as an answer.
 */
class PhoneControlConfirmActivity : ComponentActivity() {
    private var closeReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!PhoneControlBridge.hasPendingConfirmation()) {
            finish()
            return
        }
        setContent {
            SavedLookTheme {
                PhoneConfirmPanel(
                    step = PhoneControlBridge.pendingConfirmStep,
                    reason = PhoneControlBridge.pendingConfirmReason,
                    deadline = PhoneControlBridge.pendingConfirmDeadline,
                    onAnswer = { allow ->
                        PhoneControlBridge.resolveConfirmation(allow)
                        finish()
                    },
                )
            }
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                finish()
            }
        }
        closeReceiver = r
        val filter = IntentFilter(PhoneControlBridge.ACTION_CONFIRM_DENY + ".close")
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(r, filter)
        }
    }

    /** A second request can reuse this window; show the new one, never the old text. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        recreate()
    }

    override fun onDestroy() {
        closeReceiver?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }
}
