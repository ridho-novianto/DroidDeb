/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

class SystemMetricsCollector(private val context: Context) {

    private var prevIdle: Long = 0L
    private var prevTotal: Long = 0L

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

        return SystemTelemetry(
            cpuLoadPercent = readCpuLoadPercent(),
            temperatureCelsius = readDeviceTemperatureCelsius(),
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
        return try {
            val line = File("/proc/stat").bufferedReader().use { it.readLine() } ?: return 0f
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 5 || parts[0] != "cpu") return 0f
            val values = parts.drop(1).mapNotNull { it.toLongOrNull() }
            val idle = values.getOrElse(3) { 0L } + values.getOrElse(4) { 0L }
            val total = values.sum()

            val deltaIdle = idle - prevIdle
            val deltaTotal = total - prevTotal
            prevIdle = idle
            prevTotal = total

            if (deltaTotal <= 0L) {
                0f
            } else {
                (((deltaTotal - deltaIdle).toFloat() / deltaTotal.toFloat()) * 100f).coerceIn(0f, 100f)
            }
        } catch (_: Exception) {
            // Android 8+ may restrict /proc/stat in non-root SELinux contexts; fallback to /proc/loadavg
            readLoadAvgPercentFallback()
        }
    }

    private fun readLoadAvgPercentFallback(): Float {
        return try {
            val text = File("/proc/loadavg").readText().trim()
            val oneMinLoad = text.split(Regex("\\s+")).firstOrNull()?.toFloatOrNull() ?: return 0f
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            ((oneMinLoad / cores.toFloat()) * 100f).coerceIn(0f, 100f)
        } catch (_: Exception) {
            0f
        }
    }

    private fun readDeviceTemperatureCelsius(): Float? {
        // Try sysfs thermal zones first
        val thermalDir = File("/sys/class/thermal")
        if (thermalDir.isDirectory) {
            val zones = thermalDir.listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty()
            for (zone in zones) {
                try {
                    val type = File(zone, "type").readText().trim().lowercase()
                    if (type.contains("cpu") || type.contains("soc") || type.contains("tsens") || type.contains("battery")) {
                        val raw = File(zone, "temp").readText().trim().toFloatOrNull() ?: continue
                        val celsius = if (raw > 1000f) raw / 1000f else if (raw > 150f) raw / 10f else raw
                        if (celsius in 10f..110f) return celsius
                    }
                } catch (_: Exception) {
                    // Ignore restricted sysfs nodes
                }
            }
        }
        // Fallback to Android BatteryManager temperature (always accessible without root)
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            if (tenths != Int.MIN_VALUE && tenths > 0) tenths / 10f else null
        } catch (_: Exception) {
            null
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
