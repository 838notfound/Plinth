package com.plinth.clock.timer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.plinth.clock.R
import com.plinth.clock.ui.ClockActivity

/**
 * Lightweight silent foreground service kept alive ONLY while a timer or Pomodoro is running/paused.
 * Uses a completely separate channel and notification ID from AlarmService so alarms always interrupt cleanly.
 */
class TimerService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SYNC -> {
                val snap = TimerEngine.getSnapshot(this)
                if (snap.status == TimerStatus.RUNNING || snap.status == TimerStatus.PAUSED) {
                    startForeground(NOTIFICATION_ID, buildNotification(snap))
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_PAUSE -> {
                val snap = TimerEngine.pause(this)
                startForeground(NOTIFICATION_ID, buildNotification(snap))
            }
            ACTION_RESUME -> {
                val snap = TimerEngine.resume(this)
                startForeground(NOTIFICATION_ID, buildNotification(snap))
            }
            ACTION_SKIP -> {
                val snap = TimerEngine.skipCurrent(this)
                if (snap.status == TimerStatus.RUNNING || snap.status == TimerStatus.PAUSED) {
                    startForeground(NOTIFICATION_ID, buildNotification(snap))
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                TimerEngine.reset(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(snap: TimerRuntimeSnapshot): Notification {
        ensureChannel()
        val openIntent = Intent(this, ClockActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(TimerEngine.EXTRA_PAGE, "timer")
        }
        val openPending = PendingIntent.getActivity(
            this,
            51,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (snap.status == TimerStatus.RUNNING) ACTION_PAUSE else ACTION_RESUME
        val toggleLabel = getString(
            if (snap.status == TimerStatus.RUNNING) R.string.timer_pause else R.string.timer_resume
        )
        val togglePending = PendingIntent.getService(
            this,
            52,
            Intent(this, TimerService::class.java).apply { action = toggleAction },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val skipPending = PendingIntent.getService(
            this,
            53,
            Intent(this, TimerService::class.java).apply { action = ACTION_SKIP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = snap.label.ifBlank {
            getString(if (snap.mode == TimerMode.POMODORO) R.string.timer_mode_pomodoro else R.string.timer_mode_standard)
        }
        val stateText = getString(
            if (snap.status == TimerStatus.RUNNING) R.string.timer_status_running else R.string.timer_status_paused
        )
        val remainingText = TimerTimeFormatter.formatCountdownMillis(
            snap.computeRemainingMillis(TimerEngine.currentRealtimeMs())
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText("$stateText · $remainingText")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(
                if (snap.status == TimerStatus.RUNNING) R.drawable.ic_pause else R.drawable.ic_play_arrow,
                toggleLabel,
                togglePending
            )
            .addAction(R.drawable.ic_skip_next, getString(R.string.timer_skip), skipPending)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.timer_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    companion object {
        const val ACTION_SYNC = "com.plinth.clock.action.TIMER_SERVICE_SYNC"
        const val ACTION_PAUSE = "com.plinth.clock.action.TIMER_SERVICE_PAUSE"
        const val ACTION_RESUME = "com.plinth.clock.action.TIMER_SERVICE_RESUME"
        const val ACTION_SKIP = "com.plinth.clock.action.TIMER_SERVICE_SKIP"
        const val ACTION_STOP = "com.plinth.clock.action.TIMER_SERVICE_STOP"

        private const val CHANNEL_ID = "plinth_timer_active"
        private const val NOTIFICATION_ID = 7101

        fun syncState(context: Context, snap: TimerRuntimeSnapshot) {
            val app = context.applicationContext
            val active = snap.status == TimerStatus.RUNNING || snap.status == TimerStatus.PAUSED
            val intent = Intent(app, TimerService::class.java).apply { action = ACTION_SYNC }
            try {
                if (active) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        app.startForegroundService(intent)
                    } else {
                        app.startService(intent)
                    }
                } else {
                    app.stopService(intent)
                }
            } catch (_: Exception) {
            }
        }
    }
}
