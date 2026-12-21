package com.bslab.dshmuscle.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.bslab.dshmuscle.MainActivity
import com.bslab.dshmuscle.R

class MuscleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hostName = prefs.getString(KEY_HOST_NAME, null).orEmpty().ifBlank { "DSH Muscle Go -bslab" }
        val online = prefs.getBoolean(KEY_ONLINE, false)
        val statusText = prefs.getString(KEY_STATUS_TEXT, null).orEmpty().ifBlank {
            if (online) "在线" else "待连接"
        }
        val runningCount = prefs.getInt(KEY_RUNNING_COUNT, 0)
        val pendingApprovals = prefs.getInt(KEY_PENDING_APPROVALS, 0)

        val summary = buildStatusSummary(online, statusText, runningCount, pendingApprovals)
        val dotColor = if (online) COLOR_ONLINE else COLOR_OFFLINE

        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_muscle).apply {
                setTextViewText(R.id.widget_host_name, hostName)
                setTextColor(R.id.widget_status_dot, dotColor)
                setTextViewText(R.id.widget_status_text, summary)
                setOnClickPendingIntent(
                    R.id.widget_root,
                    createLaunchIntent(context, openRemoteScreen = false, requestCode = 1001)
                )
                setOnClickPendingIntent(
                    R.id.widget_btn_screen,
                    createLaunchIntent(context, openRemoteScreen = true, requestCode = 1002)
                )
            }
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    private fun buildStatusSummary(
        online: Boolean,
        statusText: String,
        runningCount: Int,
        pendingApprovals: Int
    ): String {
        val parts = mutableListOf<String>()
        parts.add(statusText)
        if (online && runningCount > 0) {
            parts.add("运行 $runningCount")
        }
        if (pendingApprovals > 0) {
            parts.add("待审批 $pendingApprovals")
        }
        return parts.joinToString(" · ")
    }

    private fun createLaunchIntent(
        context: Context,
        openRemoteScreen: Boolean,
        requestCode: Int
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

        const val EXTRA_OPEN_REMOTE_SCREEN = "dsh_open_remote_screen"

        private val COLOR_ONLINE = Color.parseColor("#FF22C55E")
        private val COLOR_OFFLINE = Color.parseColor("#FF64748B")

        @JvmStatic
        fun updateState(
            context: Context,
            hostName: String,
            online: Boolean,
            statusText: String,
            runningCount: Int,
            pendingApprovals: Int
        ) {
            val appContext = context.applicationContext
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HOST_NAME, hostName)
                .putBoolean(KEY_ONLINE, online)
                .putString(KEY_STATUS_TEXT, statusText)
                .putInt(KEY_RUNNING_COUNT, runningCount.coerceAtLeast(0))
                .putInt(KEY_PENDING_APPROVALS, pendingApprovals.coerceAtLeast(0))
                .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
                .apply()

            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(
                ComponentName(appContext, MuscleWidgetProvider::class.java)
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
