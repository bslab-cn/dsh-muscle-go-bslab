package com.bslab.dshmuscle

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import com.bslab.dshmuscle.widget.MuscleWidgetProvider

/** Refreshes cached launcher RemoteViews once per new process when widgets exist. */
class MuscleApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        LocalIslandHost.registerAppLifecycle(this)
        refreshWidgetsIfPresent()
    }

    private fun refreshWidgetsIfPresent() {
        try {
            val appContext = applicationContext ?: this
            val manager = AppWidgetManager.getInstance(appContext) ?: return
            val ids = manager.getAppWidgetIds(
                ComponentName(appContext, MuscleWidgetProvider::class.java),
            )
            if (ids.isEmpty()) return
            val views = MuscleWidgetProvider().buildViews(appContext)
            manager.updateAppWidget(ids, views)
        } catch (_: Exception) {
            // Best-effort refresh only; never block process startup.
        }
    }
}
