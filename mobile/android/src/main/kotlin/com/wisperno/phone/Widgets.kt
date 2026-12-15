package com.wisperno.phone

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import android.widget.Toast

/** Home-screen widgets: the on/off switch, the "write it as" picker and your latest dictations. */
object Widgets {
    const val ACTION_OFF = "com.wisperno.phone.WIDGET_OFF"
    const val ACTION_CYCLE = "com.wisperno.phone.WIDGET_CYCLE"
    const val ACTION_COPY = "com.wisperno.phone.WIDGET_COPY"

    private val providers = listOf(ToggleWidget::class.java, StyleWidget::class.java, HistoryWidget::class.java)

    /** Repaints every widget that is on a home screen. Cheap, so call it whenever something they show changes. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val mgr = AppWidgetManager.getInstance(app)
        providers.forEach { cls ->
            val ids = mgr.getAppWidgetIds(ComponentName(app, cls))
            if (ids.isNotEmpty()) ids.forEach { mgr.updateAppWidget(it, views(app, cls)) }
        }
    }

    fun views(c: Context, provider: Class<*>): RemoteViews = when (provider) {
        ToggleWidget::class.java -> toggle(c)
        StyleWidget::class.java -> style(c)
        else -> history(c)
    }

    fun isOn(c: Context) = Prefs(c).let { it.bubbleOn && BubbleService.running && it.snoozeUntil <= System.currentTimeMillis() }

    private fun broadcast(c: Context, action: String, data: Uri? = null): PendingIntent {
        val i = Intent(c, WidgetActions::class.java).setAction(action).apply { if (data != null) setData(data) }
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun toggle(c: Context): RemoteViews {
        val on = isOn(c)
        val v = RemoteViews(c.packageName, R.layout.widget_toggle)
        v.setInt(R.id.root, "setBackgroundResource", if (on) R.drawable.widget_bg_on else R.drawable.widget_bg)
        v.setInt(R.id.icon, "setColorFilter", if (on) Ui.NAVY else Ui.PILL_TEXT)
        v.setTextViewText(R.id.label, if (on) "On" else "Off")
        v.setTextColor(R.id.label, if (on) Ui.NAVY else Ui.PILL_TEXT)
        // Off to on needs something on screen (Android won't start the microphone service from nowhere), so that
        // goes through a see-through activity, the way the Quick Settings tile does it.
        v.setOnClickPendingIntent(R.id.root, if (on) broadcast(c, ACTION_OFF)
            else PendingIntent.getActivity(c, 1, Intent(c, TurnOnActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE))
        return v
    }

    /** The modes the widget steps through: Clean, AI polish, then your starred transforms (all of them if none are starred). */
    fun cycle(c: Context): List<String> {
        val prefs = Prefs(c)
        val items = Transforms.all(c).filter { it.id != "polish" }
        val chosen = items.filter { it.id in prefs.favourites }.ifEmpty { items }
        return listOf("clean", "polish") + chosen.map { Transforms.PREFIX + it.id }
    }

    fun next(c: Context) {
        val prefs = Prefs(c)
        val modes = cycle(c)
        prefs.mode = modes[(modes.indexOf(prefs.mode) + 1) % modes.size]
    }

    private fun style(c: Context): RemoteViews {
        val v = RemoteViews(c.packageName, R.layout.widget_style)
        v.setTextViewText(R.id.name, Transforms.modeName(c))
        v.setOnClickPendingIntent(R.id.root, broadcast(c, ACTION_CYCLE))
        return v
    }

    private fun history(c: Context): RemoteViews {
        val v = RemoteViews(c.packageName, R.layout.widget_history)
        val items = History(c).all().sortedByDescending { it.time }.take(3)
        listOf(R.id.row0, R.id.row1, R.id.row2).forEachIndexed { i, id ->
            val item = items.getOrNull(i)
            v.setTextViewText(id, item?.text ?: if (i == 0) "Nothing dictated yet" else "")
            v.setViewVisibility(id, if (item != null || i == 0) android.view.View.VISIBLE else android.view.View.INVISIBLE)
            if (item != null) v.setOnClickPendingIntent(id, broadcast(c, ACTION_COPY, Uri.parse("wisperno://copy/${item.time}")))
        }
        return v
    }
}

class ToggleWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = ids.forEach { mgr.updateAppWidget(it, Widgets.views(context, javaClass)) }
}

class StyleWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = ids.forEach { mgr.updateAppWidget(it, Widgets.views(context, javaClass)) }
}

class HistoryWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = ids.forEach { mgr.updateAppWidget(it, Widgets.views(context, javaClass)) }
}

/** What a tap on a widget does. */
class WidgetActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Widgets.ACTION_OFF -> {
                Prefs(context).bubbleOn = false
                BubbleService.stop(context)
            }
            Widgets.ACTION_CYCLE -> {
                Widgets.next(context)
                Toast.makeText(context, "Writing as ${Transforms.modeName(context)}", Toast.LENGTH_SHORT).show()
            }
            Widgets.ACTION_COPY -> {
                val time = intent.data?.lastPathSegment?.toLongOrNull()
                val item = History(context).all().firstOrNull { it.time == time } ?: return
                context.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("Wisperno", item.text))
                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
            }
        }
        Widgets.refresh(context)
    }
}
