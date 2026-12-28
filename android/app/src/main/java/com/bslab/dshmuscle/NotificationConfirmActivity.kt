package com.bslab.dshmuscle

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bslab.dshmuscle.data.ApprovalDecisionResult
import com.bslab.dshmuscle.data.ModifyGuardResult
import com.bslab.dshmuscle.data.NotificationAction
import com.bslab.dshmuscle.data.NotificationAlertKind
import com.bslab.dshmuscle.data.QuickApprovalPolicy
import com.bslab.dshmuscle.ui.QuickApprovalSheet
import com.bslab.dshmuscle.ui.SavedLookTheme

/**
 * Non-exported translucent host for quick approval cards and API 26-30 unlock-gated actions.
 * - Uses FLAG_SECURE to prevent screenshots and recents previews.
 * - Never creates a second AppViewModel; reads the active VM's StateFlow via NotificationActionBus.
 * - Never reads sensitive approval text or draft modifications from Intent extras.
 */
class NotificationConfirmActivity : ComponentActivity() {
    private var unlocked by mutableStateOf(false)
    private var initialTokenKey by mutableStateOf<String?>(null)
    private var startInModifyMode by mutableStateOf(false)
    private var screenOffReceiverRegistered = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                unlocked = false
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        if (!screenOffReceiverRegistered) {
            runCatching {
                registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
                screenOffReceiverRegistered = true
            }
        }

        if (handleDirectLegacyOrActionIntent(intent)) {
            return
        }
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_INITIAL_TOKEN_KEY)) {
            initialTokenKey = savedInstanceState.getString(STATE_INITIAL_TOKEN_KEY)
            startInModifyMode = savedInstanceState.getBoolean(STATE_START_MODIFY, false)
        } else {
            applyCardIntent(intent)
        }
        refreshLockState(promptUnlockIfLocked = true)

        setContent {
            val feed by NotificationActionBus.quickApprovalState.collectAsStateWithLifecycle()
            val reducedMotion = isReducedMotionEnabled()
            SavedLookTheme {
            QuickApprovalSheet(
                feed = feed,
                initialTokenKey = initialTokenKey,
                startInModifyMode = startInModifyMode,
                unlocked = unlocked,
                reducedMotion = reducedMotion,
                onRequestUnlock = { refreshLockState(promptUnlockIfLocked = true) },
                onApproveOnce = { token ->
                    if (!ensureCurrentlyUnlocked()) return@QuickApprovalSheet
                    val handler = NotificationActionBus.currentQuickHandler()
                    if (handler == null) {
                        Toast.makeText(this, "未连接到主界面，请打开应用核对", Toast.LENGTH_SHORT).show()
                        return@QuickApprovalSheet
                    }
                    val res = handler.approveOnce(token)
                    showDecisionToastIfRejected(res)
                },
                onDeny = { token ->
                    if (!ensureCurrentlyUnlocked()) return@QuickApprovalSheet
                    val handler = NotificationActionBus.currentQuickHandler()
                    if (handler == null) {
                        Toast.makeText(this, "未连接到主界面，请打开应用核对", Toast.LENGTH_SHORT).show()
                        return@QuickApprovalSheet
                    }
                    val res = handler.deny(token)
                    showDecisionToastIfRejected(res)
                },
                onRejectForModify = { token, draft ->
                    if (!ensureCurrentlyUnlocked()) return@QuickApprovalSheet
                    val handler = NotificationActionBus.currentQuickHandler()
                    if (handler == null) {
                        Toast.makeText(this, "未连接到主界面，请打开应用核对", Toast.LENGTH_SHORT).show()
                        return@QuickApprovalSheet
                    }
                    val res = handler.rejectForModify(token, draft)
                    showDecisionToastIfRejected(res)
                },
                onUpdateDraft = { token, draft ->
                    if (!unlocked) return@QuickApprovalSheet
                    NotificationActionBus.currentQuickHandler()?.updateModifyDraft(token, draft)
                },
                onSetVerifiedNotExecuted = { token, verified ->
                    if (!unlocked) return@QuickApprovalSheet
                    NotificationActionBus.currentQuickHandler()?.setModifyVerifiedNotExecuted(token, verified)
                },
                onSendModifyPrompt = { token, draft ->
                    if (!ensureCurrentlyUnlocked()) return@QuickApprovalSheet
                    val handler = NotificationActionBus.currentQuickHandler()
                    if (handler == null) {
                        Toast.makeText(this, "未连接到主界面，请打开应用核对", Toast.LENGTH_SHORT).show()
                        return@QuickApprovalSheet
                    }
                    val guard = handler.sendModifiedPrompt(token, draft)
                    if (guard != ModifyGuardResult.ALLOWED) {
                        val msg = when (guard) {
                            ModifyGuardResult.LOCKED_KEYGUARD -> "请先解锁后再发送"
                            ModifyGuardResult.OFFLINE -> "当前与电脑离线，禁止发送"
                            ModifyGuardResult.WRONG_HOST -> "已切换主机，禁止跨主机发送"
                            ModifyGuardResult.STALE_CONNECTION -> "连接已更新，请重新核对"
                            ModifyGuardResult.SESSION_MISSING -> "原会话已不存在，禁止发送"
                            ModifyGuardResult.EMPTY_TEXT -> "请先输入修改要求"
                            ModifyGuardResult.REJECT_NOT_CONFIRMED -> "请先勾选已核实原操作未执行"
                            ModifyGuardResult.ALREADY_SENT -> "新要求已提交，请勿重复发送"
                            ModifyGuardResult.INVALID_PHASE -> "请先完成拒绝原操作"
                            ModifyGuardResult.ALLOWED -> null
                        }
                        msg?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
                    }
                },
                onRefresh = {
                    if (ensureCurrentlyUnlocked()) {
                        NotificationActionBus.currentQuickHandler()?.refresh()
                    }
                },
                onOpenApp = { sid, hostId ->
                    val nav = Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    if (!sid.isNullOrBlank()) nav.putExtra(Notifier.EXTRA_SESSION_ID, sid)
                    if (!hostId.isNullOrBlank()) nav.putExtra(Notifier.EXTRA_HOST_ID, hostId)
                    startActivity(nav)
                    finish()
                },
                onDismiss = { finish() },
            )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleDirectLegacyOrActionIntent(intent)) {
            return
        }
        applyCardIntent(intent)
        refreshLockState(promptUnlockIfLocked = true)
    }

    override fun onResume() {
        super.onResume()
        refreshLockState(promptUnlockIfLocked = false)
        if (unlocked) {
            NotificationActionBus.currentQuickHandler()?.refresh()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isKeyguardLockedNow()) {
            unlocked = false
        }
    }

    override fun onDestroy() {
        if (screenOffReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenOffReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_INITIAL_TOKEN_KEY, initialTokenKey)
        outState.putBoolean(STATE_START_MODIFY, startInModifyMode)
    }

    private fun applyCardIntent(intent: Intent?) {
        if (intent == null) {
            initialTokenKey = QuickApprovalPolicy.INVALID_TOKEN_KEY
            startInModifyMode = false
            return
        }
        val action = intent.action
        when (action) {
            Notifier.ACTION_WIDGET_OPEN_QUEUE -> {
                initialTokenKey = null
                startInModifyMode = false
            }
            Notifier.ACTION_APPROVE_VIEW,
            Notifier.ACTION_APPROVE_MODIFY -> {
                val token = Notifier.readApprovalToken(intent)
                initialTokenKey = token?.stableKey() ?: QuickApprovalPolicy.INVALID_TOKEN_KEY
                startInModifyMode = token != null && action == Notifier.ACTION_APPROVE_MODIFY
            }
            else -> {
                val token = Notifier.readApprovalToken(intent)
                initialTokenKey = token?.stableKey() ?: QuickApprovalPolicy.INVALID_TOKEN_KEY
                startInModifyMode = false
            }
        }
        consumeExtras(intent)
    }

    private fun consumeExtras(intent: Intent) {
        intent.action = null
        intent.data = null
        intent.removeExtra(Notifier.EXTRA_HOST_ID)
        intent.removeExtra(Notifier.EXTRA_CONNECTION_GEN)
        intent.removeExtra(Notifier.EXTRA_SESSION_ID)
        intent.removeExtra(Notifier.EXTRA_EVENT_ID)
    }

    private fun isKeyguardLockedNow(): Boolean {
        val km = getSystemService(KeyguardManager::class.java) ?: return true
        return km.isKeyguardLocked || km.isDeviceLocked
    }

    private fun ensureCurrentlyUnlocked(): Boolean {
        val locked = isKeyguardLockedNow()
        if (locked) {
            unlocked = false
            Toast.makeText(this, "请先解锁后再操作", Toast.LENGTH_SHORT).show()
            return false
        }
        unlocked = true
        return true
    }

    private fun isReducedMotionEnabled(): Boolean = runCatching {
        val scale = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        scale == 0f
    }.getOrDefault(false)

    private fun refreshLockState(promptUnlockIfLocked: Boolean) {
        val km = getSystemService(KeyguardManager::class.java)
        if (km == null) {
            unlocked = false
            return
        }
        if (!km.isKeyguardLocked && !km.isDeviceLocked) {
            unlocked = true
            return
        }
        unlocked = false
        if (!promptUnlockIfLocked) return
        km.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    runOnUiThread {
                        if (!isKeyguardLockedNow()) {
                            unlocked = true
                            NotificationActionBus.currentQuickHandler()?.refresh()
                        } else {
                            unlocked = false
                        }
                    }
                }

                override fun onDismissCancelled() {
                    runOnUiThread { unlocked = false }
                }

                override fun onDismissError() {
                    runOnUiThread { unlocked = false }
                }
            },
        )
    }

    private fun runAfterUnlockForDirectAction(onUnlocked: () -> Unit) {
        val km = getSystemService(KeyguardManager::class.java)
        if (km == null) {
            Toast.makeText(this, "无法校验锁屏状态，请解锁后在应用内处理", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (!km.isKeyguardLocked && !km.isDeviceLocked) {
            onUnlocked()
            return
        }
        km.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    runOnUiThread {
                        if (isKeyguardLockedNow()) {
                            Toast.makeText(this@NotificationConfirmActivity, "尚未解锁，未执行操作", Toast.LENGTH_SHORT).show()
                            finish()
                            return@runOnUiThread
                        }
                        onUnlocked()
                    }
                }

                override fun onDismissCancelled() {
                    runOnUiThread {
                        Toast.makeText(this@NotificationConfirmActivity, "已取消解锁，未执行操作", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }

                override fun onDismissError() {
                    runOnUiThread {
                        Toast.makeText(this@NotificationConfirmActivity, "解锁校验失败，未执行操作", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
            },
        )
    }

    /** Handles API 26-30 direct broadcast-fallback intents; returns true if handled without showing card. */
    private fun handleDirectLegacyOrActionIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return when (action) {
            Notifier.ACTION_APPROVE_ALWAYS -> {
                val token = Notifier.readApprovalToken(intent)
                consumeExtras(intent)
                if (token != null) {
                    Notifier.cancelApproval(this, token)
                    Notifier.notifyRecoverableReminder(
                        context = this,
                        sessionId = token.sessionId,
                        hostId = token.hostId,
                        kind = NotificationAlertKind.EXPIRED,
                    )
                }
                Toast.makeText(this, "「以后都允许」只能在应用内设置", Toast.LENGTH_SHORT).show()
                finish()
                true
            }
            Notifier.ACTION_APPROVE_ALLOW,
            Notifier.ACTION_APPROVE_DENY -> {
                val allow = action == Notifier.ACTION_APPROVE_ALLOW
                val token = Notifier.readApprovalToken(intent)
                val fallbackSid = intent.getStringExtra(Notifier.EXTRA_SESSION_ID).orEmpty()
                val fallbackHost = intent.getStringExtra(Notifier.EXTRA_HOST_ID)
                consumeExtras(intent)
                if (token == null) {
                    Notifier.notifyRecoverableReminder(
                        context = this,
                        sessionId = fallbackSid,
                        hostId = fallbackHost,
                        kind = NotificationAlertKind.EXPIRED,
                    )
                    Toast.makeText(this, "审批信息已失效，请在应用内确认", Toast.LENGTH_SHORT).show()
                    finish()
                    return true
                }
                runAfterUnlockForDirectAction {
                    val result = NotificationActionBus.dispatch(
                        NotificationAction.Approve(
                            token = token,
                            allow = allow,
                            alwaysForSession = false,
                        ),
                    )
                    Notifier.handleDispatchOutcomeForApproval(applicationContext, token, result)
                    showDecisionToastIfRejected(result, submittedMsg = "已提交审批请求")
                    finish()
                }
                true
            }
            Notifier.ACTION_INTERRUPT -> {
                val token = Notifier.readInterruptToken(intent)
                consumeExtras(intent)
                if (token == null) {
                    Toast.makeText(this, "中断请求已失效", Toast.LENGTH_SHORT).show()
                    finish()
                    return true
                }
                runAfterUnlockForDirectAction {
                    val result = NotificationActionBus.dispatch(NotificationAction.Interrupt(token))
                    if (result == ApprovalDecisionResult.NO_CONSUMER ||
                        result == ApprovalDecisionResult.NO_ACTIVE_CONNECTION
                    ) {
                        Notifier.notifyRecoverableReminder(
                            context = applicationContext,
                            sessionId = token.sessionId,
                            hostId = token.hostId,
                            kind = NotificationAlertKind.RECOVER,
                        )
                        Toast.makeText(applicationContext, "连接未就绪，请重新打开应用后确认", Toast.LENGTH_SHORT).show()
                    } else if (result != ApprovalDecisionResult.ACCEPTED) {
                        Toast.makeText(applicationContext, "中断请求已失效", Toast.LENGTH_SHORT).show()
                    }
                    finish()
                }
                true
            }
            else -> false
        }
    }

    private fun showDecisionToastIfRejected(result: ApprovalDecisionResult, submittedMsg: String? = null) {
        val feedback = when (result) {
            ApprovalDecisionResult.ACCEPTED -> submittedMsg
            ApprovalDecisionResult.NO_CONSUMER,
            ApprovalDecisionResult.NO_ACTIVE_CONNECTION -> "当前无活跃连接，请重新打开应用确认"
            ApprovalDecisionResult.STALE_CONNECTION,
            ApprovalDecisionResult.WRONG_HOST,
            ApprovalDecisionResult.NOT_PENDING -> "该审批已过期或已处理"
            ApprovalDecisionResult.ALREADY_IN_FLIGHT -> "审批正在提交中，请稍候"
            ApprovalDecisionResult.LOCKED_KEYGUARD -> "尚未解锁，未执行操作"
            ApprovalDecisionResult.ALWAYS_ALLOW_DISALLOWED -> "「以后都允许」只能在应用内设置"
            ApprovalDecisionResult.SESSION_MISMATCH,
            ApprovalDecisionResult.INVALID_TOKEN -> "审批校验未通过，请在应用内确认"
        }
        feedback?.let { Toast.makeText(applicationContext, it, Toast.LENGTH_SHORT).show() }
    }

    private companion object {
        const val STATE_INITIAL_TOKEN_KEY = "state_initial_token_key"
        const val STATE_START_MODIFY = "state_start_modify"
    }
}
