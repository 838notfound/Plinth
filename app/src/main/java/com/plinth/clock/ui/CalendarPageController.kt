package com.plinth.clock.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.plinth.clock.R
import com.plinth.clock.calendar.CalendarAgendaItem
import com.plinth.clock.calendar.CalendarAgendaItemType
import com.plinth.clock.calendar.CalendarCacheSnapshot
import com.plinth.clock.calendar.CalendarDateHelper
import com.plinth.clock.calendar.CalendarRepository
import com.plinth.clock.calendar.GoogleAuthManager
import com.plinth.clock.calendar.GoogleSyncClient
import com.plinth.clock.databinding.ItemCalendarDayBinding
import com.plinth.clock.databinding.PageCalendarBinding
import com.plinth.clock.prefs.PlinthPrefs
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class CalendarPageController(
    private val context: Context,
    private val binding: PageCalendarBinding,
    private val onOpenSettings: () -> Unit
) {

    private val repository = CalendarRepository(context)
    private val authManager = GoogleAuthManager(context)
    private val syncClient = GoogleSyncClient(context)

    private var accentColor: Int = ContextCompat.getColor(context, PlinthPrefs.getAccentOption(context).colorRes)
    private val agendaAdapter = AgendaAdapter(context, accentColor) { item ->
        showReadOnlyDetailsDialog(item)
    }

    private val dayCells = ArrayList<DayCellRef>(42)
    private val weekdayViews = ArrayList<TextView>(7)

    private var displayedYear: Int = 2026
    private var displayedMonthOneBased: Int = 1
    private var selectedDateKey: Int? = null
    private var isSyncing = false
    private var cachedSnapshot = repository.loadSnapshot()

    private data class DayCellRef(
        val binding: ItemCalendarDayBinding,
        var dateKey: Int = 0,
        var monthOffset: Int = 0
    )

    init {
        val now = Calendar.getInstance()
        displayedYear = now.get(Calendar.YEAR)
        displayedMonthOneBased = now.get(Calendar.MONTH) + 1

        buildWeekdayHeader()
        buildMonthGrid()

        binding.recyclerAgenda.layoutManager = LinearLayoutManager(context)
        binding.recyclerAgenda.adapter = agendaAdapter

        binding.btnMonthPrev.setOnClickListener { shiftMonth(-1) }
        binding.btnMonthNext.setOnClickListener { shiftMonth(1) }
        binding.btnCalendarToday.setOnClickListener { jumpToToday() }
        binding.btnAgendaShowAll.setOnClickListener {
            selectedDateKey = null
            renderAll()
        }
        binding.btnCalendarSync.setOnClickListener { triggerSync(manual = true) }
        binding.btnCalendarSettings.setOnClickListener { onOpenSettings() }
        binding.btnConnectGoogleInline.setOnClickListener { onOpenSettings() }
    }

    fun applyAccent(color: Int) {
        accentColor = color
        binding.btnCalendarToday.setTextColor(color)
        binding.textAgendaHeader.setTextColor(color)
        binding.btnConnectGoogleInline.setTextColor(color)
        val ctaBg = binding.btnConnectGoogleInline.background.mutate() as? GradientDrawable
        ctaBg?.setStroke((1 * context.resources.displayMetrics.density).toInt(), color)
        agendaAdapter.updateAccentColor(color)
        renderAll()
    }

    fun reloadFromCacheAndMaybeSync() {
        cachedSnapshot = repository.loadSnapshot()
        updateWeekdayHeaderLabels()
        renderAll()

        if (authManager.isSignedIn()) {
            val intervalMin = PlinthPrefs.getCalendarSyncIntervalMinutes(context)
            if (intervalMin > 0) {
                val ageMs = System.currentTimeMillis() - cachedSnapshot.lastSyncMillis
                if (cachedSnapshot.lastSyncMillis == 0L || ageMs >= intervalMin * 60_000L) {
                    triggerSync(manual = false)
                }
            }
        }
    }

    fun refreshFromCacheOnly() {
        cachedSnapshot = repository.loadSnapshot()
        renderAll()
    }

    fun triggerSync(manual: Boolean) {
        if (isSyncing) return
        if (!authManager.isSignedIn()) {
            if (manual) {
                Toast.makeText(context, R.string.calendar_not_connected_toast, Toast.LENGTH_SHORT).show()
            }
            return
        }
        isSyncing = true
        binding.btnCalendarSync.alpha = 0.45f
        binding.textAgendaSyncStatus.text = context.getString(R.string.calendar_syncing)

        syncClient.syncNowAsync { result ->
            isSyncing = false
            binding.btnCalendarSync.alpha = 1.0f
            cachedSnapshot = repository.loadSnapshot()
            renderAll()

            if (manual) {
                val msg = if (result.success) {
                    result.warningMessage?.let {
                        context.getString(R.string.calendar_sync_partial, result.itemCount, it)
                    } ?: context.getString(R.string.calendar_sync_done, result.itemCount)
                } else {
                    context.getString(R.string.calendar_sync_failed, result.errorMessage ?: "Error")
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun shiftMonth(deltaMonths: Int) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayedYear)
            set(Calendar.MONTH, displayedMonthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, deltaMonths)
        }
        displayedYear = cal.get(Calendar.YEAR)
        displayedMonthOneBased = cal.get(Calendar.MONTH) + 1
        renderAll()
    }

    private fun jumpToToday() {
        val now = Calendar.getInstance()
        displayedYear = now.get(Calendar.YEAR)
        displayedMonthOneBased = now.get(Calendar.MONTH) + 1
        selectedDateKey = null
        renderAll()
    }

    private fun buildWeekdayHeader() {
        weekdayViews.clear()
        binding.weekdayHeaderRow.removeAllViews()
        val secondary = ContextCompat.getColor(context, R.color.plinth_text_muted)
        for (i in 0 until 7) {
            val tv = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                gravity = Gravity.CENTER
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(secondary)
            }
            weekdayViews.add(tv)
            binding.weekdayHeaderRow.addView(tv)
        }
        updateWeekdayHeaderLabels()
    }

    private fun updateWeekdayHeaderLabels() {
        val startMon = PlinthPrefs.isCalendarWeekStartMonday(context)
        val labels = if (startMon) {
            arrayOf("M", "T", "W", "T", "F", "S", "S")
        } else {
            arrayOf("S", "M", "T", "W", "T", "F", "S")
        }
        for (i in 0 until 7) {
            weekdayViews[i].text = labels[i]
        }
    }

    private fun buildMonthGrid() {
        dayCells.clear()
        binding.calendarGridRows.removeAllViews()
        val inflater = LayoutInflater.from(context)

        for (rowIdx in 0 until 6) {
            val rowLayout = LinearLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
                orientation = LinearLayout.HORIZONTAL
            }
            for (colIdx in 0 until 7) {
                val cellBinding = ItemCalendarDayBinding.inflate(inflater, rowLayout, false)
                cellBinding.root.layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                )
                val ref = DayCellRef(cellBinding)
                cellBinding.root.setOnClickListener {
                    if (ref.monthOffset != 0) {
                        shiftMonth(ref.monthOffset)
                    }
                    selectedDateKey = if (selectedDateKey == ref.dateKey) null else ref.dateKey
                    renderAll()
                }
                dayCells.add(ref)
                rowLayout.addView(cellBinding.root)
            }
            binding.calendarGridRows.addView(rowLayout)
        }
    }

    private fun renderAll() {
        renderMonthGrid()
        renderAgenda()
    }

    private fun renderMonthGrid() {
        val nowCal = Calendar.getInstance()
        val todayKey = CalendarDateHelper.toDateKey(nowCal)
        val isCurrentMonth = displayedYear == nowCal.get(Calendar.YEAR) &&
            displayedMonthOneBased == (nowCal.get(Calendar.MONTH) + 1)

        val monthCal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayedYear)
            set(Calendar.MONTH, displayedMonthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        binding.textCalendarMonthTitle.text =
            SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(monthCal.time).uppercase(Locale.getDefault())
        binding.btnCalendarToday.visibility = if (!isCurrentMonth || selectedDateKey != null) View.VISIBLE else View.GONE

        val firstDayOfWeek = monthCal.get(Calendar.DAY_OF_WEEK) // Sun=1..Sat=7
        val weekStartMonday = PlinthPrefs.isCalendarWeekStartMonday(context)
        val leadingEmpty = if (weekStartMonday) {
            (firstDayOfWeek - Calendar.MONDAY + 7) % 7
        } else {
            (firstDayOfWeek - Calendar.SUNDAY + 7) % 7
        }

        val gridCursor = (monthCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -leadingEmpty)
        }

        val markers = CalendarDateHelper.buildMarkersForMonth(
            items = cachedSnapshot.items,
            year = displayedYear,
            monthOneBased = displayedMonthOneBased
        )

        val primaryText = ContextCompat.getColor(context, R.color.plinth_text_clock_default)
        val disabledText = ContextCompat.getColor(context, R.color.plinth_text_disabled)
        val birthdayColor = if (accentColor == ContextCompat.getColor(context, R.color.plinth_accent_amber)) {
            ContextCompat.getColor(context, R.color.plinth_accent_red)
        } else {
            ContextCompat.getColor(context, R.color.plinth_accent_amber)
        }
        val taskColor = ContextCompat.getColor(context, R.color.plinth_accent_blue_grey)

        for (i in 0 until 42) {
            val ref = dayCells[i]
            val cellYear = gridCursor.get(Calendar.YEAR)
            val cellMonth = gridCursor.get(Calendar.MONTH) + 1
            val cellDay = gridCursor.get(Calendar.DAY_OF_MONTH)
            val key = CalendarDateHelper.toDateKey(cellYear, cellMonth, cellDay)

            val monthOffset = when {
                cellYear == displayedYear && cellMonth == displayedMonthOneBased -> 0
                (cellYear < displayedYear) || (cellYear == displayedYear && cellMonth < displayedMonthOneBased) -> -1
                else -> 1
            }

            ref.dateKey = key
            ref.monthOffset = monthOffset
            val cell = ref.binding
            cell.textDayNumber.text = cellDay.toString()

            val isToday = key == todayKey
            val isSelected = selectedDateKey == key

            when {
                isToday -> {
                    val todayDrawable = ContextCompat.getDrawable(context, R.drawable.bg_calendar_today)?.mutate() as? GradientDrawable
                    todayDrawable?.setStroke((1 * context.resources.displayMetrics.density).toInt(), accentColor)
                    cell.root.background = todayDrawable
                    cell.textDayNumber.setTextColor(accentColor)
                    cell.textDayNumber.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                isSelected -> {
                    cell.root.setBackgroundResource(R.drawable.bg_calendar_selected)
                    cell.textDayNumber.setTextColor(primaryText)
                    cell.textDayNumber.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                else -> {
                    cell.root.setBackgroundResource(0)
                    cell.textDayNumber.setTextColor(if (monthOffset == 0) primaryText else disabledText)
                    cell.textDayNumber.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                }
            }

            val dayMarkers = markers[key]
            cell.dotEvent.visibility = if (dayMarkers?.hasEvent == true) View.VISIBLE else View.GONE
            cell.dotBirthday.visibility = if (dayMarkers?.hasBirthday == true) View.VISIBLE else View.GONE
            cell.dotTask.visibility = if (dayMarkers?.hasTask == true) View.VISIBLE else View.GONE

            cell.dotEvent.setColorFilter(accentColor)
            cell.dotBirthday.setColorFilter(birthdayColor)
            cell.dotTask.setColorFilter(taskColor)

            gridCursor.add(Calendar.DAY_OF_YEAR, 1)
        }
    }

    private fun renderAgenda() {
        val now = Calendar.getInstance()
        val todayKey = CalendarDateHelper.toDateKey(now)
        val lookaheadOption = PlinthPrefs.getCalendarLookaheadOption(context)
        val includeUndated = PlinthPrefs.includeUndatedTasks(context) && PlinthPrefs.isSyncTasksEnabled(context)

        val selected = selectedDateKey
        val filteredItems = if (selected != null) {
            binding.textAgendaHeader.text = formatDayHeaderLabel(selected, todayKey)
            binding.btnAgendaShowAll.visibility = View.VISIBLE
            CalendarDateHelper.filterForSpecificDay(cachedSnapshot.items, selected)
        } else {
            val endKey = CalendarDateHelper.computeLookaheadEndDateKey(todayKey, lookaheadOption)
            binding.textAgendaHeader.text = formatLookaheadHeader(lookaheadOption)
            binding.btnAgendaShowAll.visibility = View.GONE
            CalendarDateHelper.filterForRange(cachedSnapshot.items, todayKey, endKey, includeUndated)
        }

        if (!isSyncing) {
            binding.textAgendaSyncStatus.text = formatSyncStatus(cachedSnapshot)
        }

        val isSignedIn = authManager.isSignedIn()
        if (filteredItems.isEmpty()) {
            binding.recyclerAgenda.visibility = View.GONE
            binding.emptyAgendaContainer.visibility = View.VISIBLE
            if (!isSignedIn) {
                binding.textAgendaEmpty.setText(R.string.calendar_not_connected_empty)
                binding.btnConnectGoogleInline.visibility = View.VISIBLE
            } else {
                binding.textAgendaEmpty.text = if (selected != null) {
                    context.getString(R.string.calendar_empty_day)
                } else {
                    context.getString(R.string.calendar_empty_range)
                }
                binding.btnConnectGoogleInline.visibility = View.GONE
            }
            agendaAdapter.submitRows(emptyList())
            return
        }

        binding.emptyAgendaContainer.visibility = View.GONE
        binding.recyclerAgenda.visibility = View.VISIBLE

        val rows = ArrayList<AgendaRow>()
        if (selected != null) {
            for (item in filteredItems) {
                rows.add(AgendaRow.EventItem(item))
            }
        } else {
            var lastDayKey = -1
            for (item in filteredItems) {
                val bucketKey = if (item.isUndatedTask) {
                    -2
                } else {
                    maxOf(item.startDateKey, todayKey)
                }
                if (bucketKey != lastDayKey) {
                    lastDayKey = bucketKey
                    val label = if (bucketKey == -2) {
                        context.getString(R.string.calendar_tasks_no_due_date)
                    } else {
                        formatDayHeaderLabel(bucketKey, todayKey)
                    }
                    rows.add(AgendaRow.DayHeader(label))
                }
                rows.add(AgendaRow.EventItem(item))
            }
        }
        agendaAdapter.submitRows(rows)
    }

    private fun formatLookaheadHeader(option: String): String = when (option) {
        PlinthPrefs.LOOKAHEAD_7_DAYS -> context.getString(R.string.calendar_header_7d)
        PlinthPrefs.LOOKAHEAD_14_DAYS -> context.getString(R.string.calendar_header_14d)
        PlinthPrefs.LOOKAHEAD_30_DAYS -> context.getString(R.string.calendar_header_30d)
        PlinthPrefs.LOOKAHEAD_60_DAYS -> context.getString(R.string.calendar_header_60d)
        PlinthPrefs.LOOKAHEAD_MONTH_END -> context.getString(R.string.calendar_header_month_end)
        else -> context.getString(R.string.calendar_header_14d)
    }

    private fun formatSyncStatus(snapshot: CalendarCacheSnapshot): String {
        if (!authManager.isSignedIn()) return context.getString(R.string.calendar_status_not_connected)
        if (snapshot.lastSyncMillis <= 0L) return context.getString(R.string.calendar_status_never_synced)
        val pattern = if (PlinthPrefs.use24Hour(context)) "HH:mm" else "h:mm a"
        val timeText = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(snapshot.lastSyncMillis))
        return context.getString(R.string.calendar_status_synced_at, timeText)
    }

    private fun formatDayHeaderLabel(dateKey: Int, todayKey: Int): String {
        val tomorrowKey = CalendarDateHelper.addDaysToDateKey(todayKey, 1)
        val date = Date(CalendarDateHelper.dateKeyToStartMillis(dateKey))
        val dateStr = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(date).uppercase(Locale.getDefault())
        return when (dateKey) {
            todayKey -> "TODAY · $dateStr"
            tomorrowKey -> "TOMORROW · $dateStr"
            else -> dateStr
        }
    }

    private fun showReadOnlyDetailsDialog(item: CalendarAgendaItem) {
        val use24h = PlinthPrefs.use24Hour(context)
        val details = StringBuilder()

        val whenLine = when {
            item.isUndatedTask -> context.getString(R.string.calendar_tasks_no_due_date)
            item.type == CalendarAgendaItemType.BIRTHDAY -> {
                val d = Date(CalendarDateHelper.dateKeyToStartMillis(item.startDateKey))
                SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(d)
            }
            item.allDay -> {
                val startD = Date(CalendarDateHelper.dateKeyToStartMillis(item.startDateKey))
                val fmt = SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault())
                if (item.endDateKeyInclusive > item.startDateKey) {
                    val endD = Date(CalendarDateHelper.dateKeyToStartMillis(item.endDateKeyInclusive))
                    "${fmt.format(startD)} – ${fmt.format(endD)}"
                } else {
                    fmt.format(startD)
                }
            }
            else -> {
                val pattern = if (use24h) "EEE, MMM d · HH:mm" else "EEE, MMM d · h:mm a"
                val endPat = if (use24h) "HH:mm" else "h:mm a"
                val startFmt = SimpleDateFormat(pattern, Locale.getDefault())
                val endFmt = SimpleDateFormat(endPat, Locale.getDefault())
                "${startFmt.format(Date(item.startMillis))} – ${endFmt.format(Date(item.endMillis))}"
            }
        }
        details.append(whenLine)
        if (item.sourceLabel.isNotBlank()) {
            details.append("\n").append(item.sourceLabel)
        }
        if (item.location.isNotBlank()) {
            details.append("\n").append(item.location)
        }
        if (item.notes.isNotBlank()) {
            details.append("\n\n").append(item.notes.trim())
        }

        AlertDialog.Builder(context)
            .setTitle(item.title)
            .setMessage(details.toString())
            .setPositiveButton(R.string.action_ok, null)
            .show()
    }
}
