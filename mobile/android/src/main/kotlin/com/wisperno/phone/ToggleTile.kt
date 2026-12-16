package com.wisperno.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** The Quick Settings tile: Wisperno on or off with one tap from the top of the screen. */
class ToggleTile : TileService() {
    private fun on() = Prefs(this).let { it.bubbleOn && BubbleService.running && it.snoozeUntil <= System.currentTimeMillis() }

    private fun paint(on: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Wisperno"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (on) "On" else "Off" // Samsung's quick panel shows it under the name
        tile.updateTile()
    }

    override fun onTileAdded() = paint(on())

    override fun onStartListening() = paint(on())

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (on()) {
            Prefs(this).bubbleOn = false
            BubbleService.stop(this)
            paint(false)
            return
        }
        // Android only lets the mic service start from something on screen: a see-through activity does it.
        val intent = Intent(this, TurnOnActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        const val HOW_TO = "Swipe down twice to open the quick panel, tap the pencil or +, and drag Wisperno into it."

        /** Android 13+: ask the system to add the tile, so you don't have to hunt for it. Says what happened. */
        fun offer(c: Context) {
            fun say(m: String) = android.widget.Toast.makeText(c, m, android.widget.Toast.LENGTH_LONG).show()
            if (Build.VERSION.SDK_INT < 33) return say(HOW_TO)
            request(c, ::say)
        }

        @android.annotation.TargetApi(33)
        private fun request(c: Context, say: (String) -> Unit) {
            val sm = c.getSystemService(StatusBarManager::class.java) ?: return say(HOW_TO)
            sm.requestAddTileService(ComponentName(c, ToggleTile::class.java), "Wisperno",
                Icon.createWithResource(c, R.drawable.ic_stat_mic), c.mainExecutor) { result ->
                when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> say("Wisperno is now in your quick panel.")
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> say("Wisperno is already in your quick panel. If you can't see it, swipe to its next page.")
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> {}
                    else -> say(HOW_TO)
                }
            }
        }
    }
}

/** Turns the bubble on and gets out of the way. */
class TurnOnActivity : Activity() {
    override fun onResume() {
        super.onResume()
        turnOn(this)
        finish()
    }

    companion object {
        /** Android only lets the mic service start from something on screen, which is why this is an activity. */
        fun turnOn(a: Activity) {
            val prefs = Prefs(a)
            if (Settings.canDrawOverlays(a) && a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                prefs.bubbleOn = true
                prefs.snoozeUntil = 0
                BubbleService.start(a)
            } else a.startActivity(Intent(a, MainActivity::class.java))
        }
    }
}

/**
 * The app shortcuts (long-press the icon, or add them from an edge panel's shortcut list): on, off, switch, next style.
 * See-through, does its job and leaves.
 */
class ShortcutActivity : Activity() {
    override fun onResume() {
        super.onResume()
        when (intent.getStringExtra("do")) {
            "on" -> TurnOnActivity.turnOn(this)
            "off" -> turnOff()
            "style" -> {
                Widgets.next(this)
                android.widget.Toast.makeText(this, "Writing as ${Transforms.modeName(this)}", android.widget.Toast.LENGTH_SHORT).show()
            }
            else -> if (Widgets.isOn(this)) turnOff() else TurnOnActivity.turnOn(this)
        }
        Widgets.refresh(this)
        finish()
    }

    private fun turnOff() {
        Prefs(this).bubbleOn = false
        BubbleService.stop(this)
    }
}
