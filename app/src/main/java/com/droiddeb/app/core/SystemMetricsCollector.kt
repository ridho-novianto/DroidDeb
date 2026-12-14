/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

class SystemMetricsCollector(private val context: Context) {

    private var prevIdle: Long = 0L
    private var prevTotal: Long = 0L
    private var prevProcCpuMs: Long = -1L
    private var prevProcWallMs: Long = 0L
    private var prevRxBytes: Long = -1L
    private var prevTxBytes: Long = -1L
    private var prevNetSampleMs: Long = 0L

    fun collectTelemetry(): SystemTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val totalMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        val availMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)
        val usedMb = (totalMb - availMb).coerceAtLeast(0L)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val totalBytes = statFs.totalBytes.toDouble()
        val availBytes = statFs.availableBytes.toDouble()
        val gbDivisor = 1024.0 * 1024.0 * 1024.0
        val totalGb = (totalBytes / gbDivisor).toFloat()
        val usedGb = ((totalBytes - availBytes) / gbDivisor).toFloat().coerceAtLeast(0f)

        val abis = Build.SUPPORTED_ABIS.toList()
        val primaryAbi = abis.firstOrNull() ?: "unknown"
        val debianArch = mapAndroidAbiToDebianArch(primaryAbi)
        val isSupportedAbi = SUPPORTED_ANDROID_ABIS.any { supported ->
            abis.any { it.equals(supported, ignoreCase = true) }
        }

        val battery = readBatterySnapshot()
        val (downKb, upKb) = readNetworkThroughputKb()
        val cpuTemp = readCpuThermalCelsius() ?: battery.tempCelsius

        return SystemTelemetry(
            cpuLoadPercent = readCpuLoadPercent(),
            temperatureCelsius = cpuTemp,
            batteryTempCelsius = battery.tempCelsius,
            batteryPercent = battery.percent,
            batteryStatus = battery.statusLabel,
            netDownKbPerSec = downKb,
            netUpKbPerSec = upKb,
            uptimeFormatted = formatUptime(SystemClock.elapsedRealtime()),
            memoryUsedMb = usedMb,
            memoryTotalMb = totalMb,
            storageUsedGb = usedGb,
            storageTotalGb = totalGb,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            primaryAbi = primaryAbi,
            debianArch = debianArch,
            isSupportedAbi = isSupportedAbi
        )
    }

    fun collectNetworkInfo(
        sshPort: Int,
        webPort: Int,
        hw: HardwareConnectivityState = HardwareConnectivityState()
    ): NetworkReachInfo {
        val lanIp = hw.wifiIp ?: hw.usbTetheringIp ?: hw.bluetoothPanIp ?: findLocalIpv4Address()
        val reachable = (lanIp != null && !lanIp.startsWith("127.")) || hw.tailscaleConnected
        return NetworkReachInfo(
            localIp = lanIp ?: "127.0.0.1",
            tailscaleIp = hw.tailscaleIp,
            usbTetheringIp = hw.usbTetheringIp,
            hostname = "droiddeb",
            sshPort = sshPort,
            webControlPort = webPort,
            isLanReachable = reachable
        )
    }

    private fun readCpuLoadPercent(): Float {
        try {
            val line = File("/proc/stat").bufferedReader().use { it.readLine() }
            if (line != null) {
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 5 && parts[0] == "cpu") {
                    val values = parts.drop(1).mapNotNull { it.toLongOrNull() }
                    val idle = values.getOrElse(3) { 0L } + values.getOrElse(4) { 0L }
                    val total = values.sum()

                    val deltaIdle = idle - prevIdle
                    val deltaTotal = total - prevTotal
                    prevIdle = idle
                    prevTotal = total

                    if (deltaTotal > 0L) {
                        return (((deltaTotal - deltaIdle).toFloat() / deltaTotal.toFloat()) * 100f).coerceIn(0f, 100f)
                    }
                }
            }
        } catch (_: Exception) {
            // Android 8+ blocks /proc/stat in non-root SELinux contexts
        }

        readLoadAvgPercentFallback()?.let { return it }
        readCpuFreqUtilizationFallback()?.let { return it }
        return readProcessCpuDeltaFallback()
    }

    private fun readLoadAvgPercentFallback(): Float? {
        return try {
            val text = File("/proc/loadavg").readText().trim()
            val oneMinLoad = text.split(Regex("\\s+")).firstOrNull()?.toFloatOrNull() ?: return null
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            ((oneMinLoad / cores.toFloat()) * 100f).coerceIn(0f, 100f)
        } catch (_: Exception) {
            null
        }
    }

    private fun readCpuFreqUtilizationFallback(): Float? {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        var sumRatio = 0f
        var counted = 0
        for (i in 0 until cores) {
            val base = "/sys/devices/system/cpu/cpu$i/cpufreq"
            val cur = runCatching { File("$base/scaling_cur_freq").readText().trim().toLongOrNull() }.getOrNull()
                ?: continue
            val max = runCatching { File("$base/cpuinfo_max_freq").readText().trim().toLongOrNull() }.getOrNull()
                ?: runCatching { File("$base/scaling_max_freq").readText().trim().toLongOrNull() }.getOrNull()
                ?: continue
            val min = runCatching { File("$base/cpuinfo_min_freq").readText().trim().toLongOrNull() }.getOrNull()
                ?: 0L
            if (max > 0L) {
                val span = (max - min).coerceAtLeast(1L)
                val ratio = if (cur > min) ((cur - min).toFloat() / span.toFloat()) else (cur.toFloat() / max.toFloat())
                sumRatio += ratio.coerceIn(0.03f, 1f)
                counted++
            }
        }
        return if (counted > 0) ((sumRatio / counted.toFloat()) * 100f).coerceIn(1f, 100f) else null
    }

    private fun readProcessCpuDeltaFallback(): Float {
        val nowCpu = Process.getElapsedCpuTime()
        val nowWall = SystemClock.elapsedRealtime()
        if (prevProcCpuMs < 0L || prevProcWallMs <= 0L) {
            prevProcCpuMs = nowCpu
            prevProcWallMs = nowWall
            return 2f
        }
        val dCpu = (nowCpu - prevProcCpuMs).coerceAtLeast(0L)
        val dWall = (nowWall - prevProcWallMs).coerceAtLeast(250L)
        prevProcCpuMs = nowCpu
        prevProcWallMs = nowWall
        return ((dCpu.toFloat() / dWall.toFloat()) * 100f).coerceIn(1f, 100f)
    }

    private data class BatterySnapshot(
        val percent: Int,
        val statusLabel: String,
        val tempCelsius: Float?
    )

    private fun readBatterySnapshot(): BatterySnapshot {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 0
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val label = when (status) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
                BatteryManager.BATTERY_STATUS_FULL -> "Full"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Plugged"
                else -> "On battery"
            }
            val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            val temp = if (tenths != Int.MIN_VALUE && tenths > 0) tenths / 10f else null
            BatterySnapshot(pct, label, temp)
        } catch (_: Exception) {
            BatterySnapshot(0, "Unknown", null)
        }
    }

    private fun readNetworkThroughputKb(): Pair<Float, Float> {
        val now = SystemClock.elapsedRealtime()
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            return 0f to 0f
        }
        if (prevRxBytes < 0L || prevNetSampleMs <= 0L) {
            prevRxBytes = rx
            prevTxBytes = tx
            prevNetSampleMs = now
            return 0f to 0f
        }
        val elapsedSec = ((now - prevNetSampleMs) / 1000f).coerceAtLeast(0.5f)
        val downKb = (((rx - prevRxBytes).coerceAtLeast(0L)) / 1024f) / elapsedSec
        val upKb = (((tx - prevTxBytes).coerceAtLeast(0L)) / 1024f) / elapsedSec
        prevRxBytes = rx
        prevTxBytes = tx
        prevNetSampleMs = now
        return downKb to upKb
    }

    private fun readCpuThermalCelsius(): Float? {
        val thermalDir = File("/sys/class/thermal")
        if (thermalDir.isDirectory) {
            val zones = thermalDir.listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty()
            for (zone in zones) {
                try {
                    val type = File(zone, "type").readText().trim().lowercase()
                    if (type.contains("cpu") || type.contains("soc") || type.contains("tsens")) {
                        val raw = File(zone, "temp").readText().trim().toFloatOrNull() ?: continue
                        val celsius = if (raw > 1000f) raw / 1000f else if (raw > 150f) raw / 10f else raw
                        if (celsius in 10f..110f) return celsius
                    }
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    private fun formatUptime(elapsedMs: Long): String {
        val totalMin = (elapsedMs / 60_000L).coerceAtLeast(0L)
        val days = totalMin / (60L * 24L)
        val hours = (totalMin % (60L * 24L)) / 60L
        val mins = totalMin % 60L
        return when {
            days > 0L -> "up ${days}d ${hours}h"
            hours > 0L -> "up ${hours}h ${mins}m"
            else -> "up ${mins}m"
        }
    }

    private fun findLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallbackIp: String? = null
            for (iface in interfaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap")) {
                            return host
                        }
                        if (fallbackIp == null) fallbackIp = host
                    }
                }
            }
            fallbackIp
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        val SUPPORTED_ANDROID_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

        fun mapAndroidAbiToDebianArch(abi: String): String = when (abi.lowercase()) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a", "armeabi" -> "armhf"
            "x86_64" -> "amd64"
            "x86" -> "i386"
            else -> "arm64"
        }
    }
}
