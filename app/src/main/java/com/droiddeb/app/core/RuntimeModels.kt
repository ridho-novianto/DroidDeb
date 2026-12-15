/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

enum class NavSection(val title: String, val shortLabel: String) {
    OVERVIEW("Overview", "Home"),
    CONTAINERS("Debian", "Debian"),
    DESKTOP_CODING("Desktop", "Desktop"),
    QUICK_SHELL("Shell", "Shell"),
    SYSTEM("System", "System"),
    MOBILE_SERVER("Mobile Server", "Server"),
    NETWORK_HARDWARE("Network & USB", "Network"),
    WEB_CONTROL("Web Console", "Web"),
    DOCTOR_COPYRIGHT("Doctor & Logs", "Doctor")
}

enum class ShellTarget(val label: String) {
    CONTAINER_USER("Debian (droiddeb)"),
    CONTAINER_ROOT("Debian (root)"),
    ANDROID_HOST("Android Host")
}

data class ShellLine(
    val timestamp: String,
    val text: String,
    val isCommand: Boolean = false,
    val isError: Boolean = false
)

enum class ExecutionMode(val cliValue: String, val label: String) {
    AUTO("auto", "Auto"),
    ROOT("root", "Root"),
    NON_ROOT("nonroot", "Non-Root");

    companion object {
        fun fromCli(value: String?): ExecutionMode =
            entries.firstOrNull { it.cliValue.equals(value, ignoreCase = true) } ?: AUTO
    }
}

enum class ResolvedBackend(val cliValue: String, val displayName: String) {
    ROOT("root", "Root (unshare + chroot)"),
    NON_ROOT("nonroot", "Non-Root (PRoot user-space)")
}

enum class DesktopEnvironment(val cliValue: String, val label: String, val startBinary: String) {
    XFCE4("xfce4", "XFCE4 (Lightweight)", "startxfce4"),
    LXQT("lxqt", "LXQt (Ultra-Light)", "startlxqt");

    companion object {
        fun fromCli(value: String?): DesktopEnvironment =
            entries.firstOrNull { it.cliValue.equals(value, ignoreCase = true) } ?: XFCE4
    }
}

enum class ServiceHealth {
    RUNNING,
    STOPPED,
    WARNING,
    ERROR
}

data class ServiceItem(
    val id: String,
    val name: String,
    val description: String,
    val port: Int? = null,
    val pid: Int? = null,
    val health: ServiceHealth = ServiceHealth.STOPPED,
    val detail: String = ""
)

data class SystemTelemetry(
    val cpuLoadPercent: Float = 0f,
    val temperatureCelsius: Float? = null,
    val batteryTempCelsius: Float? = null,
    val batteryPercent: Int = 0,
    val batteryStatus: String = "Unknown",
    val netDownKbPerSec: Float = 0f,
    val netUpKbPerSec: Float = 0f,
    val uptimeFormatted: String = "up 0m",
    val memoryUsedMb: Long = 0L,
    val memoryTotalMb: Long = 0L,
    val storageUsedGb: Float = 0f,
    val storageTotalGb: Float = 0f,
    val deviceModel: String = "",
    val androidVersion: String = "",
    val primaryAbi: String = "",
    val debianArch: String = "arm64",
    val isSupportedAbi: Boolean = true
) {
    val memoryRatio: Float
        get() = if (memoryTotalMb > 0L) (memoryUsedMb.toFloat() / memoryTotalMb.toFloat()).coerceIn(0f, 1f) else 0f

    val storageRatio: Float
        get() = if (storageTotalGb > 0f) (storageUsedGb / storageTotalGb).coerceIn(0f, 1f) else 0f
}

data class NetworkReachInfo(
    val localIp: String = "127.0.0.1",
    val tailscaleIp: String? = null,
    val usbTetheringIp: String? = null,
    val hostname: String = "droiddeb",
    val sshPort: Int = 2222,
    val webControlPort: Int = 8800,
    val isLanReachable: Boolean = false
)

data class RootfsInstallProgress(
    val inProgress: Boolean = false,
    val stage: String = "",
    val progress: Float = 0f,
    val detail: String = ""
)

data class RootfsCompatStatus(
    val rootfsExists: Boolean = false,
    val suite: String = "bookworm",
    val hasAidInet: Boolean = false,
    val hasAidNetRaw: Boolean = false,
    val hasAptSandboxFix: Boolean = false,
    val hasResolvConf: Boolean = false,
    val hasDefaultUser: Boolean = false
)

enum class DiagnosticSeverity {
    PASS,
    WARN,
    FAIL,
    INFO
}

data class DiagnosticCheck(
    val id: String,
    val title: String,
    val value: String,
    val detail: String,
    val severity: DiagnosticSeverity
)

data class IntegrityReport(
    val packageName: String,
    val versionName: String,
    val isDebugBuild: Boolean,
    val signingCertSha256: String,
    val expectedCertSha256: String,
    val signatureVerified: Boolean,
    val apkFileSha256: String,
    val scriptBundleSha256: String,
    val statusSummary: String
)

enum class LogLevel {
    INFO,
    WARN,
    ERROR
}

data class LogEntry(
    val timestamp: String,
    val tag: String,
    val level: LogLevel,
    val message: String
)

data class AppSettings(
    val executionMode: ExecutionMode = ExecutionMode.AUTO,
    val debianSuite: String = "bookworm",
    val rootRootfsPath: String = "/data/local/droiddeb/rootfs",
    val nonRootRootfsPath: String = "",
    val rootSshPort: Int = 22,
    val nonRootSshPort: Int = 2222,
    val webControlPort: Int = 8800,
    val webControlToken: String = "",
    val wakeLockEnabled: Boolean = true,
    val desktopEnvironment: DesktopEnvironment = DesktopEnvironment.XFCE4,
    val desktopUseTermuxX11: Boolean = false,
    val x11Display: String = ":0",
    val pulseServer: String = "127.0.0.1:4713",
    val containerUser: String = "droiddeb",
    val sshPassword: String = "droiddeb",
    val rootSshLogin: Boolean = true,
    val autoStartOnBoot: Boolean = true
) {
    fun effectiveSshPort(backend: ResolvedBackend): Int =
        if (backend == ResolvedBackend.ROOT) rootSshPort else nonRootSshPort

    fun effectiveRootfsPath(backend: ResolvedBackend, suite: String = debianSuite): String {
        val base = if (backend == ResolvedBackend.ROOT) rootRootfsPath else nonRootRootfsPath
        val cleanBase = base.trimEnd('/')
        return if (cleanBase.endsWith("-$suite")) cleanBase else "$cleanBase-$suite"
    }
}

data class TelemetryHistory(
    val cpu: List<Float> = emptyList(),
    val temp: List<Float> = emptyList(),
    val net: List<Float> = emptyList(),
    val battery: List<Float> = emptyList(),
    val memory: List<Float> = emptyList(),
    val storage: List<Float> = emptyList()
) {
    fun append(t: SystemTelemetry, maxPoints: Int = 24): TelemetryHistory = TelemetryHistory(
        cpu = (cpu + t.cpuLoadPercent).takeLast(maxPoints),
        temp = (temp + (t.temperatureCelsius ?: t.batteryTempCelsius ?: 0f)).takeLast(maxPoints),
        net = (net + t.netDownKbPerSec).takeLast(maxPoints),
        battery = (battery + t.batteryPercent.toFloat()).takeLast(maxPoints),
        memory = (memory + (t.memoryUsedMb / 1024f)).takeLast(maxPoints),
        storage = (storage + t.storageUsedGb).takeLast(maxPoints)
    )
}

data class DroidDebUiState(
    val activeSection: NavSection = NavSection.OVERVIEW,
    val settings: AppSettings = AppSettings(),
    val suAvailable: Boolean = false,
    val prootAvailable: Boolean = false,
    val launcherBinaryReady: Boolean = false,
    val resolvedBackend: ResolvedBackend = ResolvedBackend.NON_ROOT,
    val telemetry: SystemTelemetry = SystemTelemetry(),
    val telemetryHistory: TelemetryHistory = TelemetryHistory(),
    val network: NetworkReachInfo = NetworkReachInfo(),
    val hardware: HardwareConnectivityState = HardwareConnectivityState(),
    val rootfsStatus: RootfsCompatStatus = RootfsCompatStatus(),
    val bookwormInstalled: Boolean = false,
    val trixieInstalled: Boolean = false,
    val installProgress: RootfsInstallProgress = RootfsInstallProgress(),
    val foregroundServiceRunning: Boolean = false,
    val sshdRunning: Boolean = false,
    val sshdPid: Int? = null,
    val webControlRunning: Boolean = false,
    val desktopGuiRunning: Boolean = false,
    val desktopGuiPid: Int? = null,
    val desktopProgressText: String? = null,
    val lastDesktopError: String? = null,
    val localAiRunning: Boolean = false,
    val localAiPid: Int? = null,
    val localAiModelId: String = "qwen2.5-0.5b",
    val localAiBusyText: String? = null,
    val localAiError: String? = null,
    val aiChatMessages: List<AiChatMessage> = emptyList(),
    val aiChatLoading: Boolean = false,
    val x11SocketDetected: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val services: List<ServiceItem> = emptyList(),
    val diagnostics: List<DiagnosticCheck> = emptyList(),
    val integrityReport: IntegrityReport? = null,
    val logs: List<LogEntry> = emptyList(),
    val shellTarget: ShellTarget = ShellTarget.CONTAINER_USER,
    val shellHistory: List<ShellLine> = emptyList(),
    val shellRunning: Boolean = false,
    val isBusy: Boolean = false,
    val statusBannerMessage: String = "Initializing DroidDeb container runtime...",
    val statusBannerHealth: ServiceHealth = ServiceHealth.RUNNING
)
