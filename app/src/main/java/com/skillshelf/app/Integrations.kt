// Home-screen widget, Quick Settings tile, and the intent actions they use.
package com.skillshelf.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews

const val ACTION_FIRE = "com.skillshelf.app.FIRE"
const val ACTION_INSTALL = "com.skillshelf.app.INSTALL"
const val ACTION_HISTORY = "com.skillshelf.app.HISTORY"
const val EXTRA_SKILL = "skill"

private fun open(context: Context, code: Int, skillId: String? = null): PendingIntent = PendingIntent.getActivity(
    context, code,
    Intent(context, MainActivity::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_SKILL, skillId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

private val SLOTS = intArrayOf(R.id.skill1, R.id.skill2, R.id.skill3, R.id.skill4)

/** Pinned skills first, then the most fired. */
fun updateWidgets(context: Context) {
    val manager = AppWidgetManager.getInstance(context)
    val ids = manager.getAppWidgetIds(ComponentName(context, SkillWidget::class.java))
    if (ids.isEmpty()) return
    val store = (context.applicationContext as App).store
    val used = store.history.flatMap { it.skillIds }.groupingBy { it }.eachCount()
    val top = store.skills.filter { it.enabled }
        .sortedWith(compareByDescending<Skill> { it.pinned }.thenByDescending { used[it.id] ?: 0 }.thenBy { it.name })
    val views = RemoteViews(context.packageName, R.layout.widget)
    views.setOnClickPendingIntent(R.id.fire, open(context, 0))
    SLOTS.forEachIndexed { i, slot ->
        val skill = top.getOrNull(i)
        views.setViewVisibility(slot, if (skill == null) View.GONE else View.VISIBLE)
        if (skill != null) {
            views.setTextViewText(slot, "⚡ ${skill.name}")
            views.setOnClickPendingIntent(slot, open(context, i + 1, skill.id))
        }
    }
    manager.updateAppWidget(ids, views)
}

class SkillWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = updateWidgets(context)
}

class FireTile : TileService() {
    override fun onClick() {
        val intent = Intent(this, MainActivity::class.java).setAction(ACTION_FIRE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 9, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}
