package com.plinth.clock.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmRepository
import com.plinth.clock.alarm.AlarmScheduler
import com.plinth.clock.alarm.AlarmService
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.databinding.ActivityAlarmRingBinding
import com.plinth.clock.prefs.PlinthPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AlarmRingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAlarmRingBinding
    private val handler = Handler(Looper.getMainLooper())
    private var alarmId: Int = -1

    private val finishReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            finish()
        }
    }

    private val timeTicker = object : Runnable {
        override fun run() {
            updateClockText()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val accent = PlinthPrefs.getAccentOption(this)
        setTheme(accent.clockThemeRes)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )

        super.onCreate(savedInstanceState)
        binding = ActivityAlarmRingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyImmersiveMode()
        BacklightController.forceRestoreOnAlarm(this)
        window.attributes = window.attributes.apply {
            screenBrightness = 0.7f
        }

        // Prevent accidental hardware back press from silencing an active alarm without choice.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // Intentionally ignored while alarm is ringing.
                }
            }
        )

        alarmId = intent.getIntExtra(AlarmScheduler.EXTRA_ALARM_ID, -1)
        val alarm = AlarmRepository(this).getById(alarmId)
        val accentColor = ContextCompat.getColor(this, accent.colorRes)

        binding.iconRingAlarm.setColorFilter(accentColor)
        binding.textRingLabel.setTextColor(accentColor)
        binding.textRingLabel.text = alarm?.label?.ifBlank { getString(R.string.alarm_default_label) }
            ?: getString(R.string.alarm_default_label)

        val snoozeMins = alarm?.snoozeMinutes ?: PlinthPrefs.getDefaultSnoozeMinutes(this)
        binding.textSnoozeLabel.text = getString(R.string.alarm_snooze_with_mins, snoozeMins)

        val cornerRadiusPx = CornerStyleHelper.radiusPx(this)
        CornerStyleHelper.apply(binding.btnRingSnooze, cornerRadiusPx)
        CornerStyleHelper.apply(binding.btnRingDismiss, cornerRadiusPx)
        val dismissBg = binding.btnRingDismiss.background.mutate() as? GradientDrawable
        dismissBg?.setColor(accentColor)

        binding.btnRingSnooze.setOnClickListener {
            sendServiceAction(AlarmService.ACTION_SNOOZE_ALARM)
            finish()
        }
        binding.btnRingDismiss.setOnClickListener {
            sendServiceAction(AlarmService.ACTION_DISMISS_ALARM)
            finish()
        }

        updateClockText()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(AlarmService.ACTION_ALARM_FINISHED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(finishReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(finishReceiver, filter)
        }
        handler.post(timeTicker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(timeTicker)
        try {
            unregisterReceiver(finishReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun updateClockText() {
        val now = Date()
        val use24h = PlinthPrefs.use24Hour(this)
        val pattern = if (use24h) "HH:mm" else "h:mm"
        binding.textRingTime.text = SimpleDateFormat(pattern, Locale.getDefault()).format(now)
        if (use24h) {
            binding.textRingAmpm.visibility = View.GONE
        } else {
            binding.textRingAmpm.visibility = View.VISIBLE
            binding.textRingAmpm.text =
                SimpleDateFormat("a", Locale.getDefault()).format(now).uppercase(Locale.getDefault())
        }
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, AlarmService::class.java).apply {
            this.action = action
        }
        startService(intent)
    }

    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }
}
