package com.tokalot.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Keeps big imports (WhatsApp chats, long recordings) transcribing when Tokalot is in the background, with a
 * progress notification and a Pause button (Shelby's pick, January 2027). Without it Android may stop the job once
 * the app is left, and it only carried on the next time Tokalot opened. It runs only while an import is being
 * transcribed and stops itself when none is. (Android 15 caps this kind of job at about 6 hours a day for apps that
 * target it; after that the job carries on while Tokalot is open.) If Android refuses to start it, the job still runs while Tokalot is open.
 */
class ImportService : Service() {

    companion object {
        private const val CHANNEL = "imports"
        private const val ID = 11
        private const val ACTION_PAUSE = "com.tokalot.app.PAUSE_IMPORT"
        private const val EXTRA_ID = "id"

        /** Starts the service (or refreshes its notification) when an import starts. */
        fun kick(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, ImportService::class.java)) }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private val tick = object : Runnable {
        override fun run() {
            if (!NoteImport.anyRunning()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
            runCatching { getSystemService(NotificationManager::class.java).notify(ID, build()) }
            main.postDelayed(this, 5_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE) {
            val id = intent.getLongExtra(EXTRA_ID, 0)
            val i = NoteImport.info(this, id)
            if (i?.chat != null) NoteImport.pauseVoice(this, id)
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Transcribing imports", NotificationManager.IMPORTANCE_LOW))
        if (!started) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(ID, build())
                started = true
            } catch (e: Exception) {
                // Android refused (background start rules, or the daily allowance for this kind of job used up).
                stopSelf()
                return START_NOT_STICKY
            }
            main.postDelayed(tick, 5_000)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { main.removeCallbacks(tick); super.onDestroy() }

    private fun build(): Notification {
        val i = NoteImport.firstRunning(this)
        val name = i?.o?.optString("name")?.ifEmpty { null } ?: i?.title ?: "a recording"
        val total = i?.o?.optInt("voiceCount", 0) ?: 0
        val done = if (i?.chat != null) total - NoteImport.remaining(i) else 0
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Transcribing $name")
            .setContentText(if (i?.chat != null) NoteImport.voiceStatus(i) else "Working on it…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        if (i?.chat != null && total > 0) b.setProgress(total, done, false) else b.setProgress(0, 0, true)
        if (i?.chat != null) {
            val pause = PendingIntent.getService(this, 3, Intent(this, ImportService::class.java).setAction(ACTION_PAUSE).putExtra(EXTRA_ID, i.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, "Pause", pause).build())
        }
        return b.build()
    }
}
