package com.plinth.clock.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.ui.AlarmRingActivity

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmScheduler.ACTION_ALARM_TRIGGER) return

        val alarmId = intent.getIntExtra(AlarmScheduler.EXTRA_ALARM_ID, -1)
        val isSnooze = intent.getBooleanExtra(AlarmScheduler.EXTRA_IS_SNOOZE, false)
        if (alarmId <= 0) return

        AlarmWakeLock.acquireCpuWakeLock(context)
        BacklightController.forceRestoreOnAlarm(context)

        val repo = AlarmRepository(context)
        val alarm = repo.getById(alarmId)
        if (alarm == null) {
            AlarmWakeLock.release()
            return
        }

        val nowMs = System.currentTimeMillis()
        if (!isSnooze && AlarmTimeCalculator.isDateSkipped(alarm, nowMs)) {
            val pruned = AlarmTimeCalculator.pruneExpiredSkippedDates(alarm.skippedDates, nowMs)
            val saved = repo.setSkippedDates(alarm.id, pruned) ?: alarm
            AlarmScheduler.scheduleAlarm(context, saved, nowMs)
            AlarmWakeLock.release()
            return
        }

        if (isSnooze) {
            repo.clearSnooze()
        } else if (alarm.isRepeating) {
            val pruned = AlarmTimeCalculator.pruneExpiredSkippedDates(alarm.skippedDates, nowMs)
            val saved = if (pruned != alarm.skippedDates) {
                repo.setSkippedDates(alarm.id, pruned) ?: alarm
            } else {
                alarm
            }
            AlarmScheduler.scheduleAlarm(context, saved, nowMs)
        } else {
            repo.setEnabled(alarm.id, false)
        }

        val serviceIntent = Intent(context, AlarmService::class.java).apply {
            action = AlarmService.ACTION_START_ALARM
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent)
        } else {
            context.startService(serviceIntent)
        }

        val ringIntent = Intent(context, AlarmRingActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_NO_USER_ACTION
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
        }
        context.startActivity(ringIntent)
    }
}
