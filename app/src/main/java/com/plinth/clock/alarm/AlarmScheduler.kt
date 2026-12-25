package com.plinth.clock.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.plinth.clock.ui.AlarmListActivity

data class NextAlarmSchedule(
    val alarm: AlarmItem,
    val triggerMillis: Long,
    val isSnooze: Boolean
)

object AlarmScheduler {

    const val ACTION_ALARM_TRIGGER = "com.plinth.clock.action.ALARM_TRIGGER"
    const val EXTRA_ALARM_ID = "extra_alarm_id"
    const val EXTRA_IS_SNOOZE = "extra_is_snooze"
    private const val SNOOZE_REQUEST_OFFSET = 100_000

    fun scheduleAlarm(context: Context, alarm: AlarmItem, nowMillis: Long = System.currentTimeMillis()) {
        if (!alarm.enabled) {
            cancelAlarm(context, alarm.id)
            return
        }
        val triggerMillis = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, nowMillis)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val fireIntent = buildFirePendingIntent(context, alarm.id, isSnooze = false)
        val showIntent = buildShowPendingIntent(context, alarm.id)
        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerMillis, showIntent), fireIntent)
    }

    fun cancelAlarm(context: Context, alarmId: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(buildFirePendingIntent(context, alarmId, isSnooze = false))
        alarmManager.cancel(buildFirePendingIntent(context, alarmId, isSnooze = true))
    }

    fun scheduleSnooze(context: Context, alarm: AlarmItem, nowMillis: Long = System.currentTimeMillis()): Long {
        val triggerMillis = nowMillis + alarm.snoozeMinutes.coerceIn(1, 60) * 60_000L
        val repo = AlarmRepository(context)
        repo.setSnooze(alarm.id, triggerMillis)

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val fireIntent = buildFirePendingIntent(context, alarm.id, isSnooze = true)
        val showIntent = buildShowPendingIntent(context, alarm.id)
        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerMillis, showIntent), fireIntent)
        return triggerMillis
    }

    fun cancelSnooze(context: Context, alarmId: Int) {
        val repo = AlarmRepository(context)
        if (repo.getSnoozedAlarmId() == alarmId) {
            repo.clearSnooze()
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(buildFirePendingIntent(context, alarmId, isSnooze = true))
    }

    fun rescheduleAll(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val repo = AlarmRepository(context)
        val alarms = repo.pruneAllExpiredSkippedDates(nowMillis)
        for (alarm in alarms) {
            if (alarm.enabled) {
                scheduleAlarm(context, alarm, nowMillis)
            } else {
                cancelAlarm(context, alarm.id)
            }
        }

        val snoozeId = repo.getSnoozedAlarmId()
        val snoozeTrigger = repo.getSnoozeTriggerMillis()
        if (snoozeId > 0 && snoozeTrigger > nowMillis) {
            val snoozedAlarm = alarms.firstOrNull { it.id == snoozeId }
            if (snoozedAlarm != null) {
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val fireIntent = buildFirePendingIntent(context, snoozedAlarm.id, isSnooze = true)
                val showIntent = buildShowPendingIntent(context, snoozedAlarm.id)
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(snoozeTrigger, showIntent), fireIntent)
            } else {
                repo.clearSnooze()
            }
        } else if (snoozeId > 0) {
            repo.clearSnooze()
        }
    }

    fun getNextScheduledAlarm(context: Context, nowMillis: Long = System.currentTimeMillis()): NextAlarmSchedule? {
        val repo = AlarmRepository(context)
        val alarms = repo.getAll()
        var best: NextAlarmSchedule? = null

        for (alarm in alarms) {
            if (!alarm.enabled) continue
            val trigger = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, nowMillis)
            if (best == null || trigger < best.triggerMillis) {
                best = NextAlarmSchedule(alarm = alarm, triggerMillis = trigger, isSnooze = false)
            }
        }

        val snoozeId = repo.getSnoozedAlarmId()
        val snoozeTrigger = repo.getSnoozeTriggerMillis()
        if (snoozeId > 0 && snoozeTrigger > nowMillis) {
            val snoozedAlarm = alarms.firstOrNull { it.id == snoozeId }
            if (snoozedAlarm != null && (best == null || snoozeTrigger < best.triggerMillis)) {
                best = NextAlarmSchedule(alarm = snoozedAlarm, triggerMillis = snoozeTrigger, isSnooze = true)
            }
        }
        return best
    }

    private fun buildFirePendingIntent(context: Context, alarmId: Int, isSnooze: Boolean): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_ALARM_TRIGGER
            putExtra(EXTRA_ALARM_ID, alarmId)
            putExtra(EXTRA_IS_SNOOZE, isSnooze)
        }
        val requestCode = if (isSnooze) SNOOZE_REQUEST_OFFSET + alarmId else alarmId
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildShowPendingIntent(context: Context, alarmId: Int): PendingIntent {
        val intent = Intent(context, AlarmListActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            alarmId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
