package com.plinth.clock.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.SeekBar
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.viewpager2.widget.ViewPager2
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmScheduler
import com.plinth.clock.alarm.AlarmTimeCalculator
import com.plinth.clock.ambient.AmbientScheduleConfig
import com.plinth.clock.ambient.AmbientScheduleEvaluator
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.ambient.ProximityWakeManager
import com.plinth.clock.calendar.CalendarSyncScheduler
import com.plinth.clock.calendar.GoogleSyncClient
import com.plinth.clock.databinding.ActivityClockBinding
import com.plinth.clock.databinding.PageCalendarBinding
import com.plinth.clock.databinding.PageClockBinding
import com.plinth.clock.prefs.AccentOption
import com.plinth.clock.prefs.PlinthPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ClockActivity : AppCompatActivity() {

    private enum class DisplayState {
        NORMAL,
        AMBIENT_BLACKOUT,
        PROXIMITY_AWAKE
    }

    private lateinit var binding: ActivityClockBinding
    private lateinit var clockPageBinding: PageClockBinding
    private lateinit var calendarPageBinding: PageCalendarBinding
    private lateinit var calendarController: CalendarPageController
    private lateinit var proximityWakeManager: ProximityWakeManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentAccent: AccentOption = AccentOption.TEAL
    private var controlsVisible = false
    private var displayState = DisplayState.NORMAL
    private var isQuickDimActive = false
    private var isManualBlackout = false
    private var manualOverrideUntilScheduleExits = false
    private var burnInStepIndex = 0
    private var lastBurnInShiftTimeMs = 0L
    private var lastWindowBrightnessChangeMs = 0L

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateClockAndDate()
            evaluateAmbientSchedule()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateBatteryUi(intent)
        }
    }

    private val calendarUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            calendarController.refreshFromCacheOnly()
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateClockAndDate()
            maybeApplyBurnInShift()
            evaluateAmbientSchedule()
            scheduleNextTick()
        }
    }

    private val hideControlsRunnable = Runnable {
        setControlsVisible(false)
    }

    private val hideBlackoutHintRunnable = Runnable {
        binding.textBlackoutHint.animate()
            .alpha(0f)
            .setDuration(300L)
            .withEndAction { binding.textBlackoutHint.visibility = View.GONE }
            .start()
    }

    private val delayedRootBacklightOffRunnable = Runnable {
        if (displayState == DisplayState.AMBIENT_BLACKOUT && PlinthPrefs.isRootBacklightEnabled(this)) {
            BacklightController.turnBacklightOff(this) { success ->
                if (!success && displayState == DisplayState.AMBIENT_BLACKOUT) {
                    applyWindowBrightness(0.01f)
                }
            }
        }
    }

    private val proximityReBlackoutRunnable = Runnable {
        if (displayState == DisplayState.PROXIMITY_AWAKE) {
            if (controlsVisible) {
                scheduleProximityReBlackout()
            } else {
                enterBlackoutMode(manual = isManualBlackout)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        currentAccent = PlinthPrefs.getAccentOption(this)
        setTheme(currentAccent.clockThemeRes)
        super.onCreate(savedInstanceState)

        binding = ActivityClockBinding.inflate(layoutInflater)
        setContentView(binding.root)

        clockPageBinding = PageClockBinding.inflate(layoutInflater)
        calendarPageBinding = PageCalendarBinding.inflate(layoutInflater)

        calendarController = CalendarPageController(
            context = this,
            binding = calendarPageBinding,
            onOpenSettings = {
                manualOverrideUntilScheduleExits = false
                startActivity(Intent(this, SettingsActivity::class.java))
            }
        )

        setupViewPager()

        proximityWakeManager = ProximityWakeManager(this) {
            runOnUiThread { handleProximityWakeWave() }
        }

        BacklightController.restoreIfStuckZeroOnStartup(this)
        BacklightController.warmUpIfEnabled(this)
        CalendarSyncScheduler.scheduleOrCancel(this)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()
        setupControls()
        setupBlackoutGestures()
        applyAccentStyling()
        updateBrightnessUiAndWindow()
        updateAmbientStatusDisplay()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (displayState == DisplayState.AMBIENT_BLACKOUT) {
                        return
                    }
                    if (binding.clockViewPager.currentItem != 0) {
                        binding.clockViewPager.setCurrentItem(0, true)
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        )
    }

    override fun onStart() {
        super.onStart()
        val timeFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        registerReceiver(timeReceiver, timeFilter)

        val batteryIntent = registerReceiver(
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        updateBatteryUi(batteryIntent)

        val calFilter = IntentFilter(GoogleSyncClient.ACTION_CALENDAR_UPDATED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(calendarUpdateReceiver, calFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(calendarUpdateReceiver, calFilter)
        }
    }

    override fun onResume() {
        super.onResume()
        val latestAccent = PlinthPrefs.getAccentOption(this)
        if (latestAccent != currentAccent) {
            recreate()
            return
        }
        applyImmersiveMode()
        applyAccentStyling()
        updateClockAndDate()
        updateNextAlarmDisplay()
        updateAmbientStatusDisplay()
        updateBrightnessUiAndWindow()
        calendarController.reloadFromCacheAndMaybeSync()
        evaluateAmbientSchedule()
        scheduleNextTick()
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.removeCallbacks(hideControlsRunnable)
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)
        mainHandler.removeCallbacks(proximityReBlackoutRunnable)
        mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
        proximityWakeManager.stopListening()

        if (displayState != DisplayState.NORMAL || BacklightController.isBacklightCurrentlyZero()) {
            exitBlackoutMode(suppressCurrentSchedule = false)
        }
    }

    override fun onDestroy() {
        proximityWakeManager.stopListening()
        if (BacklightController.isBacklightCurrentlyZero()) {
            BacklightController.restoreOriginalBrightness(this)
        }
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(timeReceiver)
        } catch (_: IllegalArgumentException) {
        }
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: IllegalArgumentException) {
        }
        try {
            unregisterReceiver(calendarUpdateReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (displayState != DisplayState.NORMAL || BacklightController.isBacklightCurrentlyZero()) {
                exitBlackoutMode(suppressCurrentSchedule = true)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupViewPager() {
        binding.clockViewPager.adapter = ClockPagerAdapter(
            listOf(clockPageBinding.root, calendarPageBinding.root)
        )
        binding.clockViewPager.offscreenPageLimit = 1
        binding.clockViewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (position == 1) {
                    setControlsVisible(false)
                    calendarController.reloadFromCacheAndMaybeSync()
                }
            }
        })
    }

    private fun setupControls() {
        clockPageBinding.clockContentContainer.setOnClickListener {
            if (displayState != DisplayState.AMBIENT_BLACKOUT) {
                setControlsVisible(!controlsVisible)
                if (displayState == DisplayState.PROXIMITY_AWAKE) {
                    scheduleProximityReBlackout()
                }
            }
        }

        binding.controlsOverlay.setOnClickListener {
            setControlsVisible(false)
        }

        binding.btnAlarms.setOnClickListener {
            setControlsVisible(false)
            startActivity(Intent(this, AlarmListActivity::class.java))
        }

        binding.btnSettings.setOnClickListener {
            setControlsVisible(false)
            manualOverrideUntilScheduleExits = false
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnQuickDim.setOnClickListener {
            isQuickDimActive = !isQuickDimActive
            updateBrightnessUiAndWindow()
            resetControlsAutoHide()
        }

        binding.seekBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    isQuickDimActive = false
                    val percent = (progress + 1).coerceIn(1, 100)
                    PlinthPrefs.setDeskBrightness(this@ClockActivity, percent)
                    applyWindowBrightness((0.01f + (percent / 100f) * 0.99f).coerceIn(0.01f, 1.0f))
                    binding.textBrightnessPct.text = getString(R.string.clock_brightness_pct, percent)
                    resetControlsAutoHide()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                mainHandler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                resetControlsAutoHide()
            }
        })

        binding.btnBlackoutNow.setOnClickListener {
            manualOverrideUntilScheduleExits = false
            enterBlackoutMode(manual = true)
        }
    }

    private fun setupBlackoutGestures() {
        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    showBlackoutHintBriefly()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    exitBlackoutMode(suppressCurrentSchedule = true)
                    return true
                }
            }
        )
        binding.blackoutOverlay.setOnTouchListener { view, event ->
            detector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) {
                view.performClick()
            }
            true
        }
    }

    private fun evaluateAmbientSchedule() {
        val config = AmbientScheduleConfig(
            enabled = PlinthPrefs.isAmbientEnabled(this),
            startMinuteOfDay = PlinthPrefs.getAmbientStartMinutes(this),
            endMinuteOfDay = PlinthPrefs.getAmbientEndMinutes(this),
            activeDaysMask = PlinthPrefs.getAmbientDaysMask(this)
        )
        val withinSchedule = AmbientScheduleEvaluator.isWithinSchedule(config, System.currentTimeMillis())

        if (!withinSchedule) {
            manualOverrideUntilScheduleExits = false
            if (displayState != DisplayState.NORMAL && !isManualBlackout) {
                exitBlackoutMode(suppressCurrentSchedule = false)
            }
            return
        }

        if (displayState == DisplayState.NORMAL && !manualOverrideUntilScheduleExits) {
            enterBlackoutMode(manual = false)
        }
    }

    private fun enterBlackoutMode(manual: Boolean) {
        displayState = DisplayState.AMBIENT_BLACKOUT
        isManualBlackout = manual
        mainHandler.removeCallbacks(proximityReBlackoutRunnable)
        mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)

        setControlsVisible(false)
        binding.clockViewPager.isUserInputEnabled = false
        binding.blackoutOverlay.visibility = View.VISIBLE
        binding.textBlackoutHint.visibility = View.GONE

        val useRoot = PlinthPrefs.isRootBacklightEnabled(this)
        val useSleep = PlinthPrefs.useNonRootDisplaySleep(this)

        if (useRoot) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val elapsedSinceWindowChange = System.currentTimeMillis() - lastWindowBrightnessChangeMs
            val settleDelayMs = (450L - elapsedSinceWindowChange).coerceAtLeast(0L)
            if (settleDelayMs == 0L) {
                delayedRootBacklightOffRunnable.run()
            } else {
                mainHandler.postDelayed(delayedRootBacklightOffRunnable, settleDelayMs)
            }
        } else {
            if (useSleep) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            applyWindowBrightness(0.01f)
        }

        proximityWakeManager.startListening()
    }

    private fun handleProximityWakeWave() {
        if (displayState != DisplayState.AMBIENT_BLACKOUT) return

        displayState = DisplayState.PROXIMITY_AWAKE
        proximityWakeManager.stopListening()
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)

        binding.clockViewPager.setCurrentItem(0, false)
        binding.clockViewPager.isUserInputEnabled = true
        binding.blackoutOverlay.visibility = View.GONE
        binding.textBlackoutHint.visibility = View.GONE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val wakePct = PlinthPrefs.getAmbientWakeBrightness(this)
        if (PlinthPrefs.isRootBacklightEnabled(this)) {
            mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
            BacklightController.setWakeBrightness(this, wakePct) { success ->
                if (!success && displayState == DisplayState.PROXIMITY_AWAKE) {
                    val windowWake = (0.01f + (wakePct / 100f) * 0.99f).coerceIn(0.02f, 1.0f)
                    applyWindowBrightness(windowWake)
                }
            }
        } else {
            val windowWake = (0.01f + (wakePct / 100f) * 0.99f).coerceIn(0.02f, 1.0f)
            applyWindowBrightness(windowWake)
        }

        updateClockAndDate()
        updateNextAlarmDisplay()
        scheduleProximityReBlackout()
    }

    private fun scheduleProximityReBlackout() {
        mainHandler.removeCallbacks(proximityReBlackoutRunnable)
        val wakeMs = PlinthPrefs.getAmbientWakeSeconds(this) * 1000L
        mainHandler.postDelayed(proximityReBlackoutRunnable, wakeMs)
    }

    private fun exitBlackoutMode(suppressCurrentSchedule: Boolean) {
        displayState = DisplayState.NORMAL
        isManualBlackout = false
        if (suppressCurrentSchedule) {
            manualOverrideUntilScheduleExits = true
        }

        mainHandler.removeCallbacks(proximityReBlackoutRunnable)
        mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)
        proximityWakeManager.stopListening()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.clockViewPager.isUserInputEnabled = true
        binding.blackoutOverlay.visibility = View.GONE
        binding.textBlackoutHint.visibility = View.GONE

        if (PlinthPrefs.isRootBacklightEnabled(this) || BacklightController.isBacklightCurrentlyZero()) {
            BacklightController.restoreOriginalBrightness(this)
        }
        updateBrightnessUiAndWindow()
    }

    private fun showBlackoutHintBriefly() {
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)
        binding.textBlackoutHint.animate().cancel()
        binding.textBlackoutHint.alpha = 1f
        binding.textBlackoutHint.visibility = View.VISIBLE
        mainHandler.postDelayed(hideBlackoutHintRunnable, BLACKOUT_HINT_DURATION_MS)
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        mainHandler.removeCallbacks(hideControlsRunnable)
        binding.controlsOverlay.animate().cancel()
        if (visible) {
            binding.controlsOverlay.alpha = 0f
            binding.controlsOverlay.visibility = View.VISIBLE
            binding.controlsOverlay.animate()
                .alpha(1f)
                .setDuration(180L)
                .start()
            resetControlsAutoHide()
        } else if (binding.controlsOverlay.visibility == View.VISIBLE) {
            binding.controlsOverlay.animate()
                .alpha(0f)
                .setDuration(180L)
                .withEndAction { binding.controlsOverlay.visibility = View.GONE }
                .start()
        }
    }

    private fun resetControlsAutoHide() {
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (controlsVisible) {
            mainHandler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_MS)
        }
    }

    private fun applyAccentStyling() {
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        clockPageBinding.textDayOfWeek.setTextColor(accentColor)
        clockPageBinding.textClockAmpm.setTextColor(accentColor)
        calendarController.applyAccent(accentColor)
    }

    private fun updateBrightnessUiAndWindow() {
        val savedPercent = PlinthPrefs.getDeskBrightness(this)
        val effectivePercent = if (isQuickDimActive) QUICK_DIM_PERCENT else savedPercent
        binding.seekBrightness.progress = (savedPercent - 1).coerceIn(0, 99)
        binding.textBrightnessPct.text = getString(R.string.clock_brightness_pct, effectivePercent)
        binding.btnQuickDim.alpha = if (isQuickDimActive) 1.0f else 0.72f

        if (displayState == DisplayState.NORMAL) {
            val brightness = (0.01f + (effectivePercent / 100f) * 0.99f).coerceIn(0.01f, 1.0f)
            applyWindowBrightness(brightness)
        }
    }

    private fun applyWindowBrightness(brightness: Float) {
        lastWindowBrightnessChangeMs = System.currentTimeMillis()
        val params = window.attributes
        params.screenBrightness = brightness
        window.attributes = params
    }

    private fun updateClockAndDate() {
        val now = Date()
        val use24h = PlinthPrefs.use24Hour(this)
        val showSeconds = PlinthPrefs.showSeconds(this)

        val timePattern = if (use24h) "HH:mm" else "h:mm"
        val timeText = SimpleDateFormat(timePattern, Locale.getDefault()).format(now)
        clockPageBinding.textClockTime.text = timeText

        if (!use24h) {
            val amPmText = SimpleDateFormat("a", Locale.getDefault()).format(now).uppercase(Locale.getDefault())
            clockPageBinding.textClockAmpm.text = amPmText
            clockPageBinding.textClockAmpm.visibility = View.VISIBLE
        } else {
            clockPageBinding.textClockAmpm.visibility = View.GONE
        }

        if (showSeconds) {
            val secondsText = SimpleDateFormat("ss", Locale.getDefault()).format(now)
            clockPageBinding.textClockSeconds.text = secondsText
            clockPageBinding.textClockSeconds.visibility = View.VISIBLE
        } else {
            clockPageBinding.textClockSeconds.visibility = View.GONE
        }

        val hasSuffix = !use24h || showSeconds
        clockPageBinding.clockSuffixColumn.visibility = if (hasSuffix) View.VISIBLE else View.GONE
        clockPageBinding.textClockTime.gravity = if (hasSuffix) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.CENTER

        clockPageBinding.textDayOfWeek.text =
            SimpleDateFormat("EEEE", Locale.getDefault()).format(now).uppercase(Locale.getDefault())
        clockPageBinding.textDate.text =
            SimpleDateFormat("MMM d", Locale.getDefault()).format(now).uppercase(Locale.getDefault())
    }

    private fun updateBatteryUi(intent: Intent?) {
        if (intent == null) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val pct = if (level >= 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 0
        clockPageBinding.iconBattery.setImageResource(
            if (isCharging) R.drawable.ic_battery_charging else R.drawable.ic_battery_std
        )
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val secondaryColor = ContextCompat.getColor(this, R.color.plinth_text_secondary)
        clockPageBinding.iconBattery.setColorFilter(if (isCharging) accentColor else secondaryColor)
        clockPageBinding.textBattery.text = if (isCharging) {
            getString(R.string.clock_battery_charging, pct)
        } else {
            getString(R.string.clock_battery_pct, pct)
        }
    }

    private fun updateNextAlarmDisplay() {
        val next = AlarmScheduler.getNextScheduledAlarm(this)
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val mutedColor = ContextCompat.getColor(this, R.color.plinth_text_muted)
        val secondaryColor = ContextCompat.getColor(this, R.color.plinth_text_secondary)

        if (next == null) {
            clockPageBinding.iconNextAlarm.setColorFilter(mutedColor)
            clockPageBinding.textNextAlarm.setTextColor(mutedColor)
            clockPageBinding.textNextAlarm.text = getString(R.string.clock_no_alarms)
        } else {
            clockPageBinding.iconNextAlarm.setColorFilter(accentColor)
            clockPageBinding.textNextAlarm.setTextColor(secondaryColor)
            clockPageBinding.textNextAlarm.text = AlarmTimeCalculator.formatNextAlarmSummary(
                triggerMillis = next.triggerMillis,
                use24Hour = PlinthPrefs.use24Hour(this),
                isSnooze = next.isSnooze
            )
        }
    }

    private fun updateAmbientStatusDisplay() {
        val enabled = PlinthPrefs.isAmbientEnabled(this)
        val mutedColor = ContextCompat.getColor(this, R.color.plinth_text_muted)
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val secondaryColor = ContextCompat.getColor(this, R.color.plinth_text_secondary)

        if (!enabled) {
            clockPageBinding.iconAmbientStatus.setColorFilter(mutedColor)
            clockPageBinding.textAmbientStatus.setTextColor(mutedColor)
            clockPageBinding.textAmbientStatus.text = getString(R.string.clock_ambient_off)
            return
        }

        val use24h = PlinthPrefs.use24Hour(this)
        val start = AmbientScheduleEvaluator.formatMinuteOfDay(PlinthPrefs.getAmbientStartMinutes(this), use24h)
        val end = AmbientScheduleEvaluator.formatMinuteOfDay(PlinthPrefs.getAmbientEndMinutes(this), use24h)
        val base = getString(R.string.clock_ambient_armed, start, end)
        clockPageBinding.iconAmbientStatus.setColorFilter(accentColor)
        clockPageBinding.textAmbientStatus.setTextColor(secondaryColor)
        clockPageBinding.textAmbientStatus.text = if (PlinthPrefs.isRootBacklightEnabled(this)) {
            "$base · Root"
        } else {
            base
        }
    }

    private fun scheduleNextTick() {
        mainHandler.removeCallbacks(tickRunnable)
        val nowMs = System.currentTimeMillis()
        val delayMs = if (PlinthPrefs.showSeconds(this) && displayState != DisplayState.AMBIENT_BLACKOUT) {
            1000L - (nowMs % 1000L)
        } else {
            val msIntoMinute = nowMs % 60_000L
            val toNextMinute = 60_000L - msIntoMinute
            minOf(toNextMinute, 15_000L).coerceAtLeast(500L)
        }
        mainHandler.postDelayed(tickRunnable, delayMs)
    }

    private fun maybeApplyBurnInShift() {
        if (!PlinthPrefs.isBurnInShiftEnabled(this) || displayState == DisplayState.AMBIENT_BLACKOUT) {
            if (clockPageBinding.clockContentContainer.translationX != 0f ||
                clockPageBinding.clockContentContainer.translationY != 0f
            ) {
                clockPageBinding.clockContentContainer.animate().translationX(0f).translationY(0f).setDuration(300L).start()
                calendarPageBinding.calendarContentContainer.animate().translationX(0f).translationY(0f).setDuration(300L).start()
            }
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastBurnInShiftTimeMs < BURN_IN_INTERVAL_MS) return
        lastBurnInShiftTimeMs = now

        val maxShiftPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            10f,
            resources.displayMetrics
        )
        val pattern = BURN_IN_OFFSETS[burnInStepIndex % BURN_IN_OFFSETS.size]
        burnInStepIndex = (burnInStepIndex + 1) % BURN_IN_OFFSETS.size

        val tx = pattern.first * maxShiftPx
        val ty = pattern.second * maxShiftPx
        clockPageBinding.clockContentContainer.animate().translationX(tx).translationY(ty).setDuration(600L).start()
        calendarPageBinding.calendarContentContainer.animate().translationX(tx).translationY(ty).setDuration(600L).start()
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

    companion object {
        private const val CONTROLS_AUTO_HIDE_MS = 4000L
        private const val BLACKOUT_HINT_DURATION_MS = 1800L
        private const val BURN_IN_INTERVAL_MS = 60_000L
        private const val QUICK_DIM_PERCENT = 8

        private val BURN_IN_OFFSETS = arrayOf(
            0.0f to 0.0f,
            0.6f to 0.4f,
            1.0f to 0.0f,
            0.6f to -0.6f,
            0.0f to -0.8f,
            -0.6f to -0.6f,
            -1.0f to 0.0f,
            -0.6f to 0.6f,
            0.0f to 0.8f
        )
    }
}
