package com.plinth.clock.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import com.plinth.clock.R
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.timer.TimerEngine
import com.plinth.clock.ui.AlarmRingActivity
import com.plinth.clock.ui.ClockActivity
import java.io.File
import java.io.FileInputStream

class AlarmService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var toneGenerator: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var activeAlarm: AlarmItem? = null
    private var rampStartTimeMs = 0L

    private val volumeRampRunnable = object : Runnable {
        override fun run() {
            val player = mediaPlayer ?: return
            val elapsed = System.currentTimeMillis() - rampStartTimeMs
            val fraction = (elapsed.toFloat() / VOLUME_RAMP_DURATION_MS).coerceIn(0.05f, 1.0f)
            try {
                player.setVolume(fraction, fraction)
            } catch (_: IllegalStateException) {
                return
            }
            if (fraction < 1.0f) {
                handler.postDelayed(this, VOLUME_RAMP_STEP_MS)
            }
        }
    }

    private val fallbackToneRunnable = object : Runnable {
        override fun run() {
            try {
                toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600)
            } catch (_: RuntimeException) {
            }
            handler.postDelayed(this, 1200L)
        }
    }

    private val autoDismissRunnable = Runnable {
        val alarm = activeAlarm
        alarm?.let {
            AlarmScheduler.cancelSnooze(this, it.id)
            showMissedAlarmNotification(it)
        }
        sendFinishBroadcast()
        stopAlarmAndSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_ALARM -> {
                val alarmId = intent.getIntExtra(AlarmScheduler.EXTRA_ALARM_ID, -1)
                val alarm = AlarmRepository(this).getById(alarmId)
                if (alarm == null) {
                    stopAlarmAndSelf()
                    return START_NOT_STICKY
                }
                startAlarm(alarm)
            }
            ACTION_DISMISS_ALARM -> {
                activeAlarm?.let { AlarmScheduler.cancelSnooze(this, it.id) }
                sendFinishBroadcast()
                stopAlarmAndSelf()
            }
            ACTION_SNOOZE_ALARM -> {
                activeAlarm?.let { AlarmScheduler.scheduleSnooze(this, it) }
                sendFinishBroadcast()
                stopAlarmAndSelf()
            }
            else -> stopAlarmAndSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanupMediaAndVibrator()
        AlarmWakeLock.release()
        super.onDestroy()
    }

    private fun startAlarm(alarm: AlarmItem) {
        cleanupMediaAndVibrator()
        activeAlarm = alarm
        TimerEngine.onAlarmStarted(this)
        BacklightController.forceRestoreOnAlarm(this)

        val notification = buildNotification(alarm)
        startForeground(NOTIFICATION_ID, notification)

        requestAlarmAudioFocus()
        startAudio(alarm)
        if (alarm.vibrate) {
            startVibration()
        }

        val timeoutMs = computeAutoDismissTimeoutMs(PlinthPrefs.getAlarmAutoDismissMinutes(this))
        if (timeoutMs != null) {
            AlarmWakeLock.acquireCpuWakeLock(this, timeoutMs + 10_000L)
            handler.postDelayed(autoDismissRunnable, timeoutMs)
        }
    }

    private fun startAudio(alarm: AlarmItem) {
        val rawUri = alarm.ringtoneUri
        if (rawUri != null && rawUri.isEmpty()) {
            // Explicitly silent alarm.
            return
        }

        val candidates = ArrayList<Uri>()
        if (!rawUri.isNullOrBlank()) {
            val parsed = if (rawUri.startsWith("/")) {
                Uri.fromFile(File(rawUri))
            } else {
                Uri.parse(rawUri)
            }
            candidates.add(parsed)
        }
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)?.let { candidates.add(it) }
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let { candidates.add(it) }
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.let { candidates.add(it) }

        for (uri in candidates) {
            if (tryStartMediaPlayer(uri, alarm.volumeRamp)) {
                return
            }
        }

        // Last-resort tone fallback if device has no accessible ringtone URIs.
        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            handler.post(fallbackToneRunnable)
        } catch (_: RuntimeException) {
        }
    }

    private fun tryStartMediaPlayer(uri: Uri, volumeRamp: Boolean): Boolean {
        val player = MediaPlayer()
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            player.setAudioAttributes(attrs)
            val filePath = if ("file".equals(uri.scheme, ignoreCase = true)) uri.path else null
            if (!filePath.isNullOrBlank()) {
                FileInputStream(File(filePath)).use { fis ->
                    player.setDataSource(fis.fd)
                }
            } else {
                player.setDataSource(applicationContext, uri)
            }
            player.isLooping = true
            player.prepare()
            if (volumeRamp) {
                player.setVolume(0.05f, 0.05f)
                rampStartTimeMs = System.currentTimeMillis()
                handler.postDelayed(volumeRampRunnable, VOLUME_RAMP_STEP_MS)
            } else {
                player.setVolume(1.0f, 1.0f)
            }
            player.start()
            mediaPlayer = player
            true
        } catch (_: Exception) {
            try {
                player.release()
            } catch (_: Exception) {
            }
            false
        }
    }

    private fun startVibration() {
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator = vib
        val pattern = longArrayOf(0L, 500L, 500L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(pattern, 0)
        }
    }

    private fun requestAlarmAudioFocus() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager = am
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
    }

    private fun abandonAlarmAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }

    private fun buildNotification(alarm: AlarmItem): Notification {
        ensureNotificationChannel()

        val ringIntent = Intent(this, AlarmRingActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
        }
        val fullScreenPending = PendingIntent.getActivity(
            this,
            alarm.id,
            ringIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(this, AlarmService::class.java).apply {
            action = ACTION_SNOOZE_ALARM
        }
        val snoozePending = PendingIntent.getService(
            this,
            1,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(this, AlarmService::class.java).apply {
            action = ACTION_DISMISS_ALARM
        }
        val dismissPending = PendingIntent.getService(
            this,
            2,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val timeText = AlarmTimeCalculator.formatTime(alarm.hour, alarm.minute, PlinthPrefs.use24Hour(this))
        val title = alarm.label.ifBlank { getString(R.string.alarm_default_label) }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(title)
            .setContentText(timeText)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreenPending)
            .setFullScreenIntent(fullScreenPending, true)
            .addAction(R.drawable.ic_snooze, getString(R.string.alarm_action_snooze), snoozePending)
            .addAction(R.drawable.ic_close, getString(R.string.alarm_action_dismiss), dismissPending)
            .build()
    }

    private fun showMissedAlarmNotification(alarm: AlarmItem) {
        ensureNotificationChannel()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, ClockActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            alarm.id + 1000,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val timeText = AlarmTimeCalculator.formatTime(alarm.hour, alarm.minute, PlinthPrefs.use24Hour(this))
        val label = alarm.label.ifBlank { getString(R.string.alarm_default_label) }
        val notification = NotificationCompat.Builder(this, MISSED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(getString(R.string.alarm_auto_dismissed_title))
            .setContentText(getString(R.string.alarm_auto_dismissed_text, label, timeText))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        nm.notify(MISSED_NOTIFICATION_ID, notification)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.alarm_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(channel)
            }
            if (nm.getNotificationChannel(MISSED_CHANNEL_ID) == null) {
                val missedChannel = NotificationChannel(
                    MISSED_CHANNEL_ID,
                    getString(R.string.alarm_missed_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(missedChannel)
            }
        }
    }

    private fun sendFinishBroadcast() {
        sendBroadcast(Intent(ACTION_ALARM_FINISHED).setPackage(packageName))
    }

    private fun stopAlarmAndSelf() {
        cleanupMediaAndVibrator()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupMediaAndVibrator() {
        handler.removeCallbacks(autoDismissRunnable)
        handler.removeCallbacks(volumeRampRunnable)
        handler.removeCallbacks(fallbackToneRunnable)

        mediaPlayer?.let { player ->
            try {
                if (player.isPlaying) {
                    player.stop()
                }
            } catch (_: Exception) {
            }
            try {
                player.release()
            } catch (_: Exception) {
            }
        }
        mediaPlayer = null

        toneGenerator?.let { tg ->
            try {
                tg.stopTone()
                tg.release()
            } catch (_: Exception) {
            }
        }
        toneGenerator = null

        vibrator?.let { vib ->
            try {
                vib.cancel()
            } catch (_: Exception) {
            }
        }
        vibrator = null

        abandonAlarmAudioFocus()
    }

    companion object {
        const val ACTION_START_ALARM = "com.plinth.clock.action.START_ALARM"
        const val ACTION_DISMISS_ALARM = "com.plinth.clock.action.DISMISS_ALARM"
        const val ACTION_SNOOZE_ALARM = "com.plinth.clock.action.SNOOZE_ALARM"
        const val ACTION_ALARM_FINISHED = "com.plinth.clock.action.ALARM_FINISHED"

        private const val CHANNEL_ID = "plinth_alarm_ringing"
        private const val MISSED_CHANNEL_ID = "plinth_alarm_missed"
        private const val NOTIFICATION_ID = 7001
        private const val MISSED_NOTIFICATION_ID = 7002
        private const val VOLUME_RAMP_DURATION_MS = 30_000L
        private const val VOLUME_RAMP_STEP_MS = 500L

        fun computeAutoDismissTimeoutMs(minutes: Int): Long? {
            if (minutes <= 0) return null
            return minutes.coerceIn(1, 60) * 60_000L
        }
    }
}
