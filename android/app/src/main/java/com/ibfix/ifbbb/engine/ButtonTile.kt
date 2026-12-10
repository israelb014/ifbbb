package com.ibfix.ifbbb.engine

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Quick Settings tile that fires a Button rule: the rule id stored in kv "tile_rule" if set (UI may write it),
 * otherwise the newest enabled Button rule. No rule -> opens the app.
 */
class ButtonTile : TileService() {

    private suspend fun target(): Rule? {
        val repo = IfbbbRepo.of()
        val buttons = repo.all().filter { it.enabled && it.trigger.type == "button" }
        val pinned = repo.kv("tile_rule")?.takeIf { it.isNotBlank() }
        return buttons.firstOrNull { it.id == pinned } ?: buttons.firstOrNull()
    }

    override fun onStartListening() {
        super.onStartListening()
        val e = Engine.get() ?: return
        e.scope.launch {
            val r = target()
            withContext(Dispatchers.Main) {
                val t = qsTile ?: return@withContext
                t.label = r?.name?.ifBlank { "כפתור" } ?: "ifbbb"
                if (Build.VERSION.SDK_INT >= 29) t.subtitle = if (r != null) "הקש להפעלה" else "אין כפתור"
                t.state = if (r != null) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
                t.updateTile()
            }
        }
    }

    override fun onClick() {
        super.onClick()
        val e = Engine.get() ?: return
        e.scope.launch {
            val r = target()
            withContext(Dispatchers.Main) {
                if (r == null) { openApp(); return@withContext }
                qsTile?.let { it.state = Tile.STATE_ACTIVE; it.updateTile() }
                Toast.makeText(applicationContext, "מפעיל: ${r.name}", Toast.LENGTH_SHORT).show()
            }
            if (r != null) {
                e.fireButton(r.id, "tile")
                withContext(Dispatchers.Main) { qsTile?.let { it.state = Tile.STATE_INACTIVE; it.updateTile() } }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openApp() {
        val i = packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else startActivityAndCollapse(i)
    }
}
