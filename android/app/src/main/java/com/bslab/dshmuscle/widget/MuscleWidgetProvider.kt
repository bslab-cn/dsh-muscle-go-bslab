package com.bslab.dshmuscle.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import com.bslab.dshmuscle.MainActivity
import com.bslab.dshmuscle.NotificationConfirmActivity
import com.bslab.dshmuscle.Notifier
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.data.QuickApprovalPolicy
import com.bslab.dshmuscle.data.WidgetDotTone
import com.bslab.dshmuscle.data.WidgetSnapshot
import com.bslab.dshmuscle.data.WidgetSnapshotPolicy
import com.bslab.dshmuscle.data.WidgetSyncStatus

class MuscleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        val nowMs = System.currentTimeMillis()
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildViews(context, nowMs))
        }
    }

    internal fun buildViews(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): RemoteViews {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val snapshot = readSnapshot(prefs)
        val model = WidgetSnapshotPolicy.resolve(
            snapshot = snapshot,
            nowMs = nowMs,
            currentProcessInstanceId = WidgetSnapshotPolicy.CURRENT_PROCESS_INSTANCE_ID,
        )
        val dotColor = when (model.dotTone) {
            WidgetDotTone.ONLINE -> COLOR_ONLINE
            WidgetDotTone.VERIFY -> COLOR_VERIFY
            WidgetDotTone.OFFLINE -> COLOR_OFFLINE
        }
        val statusColor = when {
            model.status == WidgetSyncStatus.LIVE && model.pendingApprovals > 0 -> COLOR_PENDING_TEXT
            model.status == WidgetSyncStatus.LIVE -> COLOR_LIVE_TEXT
            model.status == WidgetSyncStatus.SYNCING ||
                model.status == WidgetSyncStatus.HOST_SWITCHED ||
                model.status == WidgetSyncStatus.PROCESS_RESTARTED ||
                model.status == WidgetSyncStatus.INVALID_TIMESTAMP ||
                model.status == WidgetSyncStatus.STALE -> COLOR_VERIFY_TEXT
            else -> COLOR_MUTED_TEXT
        }
        val rootIntent = if (model.canOpenQuickQueue) {
            createQuickQueueIntent(context, requestCode = 1003)
        } else {
            createLaunchIntent(context, openRemoteScreen = false, requestCode = 1001)
        }
        val rootDesc = buildString {
            append(model.hostName)
            append("，")
            append(model.statusText)
            model.syncTimeText?.let {
                append("，")
                append(it)
            }
        }

        return RemoteViews(context.packageName, R.layout.widget_muscle).apply {
            setTextViewText(R.id.widget_host_name, model.hostName)
            setTextColor(R.id.widget_status_dot, dotColor)
            setTextViewText(R.id.widget_status_text, model.statusText)
            setTextColor(R.id.widget_status_text, statusColor)
            if (model.syncTimeText != null) {
                setTextViewText(R.id.widget_sync_time, model.syncTimeText)
                setViewVisibility(R.id.widget_sync_time, View.VISIBLE)
            } else {
                setTextViewText(R.id.widget_sync_time, "")
                setViewVisibility(R.id.widget_sync_time, View.GONE)
            }
            setContentDescription(R.id.widget_root, rootDesc)
            setOnClickPendingIntent(R.id.widget_root, rootIntent)
            setOnClickPendingIntent(
                R.id.widget_btn_screen,
                createLaunchIntent(context, openRemoteScreen = true, requestCode = 1002),
            )
        }
    }

    /** Immutable launch intent carrying NO sensitive approval details or tokens. */
    private fun createQuickQueueIntent(
        context: Context,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, NotificationConfirmActivity::class.java).apply {
            action = Notifier.ACTION_WIDGET_OPEN_QUEUE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, requestCode, intent, flags)
    }

    private fun createLaunchIntent(
        context: Context,
        openRemoteScreen: Boolean,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (openRemoteScreen) {
                putExtra(EXTRA_OPEN_REMOTE_SCREEN, true)
            }
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, requestCode, intent, flags)
    }

    companion object {
        const val PREFS_NAME = "muscle_widget"
        const val KEY_HOST_NAME = "host_name"
        const val KEY_ONLINE = "online"
        const val KEY_STATUS_TEXT = "status_text"
        const val KEY_RUNNING_COUNT = "running_count"
        const val KEY_PENDING_APPROVALS = "pending_approvals"
        const val KEY_UPDATED_AT = "updated_at"
        const val KEY_PROCESS_INSTANCE_ID = "process_instance_id"
        const val KEY_APPROVAL_SYNCING = "approval_syncing"
        const val KEY_HOST_SWITCHED = "host_switched"

        const val EXTRA_OPEN_REMOTE_SCREEN = "dsh_open_remote_screen"

        private val COLOR_ONLINE = Color.parseColor("#FF22C55E")
        private val COLOR_VERIFY = Color.parseColor("#FFF59E0B")
        private val COLOR_OFFLINE = Color.parseColor("#FF64748B")
        private val COLOR_PENDING_TEXT = Color.parseColor("#FFFDE68A")
        private val COLOR_LIVE_TEXT = Color.parseColor("#FFCBD5E1")
        private val COLOR_VERIFY_TEXT = Color.parseColor("#FFFCD34D")
        private val COLOR_MUTED_TEXT = Color.parseColor("#FF94A3B8")

        private fun readSnapshot(prefs: SharedPreferences): WidgetSnapshot = WidgetSnapshot(
            hostName = prefs.getString(KEY_HOST_NAME, null).orEmpty(),
            online = prefs.getBoolean(KEY_ONLINE, false),
            runningCount = prefs.getInt(KEY_RUNNING_COUNT, 0),
            pendingApprovals = prefs.getInt(KEY_PENDING_APPROVALS, 0),
            updatedAtMs = prefs.getLong(KEY_UPDATED_AT, 0L),
            processInstanceId = prefs.getString(KEY_PROCESS_INSTANCE_ID, null),
            approvalSyncing = prefs.getBoolean(KEY_APPROVAL_SYNCING, false),
            hostSwitched = prefs.getBoolean(KEY_HOST_SWITCHED, false),
        )

        @JvmStatic
        @JvmOverloads
        fun updateState(
            context: Context,
            hostName: String,
            online: Boolean,
            @Suppress("UNUSED_PARAMETER") statusText: String,
            runningCount: Int,
            pendingApprovals: Int,
            approvalSyncing: Boolean = false,
            clearSnapshot: Boolean = false,
        ) {
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            if (clearSnapshot) {
                editor.clear().apply()
            } else {
                val previous = readSnapshot(prefs)
                val next = WidgetSnapshotPolicy.prepareWrite(
                    previous = previous,
                    hostName = hostName,
                    online = online,
                    runningCount = runningCount,
                    pendingApprovals = pendingApprovals,
                    nowMs = System.currentTimeMillis(),
                    processInstanceId = WidgetSnapshotPolicy.CURRENT_PROCESS_INSTANCE_ID,
                    approvalSyncing = approvalSyncing,
                    clearSnapshot = false,
                )
                val safeSummary = if (next.online && !next.approvalSyncing && !next.hostSwitched) {
                    QuickApprovalPolicy.buildWidgetStatusText(
                        online = true,
                        runningCount = next.runningCount,
                        pendingApprovals = next.pendingApprovals,
                    )
                } else {
                    ""
                }
                editor
                    .putString(KEY_HOST_NAME, next.hostName)
                    .putBoolean(KEY_ONLINE, next.online)
                    .putString(KEY_STATUS_TEXT, safeSummary)
                    .putInt(KEY_RUNNING_COUNT, next.runningCount)
                    .putInt(KEY_PENDING_APPROVALS, next.pendingApprovals)
                    .putLong(KEY_UPDATED_AT, next.updatedAtMs)
                    .putString(KEY_PROCESS_INSTANCE_ID, next.processInstanceId)
                    .putBoolean(KEY_APPROVAL_SYNCING, next.approvalSyncing)
                    .putBoolean(KEY_HOST_SWITCHED, next.hostSwitched)
                    .apply()
            }

            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(
                ComponentName(appContext, MuscleWidgetProvider::class.java),
            )
            if (ids.isNotEmpty()) {
                val intent = Intent(appContext, MuscleWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                appContext.sendBroadcast(intent)
            }
        }
    }
}
