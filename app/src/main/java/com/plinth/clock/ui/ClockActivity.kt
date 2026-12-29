package com.plinth.clock.ui

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat
import androidx.viewpager2.widget.ViewPager2
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmScheduler
import com.plinth.clock.alarm.AlarmTimeCalculator
import com.plinth.clock.alarm.StorageAudioHelper
import com.plinth.clock.ambient.AmbientLightConfig
import com.plinth.clock.ambient.AmbientLightMonitor
import com.plinth.clock.ambient.AmbientScheduleConfig
import com.plinth.clock.ambient.AmbientScheduleEvaluator
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.ambient.ProximityWakeManager
import com.plinth.clock.calendar.CalendarAgendaItem
import com.plinth.clock.calendar.CalendarAgendaItemType
import com.plinth.clock.calendar.CalendarCacheSnapshot
import com.plinth.clock.calendar.CalendarDateHelper
import com.plinth.clock.calendar.CalendarSyncScheduler
import com.plinth.clock.calendar.GoogleSyncClient
import com.plinth.clock.databinding.ActivityClockBinding
import com.plinth.clock.databinding.PageCalendarBinding
import com.plinth.clock.databinding.PageClockBinding
import com.plinth.clock.databinding.PageMediaBinding
import com.plinth.clock.databinding.PageTimerBinding
import com.plinth.clock.media.MediaAction
import com.plinth.clock.media.MediaPlaybackState
import com.plinth.clock.media.MediaPlaybackStore
import com.plinth.clock.media.MediaTimeFormatter
import com.plinth.clock.prefs.AccentOption
import com.plinth.clock.prefs.ClockFontLoader
import com.plinth.clock.prefs.ClockVariableFontSpec
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.server.AlarmWebServer
import com.plinth.clock.server.AlarmWebServerService
import com.plinth.clock.server.SettingsApiCodec
import com.plinth.clock.timer.TimerEngine
import com.plinth.clock.timer.TimerStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class ClockActivity : AppCompatActivity() {

    private enum class DisplayState {
        NORMAL,
        AMBIENT_BLACKOUT,
        PROXIMITY_AWAKE
    }

    private lateinit var binding: ActivityClockBinding
    private lateinit var pagerAdapter: ClockPagerAdapter
    private lateinit var clockPageBinding: PageClockBinding
    private lateinit var timerPageBinding: PageTimerBinding
    private lateinit var calendarPageBinding: PageCalendarBinding
    private lateinit var mediaPageBinding: PageMediaBinding
    private lateinit var timerController: TimerPageController
    private lateinit var calendarController: CalendarPageController
    private lateinit var mediaController: MediaPageController
    private lateinit var proximityWakeManager: ProximityWakeManager
    private lateinit var ambientLightMonitor: AmbientLightMonitor
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentAccent: AccentOption = AccentOption.TEAL
    private var defaultClockTimeTypeface: Typeface? = null
    private var defaultClockAmPmTypeface: Typeface? = null
    private var defaultClockSecondsTypeface: Typeface? = null
    private var defaultDayOfWeekTypeface: Typeface? = null
    private var defaultDateTypeface: Typeface? = null
    private var appliedClockFontKey: String? = null
    private var appliedClockAxesKey: String? = null
    private var appliedFontToDate: Boolean? = null
    private var isActivityResumed = false
    private var controlsVisible = false
    private var displayState = DisplayState.NORMAL
    private var isQuickDimActive = false
    private var isManualBlackout = false
    private var manualOverrideUntilScheduleExits = false
    private var lightWantsBlackout = false
    private var manualOverrideUntilLightBright = false
    private var burnInStepIndex = 0
    private var lastBurnInShiftTimeMs = 0L
    private var lastWindowBrightnessChangeMs = 0L
    private var windowBrightnessAnimator: ValueAnimator? = null
    private var lastBatteryIntent: Intent? = null
    private var lastCalendarSnapshot = CalendarCacheSnapshot(emptyList(), emptyList(), 0L, "")
    private var mediaDismissState = ClockMediaDismissPolicy.State()
    private var isPausedCollapsePending = false
    private var currentPageOrder: List<ClockPagerPage> = ClockPageOrderHelper.DEFAULT_ORDER
    private var pendingPageOrderMediaActive: Boolean? = null
    private var lastMediaPriorityActive = false
    private var appliedCornerRadiusPx = -1f
    private var pendingClockAutoSizeListener: View.OnLayoutChangeListener? = null

    private val storagePermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            // Checked dynamically via StorageAudioHelper.hasStoragePermission when needed.
        }

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateClockAndDate()
            updateNextAlarmDisplay()
            updateTodayEventDisplay()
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

    private val alarmsChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateNextAlarmDisplay()
        }
    }

    private val mediaChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshMediaUi(resetDismiss = true)
        }
    }

    private val settingsChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            handleRemoteSettingsUpdated()
        }
    }

    private val timerUpdatedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshTimerUi()
        }
    }

    private val switchPageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pageKey = intent?.getStringExtra(TimerEngine.EXTRA_PAGE) ?: return
            val wake = intent.getBooleanExtra(TimerEngine.EXTRA_WAKE, true)
            switchToPageKey(pageKey, wake = wake, smooth = true)
        }
    }

    private val timerTickRunnable = object : Runnable {
        override fun run() {
            val snap = TimerEngine.getSnapshot(this@ClockActivity)
            if (!isActivityResumed || displayState == DisplayState.AMBIENT_BLACKOUT || snap.status != TimerStatus.RUNNING) {
                return
            }
            val nowRt = TimerEngine.currentRealtimeMs()
            timerController.updateTickOnly(snap, nowRt)
            val remainingMs = snap.computeRemainingMillis(nowRt)
            val delayMs = (remainingMs % 1000L).let { if (it in 50L..1000L) it else 250L }
            mainHandler.postDelayed(this, delayMs)
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateClockAndDate()
            updateNextAlarmDisplay()
            updateTodayEventDisplay()
            maybeApplyBurnInShift()
            if (PlinthPrefs.isLightBlackoutEnabled(this@ClockActivity)) {
                ambientLightMonitor.ensureActive()
            }
            evaluateAmbientSchedule()
            scheduleNextTick()
        }
    }

    private val mediaProgressRunnable = object : Runnable {
        override fun run() {
            val state = MediaPlaybackStore.getState()
            if (!isActivityResumed ||
                displayState == DisplayState.AMBIENT_BLACKOUT ||
                !state.active ||
                !state.isPlaying
            ) {
                return
            }
            val nowRt = MediaPlaybackStore.currentRealtimeMs()
            mediaController.updateProgressOnly(state, nowRt)
            if (clockPageBinding.panelClockMedia.visibility == View.VISIBLE) {
                renderClockMediaTimeOnly(state, nowRt)
            }
            scheduleNextMediaProgressTick(state.computePositionMillis(nowRt))
        }
    }

    private val collapsePausedClockMediaRunnable = Runnable {
        isPausedCollapsePending = false
        val state = MediaPlaybackStore.getState()
        if (state.active && !state.isPlaying) {
            mediaDismissState = mediaDismissState.copy(pausedCollapsed = true)
            refreshMediaUi(resetDismiss = false)
        }
    }

    private val calendarIdleTimeoutRunnable = Runnable {
        if (!isActivityResumed || displayState != DisplayState.NORMAL) return@Runnable
        if (!PlinthPrefs.isCalendarTimeoutEnabled(this)) return@Runnable
        if (currentPage() == ClockPagerPage.CALENDAR) {
            binding.clockViewPager.setCurrentItem(indexOfPage(ClockPagerPage.CLOCK), true)
        }
    }

    private val hideControlsRunnable = Runnable {
        setControlsVisible(false, dimBackIfBlackedOut = true)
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
            BacklightController.turnBacklightOff(
                context = this,
                animate = true,
                durationMs = DISPLAY_FADE_OFF_MS
            ) { success ->
                if (!success && displayState == DisplayState.AMBIENT_BLACKOUT) {
                    animateWindowBrightness(MIN_WINDOW_BRIGHTNESS, DISPLAY_FADE_OFF_MS)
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
        val intentPage = intent?.getStringExtra(TimerEngine.EXTRA_PAGE)?.let { ClockPagerPage.fromKey(it) }
        val savedPage = savedInstanceState?.getString(STATE_CURRENT_PAGE_KEY)?.let { ClockPagerPage.fromKey(it) }
        val initialPage = intentPage ?: savedPage ?: ClockPagerPage.CLOCK
        applyOrientationForPage(initialPage)
        currentAccent = PlinthPrefs.getAccentOption(this)
        setTheme(currentAccent.clockThemeRes)
        super.onCreate(savedInstanceState)

        binding = ActivityClockBinding.inflate(layoutInflater)
        setContentView(binding.root)

        timerPageBinding = PageTimerBinding.inflate(layoutInflater)
        clockPageBinding = PageClockBinding.inflate(layoutInflater)
        defaultClockTimeTypeface = clockPageBinding.textClockTime.typeface
        defaultClockAmPmTypeface = clockPageBinding.textClockAmpm.typeface
        defaultClockSecondsTypeface = clockPageBinding.textClockSeconds.typeface
        defaultDayOfWeekTypeface = clockPageBinding.textDayOfWeek.typeface
        defaultDateTypeface = clockPageBinding.textDate.typeface
        calendarPageBinding = PageCalendarBinding.inflate(layoutInflater)
        mediaPageBinding = PageMediaBinding.inflate(layoutInflater)

        timerController = TimerPageController(
            context = this,
            binding = timerPageBinding
        )

        calendarController = CalendarPageController(
            context = this,
            binding = calendarPageBinding,
            onOpenSettings = {
                manualOverrideUntilScheduleExits = false
                startActivity(Intent(this, SettingsActivity::class.java))
            },
            onSnapshotUpdated = { snapshot ->
                lastCalendarSnapshot = snapshot
                updateTodayEventDisplay()
            }
        )
        calendarController.restoreState(savedInstanceState)

        mediaController = MediaPageController(
            context = this,
            binding = mediaPageBinding,
            onAction = { action, seekPos ->
                dispatchMediaControl(action, seekPos)
            },
            onClear = {
                clearActiveMediaSession()
            }
        )

        setupViewPager(initialPage)

        proximityWakeManager = ProximityWakeManager(this) {
            runOnUiThread { handleProximityWakeWave() }
        }
        ambientLightMonitor = AmbientLightMonitor(
            context = this,
            configProvider = { buildAmbientLightConfig() },
            onLightStateChanged = { isDark, _ ->
                runOnUiThread { handleAmbientLightTransition(isDark) }
            }
        )

        BacklightController.restoreIfStuckZeroOnStartup(this)
        BacklightController.warmUpIfEnabled(this)
        CalendarSyncScheduler.scheduleOrCancel(this)
        AlarmWebServerService.syncServiceState(this)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()
        setupControls()
        setupBlackoutGestures()
        applyAccentStyling()
        applyCornerStyle()
        applyClockTypography()
        updateBrightnessUiAndWindow()
        updateTodayEventDisplay()
        refreshMediaUi(resetDismiss = false)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (displayState == DisplayState.AMBIENT_BLACKOUT) {
                        return
                    }
                    if (currentPage() != ClockPagerPage.CLOCK) {
                        binding.clockViewPager.setCurrentItem(indexOfPage(ClockPagerPage.CLOCK), true)
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val requestedPage = intent.getStringExtra(TimerEngine.EXTRA_PAGE) ?: return
        switchToPageKey(requestedPage, wake = true, smooth = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::binding.isInitialized) {
            outState.putString(STATE_CURRENT_PAGE_KEY, currentPage().key)
        }
        if (::calendarController.isInitialized) {
            calendarController.saveState(outState)
        }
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
        val alarmsFilter = IntentFilter(AlarmWebServer.ACTION_ALARMS_CHANGED)
        val mediaFilter = IntentFilter(MediaPlaybackStore.ACTION_MEDIA_CHANGED)
        val settingsFilter = IntentFilter(SettingsApiCodec.ACTION_SETTINGS_CHANGED)
        val timerFilter = IntentFilter(TimerEngine.ACTION_TIMER_UPDATED)
        val pageFilter = IntentFilter(TimerEngine.ACTION_SWITCH_PAGE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(calendarUpdateReceiver, calFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(alarmsChangedReceiver, alarmsFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(mediaChangedReceiver, mediaFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(settingsChangedReceiver, settingsFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(timerUpdatedReceiver, timerFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(switchPageReceiver, pageFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(calendarUpdateReceiver, calFilter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(alarmsChangedReceiver, alarmsFilter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(mediaChangedReceiver, mediaFilter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(settingsChangedReceiver, settingsFilter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(timerUpdatedReceiver, timerFilter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(switchPageReceiver, pageFilter)
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        val latestAccent = PlinthPrefs.getAccentOption(this)
        if (latestAccent != currentAccent) {
            recreate()
            return
        }
        applyImmersiveMode()
        applyAccentStyling()
        applyCornerStyle()
        applyClockTypography()
        updateClockAndDate()
        updateNextAlarmDisplay()
        updateTodayEventDisplay()
        updateBrightnessUiAndWindow()
        refreshMediaUi(resetDismiss = false)
        refreshTimerUi()
        calendarController.loadCacheAsync(andSyncIfStale = true)
        syncAmbientLightMonitor(reevaluate = false)
        evaluateAmbientSchedule()
        resetCalendarIdleTimeout()
        scheduleNextTick()
        maybePromptStoragePermission()
    }

    override fun onPause() {
        isActivityResumed = false
        super.onPause()
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.removeCallbacks(timerTickRunnable)
        mainHandler.removeCallbacks(mediaProgressRunnable)
        mainHandler.removeCallbacks(collapsePausedClockMediaRunnable)
        isPausedCollapsePending = false
        mainHandler.removeCallbacks(calendarIdleTimeoutRunnable)
        mainHandler.removeCallbacks(hideControlsRunnable)
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)
        mainHandler.removeCallbacks(proximityReBlackoutRunnable)
        mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
        proximityWakeManager.stopListening()
        ambientLightMonitor.stopListening()
        cancelDisplayFades()
        lightWantsBlackout = false
        manualOverrideUntilLightBright = false

        if (displayState != DisplayState.NORMAL || BacklightController.isBacklightDimmedOrFading()) {
            exitBlackoutMode(suppressCurrentSchedule = false, animate = false)
        }
    }

    override fun onDestroy() {
        cancelDisplayFades()
        proximityWakeManager.stopListening()
        ambientLightMonitor.stopListening()
        if (BacklightController.isBacklightDimmedOrFading()) {
            BacklightController.restoreOriginalBrightness(this, animate = false)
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
        try {
            unregisterReceiver(alarmsChangedReceiver)
        } catch (_: IllegalArgumentException) {
        }
        try {
            unregisterReceiver(mediaChangedReceiver)
        } catch (_: IllegalArgumentException) {
        }
        try {
            unregisterReceiver(settingsChangedReceiver)
        } catch (_: IllegalArgumentException) {
        }
        try {
            unregisterReceiver(timerUpdatedReceiver)
        } catch (_: IllegalArgumentException) {
        }
        try {
            unregisterReceiver(switchPageReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun handleRemoteSettingsUpdated() {
        val latestAccent = PlinthPrefs.getAccentOption(this)
        if (latestAccent != currentAccent) {
            recreate()
            return
        }
        applyClockTypography()
        applyCornerStyle()
        applyAutoLightButtonTint()
        updateClockAndDate()
        updateNextAlarmDisplay()
        updateTodayEventDisplay()
        updateBrightnessUiAndWindow()
        maybeApplyBurnInShift()
        syncAmbientLightMonitor(reevaluate = true)
        evaluateAmbientSchedule()
        calendarController.refreshFromCacheOnly()
        refreshMediaUi(resetDismiss = false)
        resetCalendarIdleTimeout()
        scheduleNextTick()
    }

    private fun maybePromptStoragePermission() {
        if (displayState != DisplayState.NORMAL) return
        if (StorageAudioHelper.hasStoragePermission(this) || PlinthPrefs.wasStoragePromptShown(this)) return

        PlinthPrefs.setStoragePromptShown(this, true)
        StoragePermissionPrompt.showDialog(
            context = this,
            onRequestLegacyRuntime = {
                storagePermLauncher.launch(StoragePermissionPrompt.LEGACY_PERMISSIONS)
            }
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
            if (displayState != DisplayState.AMBIENT_BLACKOUT) {
                updateClockAndDate()
                updateTodayEventDisplay()
                refreshMediaUi(resetDismiss = false)
                scheduleNextTick()
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev != null && ::binding.isInitialized &&
            displayState == DisplayState.NORMAL &&
            currentPage() == ClockPagerPage.CALENDAR
        ) {
            resetCalendarIdleTimeout()
        }
        return super.dispatchTouchEvent(ev)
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

    private fun applyOrientationForPage(page: ClockPagerPage) {
        val target = if (page == ClockPagerPage.CALENDAR) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (requestedOrientation != target) {
            requestedOrientation = target
        }
    }

    private fun pageEntriesForOrder(order: List<ClockPagerPage>): List<Pair<ClockPagerPage, View>> =
        order.map { page ->
            val view = when (page) {
                ClockPagerPage.TIMER -> timerPageBinding.root
                ClockPagerPage.CLOCK -> clockPageBinding.root
                ClockPagerPage.CALENDAR -> calendarPageBinding.root
                ClockPagerPage.MEDIA -> mediaPageBinding.root
            }
            page to view
        }

    private fun currentPage(): ClockPagerPage =
        currentPageOrder.getOrElse(binding.clockViewPager.currentItem) { ClockPagerPage.CLOCK }

    private fun indexOfPage(page: ClockPagerPage): Int =
        currentPageOrder.indexOf(page).takeIf { it >= 0 } ?: 1

    private fun applyPageOrderIfIdle(mediaPriorityActive: Boolean) {
        lastMediaPriorityActive = mediaPriorityActive
        if (!::pagerAdapter.isInitialized) return
        if (binding.clockViewPager.scrollState != ViewPager2.SCROLL_STATE_IDLE) {
            pendingPageOrderMediaActive = mediaPriorityActive
            return
        }
        pendingPageOrderMediaActive = null
        val targetOrder = ClockPageOrderHelper.computeOrder(
            prioritizeMedia = PlinthPrefs.isMediaPrioritizePageEnabled(this),
            mediaActive = mediaPriorityActive
        )
        if (targetOrder == currentPageOrder) return

        val stayingOnPage = currentPage()
        currentPageOrder = targetOrder
        val updated = pagerAdapter.updateOrder(pageEntriesForOrder(targetOrder))
        if (updated) {
            val newIndex = indexOfPage(stayingOnPage)
            if (binding.clockViewPager.currentItem != newIndex) {
                binding.clockViewPager.setCurrentItem(newIndex, false)
            }
            TimerEngine.setCurrentPage(stayingOnPage.key)
            applyOrientationForPage(stayingOnPage)
        }
    }

    private fun resetCalendarIdleTimeout() {
        mainHandler.removeCallbacks(calendarIdleTimeoutRunnable)
        if (isActivityResumed &&
            displayState == DisplayState.NORMAL &&
            PlinthPrefs.isCalendarTimeoutEnabled(this) &&
            ::binding.isInitialized &&
            currentPage() == ClockPagerPage.CALENDAR
        ) {
            val delayMs = PlinthPrefs.getCalendarTimeoutSeconds(this) * 1000L
            mainHandler.postDelayed(calendarIdleTimeoutRunnable, delayMs)
        }
    }

    private fun setupViewPager(initialPage: ClockPagerPage) {
        val mediaState = MediaPlaybackStore.getState()
        lastMediaPriorityActive = mediaState.active && mediaState.isPlaying
        currentPageOrder = ClockPageOrderHelper.computeOrder(
            prioritizeMedia = PlinthPrefs.isMediaPrioritizePageEnabled(this),
            mediaActive = lastMediaPriorityActive
        )
        pagerAdapter = ClockPagerAdapter(pageEntriesForOrder(currentPageOrder))
        binding.clockViewPager.adapter = pagerAdapter
        binding.clockViewPager.offscreenPageLimit = 3
        val safeInitialIndex = indexOfPage(initialPage)
        binding.clockViewPager.setCurrentItem(safeInitialIndex, false)
        TimerEngine.setCurrentPage(initialPage.key)
        binding.clockViewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                val page = currentPageOrder.getOrElse(position) { ClockPagerPage.CLOCK }
                TimerEngine.setCurrentPage(page.key)
                if (page != ClockPagerPage.CLOCK && controlsVisible) {
                    setControlsVisible(false)
                }
                resetCalendarIdleTimeout()
            }

            override fun onPageScrollStateChanged(state: Int) {
                val isScrolling = state != ViewPager2.SCROLL_STATE_IDLE
                val targetLayer = if (isScrolling) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
                if (timerPageBinding.root.layerType != targetLayer) {
                    timerPageBinding.root.setLayerType(targetLayer, null)
                }
                if (clockPageBinding.root.layerType != targetLayer) {
                    clockPageBinding.root.setLayerType(targetLayer, null)
                }
                if (calendarPageBinding.root.layerType != targetLayer) {
                    calendarPageBinding.root.setLayerType(targetLayer, null)
                }
                if (mediaPageBinding.root.layerType != targetLayer) {
                    mediaPageBinding.root.setLayerType(targetLayer, null)
                }
                if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    pendingPageOrderMediaActive?.let { applyPageOrderIfIdle(it) }
                    val page = currentPage()
                    applyOrientationForPage(page)
                    if (page == ClockPagerPage.CALENDAR) {
                        calendarController.syncIfStale()
                    }
                    resetCalendarIdleTimeout()
                }
            }
        })
    }

    private fun switchToPageKey(pageKey: String, wake: Boolean, smooth: Boolean) {
        val targetPage = ClockPagerPage.fromKey(pageKey) ?: return
        if (wake && displayState != DisplayState.NORMAL) {
            exitBlackoutMode(suppressCurrentSchedule = true, animate = true)
        }
        val targetIndex = indexOfPage(targetPage)
        applyOrientationForPage(targetPage)
        binding.clockViewPager.setCurrentItem(targetIndex, smooth)
        TimerEngine.setCurrentPage(targetPage.key)
        resetCalendarIdleTimeout()
    }

    private fun refreshTimerUi() {
        val snap = TimerEngine.getSnapshot(this)
        val nowRt = TimerEngine.currentRealtimeMs()
        timerController.render(snap, nowRt)
        mainHandler.removeCallbacks(timerTickRunnable)
        if (isActivityResumed && displayState != DisplayState.AMBIENT_BLACKOUT && snap.status == TimerStatus.RUNNING) {
            mainHandler.postDelayed(timerTickRunnable, 250L)
        }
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

        clockPageBinding.btnClockMediaPrev.setOnClickListener {
            dispatchMediaControl(MediaAction.PREVIOUS, null)
        }
        clockPageBinding.btnClockMediaPlayPause.setOnClickListener {
            dispatchMediaControl(MediaAction.TOGGLE, null)
        }
        clockPageBinding.btnClockMediaNext.setOnClickListener {
            dispatchMediaControl(MediaAction.NEXT, null)
        }
        clockPageBinding.btnClockMediaExpand.setOnClickListener {
            setControlsVisible(false)
            binding.clockViewPager.setCurrentItem(indexOfPage(ClockPagerPage.MEDIA), true)
        }
        clockPageBinding.btnClockMediaDismiss.setOnClickListener {
            mediaDismissState = mediaDismissState.copy(userDismissed = true)
            refreshMediaUi(resetDismiss = false)
        }

        binding.controlsOverlay.setOnClickListener {
            setControlsVisible(false, dimBackIfBlackedOut = true)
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

        binding.btnAutoLight.setOnClickListener {
            if (!ambientLightMonitor.isSensorAvailable()) {
                Toast.makeText(this, R.string.clock_auto_light_unavailable, Toast.LENGTH_SHORT).show()
                resetControlsAutoHide()
                return@setOnClickListener
            }
            val nextEnabled = !PlinthPrefs.isLightBlackoutEnabled(this)
            PlinthPrefs.setLightBlackoutEnabled(this, nextEnabled)
            manualOverrideUntilLightBright = false
            syncAmbientLightMonitor(reevaluate = true)
            applyAutoLightButtonTint()
            val msg = if (nextEnabled) {
                getString(R.string.clock_auto_light_on, PlinthPrefs.getLightOffLux(this))
            } else {
                getString(R.string.clock_auto_light_off)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            resetControlsAutoHide()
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
                    if (PlinthPrefs.isAutoBrightnessEnabled(this@ClockActivity)) {
                        PlinthPrefs.setAutoBrightnessEnabled(this@ClockActivity, false)
                        binding.seekBrightness.alpha = 1.0f
                    }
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
            if (displayState != DisplayState.NORMAL) {
                exitBlackoutMode(suppressCurrentSchedule = true)
                setControlsVisible(false, dimBackIfBlackedOut = false)
            } else {
                manualOverrideUntilScheduleExits = false
                manualOverrideUntilLightBright = false
                enterBlackoutMode(manual = true)
            }
        }
    }

    private fun setupBlackoutGestures() {
        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    setControlsVisible(!controlsVisible, dimBackIfBlackedOut = true)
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

    private fun buildAmbientLightConfig(): AmbientLightConfig = AmbientLightConfig(
        enabled = PlinthPrefs.isLightBlackoutEnabled(this),
        turnOffLux = PlinthPrefs.getLightOffLux(this).toFloat(),
        turnOnLux = PlinthPrefs.getLightOnLux(this).toFloat(),
        debounceMillis = PlinthPrefs.getLightDebounceSeconds(this) * 1000L
    )

    private fun isWithinActiveSchedule(): Boolean {
        val config = AmbientScheduleConfig(
            enabled = PlinthPrefs.isAmbientEnabled(this),
            startMinuteOfDay = PlinthPrefs.getAmbientStartMinutes(this),
            endMinuteOfDay = PlinthPrefs.getAmbientEndMinutes(this),
            activeDaysMask = PlinthPrefs.getAmbientDaysMask(this)
        )
        return AmbientScheduleEvaluator.isWithinSchedule(config, System.currentTimeMillis())
    }

    private fun syncAmbientLightMonitor(reevaluate: Boolean) {
        val shouldListen = isActivityResumed &&
            PlinthPrefs.isLightBlackoutEnabled(this) &&
            ambientLightMonitor.isSensorAvailable()
        if (shouldListen) {
            ambientLightMonitor.startListening(initialDark = lightWantsBlackout)
            if (reevaluate) {
                ambientLightMonitor.reevaluateNow()
            }
        } else {
            ambientLightMonitor.stopListening()
            val wasDark = lightWantsBlackout
            lightWantsBlackout = false
            manualOverrideUntilLightBright = false
            val scheduleHolding = isWithinActiveSchedule() && !manualOverrideUntilScheduleExits
            if (wasDark && displayState != DisplayState.NORMAL && !isManualBlackout && !scheduleHolding) {
                exitBlackoutMode(suppressCurrentSchedule = false)
            }
        }
    }

    private fun handleAmbientLightTransition(isDark: Boolean) {
        if (!isActivityResumed || !PlinthPrefs.isLightBlackoutEnabled(this)) return
        lightWantsBlackout = isDark
        if (isDark) {
            if (displayState == DisplayState.NORMAL && !manualOverrideUntilLightBright) {
                enterBlackoutMode(manual = false)
            }
        } else {
            manualOverrideUntilLightBright = false
            val scheduleHolding = isWithinActiveSchedule() && !manualOverrideUntilScheduleExits
            if (displayState != DisplayState.NORMAL && !isManualBlackout && !scheduleHolding) {
                exitBlackoutMode(suppressCurrentSchedule = false)
            }
        }
    }

    private fun evaluateAmbientSchedule() {
        val withinSchedule = isWithinActiveSchedule()

        if (!withinSchedule) {
            manualOverrideUntilScheduleExits = false
            val lightHolding = PlinthPrefs.isLightBlackoutEnabled(this) &&
                lightWantsBlackout &&
                !manualOverrideUntilLightBright
            if (displayState != DisplayState.NORMAL && !isManualBlackout && !lightHolding) {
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
        mainHandler.removeCallbacks(mediaProgressRunnable)
        mainHandler.removeCallbacks(timerTickRunnable)
        mainHandler.removeCallbacks(calendarIdleTimeoutRunnable)
        cancelDisplayFades()

        setControlsVisible(false)
        updateBlackoutToggleUi()
        binding.clockViewPager.isUserInputEnabled = false
        binding.textBlackoutHint.visibility = View.GONE

        val useRoot = PlinthPrefs.isRootBacklightEnabled(this)
        val useSleep = PlinthPrefs.useNonRootDisplaySleep(this)

        fadeBlackoutOverlay(toVisible = true, durationMs = DISPLAY_FADE_OFF_MS) {
            if (displayState == DisplayState.AMBIENT_BLACKOUT) {
                binding.clockViewPager.setCurrentItem(indexOfPage(ClockPagerPage.CLOCK), false)
                applyOrientationForPage(ClockPagerPage.CLOCK)
                if (!useRoot && useSleep) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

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
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            animateWindowBrightness(MIN_WINDOW_BRIGHTNESS, DISPLAY_FADE_OFF_MS)
        }

        proximityWakeManager.startListening()
        scheduleNextTick()
    }

    private fun handleProximityWakeWave() {
        if (displayState != DisplayState.AMBIENT_BLACKOUT) return

        displayState = DisplayState.PROXIMITY_AWAKE
        proximityWakeManager.stopListening()
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)
        cancelDisplayFades()

        binding.clockViewPager.setCurrentItem(indexOfPage(ClockPagerPage.CLOCK), false)
        applyOrientationForPage(ClockPagerPage.CLOCK)
        binding.clockViewPager.isUserInputEnabled = true
        binding.textBlackoutHint.visibility = View.GONE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val wakePct = PlinthPrefs.getAmbientWakeBrightness(this)
        val windowWake = (MIN_WINDOW_BRIGHTNESS + (wakePct / 100f) * 0.99f).coerceIn(0.02f, 1.0f)

        fadeBlackoutOverlay(toVisible = false, durationMs = DISPLAY_FADE_ON_MS)

        if (PlinthPrefs.isRootBacklightEnabled(this)) {
            mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
            BacklightController.setWakeBrightness(
                context = this,
                wakePercent = wakePct,
                animate = true,
                durationMs = DISPLAY_FADE_ON_MS
            ) { success ->
                if (!success && displayState == DisplayState.PROXIMITY_AWAKE) {
                    animateWindowBrightness(windowWake, DISPLAY_FADE_ON_MS)
                }
            }
        } else {
            animateWindowBrightness(windowWake, DISPLAY_FADE_ON_MS)
        }

        updateClockAndDate()
        updateNextAlarmDisplay()
        updateTodayEventDisplay()
        refreshMediaUi(resetDismiss = false)
        refreshTimerUi()
        updateBlackoutToggleUi()
        scheduleNextTick()
        scheduleProximityReBlackout()
    }

    private fun scheduleProximityReBlackout() {
        mainHandler.removeCallbacks(proximityReBlackoutRunnable)
        val wakeMs = PlinthPrefs.getAmbientWakeSeconds(this) * 1000L
        mainHandler.postDelayed(proximityReBlackoutRunnable, wakeMs)
    }

    private fun exitBlackoutMode(suppressCurrentSchedule: Boolean, animate: Boolean = true) {
        displayState = DisplayState.NORMAL
        isManualBlackout = false
        if (suppressCurrentSchedule) {
            if (isWithinActiveSchedule()) {
                manualOverrideUntilScheduleExits = true
            }
            if (PlinthPrefs.isLightBlackoutEnabled(this) && lightWantsBlackout) {
                manualOverrideUntilLightBright = true
            }
        }

        mainHandler.removeCallbacks(proximityReBlackoutRunnable)
        mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)
        proximityWakeManager.stopListening()
        cancelDisplayFades()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.clockViewPager.isUserInputEnabled = true
        binding.textBlackoutHint.visibility = View.GONE

        if (animate) {
            fadeBlackoutOverlay(toVisible = false, durationMs = DISPLAY_FADE_ON_MS)
        } else {
            binding.blackoutOverlay.alpha = 0f
            binding.blackoutOverlay.visibility = View.GONE
        }

        if (PlinthPrefs.isRootBacklightEnabled(this) || BacklightController.isBacklightDimmedOrFading()) {
            BacklightController.restoreOriginalBrightness(
                context = this,
                animate = animate,
                durationMs = DISPLAY_FADE_ON_MS
            )
        }
        updateBrightnessUiAndWindow(animate = animate)
        updateClockAndDate()
        updateNextAlarmDisplay()
        updateTodayEventDisplay()
        refreshMediaUi(resetDismiss = false)
        refreshTimerUi()
        updateBlackoutToggleUi()
        resetCalendarIdleTimeout()
        scheduleNextTick()
    }

    private fun cancelDisplayFades() {
        binding.blackoutOverlay.animate().cancel()
        windowBrightnessAnimator?.cancel()
        windowBrightnessAnimator = null
    }

    private fun fadeBlackoutOverlay(
        toVisible: Boolean,
        durationMs: Long,
        onEnd: (() -> Unit)? = null
    ) {
        val overlay = binding.blackoutOverlay
        overlay.animate().cancel()
        if (toVisible) {
            if (overlay.visibility == View.VISIBLE && overlay.alpha >= 0.99f) {
                onEnd?.invoke()
                return
            }
            if (overlay.visibility != View.VISIBLE) {
                overlay.alpha = 0f
                overlay.visibility = View.VISIBLE
            }
            overlay.animate()
                .alpha(1f)
                .setDuration(durationMs)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .withEndAction {
                    if (displayState == DisplayState.AMBIENT_BLACKOUT) {
                        overlay.alpha = 1f
                        onEnd?.invoke()
                    }
                }
                .start()
        } else {
            if (overlay.visibility != View.VISIBLE) {
                overlay.alpha = 0f
                onEnd?.invoke()
                return
            }
            overlay.animate()
                .alpha(0f)
                .setDuration(durationMs)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .withEndAction {
                    if (displayState != DisplayState.AMBIENT_BLACKOUT) {
                        overlay.alpha = 0f
                        overlay.visibility = View.GONE
                        onEnd?.invoke()
                    }
                }
                .start()
        }
    }

    private fun showBlackoutHintBriefly() {
        mainHandler.removeCallbacks(hideBlackoutHintRunnable)
        binding.textBlackoutHint.animate().cancel()
        binding.textBlackoutHint.alpha = 1f
        binding.textBlackoutHint.visibility = View.VISIBLE
        mainHandler.postDelayed(hideBlackoutHintRunnable, BLACKOUT_HINT_DURATION_MS)
    }

    private fun setControlsVisible(visible: Boolean, dimBackIfBlackedOut: Boolean = false) {
        val wasVisible = controlsVisible
        controlsVisible = visible
        mainHandler.removeCallbacks(hideControlsRunnable)
        binding.controlsOverlay.animate().cancel()
        if (visible) {
            updateBlackoutToggleUi()
            if (displayState == DisplayState.AMBIENT_BLACKOUT) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val wakePct = PlinthPrefs.getAmbientWakeBrightness(this)
                val peekWindow = (MIN_WINDOW_BRIGHTNESS + (wakePct / 100f) * 0.99f).coerceIn(0.18f, 1.0f)
                if (PlinthPrefs.isRootBacklightEnabled(this)) {
                    mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
                    BacklightController.setWakeBrightness(
                        context = this,
                        wakePercent = wakePct.coerceAtLeast(15),
                        animate = true,
                        durationMs = 220L
                    ) { success ->
                        if (!success && controlsVisible && displayState == DisplayState.AMBIENT_BLACKOUT) {
                            animateWindowBrightness(peekWindow, 220L)
                        }
                    }
                } else {
                    animateWindowBrightness(peekWindow, 220L)
                }
            }
            binding.controlsOverlay.alpha = 0f
            binding.controlsOverlay.visibility = View.VISIBLE
            binding.controlsOverlay.animate()
                .alpha(1f)
                .setDuration(180L)
                .start()
            resetControlsAutoHide()
        } else {
            if (binding.controlsOverlay.visibility == View.VISIBLE) {
                binding.controlsOverlay.animate()
                    .alpha(0f)
                    .setDuration(180L)
                    .withEndAction { binding.controlsOverlay.visibility = View.GONE }
                    .start()
            }
            if (wasVisible && dimBackIfBlackedOut && displayState == DisplayState.AMBIENT_BLACKOUT) {
                val useRoot = PlinthPrefs.isRootBacklightEnabled(this)
                val useSleep = PlinthPrefs.useNonRootDisplaySleep(this)
                if (useRoot) {
                    mainHandler.removeCallbacks(delayedRootBacklightOffRunnable)
                    mainHandler.postDelayed(delayedRootBacklightOffRunnable, 150L)
                } else {
                    animateWindowBrightness(MIN_WINDOW_BRIGHTNESS, DISPLAY_FADE_OFF_MS)
                    if (useSleep) {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        }
    }

    private fun updateBlackoutToggleUi() {
        val isBlackedOut = displayState != DisplayState.NORMAL
        val tintColor = ContextCompat.getColor(
            this,
            if (isBlackedOut) currentAccent.colorRes else R.color.plinth_text_primary
        )
        val iconRes = if (isBlackedOut) R.drawable.ic_visibility else R.drawable.ic_visibility_off
        binding.btnBlackoutNow.setText(
            if (isBlackedOut) R.string.action_blackout_off else R.string.action_blackout
        )
        binding.btnBlackoutNow.setTextColor(tintColor)
        binding.btnBlackoutNow.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        TextViewCompat.setCompoundDrawableTintList(binding.btnBlackoutNow, ColorStateList.valueOf(tintColor))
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
        timerController.applyAccent(accentColor)
        calendarController.applyAccent(accentColor)
        mediaController.applyAccent(accentColor)
        applyAutoLightButtonTint()
        updateBlackoutToggleUi()
        updateBatteryUi(lastBatteryIntent)
        updateNextAlarmDisplay()
        updateTodayEventDisplay()
        refreshMediaUi(resetDismiss = false)
    }

    private fun applyCornerStyle() {
        val radiusPx = CornerStyleHelper.radiusPx(this)
        if (abs(radiusPx - appliedCornerRadiusPx) < 0.01f) return
        appliedCornerRadiusPx = radiusPx
        CornerStyleHelper.apply(clockPageBinding.btnClockMediaPlayPause, radiusPx)
        timerController.applyCornerRadius(radiusPx)
        calendarController.applyCornerRadius(radiusPx)
        mediaController.applyCornerRadius(radiusPx)
    }

    private fun applyAutoLightButtonTint() {
        val enabled = PlinthPrefs.isLightBlackoutEnabled(this) && ambientLightMonitor.isSensorAvailable()
        val color = ContextCompat.getColor(
            this,
            if (enabled) currentAccent.colorRes else R.color.plinth_text_muted
        )
        binding.btnAutoLight.imageTintList = ColorStateList.valueOf(color)
        binding.btnAutoLight.alpha = if (enabled) 1.0f else 0.72f
    }

    private fun applyClockTypography() {
        val fontOption = PlinthPrefs.getClockFontOption(this)
        val axisOverrides = PlinthPrefs.getClockFontAxesFor(this, fontOption.key)
        val axesCacheKey = ClockVariableFontSpec.serializeAllAxes(mapOf(fontOption.key to axisOverrides))
        val applyToDate = PlinthPrefs.applyClockFontToDate(this)
        if (appliedClockFontKey == fontOption.key &&
            appliedClockAxesKey == axesCacheKey &&
            appliedFontToDate == applyToDate
        ) {
            return
        }
        appliedClockFontKey = fontOption.key
        appliedClockAxesKey = axesCacheKey
        appliedFontToDate = applyToDate

        val loaded = ClockFontLoader.loadClockTypefaces(this, fontOption, axisOverrides)
        val displayTypeface = loaded.display
        val labelTypeface = loaded.label

        clockPageBinding.textClockTime.typeface = displayTypeface ?: defaultClockTimeTypeface
        clockPageBinding.textClockTime.fontFeatureSettings = "tnum"
        clockPageBinding.textClockSeconds.typeface = displayTypeface ?: defaultClockSecondsTypeface
        clockPageBinding.textClockSeconds.fontFeatureSettings = "tnum"
        clockPageBinding.textClockAmpm.typeface = labelTypeface ?: defaultClockAmPmTypeface

        if (applyToDate && displayTypeface != null) {
            clockPageBinding.textDayOfWeek.typeface = labelTypeface ?: displayTypeface
            clockPageBinding.textDate.typeface = displayTypeface
        } else {
            clockPageBinding.textDayOfWeek.typeface = defaultDayOfWeekTypeface
            clockPageBinding.textDate.typeface = defaultDateTypeface
        }
        clockPageBinding.textClockTime.post { retriggerClockAutoSizeNow() }
    }

    private fun updateBrightnessUiAndWindow(animate: Boolean = false) {
        val autoBrightness = PlinthPrefs.isAutoBrightnessEnabled(this)
        val savedPercent = PlinthPrefs.getDeskBrightness(this)
        val effectivePercent = if (isQuickDimActive) QUICK_DIM_PERCENT else savedPercent
        val usingAuto = autoBrightness && !isQuickDimActive
        binding.seekBrightness.progress = (savedPercent - 1).coerceIn(0, 99)
        binding.seekBrightness.alpha = if (usingAuto) 0.45f else 1.0f
        binding.textBrightnessPct.text = if (usingAuto) {
            getString(R.string.clock_brightness_auto)
        } else {
            getString(R.string.clock_brightness_pct, effectivePercent)
        }
        binding.btnQuickDim.alpha = if (isQuickDimActive) 1.0f else 0.72f

        if (displayState == DisplayState.NORMAL) {
            if (usingAuto) {
                windowBrightnessAnimator?.cancel()
                windowBrightnessAnimator = null
                applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
            } else {
                val brightness = (MIN_WINDOW_BRIGHTNESS + (effectivePercent / 100f) * 0.99f)
                    .coerceIn(MIN_WINDOW_BRIGHTNESS, 1.0f)
                if (animate) {
                    animateWindowBrightness(brightness, DISPLAY_FADE_ON_MS)
                } else {
                    windowBrightnessAnimator?.cancel()
                    windowBrightnessAnimator = null
                    applyWindowBrightness(brightness)
                }
            }
        }
    }

    private fun animateWindowBrightness(targetBrightness: Float, durationMs: Long) {
        windowBrightnessAnimator?.cancel()
        val safeTarget = targetBrightness.coerceIn(MIN_WINDOW_BRIGHTNESS, 1.0f)
        val rawCurrent = window.attributes.screenBrightness
        val startBrightness = if (rawCurrent >= MIN_WINDOW_BRIGHTNESS) {
            rawCurrent
        } else {
            readSystemScreenBrightnessNormalized() ?: safeTarget
        }
        if (abs(startBrightness - safeTarget) < 0.005f || durationMs <= 0L) {
            applyWindowBrightness(safeTarget)
            return
        }
        windowBrightnessAnimator = ValueAnimator.ofFloat(startBrightness, safeTarget).apply {
            duration = durationMs
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                applyWindowBrightness(anim.animatedValue as Float)
            }
            start()
        }
    }

    private fun readSystemScreenBrightnessNormalized(): Float? = try {
        val raw = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        (MIN_WINDOW_BRIGHTNESS + (raw.coerceIn(0, 255) / 255f) * 0.99f)
            .coerceIn(MIN_WINDOW_BRIGHTNESS, 1.0f)
    } catch (_: Exception) {
        null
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
        if (::timerController.isInitialized) {
            timerController.updateCurrentClock()
        }
    }

    private fun updateBatteryUi(intent: Intent?) {
        if (intent == null) {
            binding.rowOverlayBattery.visibility = View.GONE
            return
        }
        lastBatteryIntent = intent
        binding.rowOverlayBattery.visibility = View.VISIBLE

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val pct = if (level >= 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 0
        binding.iconBattery.setImageResource(
            if (isCharging) R.drawable.ic_battery_charging else R.drawable.ic_battery_std
        )
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val secondaryColor = ContextCompat.getColor(this, R.color.plinth_text_secondary)
        binding.iconBattery.setColorFilter(if (isCharging) accentColor else secondaryColor)
        binding.textBattery.text = if (isCharging) {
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

    private fun updateTodayEventDisplay() {
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val media = MediaPlaybackStore.getState()
        if (media.active && media.isPlaying) {
            clockPageBinding.iconTodayEvents.setImageResource(R.drawable.ic_music_note)
            clockPageBinding.iconTodayEvents.setColorFilter(accentColor)
            clockPageBinding.textTodayHeader.setText(R.string.media_status_playing)
            clockPageBinding.textTodayHeader.setTextColor(accentColor)
            clockPageBinding.textTodayEventsEmpty.visibility = View.GONE
            clockPageBinding.todayEventPrimary.visibility = View.VISIBLE
            clockPageBinding.viewTodayEventBar.setBackgroundColor(accentColor)
            clockPageBinding.textTodayEventTime.visibility = View.GONE
            clockPageBinding.textTodayEventTitle.text =
                media.title.ifBlank { getString(R.string.media_empty_title) }
            clockPageBinding.textTodayEventSubtitle.text = media.artist
            clockPageBinding.textTodayEventSubtitle.visibility =
                if (media.artist.isBlank()) View.GONE else View.VISIBLE
            clockPageBinding.textTodayEventSecondary.visibility = View.GONE
            return
        }

        val nowMs = System.currentTimeMillis()
        val use24h = PlinthPrefs.use24Hour(this)
        val mutedColor = ContextCompat.getColor(this, R.color.plinth_text_muted)

        clockPageBinding.iconTodayEvents.setImageResource(R.drawable.ic_event)
        clockPageBinding.textTodayHeader.setText(R.string.clock_today_header)
        clockPageBinding.textTodayEventTime.visibility = View.VISIBLE
        clockPageBinding.textTodayEventSubtitle.visibility = View.GONE

        val summary = CalendarDateHelper.summarizeTodayUpcoming(lastCalendarSnapshot.items, nowMs)
        val upcoming = summary.upcomingItems

        if (upcoming.isEmpty()) {
            clockPageBinding.iconTodayEvents.setColorFilter(mutedColor)
            clockPageBinding.textTodayHeader.setTextColor(mutedColor)
            clockPageBinding.todayEventPrimary.visibility = View.GONE
            clockPageBinding.textTodayEventSecondary.visibility = View.GONE
            clockPageBinding.textTodayEventsEmpty.visibility = View.VISIBLE
            clockPageBinding.textTodayEventsEmpty.setText(
                if (summary.totalTodayCount > 0) {
                    R.string.clock_today_no_more_events
                } else {
                    R.string.clock_today_no_events
                }
            )
            return
        }

        val first = upcoming[0]
        clockPageBinding.iconTodayEvents.setColorFilter(accentColor)
        clockPageBinding.textTodayHeader.setTextColor(accentColor)
        clockPageBinding.textTodayEventsEmpty.visibility = View.GONE
        clockPageBinding.todayEventPrimary.visibility = View.VISIBLE

        clockPageBinding.viewTodayEventBar.setBackgroundColor(parseEventColorSafe(first.colorHex, accentColor))
        clockPageBinding.textTodayEventTime.text = formatEventTimeLabel(first, use24h, includeEnd = true)
        clockPageBinding.textTodayEventTitle.text = first.title

        if (upcoming.size >= 2) {
            val second = upcoming[1]
            val secondPrefix = formatEventTimeLabel(second, use24h, includeEnd = false)
            val secondSummary = "$secondPrefix · ${second.title}"
            clockPageBinding.textTodayEventSecondary.text = if (upcoming.size == 2) {
                getString(R.string.clock_today_next_single, secondSummary)
            } else {
                getString(R.string.clock_today_next_more, upcoming.size - 1, secondSummary)
            }
            clockPageBinding.textTodayEventSecondary.visibility = View.VISIBLE
        } else {
            clockPageBinding.textTodayEventSecondary.visibility = View.GONE
        }
    }

    private fun formatEventTimeLabel(
        item: CalendarAgendaItem,
        use24h: Boolean,
        includeEnd: Boolean
    ): String = when {
        item.type == CalendarAgendaItemType.BIRTHDAY -> getString(R.string.calendar_badge_birthday)
        item.type == CalendarAgendaItemType.TASK -> getString(R.string.calendar_badge_task)
        item.allDay -> getString(R.string.calendar_badge_all_day)
        else -> {
            val fmt = SimpleDateFormat(if (use24h) "HH:mm" else "h:mm a", Locale.getDefault())
            val startStr = fmt.format(Date(item.startMillis))
            if (includeEnd && item.endMillis > item.startMillis) {
                "$startStr – ${fmt.format(Date(item.endMillis))}"
            } else {
                startStr
            }
        }
    }

    private fun parseEventColorSafe(hex: String, fallback: Int): Int {
        if (hex.isBlank()) return fallback
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun dispatchMediaControl(action: MediaAction, seekPosMillis: Long?) {
        val (updated, _) = MediaPlaybackStore.dispatchControlAction(action, seekPosMillis)
        mediaDismissState = ClockMediaDismissPolicy.onMediaChanged(
            current = mediaDismissState,
            active = updated.active,
            isPlaying = updated.isPlaying
        )
        refreshMediaUi(resetDismiss = false)
    }

    private fun clearActiveMediaSession() {
        MediaPlaybackStore.clearSession()
        mediaDismissState = ClockMediaDismissPolicy.State()
        refreshMediaUi(resetDismiss = false)
    }

    private fun refreshMediaUi(resetDismiss: Boolean) {
        val state = MediaPlaybackStore.getState()
        if (resetDismiss) {
            val prev = mediaDismissState
            mediaDismissState = ClockMediaDismissPolicy.onMediaChanged(
                current = mediaDismissState,
                active = state.active,
                isPlaying = state.isPlaying
            )
            if (mediaDismissState != prev) {
                mainHandler.removeCallbacks(collapsePausedClockMediaRunnable)
                isPausedCollapsePending = false
            }
        }

        val nowRt = MediaPlaybackStore.currentRealtimeMs()
        mediaController.render(state, nowRt)

        val pausedRemainingMs = if (state.active && !state.isPlaying && mediaDismissState.shouldShowCompactMedia(state.active)) {
            val elapsedPausedMs = if (state.updatedAtWallMs > 0L) {
                (System.currentTimeMillis() - state.updatedAtWallMs).coerceAtLeast(0L)
            } else {
                0L
            }
            (PAUSED_COLLAPSE_DELAY_MS - elapsedPausedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        if (state.active && !state.isPlaying && mediaDismissState.shouldShowCompactMedia(state.active) && pausedRemainingMs == 0L) {
            mediaDismissState = mediaDismissState.copy(pausedCollapsed = true)
        }

        val showClockMedia = mediaDismissState.shouldShowCompactMedia(state.active)
        val prioritizeMedia = mediaDismissState.shouldPrioritizeMediaPage(state.active, state.isPlaying)
        applyPageOrderIfIdle(prioritizeMedia)
        applyClockSplit(showClockMedia)
        updateTodayEventDisplay()
        if (showClockMedia) {
            renderClockMediaPanel(state, nowRt)
            if (state.isPlaying) {
                mainHandler.removeCallbacks(collapsePausedClockMediaRunnable)
                isPausedCollapsePending = false
            } else if (!isPausedCollapsePending) {
                isPausedCollapsePending = true
                mainHandler.postDelayed(collapsePausedClockMediaRunnable, pausedRemainingMs)
            }
        } else {
            mainHandler.removeCallbacks(collapsePausedClockMediaRunnable)
            isPausedCollapsePending = false
        }

        if (isActivityResumed && displayState != DisplayState.AMBIENT_BLACKOUT && state.active && state.isPlaying) {
            scheduleNextMediaProgressTick(state.computePositionMillis(nowRt))
        } else {
            mainHandler.removeCallbacks(mediaProgressRunnable)
        }
    }

    private fun applyClockSplit(showMedia: Boolean) {
        val targetPercent = if (showMedia) 0.50f else 0.62f
        val mediaWasVisible = clockPageBinding.panelClockMedia.visibility == View.VISIBLE
        val lp = clockPageBinding.zoneGuideline.layoutParams as? ConstraintLayout.LayoutParams
        val splitChanged = lp != null && abs(lp.guidePercent - targetPercent) > 0.001f
        if (splitChanged && lp != null) {
            clockPageBinding.zoneGuideline.setGuidelinePercent(targetPercent)
            clockPageBinding.primaryClockZone.requestLayout()
            clockPageBinding.clockContentContainer.requestLayout()
        }

        if (showMedia) {
            clockPageBinding.panelIdleInfo.animate().cancel()
            clockPageBinding.panelIdleInfo.visibility = View.GONE
            if (clockPageBinding.panelClockMedia.visibility != View.VISIBLE) {
                clockPageBinding.panelClockMedia.animate().cancel()
                clockPageBinding.panelClockMedia.alpha = 0f
                clockPageBinding.panelClockMedia.visibility = View.VISIBLE
                clockPageBinding.panelClockMedia.animate().alpha(1f).setDuration(160L).start()
            }
        } else {
            clockPageBinding.panelClockMedia.animate().cancel()
            clockPageBinding.panelClockMedia.visibility = View.GONE
            if (clockPageBinding.panelIdleInfo.visibility != View.VISIBLE) {
                clockPageBinding.panelIdleInfo.animate().cancel()
                clockPageBinding.panelIdleInfo.alpha = 0f
                clockPageBinding.panelIdleInfo.visibility = View.VISIBLE
                clockPageBinding.panelIdleInfo.animate().alpha(1f).setDuration(160L).start()
            }
        }

        if (splitChanged) {
            scheduleClockAutoSizeRetrigger()
        } else if (!showMedia && mediaWasVisible) {
            clockPageBinding.textClockTime.post { retriggerClockAutoSizeNow() }
        }
    }

    private fun scheduleClockAutoSizeRetrigger() {
        val zone = clockPageBinding.primaryClockZone
        pendingClockAutoSizeListener?.let { zone.removeOnLayoutChangeListener(it) }
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int
            ) {
                v.removeOnLayoutChangeListener(this)
                if (pendingClockAutoSizeListener === this) {
                    pendingClockAutoSizeListener = null
                }
                clockPageBinding.textClockTime.post { retriggerClockAutoSizeNow() }
            }
        }
        pendingClockAutoSizeListener = listener
        zone.addOnLayoutChangeListener(listener)
    }

    private fun retriggerClockAutoSizeNow() {
        val tv = clockPageBinding.textClockTime
        if (tv.width <= 0) return
        TextViewCompat.setAutoSizeTextTypeWithDefaults(tv, TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, CLOCK_MAX_TEXT_SIZE_SP)
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            tv,
            CLOCK_MIN_TEXT_SIZE_SP,
            CLOCK_MAX_TEXT_SIZE_SP.toInt(),
            CLOCK_AUTO_SIZE_STEP_SP,
            TypedValue.COMPLEX_UNIT_SP
        )
        tv.requestLayout()
        tv.invalidate()
    }

    private fun renderClockMediaPanel(state: MediaPlaybackState, nowRt: Long) {
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val mutedColor = ContextCompat.getColor(this, R.color.plinth_text_muted)

        if (state.isPlaying) {
            clockPageBinding.iconClockMediaStatus.setColorFilter(accentColor)
            clockPageBinding.textClockMediaStatus.setTextColor(accentColor)
            clockPageBinding.textClockMediaStatus.setText(R.string.media_status_playing)
            clockPageBinding.btnClockMediaPlayPause.setImageResource(R.drawable.ic_pause)
        } else {
            clockPageBinding.iconClockMediaStatus.setColorFilter(mutedColor)
            clockPageBinding.textClockMediaStatus.setTextColor(mutedColor)
            clockPageBinding.textClockMediaStatus.setText(R.string.media_status_paused)
            clockPageBinding.btnClockMediaPlayPause.setImageResource(R.drawable.ic_play_arrow)
        }

        clockPageBinding.btnClockMediaPlayPause.imageTintList = ColorStateList.valueOf(accentColor)
        val strokePx = (1 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val frame = clockPageBinding.btnClockMediaPlayPause.background.mutate() as? GradientDrawable
        frame?.setStroke(strokePx, accentColor)

        clockPageBinding.textClockMediaTitle.text =
            state.title.ifBlank { getString(R.string.media_empty_title) }
        clockPageBinding.textClockMediaArtist.text = state.artist
        clockPageBinding.textClockMediaArtist.visibility =
            if (state.artist.isBlank()) View.GONE else View.VISIBLE

        renderClockMediaTimeOnly(state, nowRt)
    }

    private fun renderClockMediaTimeOnly(state: MediaPlaybackState, nowRt: Long) {
        if (!state.active) return
        val elapsed = MediaTimeFormatter.formatDurationMillis(state.computePositionMillis(nowRt))
        clockPageBinding.textClockMediaTime.text = if (state.durationMillis > 0L) {
            "$elapsed / ${MediaTimeFormatter.formatDurationMillis(state.durationMillis)}"
        } else {
            elapsed
        }
    }

    private fun scheduleNextMediaProgressTick(currentPosMs: Long) {
        mainHandler.removeCallbacks(mediaProgressRunnable)
        if (!isActivityResumed || displayState == DisplayState.AMBIENT_BLACKOUT) return
        val state = MediaPlaybackStore.getState()
        if (!state.active || !state.isPlaying) return
        val toNextSecond = (1000L - (currentPosMs % 1000L)).coerceIn(200L, 1000L)
        mainHandler.postDelayed(mediaProgressRunnable, toNextSecond)
    }

    private fun scheduleNextTick() {
        mainHandler.removeCallbacks(tickRunnable)
        if (!isActivityResumed) return
        val nowMs = System.currentTimeMillis()
        val delayMs = if (PlinthPrefs.showSeconds(this) && displayState != DisplayState.AMBIENT_BLACKOUT) {
            (1000L - (nowMs % 1000L) + 20L).coerceIn(50L, 1020L)
        } else {
            val msIntoMinute = nowMs % 60_000L
            val toNextMinute = (60_000L - msIntoMinute) + 25L
            minOf(toNextMinute, 15_000L).coerceAtLeast(100L)
        }
        mainHandler.postDelayed(tickRunnable, delayMs)
    }

    private fun maybeApplyBurnInShift() {
        if (!PlinthPrefs.isBurnInShiftEnabled(this) || displayState == DisplayState.AMBIENT_BLACKOUT) {
            if (clockPageBinding.clockContentContainer.translationX != 0f ||
                clockPageBinding.clockContentContainer.translationY != 0f
            ) {
                timerPageBinding.timerContentContainer.animate().translationX(0f).translationY(0f).setDuration(300L).start()
                clockPageBinding.clockContentContainer.animate().translationX(0f).translationY(0f).setDuration(300L).start()
                calendarPageBinding.calendarContentContainer.animate().translationX(0f).translationY(0f).setDuration(300L).start()
                mediaPageBinding.mediaContentContainer.animate().translationX(0f).translationY(0f).setDuration(300L).start()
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
        timerPageBinding.timerContentContainer.animate().translationX(tx).translationY(ty).setDuration(600L).start()
        clockPageBinding.clockContentContainer.animate().translationX(tx).translationY(ty).setDuration(600L).start()
        calendarPageBinding.calendarContentContainer.animate().translationX(tx).translationY(ty).setDuration(600L).start()
        mediaPageBinding.mediaContentContainer.animate().translationX(tx).translationY(ty).setDuration(600L).start()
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
        private const val STATE_CURRENT_PAGE_KEY = "state_current_page_key"
        private const val CONTROLS_AUTO_HIDE_MS = 4000L
        private const val BLACKOUT_HINT_DURATION_MS = 1800L
        private const val DISPLAY_FADE_OFF_MS = 550L
        private const val DISPLAY_FADE_ON_MS = 450L
        private const val MIN_WINDOW_BRIGHTNESS = 0.01f
        private const val BURN_IN_INTERVAL_MS = 60_000L
        private const val PAUSED_COLLAPSE_DELAY_MS = 15_000L
        private const val CLOCK_MIN_TEXT_SIZE_SP = 48
        private const val CLOCK_MAX_TEXT_SIZE_SP = 136f
        private const val CLOCK_AUTO_SIZE_STEP_SP = 2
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
