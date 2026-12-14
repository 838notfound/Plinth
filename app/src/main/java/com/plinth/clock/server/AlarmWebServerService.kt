package com.plinth.clock.server

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.IBinder
import com.plinth.clock.prefs.PlinthPrefs

class AlarmWebServerService : Service() {

    private var webServer: AlarmWebServer? = null
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var cachedIndexBytes: ByteArray? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !PlinthPrefs.isWebServerEnabled(this)) {
            stopServerAndSelf()
            return START_NOT_STICKY
        }

        ensureStarted()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterNsd()
        webServer?.stop()
        webServer = null
        AlarmWebServerState.update(running = false, port = 0)
        super.onDestroy()
    }

    private fun ensureStarted() {
        val existing = webServer
        if (existing != null && existing.isRunning()) {
            AlarmWebServerState.update(running = true, port = existing.boundPort)
            return
        }

        val server = AlarmWebServer(this) { loadIndexHtmlBytes() }
        val port = try {
            server.start(PlinthPrefs.getPreferredWebServerPort(this))
        } catch (_: Exception) {
            AlarmWebServerState.update(running = false, port = 0)
            stopSelf()
            return
        }

        webServer = server
        AlarmWebServerState.update(running = true, port = port)
        registerNsd(port)
    }

    private fun loadIndexHtmlBytes(): ByteArray {
        cachedIndexBytes?.let { return it }
        val bytes = try {
            assets.open("web/index.html").use { it.readBytes() }
        } catch (_: Exception) {
            "<!doctype html><html><body><h3>Plinth Web UI missing</h3></body></html>"
                .toByteArray(Charsets.UTF_8)
        }
        cachedIndexBytes = bytes
        return bytes
    }

    private fun registerNsd(port: Int) {
        unregisterNsd()
        try {
            val mgr = getSystemService(Context.NSD_SERVICE) as NsdManager
            nsdManager = mgr
            val info = NsdServiceInfo().apply {
                serviceName = "Plinth"
                serviceType = NSD_SERVICE_TYPE
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nsdListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
        }
    }

    private fun unregisterNsd() {
        val mgr = nsdManager
        val listener = nsdListener
        nsdListener = null
        if (mgr != null && listener != null) {
            try {
                mgr.unregisterService(listener)
            } catch (_: Exception) {
            }
        }
    }

    private fun stopServerAndSelf() {
        unregisterNsd()
        webServer?.stop()
        webServer = null
        AlarmWebServerState.update(running = false, port = 0)
        stopSelf()
    }

    companion object {
        const val NSD_SERVICE_TYPE = "_plinth-alarm._tcp."
        const val ACTION_START = "com.plinth.clock.action.WEB_SERVER_START"
        const val ACTION_STOP = "com.plinth.clock.action.WEB_SERVER_STOP"

        fun syncServiceState(context: Context) {
            val appCtx = context.applicationContext
            if (PlinthPrefs.isWebServerEnabled(appCtx)) {
                appCtx.startService(
                    Intent(appCtx, AlarmWebServerService::class.java).apply { action = ACTION_START }
                )
            } else {
                appCtx.stopService(Intent(appCtx, AlarmWebServerService::class.java))
            }
        }

        fun restartIfEnabled(context: Context) {
            val appCtx = context.applicationContext
            appCtx.stopService(Intent(appCtx, AlarmWebServerService::class.java))
            syncServiceState(appCtx)
        }
    }
}

object AlarmWebServerState {
    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var activePort: Int = 0
        private set

    fun update(running: Boolean, port: Int) {
        isRunning = running
        activePort = port
    }

    fun getPrimaryUrl(): String? {
        if (!isRunning || activePort <= 0) return null
        val ips = AlarmWebServer.getLanIpv4Addresses()
        val host = ips.firstOrNull() ?: "127.0.0.1"
        return "http://$host:$activePort"
    }

    fun getAllUrls(): List<String> {
        if (!isRunning || activePort <= 0) return emptyList()
        val ips = AlarmWebServer.getLanIpv4Addresses()
        return if (ips.isEmpty()) {
            listOf("http://127.0.0.1:$activePort")
        } else {
            ips.map { "http://$it:$activePort" }
        }
    }
}
