package com.plinth.clock.alarm

import android.content.Context
import android.os.PowerManager

object AlarmWakeLock {
    private var cpuWakeLock: PowerManager.WakeLock? = null

    @Synchronized
    fun acquireCpuWakeLock(context: Context, timeoutMs: Long = 15_000L) {
        release()
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Plinth:AlarmTrigger")
        wl.setReferenceCounted(false)
        wl.acquire(timeoutMs)
        cpuWakeLock = wl
    }

    @Synchronized
    fun release() {
        val wl = cpuWakeLock
        cpuWakeLock = null
        if (wl != null && wl.isHeld) {
            try {
                wl.release()
            } catch (_: RuntimeException) {
            }
        }
    }
}
