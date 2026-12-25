package com.plinth.clock.alarm

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

class AlarmRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getAll(): List<AlarmItem> {
        val raw = prefs.getString(KEY_ALARMS_JSON, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val list = ArrayList<AlarmItem>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val hasRingtoneKey = obj.has(FIELD_RINGTONE) && !obj.isNull(FIELD_RINGTONE)
                val ringtone = if (hasRingtoneKey) obj.getString(FIELD_RINGTONE) else null
                val skippedArr = obj.optJSONArray(FIELD_SKIPPED_DATES)
                val skippedSet = if (skippedArr != null) {
                    val parsed = sortedSetOf<String>()
                    for (j in 0 until skippedArr.length()) {
                        val key = AlarmTimeCalculator.normalizeDateKey(skippedArr.optString(j, ""))
                        if (key != null) parsed.add(key)
                    }
                    parsed
                } else {
                    emptySet()
                }
                list.add(
                    AlarmItem(
                        id = obj.getInt(FIELD_ID),
                        hour = obj.getInt(FIELD_HOUR).coerceIn(0, 23),
                        minute = obj.getInt(FIELD_MINUTE).coerceIn(0, 59),
                        enabled = obj.optBoolean(FIELD_ENABLED, true),
                        daysMask = obj.optInt(FIELD_DAYS_MASK, 0),
                        label = obj.optString(FIELD_LABEL, ""),
                        ringtoneUri = ringtone,
                        vibrate = obj.optBoolean(FIELD_VIBRATE, true),
                        snoozeMinutes = obj.optInt(FIELD_SNOOZE_MINUTES, 9).coerceIn(1, 60),
                        volumeRamp = obj.optBoolean(FIELD_VOLUME_RAMP, true),
                        skippedDates = skippedSet
                    )
                )
            }
            list.sortedWith(compareBy<AlarmItem> { it.hour }.thenBy { it.minute }.thenBy { it.id })
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun getById(id: Int): AlarmItem? = getAll().firstOrNull { it.id == id }

    @Synchronized
    fun save(alarm: AlarmItem): AlarmItem {
        val current = getAll().toMutableList()
        val prunedSkips = AlarmTimeCalculator.pruneExpiredSkippedDates(
            alarm.skippedDates,
            System.currentTimeMillis()
        )
        val normalized = alarm.copy(skippedDates = prunedSkips)
        val assignedAlarm = if (normalized.id <= 0) {
            normalized.copy(id = allocateNextId())
        } else {
            normalized
        }
        val index = current.indexOfFirst { it.id == assignedAlarm.id }
        if (index >= 0) {
            current[index] = assignedAlarm
        } else {
            current.add(assignedAlarm)
        }
        persistList(current)
        return assignedAlarm
    }

    @Synchronized
    fun delete(alarmId: Int) {
        val updated = getAll().filterNot { it.id == alarmId }
        persistList(updated)
        if (getSnoozedAlarmId() == alarmId) {
            clearSnooze()
        }
    }

    @Synchronized
    fun setEnabled(alarmId: Int, enabled: Boolean): AlarmItem? {
        val existing = getById(alarmId) ?: return null
        val updated = existing.copy(enabled = enabled)
        save(updated)
        if (!enabled && getSnoozedAlarmId() == alarmId) {
            clearSnooze()
        }
        return updated
    }

    @Synchronized
    fun setSkippedDates(alarmId: Int, skippedDates: Set<String>): AlarmItem? {
        val existing = getById(alarmId) ?: return null
        val updated = existing.copy(skippedDates = skippedDates)
        return save(updated)
    }

    @Synchronized
    fun pruneAllExpiredSkippedDates(nowMillis: Long = System.currentTimeMillis()): List<AlarmItem> {
        val all = getAll()
        var changed = false
        val prunedList = all.map { alarm ->
            val pruned = AlarmTimeCalculator.pruneExpiredSkippedDates(alarm.skippedDates, nowMillis)
            if (pruned != alarm.skippedDates) {
                changed = true
                alarm.copy(skippedDates = pruned)
            } else {
                alarm
            }
        }
        if (changed) {
            persistList(prunedList)
        }
        return prunedList
    }

    @Synchronized
    fun replaceAll(alarms: List<AlarmItem>): List<AlarmItem> {
        val usedIds = HashSet<Int>(alarms.size)
        var maxId = 0
        val pending = ArrayList<AlarmItem>(alarms.size)
        val needsId = ArrayList<Int>()

        for (alarm in alarms) {
            val safeId = if (alarm.id > 0 && usedIds.add(alarm.id)) {
                if (alarm.id > maxId) maxId = alarm.id
                alarm.id
            } else {
                needsId.add(pending.size)
                0
            }
            pending.add(alarm.copy(id = safeId))
        }

        for (idx in needsId) {
            maxId += 1
            pending[idx] = pending[idx].copy(id = maxId)
        }

        persistList(pending)
        prefs.edit()
            .putInt(KEY_NEXT_ID, (maxId + 1).coerceAtLeast(1))
            .remove(KEY_SNOOZE_ALARM_ID)
            .remove(KEY_SNOOZE_TRIGGER_MS)
            .apply()
        return pending.sortedWith(compareBy<AlarmItem> { it.hour }.thenBy { it.minute }.thenBy { it.id })
    }

    @Synchronized
    fun mergeAll(alarms: List<AlarmItem>): List<AlarmItem> {
        val current = getAll().toMutableList()
        var nextId = prefs.getInt(KEY_NEXT_ID, 1).coerceAtLeast(1)
        for (existing in current) {
            if (existing.id >= nextId) nextId = existing.id + 1
        }
        val added = ArrayList<AlarmItem>(alarms.size)
        for (alarm in alarms) {
            val assigned = alarm.copy(id = nextId++)
            current.add(assigned)
            added.add(assigned)
        }
        persistList(current)
        prefs.edit().putInt(KEY_NEXT_ID, nextId).apply()
        return added
    }

    @Synchronized
    fun setSnooze(alarmId: Int, triggerMillis: Long) {
        prefs.edit()
            .putInt(KEY_SNOOZE_ALARM_ID, alarmId)
            .putLong(KEY_SNOOZE_TRIGGER_MS, triggerMillis)
            .apply()
    }

    @Synchronized
    fun getSnoozedAlarmId(): Int = prefs.getInt(KEY_SNOOZE_ALARM_ID, -1)

    @Synchronized
    fun getSnoozeTriggerMillis(): Long = prefs.getLong(KEY_SNOOZE_TRIGGER_MS, 0L)

    @Synchronized
    fun clearSnooze() {
        prefs.edit()
            .remove(KEY_SNOOZE_ALARM_ID)
            .remove(KEY_SNOOZE_TRIGGER_MS)
            .apply()
    }

    private fun allocateNextId(): Int {
        val next = prefs.getInt(KEY_NEXT_ID, 1).coerceAtLeast(1)
        prefs.edit().putInt(KEY_NEXT_ID, next + 1).apply()
        return next
    }

    private fun persistList(alarms: List<AlarmItem>) {
        val array = JSONArray()
        for (alarm in alarms) {
            val obj = JSONObject().apply {
                put(FIELD_ID, alarm.id)
                put(FIELD_HOUR, alarm.hour)
                put(FIELD_MINUTE, alarm.minute)
                put(FIELD_ENABLED, alarm.enabled)
                put(FIELD_DAYS_MASK, alarm.daysMask)
                put(FIELD_LABEL, alarm.label)
                if (alarm.ringtoneUri != null) {
                    put(FIELD_RINGTONE, alarm.ringtoneUri)
                } else {
                    put(FIELD_RINGTONE, JSONObject.NULL)
                }
                put(FIELD_VIBRATE, alarm.vibrate)
                put(FIELD_SNOOZE_MINUTES, alarm.snoozeMinutes)
                put(FIELD_VOLUME_RAMP, alarm.volumeRamp)
                val skippedArr = JSONArray()
                for (dateKey in alarm.skippedDates.sorted()) {
                    skippedArr.put(dateKey)
                }
                put(FIELD_SKIPPED_DATES, skippedArr)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_ALARMS_JSON, array.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "plinth_alarms_store"
        private const val KEY_ALARMS_JSON = "alarms_json"
        private const val KEY_NEXT_ID = "next_alarm_id"
        private const val KEY_SNOOZE_ALARM_ID = "snooze_alarm_id"
        private const val KEY_SNOOZE_TRIGGER_MS = "snooze_trigger_ms"

        private const val FIELD_ID = "id"
        private const val FIELD_HOUR = "hour"
        private const val FIELD_MINUTE = "minute"
        private const val FIELD_ENABLED = "enabled"
        private const val FIELD_DAYS_MASK = "days_mask"
        private const val FIELD_LABEL = "label"
        private const val FIELD_RINGTONE = "ringtone_uri"
        private const val FIELD_VIBRATE = "vibrate"
        private const val FIELD_SNOOZE_MINUTES = "snooze_minutes"
        private const val FIELD_VOLUME_RAMP = "volume_ramp"
        private const val FIELD_SKIPPED_DATES = "skipped_dates"
    }
}
