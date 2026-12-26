package com.bslab.dshmuscle

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import com.bslab.dshmuscle.data.AtomicProgressConfig
import com.bslab.dshmuscle.data.AtomicProgressPolicy
import com.bslab.dshmuscle.data.AtomicProgressStateMachine
import com.bslab.dshmuscle.data.AtomicStepDecision
import com.bslab.dshmuscle.data.AtomicTaskKey

/**
 * Experimental vivo/iQOO local atomic notification adapter (strictly disabled by default).
 * Reads only app-private manifest metadata and appends public `notification.superx.*` extras
 * to the existing progress Notification.Builder without sending a second notification.
 * Never embeds session/file/task IDs, titles, credentials, or approval actions.
 */
internal object VivoAtomicProgress {
    private const val EXTRA_OPERATION = "notification.superx.operation"
    private const val EXTRA_SHOW_NOTIFY = "notification.superx.showNotify"
    private const val EXTRA_TEMPLATE = "notification.superx.template"
    private const val EXTRA_SCENE = "notification.superx.scene"
    private const val EXTRA_CLICK_RESP = "notification.superx.clickResp"
    private const val EXTRA_BASE_INFOS = "notification.superx.baseInfos"
    private const val EXTRA_BASE_ICON = "notification.superx.baseInfos.icon"
    private const val EXTRA_BASE_TITLE = "notification.superx.baseInfos.title"
    private const val EXTRA_BASE_CONTENT = "notification.superx.baseInfos.content"

    private val stateMachine = AtomicProgressStateMachine()

    fun resolveConfig(context: Context): AtomicProgressConfig? {
        if (!AtomicProgressPolicy.isTargetVendor(Build.MANUFACTURER, Build.BRAND)) {
            return null
        }
        return runCatching {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= 33) {
                pm.getApplicationInfo(
                    context.packageName,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            }
            val meta = appInfo.metaData ?: return@runCatching null
            val scene = meta.getString(AtomicProgressPolicy.META_APPROVED_SCENE)
            val template = if (meta.containsKey(AtomicProgressPolicy.META_APPROVED_TEMPLATE)) {
                meta.getInt(AtomicProgressPolicy.META_APPROVED_TEMPLATE, 0)
            } else {
                null
            }
            AtomicProgressPolicy.resolveConfig(
                manufacturer = Build.MANUFACTURER,
                brand = Build.BRAND,
                approvedScene = scene,
                approvedTemplate = template,
            )
        }.getOrNull()
    }

    fun isStaleGen(gen: Long): Boolean = stateMachine.isStaleGen(gen)

    fun activeKey(): AtomicTaskKey? = stateMachine.activeKey()

    fun resetActiveOnly() = stateMachine.resetActiveOnly()

    fun decideProgress(
        hostId: String,
        connectionGen: Long,
        sessionId: String,
        done: Int,
        total: Int,
        isSelectedActiveTask: Boolean,
    ): AtomicStepDecision = stateMachine.decide(
        key = AtomicTaskKey(hostId = hostId, connectionGen = connectionGen, sessionId = sessionId),
        done = done,
        total = total,
        isSelectedActiveTask = isSelectedActiveTask,
    )

    fun finishActive(expectedGen: Long? = null) = stateMachine.onFinish(expectedGen)

    fun attachExtras(
        context: Context,
        builder: Notification.Builder,
        config: AtomicProgressConfig,
        operation: Int,
        title: String,
        content: String,
        viewPendingIntent: PendingIntent,
    ): Boolean = runCatching {
        val baseInfos = Bundle().apply {
            putParcelable(EXTRA_BASE_ICON, Icon.createWithResource(context, R.drawable.ic_stat))
            putString(EXTRA_BASE_TITLE, title)
            putString(EXTRA_BASE_CONTENT, content)
        }
        val extras = Bundle().apply {
            putInt(EXTRA_OPERATION, operation)
            putBoolean(EXTRA_SHOW_NOTIFY, true)
            putInt(EXTRA_TEMPLATE, config.template)
            putString(EXTRA_SCENE, config.scene)
            putParcelable(EXTRA_CLICK_RESP, viewPendingIntent)
            putBundle(EXTRA_BASE_INFOS, baseInfos)
        }
        builder.addExtras(extras)
        true
    }.getOrDefault(false)
}
