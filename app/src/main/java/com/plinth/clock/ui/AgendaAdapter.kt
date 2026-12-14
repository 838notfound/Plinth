package com.plinth.clock.ui

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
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
) : ListAdapter<AgendaRow, RecyclerView.ViewHolder>(AgendaDiffCallback) {

    private var currentAccentColor = accentColor
    private var cachedUse24h = PlinthPrefs.use24Hour(context)
    private val timeFormat24 = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val timeFormat12 = SimpleDateFormat("h:mm a", Locale.getDefault())
    private val colorCache = HashMap<String, Int>(16)

    fun updateAccentColor(color: Int) {
        if (currentAccentColor != color) {
            currentAccentColor = color
            notifyDataSetChanged()
        }
    }

    fun submitRows(newRows: List<AgendaRow>) {
        cachedUse24h = PlinthPrefs.use24Hour(context)
        submitList(newRows)
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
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
        when (val row = getItem(position)) {
            is AgendaRow.DayHeader -> (holder as HeaderViewHolder).bind(row)
            is AgendaRow.EventItem -> (holder as EventViewHolder).bind(row.item)
        }
    }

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
            binding.textEventTitle.text = item.title

            val barColor = parseColorCached(item.colorHex, currentAccentColor)
            binding.viewEventColorBar.setBackgroundColor(barColor)

            binding.textEventTime.text = when {
                item.type == CalendarAgendaItemType.BIRTHDAY -> context.getString(R.string.calendar_badge_birthday)
                item.type == CalendarAgendaItemType.TASK -> context.getString(R.string.calendar_badge_task)
                item.allDay -> context.getString(R.string.calendar_badge_all_day)
                else -> formatTimeRange(item.startMillis, item.endMillis, cachedUse24h)
            }

            val meta = when {
                item.sourceLabel.isNotBlank() && item.location.isNotBlank() ->
                    "${item.sourceLabel} · ${item.location}"
                item.sourceLabel.isNotBlank() -> item.sourceLabel
                item.location.isNotBlank() -> item.location
                else -> ""
            }
            binding.textEventMeta.text = meta
            binding.textEventMeta.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE

            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    val row = getItem(pos)
                    if (row is AgendaRow.EventItem) {
                        onItemClick(row.item)
                    }
                }
            }
        }

        private fun formatTimeRange(startMs: Long, endMs: Long, use24h: Boolean): String {
            val fmt = if (use24h) timeFormat24 else timeFormat12
            val startStr = fmt.format(Date(startMs))
            if (endMs <= startMs) return startStr
            val endStr = fmt.format(Date(endMs))
            return "$startStr\n$endStr"
        }

        private fun parseColorCached(hex: String, fallback: Int): Int {
            if (hex.isBlank()) return fallback
            return colorCache[hex] ?: try {
                Color.parseColor(hex).also { colorCache[hex] = it }
            } catch (_: Exception) {
                fallback
            }
        }
    }

    private object AgendaDiffCallback : DiffUtil.ItemCallback<AgendaRow>() {
        override fun areItemsTheSame(oldItem: AgendaRow, newItem: AgendaRow): Boolean = when {
            oldItem is AgendaRow.DayHeader && newItem is AgendaRow.DayHeader ->
                oldItem.label == newItem.label
            oldItem is AgendaRow.EventItem && newItem is AgendaRow.EventItem ->
                oldItem.item.id == newItem.item.id
            else -> false
        }

        override fun areContentsTheSame(oldItem: AgendaRow, newItem: AgendaRow): Boolean =
            oldItem == newItem
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_EVENT = 1
    }
}
