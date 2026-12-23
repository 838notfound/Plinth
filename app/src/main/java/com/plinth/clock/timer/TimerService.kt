package com.plinth.clock.timer

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmService
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.ui.ClockActivity

/**
 * Lightweight foreground service kept alive while a timer or Pomodoro is running/paused
 * or while a completed timer/Pomodoro sound is actively looping until dismissed.
 * Uses separate channels and notification ID from AlarmService so alarms always interrupt cleanly.
 */
class TimerService : Service() {

    private var ringingWakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SYNC -> {
                val snap = TimerEngine.getSnapshot(this)
                when {
                    snap.status == TimerStatus.COMPLETED && snap.isRinging -> {
                        acquireRingingWakeLock()
                        startForeground(NOTIFICATION_ID, buildRingingNotification(snap))
                    }
                    snap.status == TimerStatus.RUNNING || snap.status == TimerStatus.PAUSED -> {
                        releaseRingingWakeLock()
                        startForeground(NOTIFICATION_ID, buildNotification(snap))
                    }
                    else -> {
                        releaseRingingWakeLock()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
            ACTION_PAUSE -> {
                releaseRingingWakeLock()
                val snap = TimerEngine.pause(this)
                startForeground(NOTIFICATION_ID, buildNotification(snap))
            }
            ACTION_RESUME -> {
                releaseRingingWakeLock()
                val snap = TimerEngine.resume(this)
                startForeground(NOTIFICATION_ID, buildNotification(snap))
            }
            ACTION_SKIP -> {
                releaseRingingWakeLock()
                val snap = TimerEngine.skipCurrent(this)
                if (snap.status == TimerStatus.RUNNING || snap.status == TimerStatus.PAUSED) {
                    startForeground(NOTIFICATION_ID, buildNotification(snap))
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                releaseRingingWakeLock()
                TimerEngine.reset(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> {
                releaseRingingWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseRingingWakeLock()
        super.onDestroy()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireRingingWakeLock() {
        releaseRingingWakeLock()
        val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Plinth:TimerRinging")
        wl.setReferenceCounted(false)
        val timeoutMs = AlarmService.computeAutoDismissTimeoutMs(PlinthPrefs.getAlarmAutoDismissMinutes(this))
        if (timeoutMs != null) {
            wl.acquire(timeoutMs + 10_000L)
        } else {
            wl.acquire()
        }
        ringingWakeLock = wl
    }

    private fun releaseRingingWakeLock() {
        val wl = ringingWakeLock
        ringingWakeLock = null
        if (wl != null && wl.isHeld) {
            try {
                wl.release()
            } catch (_: RuntimeException) {
            }
        }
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

    private fun buildRingingNotification(snap: TimerRuntimeSnapshot): Notification {
        ensureChannel()
        val openIntent = Intent(this, ClockActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(TimerEngine.EXTRA_PAGE, "timer")
        }
        val openPending = PendingIntent.getActivity(
            this,
            54,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dismissPending = PendingIntent.getService(
            this,
            55,
            Intent(this, TimerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = snap.label.ifBlank {
            snap.lastCompletedLabel.ifBlank {
                getString(if (snap.mode == TimerMode.POMODORO) R.string.timer_mode_pomodoro else R.string.timer_mode_standard)
            }
        }
        return NotificationCompat.Builder(this, RINGING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText(getString(R.string.timer_ringing_notification_text))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(openPending)
            .addAction(R.drawable.ic_close, getString(R.string.alarm_action_dismiss), dismissPending)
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
            if (nm.getNotificationChannel(RINGING_CHANNEL_ID) == null) {
                val ringingCh = NotificationChannel(
                    RINGING_CHANNEL_ID,
                    getString(R.string.timer_ringing_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(ringingCh)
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
        private const val RINGING_CHANNEL_ID = "plinth_timer_ringing"
        private const val NOTIFICATION_ID = 7101

        fun syncState(context: Context, snap: TimerRuntimeSnapshot) {
            val app = context.applicationContext
            val active = snap.status == TimerStatus.RUNNING ||
                snap.status == TimerStatus.PAUSED ||
                (snap.status == TimerStatus.COMPLETED && snap.isRinging)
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
