package com.tokalot.app

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Float a note (beta), from outside the keyboard and the floating mic: the app icon's long-press menu and the Quick
 * Settings tile open this see-through screen, which floats the panel (see [NoteFloat]) and closes at once. An intent
 * with [EXTRA_NOTE] floats that note straight away.
 */
class FloatActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent?.getLongExtra(EXTRA_NOTE, -1L)?.takeIf { it > 0 }
        if (id == null && NoteFloat.isShowing) NoteFloat.hide() else NoteFloat.show(this, id)
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_NOTE = "note"

        fun intent(ctx: Context, noteId: Long? = null) = Intent(ctx, FloatActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .apply { if (noteId != null) putExtra(EXTRA_NOTE, noteId) }

        /** Puts "Float a note" in the app icon's long-press menu (a dynamic shortcut, so the dev build's id is right). */
        fun addShortcut(ctx: Context) {
            runCatching {
                val sm = ctx.getSystemService(ShortcutManager::class.java) ?: return
                if (sm.dynamicShortcuts.any { it.id == SHORTCUT }) return
                val s = ShortcutInfo.Builder(ctx, SHORTCUT)
                    .setShortLabel("Float a note")
                    .setLongLabel("Float a note on screen")
                    .setIcon(Icon.createWithResource(ctx, R.drawable.ic_float))
                    .setIntent(Intent(ctx, FloatActivity::class.java).setAction(Intent.ACTION_VIEW))
                    .build()
                sm.addDynamicShortcuts(listOf(s))
            }
        }

        private const val SHORTCUT = "float_note"
    }
}

/** Quick Settings tile: Float a note (beta). Tapping again closes the panel. */
class FloatTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = if (NoteFloat.isShowing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { go() } else go()
    }

    private fun go() {
        val service = OfflineFlowService.instance
        if (service != null) {
            // The shade closes so the panel and the app under it can be seen.
            if (Build.VERSION.SDK_INT >= 31) service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            else @Suppress("DEPRECATION") sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
            NoteFloat.toggle(this)
            return
        }
        // Without the accessibility service, the see-through screen floats it (as an app overlay) and closes the shade,
        // or asks for "Display over other apps" first.
        val open = FloatActivity.intent(this)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(open)
    }
}
