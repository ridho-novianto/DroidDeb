/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.droiddeb.app.DroidDebApp
import com.droiddeb.app.MainActivity
import com.droiddeb.app.R
import com.droiddeb.app.core.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class DroidDebForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as DroidDebApp).container
        val action = intent?.action ?: ACTION_START_SERVER

        when (action) {
            ACTION_START_SERVER -> {
                if (_isRunning.value) {
                    container.logStore.info("ForegroundService", "Mobile Server service already active — preventing double-start.")
                    refreshNotification("DroidDeb Mobile Server active")
                    return START_STICKY
                }
                val initialNotification = buildNotification("Starting Debian Mobile Server...")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        initialNotification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                } else {
                    startForeground(NOTIFICATION_ID, initialNotification)
                }
                _isRunning.value = true

                val settings = container.settingsRepository.settings.value
                if (settings.wakeLockEnabled) {
                    acquireWakeLock()
                }

                serviceScope.launch { applySshStart(settings) }
            }

            ACTION_RESTART_SERVER -> {
                if (!_isRunning.value) {
                    return START_STICKY
                }
                serviceScope.launch {
                    val settings = container.settingsRepository.settings.value
                    val suOk = container.containerEngine.detectSuAvailable()
                    val backend = container.containerEngine.resolveBackend(settings.executionMode, suOk)
                    container.logStore.info("MobileServer", "Restarting sshd to apply new credentials/settings...")
                    container.containerEngine.stopSshServer(backend, settings)
                    _sshdPid.value = null
                    delay(800L)
                    applySshStart(settings)
                }
            }

            ACTION_TOGGLE_WAKELOCK -> {
                val enable = intent?.getBooleanExtra(EXTRA_ENABLE_WAKELOCK, false) ?: false
                if (enable) acquireWakeLock() else releaseWakeLock()
                if (_isRunning.value) {
                    refreshNotification("WakeLock ${if (_wakeLockHeld.value) "ON" else "OFF"} • PID ${_sshdPid.value ?: "-"}")
                }
            }

            ACTION_STOP_SERVER -> {
                serviceScope.launch {
                    val settings = container.settingsRepository.settings.value
                    val suOk = container.containerEngine.detectSuAvailable()
                    val backend = container.containerEngine.resolveBackend(settings.executionMode, suOk)
                    container.containerEngine.stopSshServer(backend, settings)
                    _sshdPid.value = null
                    releaseWakeLock()
                    _isRunning.value = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }

        return START_STICKY
    }

    /**
     * Provisions SSH credentials inside the container and starts sshd, then updates
     * the notification with the real result (listen port + PID or failure reason).
     */
    private suspend fun applySshStart(settings: AppSettings) {
        val container = (application as DroidDebApp).container
        val suOk = container.containerEngine.detectSuAvailable(forceRecheck = true)
        val backend = container.containerEngine.resolveBackend(settings.executionMode, suOk)
        val (result, pid) = container.containerEngine.startSshServer(backend, settings)
        val port = settings.effectiveSshPort(backend)
        _sshdPid.value = pid
        val statusText = if (result.isSuccess) {
            "SSH :$port (${backend.cliValue}) • PID ${pid ?: "active"}"
        } else {
            "Foreground active • SSH standby (${result.stderr.take(40)})"
        }
        refreshNotification(statusText)
    }

    override fun onDestroy() {
        releaseWakeLock()
        _isRunning.value = false
        _sshdPid.value = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) {
            _wakeLockHeld.value = true
            return
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidDeb::MobileServerWakeLock")
        wl.setReferenceCounted(false)
        // Safety 4-hour acquisition window; can be renewed by toggling or restarting server
        wl.acquire(4L * 60L * 60L * 1000L)
        wakeLock = wl
        _wakeLockHeld.value = true
        (application as DroidDebApp).container.logStore.info("WakeLock", "PARTIAL_WAKE_LOCK acquired (4h safety ceiling)")
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                (application as DroidDebApp).container.logStore.info("WakeLock", "PARTIAL_WAKE_LOCK released")
            }
        } catch (_: Exception) {
        }
        wakeLock = null
        _wakeLockHeld.value = false
    }

    private fun refreshNotification(contentText: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DroidDebForegroundService::class.java).apply { action = ACTION_STOP_SERVER },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("DroidDeb Mobile Server")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Server", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "droiddeb_mobile_server_channel"
        const val NOTIFICATION_ID = 2026
        const val ACTION_START_SERVER = "com.droiddeb.app.action.START_SERVER"
        const val ACTION_RESTART_SERVER = "com.droiddeb.app.action.RESTART_SERVER"
        const val ACTION_STOP_SERVER = "com.droiddeb.app.action.STOP_SERVER"
        const val ACTION_TOGGLE_WAKELOCK = "com.droiddeb.app.action.TOGGLE_WAKELOCK"
        const val EXTRA_ENABLE_WAKELOCK = "enable_wakelock"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _sshdPid = MutableStateFlow<Int?>(null)
        val sshdPid: StateFlow<Int?> = _sshdPid.asStateFlow()

        private val _wakeLockHeld = MutableStateFlow(false)
        val wakeLockHeld: StateFlow<Boolean> = _wakeLockHeld.asStateFlow()

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_channel_desc)
                }
                manager.createNotificationChannel(channel)
            }
        }

        fun startServer(context: Context) {
            val intent = Intent(context, DroidDebForegroundService::class.java).apply {
                action = ACTION_START_SERVER
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopServer(context: Context) {
            val intent = Intent(context, DroidDebForegroundService::class.java).apply {
                action = ACTION_STOP_SERVER
            }
            context.startService(intent)
        }

        /** Restarts sshd in place so new password / PermitRootLogin settings take effect. */
        fun restartServer(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context, DroidDebForegroundService::class.java).apply {
                action = ACTION_RESTART_SERVER
            }
            context.startService(intent)
        }

        fun updateWakeLock(context: Context, enabled: Boolean) {
            if (!_isRunning.value) return
            val intent = Intent(context, DroidDebForegroundService::class.java).apply {
                action = ACTION_TOGGLE_WAKELOCK
                putExtra(EXTRA_ENABLE_WAKELOCK, enabled)
            }
            context.startService(intent)
        }
    }
}
