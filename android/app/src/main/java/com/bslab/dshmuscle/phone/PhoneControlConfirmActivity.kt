package com.bslab.dshmuscle.phone

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity

/** 高危动作确认弹窗：允许本次 / 拒绝并急停（30 秒无操作由桥接层自动拒绝）。 */
class PhoneControlConfirmActivity : ComponentActivity() {
    private var closeReceiver: BroadcastReceiver? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!PhoneControlBridge.hasPendingConfirmation()) {
            finish()
            return
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("AI 请求高危操作")
            .setMessage(PhoneControlBridge.pendingConfirmReason + "\n\n30 秒内未确认将自动拒绝。")
            .setCancelable(false)
            .setPositiveButton("允许本次") { _, _ ->
                PhoneControlBridge.resolveConfirmation(true)
                finish()
            }
            .setNegativeButton("拒绝并急停") { _, _ ->
                PhoneControlBridge.resolveConfirmation(false)
                finish()
            }
            .show()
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

    override fun onDestroy() {
        closeReceiver?.let { runCatching { unregisterReceiver(it) } }
        dialog?.dismiss()
        super.onDestroy()
    }
}
