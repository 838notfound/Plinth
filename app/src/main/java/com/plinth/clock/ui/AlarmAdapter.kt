package com.plinth.clock.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.alarm.AlarmTimeCalculator
import com.plinth.clock.databinding.ItemAlarmBinding
import com.plinth.clock.prefs.PlinthPrefs
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class AlarmAdapter(
    private val context: Context,
    private val onToggleEnabled: (AlarmItem, Boolean) -> Unit,
    private val onEditAlarm: (AlarmItem) -> Unit,
    private val onSkipAlarm: (AlarmItem) -> Unit,
    private val onDeleteAlarm: (AlarmItem) -> Unit
) : ListAdapter<AlarmItem, AlarmAdapter.AlarmViewHolder>(AlarmDiffCallback) {

    private var cornerRadiusPx: Float = CornerStyleHelper.radiusPx(context)

    fun updateCornerRadius(radiusPx: Float): Boolean {
        if (kotlin.math.abs(cornerRadiusPx - radiusPx) < 0.01f) return false
        cornerRadiusPx = radiusPx
        notifyDataSetChanged()
        return true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AlarmViewHolder {
        val binding = ItemAlarmBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return AlarmViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AlarmViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AlarmViewHolder(private val binding: ItemAlarmBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(alarm: AlarmItem) {
            CornerStyleHelper.apply(binding.root, cornerRadiusPx)
            val use24h = PlinthPrefs.use24Hour(context)
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, alarm.hour)
                set(Calendar.MINUTE, alarm.minute)
            }
            val timePattern = if (use24h) "HH:mm" else "h:mm"
            binding.textAlarmTime.text =
                SimpleDateFormat(timePattern, Locale.getDefault()).format(cal.time)

            if (use24h) {
                binding.textAlarmAmpm.visibility = View.GONE
            } else {
                binding.textAlarmAmpm.visibility = View.VISIBLE
                binding.textAlarmAmpm.text =
                    SimpleDateFormat("a", Locale.getDefault()).format(cal.time).uppercase(Locale.getDefault())
            }

            val daysText = AlarmTimeCalculator.formatDaysSummary(alarm.daysMask)
            binding.textAlarmSubtitle.text = if (alarm.label.isNotBlank()) {
                "${alarm.label} · $daysText"
            } else {
                daysText
            }

            val metaParts = ArrayList<String>(4)
            metaParts.add(context.getString(R.string.alarm_snooze_with_mins, alarm.snoozeMinutes))
            if (alarm.volumeRamp) metaParts.add("Fade-in")
            if (alarm.vibrate) metaParts.add("Vibrate")
            if (alarm.ringtoneUri != null && alarm.ringtoneUri.isEmpty()) metaParts.add("Silent")
            binding.textAlarmMeta.text = metaParts.joinToString(" · ")

            val accentColor = ContextCompat.getColor(context, PlinthPrefs.getAccentOption(context).colorRes)
            val mutedColor = ContextCompat.getColor(context, R.color.plinth_text_muted)
            val skipSummary = AlarmTimeCalculator.formatSkippedDatesSummary(alarm.skippedDates)
            if (skipSummary.isNotEmpty()) {
                binding.textAlarmSkipped.text = context.getString(R.string.alarm_skip_badge, skipSummary)
                binding.textAlarmSkipped.setTextColor(accentColor)
                binding.textAlarmSkipped.visibility = View.VISIBLE
                binding.btnAlarmSkip.imageTintList = ColorStateList.valueOf(accentColor)
            } else {
                binding.textAlarmSkipped.visibility = View.GONE
                binding.btnAlarmSkip.imageTintList = ColorStateList.valueOf(mutedColor)
            }

            applyEnabledColors(alarm.enabled)

            binding.switchAlarmEnabled.setOnCheckedChangeListener(null)
            binding.switchAlarmEnabled.isChecked = alarm.enabled
            binding.switchAlarmEnabled.setOnCheckedChangeListener { _, isChecked ->
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    val current = getItem(pos)
                    applyEnabledColors(isChecked)
                    onToggleEnabled(current.copy(enabled = isChecked), isChecked)
                }
            }

            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onEditAlarm(getItem(pos))
                }
            }
            binding.btnAlarmSkip.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onSkipAlarm(getItem(pos))
                }
            }
            binding.btnAlarmDelete.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onDeleteAlarm(getItem(pos))
                }
            }
        }

        private fun applyEnabledColors(enabled: Boolean) {
            val primaryColor = ContextCompat.getColor(
                context,
                if (enabled) R.color.plinth_text_primary else R.color.plinth_text_muted
            )
            val secondaryColor = ContextCompat.getColor(
                context,
                if (enabled) R.color.plinth_text_secondary else R.color.plinth_text_disabled
            )
            binding.textAlarmTime.setTextColor(primaryColor)
            binding.textAlarmAmpm.setTextColor(secondaryColor)
            binding.textAlarmSubtitle.setTextColor(secondaryColor)
        }
    }

    private object AlarmDiffCallback : DiffUtil.ItemCallback<AlarmItem>() {
        override fun areItemsTheSame(oldItem: AlarmItem, newItem: AlarmItem): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: AlarmItem, newItem: AlarmItem): Boolean =
            oldItem == newItem
    }
}
