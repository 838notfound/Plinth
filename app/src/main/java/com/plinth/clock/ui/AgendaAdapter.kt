package com.plinth.clock.ui

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.plinth.clock.R
import com.plinth.clock.calendar.CalendarAgendaItem
import com.plinth.clock.calendar.CalendarAgendaItemType
import com.plinth.clock.databinding.ItemAgendaEventBinding
import com.plinth.clock.databinding.ItemAgendaHeaderBinding
import com.plinth.clock.prefs.PlinthPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class AgendaRow {
    data class DayHeader(val label: String) : AgendaRow()
    data class EventItem(val item: CalendarAgendaItem) : AgendaRow()
}

class AgendaAdapter(
    private val context: Context,
    private val accentColor: Int,
    private val onItemClick: (CalendarAgendaItem) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val rows = ArrayList<AgendaRow>()
    private var currentAccentColor = accentColor

    fun updateAccentColor(color: Int) {
        currentAccentColor = color
        notifyDataSetChanged()
    }

    fun submitRows(newRows: List<AgendaRow>) {
        rows.clear()
        rows.addAll(newRows)
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is AgendaRow.DayHeader -> VIEW_TYPE_HEADER
        is AgendaRow.EventItem -> VIEW_TYPE_EVENT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            HeaderViewHolder(ItemAgendaHeaderBinding.inflate(inflater, parent, false))
        } else {
            EventViewHolder(ItemAgendaEventBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is AgendaRow.DayHeader -> (holder as HeaderViewHolder).bind(row)
            is AgendaRow.EventItem -> (holder as EventViewHolder).bind(row.item)
        }
    }

    override fun getItemCount(): Int = rows.size

    inner class HeaderViewHolder(private val binding: ItemAgendaHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(header: AgendaRow.DayHeader) {
            binding.textAgendaDayHeader.text = header.label
            binding.textAgendaDayHeader.setTextColor(currentAccentColor)
        }
    }

    inner class EventViewHolder(private val binding: ItemAgendaEventBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: CalendarAgendaItem) {
            val use24h = PlinthPrefs.use24Hour(context)
            binding.textEventTitle.text = item.title

            val barColor = parseColorSafe(item.colorHex, currentAccentColor)
            binding.viewEventColorBar.setBackgroundColor(barColor)

            binding.textEventTime.text = when {
                item.type == CalendarAgendaItemType.BIRTHDAY -> context.getString(R.string.calendar_badge_birthday)
                item.type == CalendarAgendaItemType.TASK -> context.getString(R.string.calendar_badge_task)
                item.allDay -> context.getString(R.string.calendar_badge_all_day)
                else -> formatTimeRange(item.startMillis, item.endMillis, use24h)
            }

            val metaParts = ArrayList<String>(2)
            if (item.sourceLabel.isNotBlank()) metaParts.add(item.sourceLabel)
            if (item.location.isNotBlank()) metaParts.add(item.location)
            binding.textEventMeta.text = metaParts.joinToString(" · ")
            binding.textEventMeta.visibility = if (metaParts.isEmpty()) View.GONE else View.VISIBLE

            binding.root.setOnClickListener { onItemClick(item) }
        }

        private fun formatTimeRange(startMs: Long, endMs: Long, use24h: Boolean): String {
            val pattern = if (use24h) "HH:mm" else "h:mm a"
            val fmt = SimpleDateFormat(pattern, Locale.getDefault())
            val startStr = fmt.format(Date(startMs))
            if (endMs <= startMs) return startStr
            val endStr = fmt.format(Date(endMs))
            return "$startStr\n$endStr"
        }

        private fun parseColorSafe(hex: String, fallback: Int): Int {
            return try {
                if (hex.isBlank()) fallback else Color.parseColor(hex)
            } catch (_: Exception) {
                fallback
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_EVENT = 1
    }
}
