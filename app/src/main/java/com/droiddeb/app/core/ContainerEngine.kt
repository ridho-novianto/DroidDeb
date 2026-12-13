/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

class ContainerEngine(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val commandRunner: CommandRunner,
    private val logStore: LogStore,
    private val integrityChecker: IntegrityChecker
) {
    val scriptsDir: File = File(context.filesDir, "scripts")
    val nonRootBaseDir: File = File(context.filesDir, "nonroot")
    val nativeLauncherFile: File = File(context.applicationInfo.nativeLibraryDir, "libdroiddeb_launcher.so")

    private val ctlScript: File get() = File(scriptsDir, "droiddeb-ctl.sh")

    fun ensureScriptsDeployed() {
        if (!scriptsDir.exists()) scriptsDir.mkdirs()
        if (!nonRootBaseDir.exists()) nonRootBaseDir.mkdirs()

        val bundled = listOf("bootstrap-rootfs.sh", "droiddeb-ctl.sh", "setup-dev-env.sh")
        for (name in bundled) {
            val dest = File(scriptsDir, name)
            try {
                context.assets.open("scripts/$name").use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                dest.setExecutable(true, false)
            } catch (e: Exception) {
                logStore.warn("Engine", "Could not deploy script $name: ${e.message}")
            }
        }
    }

    suspend fun detectSuAvailable(): Boolean {
        val result = commandRunner.run(listOf("su", "-c", "id -u"), timeoutSeconds = 5L)
        return result.isSuccess && result.stdout.lines().any { it.trim() == "0" }
    }

    suspend fun detectProotPath(): String? {
        val candidates = listOf(
            File(context.applicationInfo.nativeLibraryDir, "libproot.so").absolutePath,
            File(context.filesDir, "bin/proot").absolutePath,
            "/data/data/com.termux/files/usr/bin/proot",
            "/system/bin/proot",
            "/system/xbin/proot"
        )
        candidates.firstOrNull { File(it).canExecute() }?.let { return it }

        val which = commandRunner.run(listOf("sh", "-c", "command -v proot"), timeoutSeconds = 4L)
        val found = which.stdout.trim()
        return found.ifBlank { null }
    }

    fun isLauncherBinaryReady(): Boolean =
        nativeLauncherFile.exists() && nativeLauncherFile.canExecute()

    fun resolveBackend(mode: ExecutionMode, suAvailable: Boolean): ResolvedBackend = when (mode) {
        ExecutionMode.ROOT -> ResolvedBackend.ROOT
        ExecutionMode.NON_ROOT -> ResolvedBackend.NON_ROOT
        ExecutionMode.AUTO -> if (suAvailable) ResolvedBackend.ROOT else ResolvedBackend.NON_ROOT
    }

    fun detectX11SocketDirectory(): String? {
        val candidates = listOf(
            "/data/data/com.termux/files/usr/tmp/.X11-unix",
            "/tmp/.X11-unix",
            File(context.cacheDir, ".X11-unix").absolutePath
        )
        return candidates.firstOrNull { File(it).isDirectory }
    }

    suspend fun inspectRootfs(backend: ResolvedBackend, settings: AppSettings): RootfsCompatStatus =
        withContext(Dispatchers.IO) {
            val rootfsPath = settings.effectiveRootfsPath(backend)
            val isRoot = backend == ResolvedBackend.ROOT

            if (isRoot) {
                val script = """
                    R=${CommandRunner.shellEscape(rootfsPath)}
                    echo "EXISTS=$( [ -d "${'$'}R/etc" ] && echo 1 || echo 0 )"
                    echo "AID_INET=$( grep -q '^aid_inet:x:3003:' "${'$'}R/etc/group" 2>/dev/null && echo 1 || echo 0 )"
                    echo "AID_NET_RAW=$( grep -q '^aid_net_raw:x:3004:' "${'$'}R/etc/group" 2>/dev/null && echo 1 || echo 0 )"
                    echo "APT_FIX=$( grep -q 'APT::Sandbox::User' "${'$'}R/etc/apt/apt.conf.d/99droiddeb-sandbox" 2>/dev/null && echo 1 || echo 0 )"
                    echo "RESOLV=$( [ -s "${'$'}R/etc/resolv.conf" ] && echo 1 || echo 0 )"
                    echo "USER=$( grep -q "^${settings.containerUser}:" "${'$'}R/etc/passwd" 2>/dev/null && echo 1 || echo 0 )"
                """.trimIndent()
                val res = commandRunner.run(listOf("sh", "-c", script), asRoot = true, timeoutSeconds = 6L)
                val map = parseKeyValues(res.stdout)
                RootfsCompatStatus(
                    rootfsExists = map["EXISTS"] == "1",
                    suite = settings.debianSuite,
                    hasAidInet = map["AID_INET"] == "1",
                    hasAidNetRaw = map["AID_NET_RAW"] == "1",
                    hasAptSandboxFix = map["APT_FIX"] == "1",
                    hasResolvConf = map["RESOLV"] == "1",
                    hasDefaultUser = map["USER"] == "1"
                )
            } else {
                val rootfs = File(rootfsPath)
                val etc = File(rootfs, "etc")
                val groupFile = File(etc, "group")
                val passwdFile = File(etc, "passwd")
                val aptFix = File(etc, "apt/apt.conf.d/99droiddeb-sandbox")
                val resolv = File(etc, "resolv.conf")

                val groupText = runCatching { groupFile.readText() }.getOrDefault("")
                val passwdText = runCatching { passwdFile.readText() }.getOrDefault("")
                val aptText = runCatching { aptFix.readText() }.getOrDefault("")

                RootfsCompatStatus(
                    rootfsExists = etc.isDirectory,
                    suite = settings.debianSuite,
                    hasAidInet = groupText.contains("aid_inet:x:3003:"),
                    hasAidNetRaw = groupText.contains("aid_net_raw:x:3004:"),
                    hasAptSandboxFix = aptText.contains("APT::Sandbox::User"),
                    hasResolvConf = resolv.isFile && resolv.length() > 0L,
                    hasDefaultUser = passwdText.contains("${settings.containerUser}:")
                )
            }
        }

    suspend fun applyAndroidCompatOnly(backend: ResolvedBackend, settings: AppSettings): CommandResult {
        val rootfs = settings.effectiveRootfsPath(backend)
        val bootstrapScript = File(scriptsDir, "bootstrap-rootfs.sh").absolutePath
        logStore.info("Rootfs", "Applying Android compatibility layer to $rootfs (${backend.cliValue})")
        return commandRunner.run(
            command = listOf(
                "sh", bootstrapScript,
                "--rootfs", rootfs,
                "--suite", settings.debianSuite,
                "--user", settings.containerUser,
                "--apply-only"
            ),
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 20L,
            logTag = "Rootfs"
        )
    }

    suspend fun startSshServer(backend: ResolvedBackend, settings: AppSettings): Pair<CommandResult, Int?> {
        val port = settings.effectiveSshPort(backend)
        val env = buildCtlEnv(backend, settings)
        logStore.info("MobileServer", "Starting sshd via ${backend.cliValue} backend on port $port...")
        val res = commandRunner.run(
            command = listOf("sh", ctlScript.absolutePath, "--mode", backend.cliValue, "server", "start", "--port", port.toString()),
            env = env,
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 20L,
            logTag = "MobileServer"
        )
        val pid = querySshServerPid(backend, settings)
        return res to pid
    }

    suspend fun stopSshServer(backend: ResolvedBackend, settings: AppSettings): CommandResult {
        val port = settings.effectiveSshPort(backend)
        val env = buildCtlEnv(backend, settings)
        logStore.info("MobileServer", "Stopping sshd (${backend.cliValue})...")
        return commandRunner.run(
            command = listOf("sh", ctlScript.absolutePath, "--mode", backend.cliValue, "server", "stop", "--port", port.toString()),
            env = env,
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 15L,
            logTag = "MobileServer"
        )
    }

    suspend fun querySshServerPid(backend: ResolvedBackend, settings: AppSettings): Int? {
        val port = settings.effectiveSshPort(backend)
        val env = buildCtlEnv(backend, settings)
        val res = commandRunner.run(
            command = listOf("sh", ctlScript.absolutePath, "--mode", backend.cliValue, "server", "status", "--port", port.toString()),
            env = env,
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 6L
        )
        if (!res.isSuccess) return null
        return Regex("""pid=(\d+)""").find(res.stdout)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    suspend fun startDesktopGui(
        backend: ResolvedBackend,
        settings: AppSettings,
        de: DesktopEnvironment = settings.desktopEnvironment
    ): Pair<CommandResult, Int?> {
        val env = buildCtlEnv(backend, settings)
        logStore.info(
            "DesktopGUI",
            "Starting ${de.label} directly on Android screen (DISPLAY=${settings.x11Display}, PULSE_SERVER=${settings.pulseServer})..."
        )
        val res = commandRunner.run(
            command = listOf(
                "sh", ctlScript.absolutePath,
                "--mode", backend.cliValue,
                "gui", "start",
                "--de", de.cliValue,
                "--display", settings.x11Display,
                "--user", settings.containerUser
            ),
            env = env,
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 20L,
            logTag = "DesktopGUI"
        )
        val pid = queryDesktopGuiPid(backend, settings, de)
        return res to pid
    }

    suspend fun stopDesktopGui(
        backend: ResolvedBackend,
        settings: AppSettings,
        de: DesktopEnvironment = settings.desktopEnvironment
    ): CommandResult {
        val env = buildCtlEnv(backend, settings)
        logStore.info("DesktopGUI", "Stopping ${de.label} session...")
        return commandRunner.run(
            command = listOf(
                "sh", ctlScript.absolutePath,
                "--mode", backend.cliValue,
                "gui", "stop",
                "--de", de.cliValue
            ),
            env = env,
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 12L,
            logTag = "DesktopGUI"
        )
    }

    suspend fun launchVsCodeOnAndroidX11(backend: ResolvedBackend, settings: AppSettings): CommandResult {
        val env = buildCtlEnv(backend, settings)
        logStore.info("DesktopGUI", "Launching VS Code ARM64 on local Android X11 (${settings.x11Display})...")
        return commandRunner.run(
            command = listOf(
                "sh", ctlScript.absolutePath,
                "--mode", backend.cliValue,
                "shell", "--user", settings.containerUser,
                "-c",
                "DISPLAY=${settings.x11Display} PULSE_SERVER=${settings.pulseServer} nohup code-droiddeb >/tmp/vscode-droiddeb.log 2>&1 &"
            ),
            env = env,
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 15L,
            logTag = "DesktopGUI"
        )
    }

    suspend fun runQuickShellCommand(
        target: ShellTarget,
        commandLine: String,
        backend: ResolvedBackend,
        settings: AppSettings
    ): CommandResult {
        val trimmed = commandLine.trim()
        if (trimmed.isEmpty()) {
            return CommandResult(exitCode = 0, stdout = "", stderr = "")
        }

        val env = buildCtlEnv(backend, settings)
        logStore.info("QuickShell", "[${target.label}/${backend.cliValue}] $trimmed")

        return when (target) {
            ShellTarget.ANDROID_HOST -> {
                commandRunner.run(
                    command = listOf("sh", "-c", trimmed),
                    env = env,
                    asRoot = backend == ResolvedBackend.ROOT,
                    timeoutSeconds = 30L
                )
            }
            ShellTarget.CONTAINER_ROOT -> {
                commandRunner.run(
                    command = listOf(
                        "sh", ctlScript.absolutePath,
                        "--mode", backend.cliValue,
                        "shell", "--user", "root",
                        "-c", trimmed
                    ),
                    env = env,
                    asRoot = backend == ResolvedBackend.ROOT,
                    timeoutSeconds = 45L
                )
            }
            ShellTarget.CONTAINER_USER -> {
                commandRunner.run(
                    command = listOf(
                        "sh", ctlScript.absolutePath,
                        "--mode", backend.cliValue,
                        "shell", "--user", settings.containerUser,
                        "-c", trimmed
                    ),
                    env = env,
                    asRoot = backend == ResolvedBackend.ROOT,
                    timeoutSeconds = 45L
                )
            }
        }
    }

    suspend fun queryDesktopGuiPid(
        backend: ResolvedBackend,
        settings: AppSettings,
        de: DesktopEnvironment = settings.desktopEnvironment
    ): Int? {
        val env = buildCtlEnv(backend, settings)
        val res = commandRunner.run(
            command = listOf(
                "sh", ctlScript.absolutePath,
                "--mode", backend.cliValue,
                "gui", "status",
                "--de", de.cliValue
            ),
            env = env,
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 6L
        )
        if (!res.isSuccess) return null
        return Regex("""pid=(\d+)""").find(res.stdout)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    suspend fun runDoctorDiagnostics(
        telemetry: SystemTelemetry,
        settings: AppSettings,
        webControlRunning: Boolean
    ): Pair<List<DiagnosticCheck>, IntegrityReport> {
        val suOk = detectSuAvailable()
        val prootPath = detectProotPath()
        val launcherReady = isLauncherBinaryReady()
        val backend = resolveBackend(settings.executionMode, suOk)
        val rootfsStatus = inspectRootfs(backend, settings)
        val x11Dir = detectX11SocketDirectory()
        val sshPort = settings.effectiveSshPort(backend)
        val sshListening = isLocalPortOpen(sshPort)
        val webListening = isLocalPortOpen(settings.webControlPort)
        val integrity = integrityChecker.inspect(scriptsDir)

        val checks = listOf(
            DiagnosticCheck(
                id = "abi",
                title = "Target Architecture (Universal Multi-ABI)",
                value = "${telemetry.primaryAbi} → Debian ${telemetry.debianArch}",
                detail = if (telemetry.isSupportedAbi) {
                    "Supported ABI across arm64-v8a, armeabi-v7a, x86_64, and x86 (Android 8.0+ / API 26+)."
                } else {
                    "Unrecognized ABI (${telemetry.primaryAbi}); attempting fallback."
                },
                severity = if (telemetry.isSupportedAbi) DiagnosticSeverity.PASS else DiagnosticSeverity.WARN
            ),
            DiagnosticCheck(
                id = "su",
                title = "Root Access (su / Linux Namespaces)",
                value = if (suOk) "Available" else "Unavailable",
                detail = if (suOk) "Can use unshare + chroot native backend." else "Non-root PRoot backend will be used in Auto mode.",
                severity = if (suOk) DiagnosticSeverity.PASS else DiagnosticSeverity.INFO
            ),
            DiagnosticCheck(
                id = "launcher",
                title = "Native C Launcher (${telemetry.primaryAbi} static)",
                value = if (launcherReady) "Bundled & Executable" else "Not Packaged",
                detail = nativeLauncherFile.absolutePath,
                severity = if (launcherReady) DiagnosticSeverity.PASS else DiagnosticSeverity.WARN
            ),
            DiagnosticCheck(
                id = "proot",
                title = "PRoot User-Space Binary",
                value = prootPath ?: "Not Found",
                detail = if (prootPath != null) "Non-root container execution available." else "Install proot for non-root mode.",
                severity = if (prootPath != null) DiagnosticSeverity.PASS else DiagnosticSeverity.WARN
            ),
            DiagnosticCheck(
                id = "rootfs",
                title = "Debian ${settings.debianSuite} (${telemetry.debianArch}) Rootfs",
                value = if (rootfsStatus.rootfsExists) "Installed" else "Not Initialized",
                detail = settings.effectiveRootfsPath(backend),
                severity = if (rootfsStatus.rootfsExists) DiagnosticSeverity.PASS else DiagnosticSeverity.WARN
            ),
            DiagnosticCheck(
                id = "compat",
                title = "Android Compat Layer (3003/3004 + APT + DNS)",
                value = listOf(
                    if (rootfsStatus.hasAidInet) "aid_inet" else null,
                    if (rootfsStatus.hasAidNetRaw) "aid_net_raw" else null,
                    if (rootfsStatus.hasAptSandboxFix) "APT" else null,
                    if (rootfsStatus.hasResolvConf) "DNS" else null
                ).filterNotNull().joinToString(" • ").ifBlank { "Missing" },
                detail = "Requires aid_inet (3003), aid_net_raw (3004), APT::Sandbox::User \"root\";, and /etc/resolv.conf.",
                severity = if (rootfsStatus.hasAidInet && rootfsStatus.hasAptSandboxFix && rootfsStatus.hasResolvConf) {
                    DiagnosticSeverity.PASS
                } else {
                    DiagnosticSeverity.WARN
                }
            ),
            DiagnosticCheck(
                id = "x11",
                title = "Local Android X11 Socket (/tmp/.X11-unix)",
                value = x11Dir ?: "Inactive",
                detail = if (x11Dir != null) "Ready for direct XFCE4/LXQt & VS Code display on Android." else "Start Termux:X11 on Android before launching Desktop GUI.",
                severity = if (x11Dir != null) DiagnosticSeverity.PASS else DiagnosticSeverity.INFO
            ),
            DiagnosticCheck(
                id = "ports",
                title = "Service Ports (SSH :$sshPort / Web :${settings.webControlPort})",
                value = "SSH ${if (sshListening) "OPEN" else "IDLE"} | Web ${if (webListening || webControlRunning) "OPEN" else "IDLE"}",
                detail = "Default SSH is 2222 (non-root) or 22 (root); Laptop Web Control defaults to 8800.",
                severity = DiagnosticSeverity.INFO
            ),
            DiagnosticCheck(
                id = "integrity",
                title = "APK Signature & SHA-256 Integrity",
                value = if (integrity.signatureVerified) "Verified" else if (integrity.isDebugBuild) "Debug Build" else "Unpinned / Mismatch",
                detail = integrity.statusSummary,
                severity = when {
                    integrity.signatureVerified -> DiagnosticSeverity.PASS
                    integrity.isDebugBuild -> DiagnosticSeverity.INFO
                    else -> DiagnosticSeverity.WARN
                }
            )
        )

        return checks to integrity
    }

    fun buildSetupCommands(backend: ResolvedBackend, settings: AppSettings, debianArch: String = "arm64"): Map<String, String> {
        val rootfs = settings.effectiveRootfsPath(backend)
        val ctl = ctlScript.absolutePath
        val mode = backend.cliValue
        return mapOf(
            "bootstrap" to "sh ${File(scriptsDir, "bootstrap-rootfs.sh").absolutePath} --rootfs $rootfs --suite ${settings.debianSuite} --arch $debianArch",
            "extract" to "sh $ctl --mode $mode install --tarball /sdcard/Download/droiddeb-${settings.debianSuite}-$debianArch.tar.gz",
            "codingStack" to "sh $ctl --mode $mode shell --user root -c \"bash /root/setup-dev-env.sh --user ${settings.containerUser}\"",
            "desktopStack" to "sh $ctl --mode $mode shell --user root -c \"bash /root/setup-dev-env.sh --de ${settings.desktopEnvironment.cliValue} --vscode --user ${settings.containerUser}\"",
            "sshConnect" to "ssh -p ${settings.effectiveSshPort(backend)} ${settings.containerUser}@<ANDROID_IP>",
            "opencode" to "sh $ctl --mode $mode shell --user ${settings.containerUser} -c \"opencode\""
        )
    }

    private suspend fun buildCtlEnv(backend: ResolvedBackend, settings: AppSettings): Map<String, String> {
        val proot = detectProotPath().orEmpty()
        return buildMap {
            put("DROIDDEB_MODE", backend.cliValue)
            put("DROIDDEB_ROOT_ROOTFS", settings.rootRootfsPath)
            put("DROIDDEB_NONROOT_DIR", nonRootBaseDir.absolutePath)
            put("DROIDDEB_LAUNCHER_BIN", nativeLauncherFile.absolutePath)
            if (proot.isNotBlank()) put("DROIDDEB_PROOT_BIN", proot)
            put("DROIDDEB_PULSE_SERVER", settings.pulseServer)
            detectX11SocketDirectory()?.let { put("DROIDDEB_X11_DIR", it) }
        }
    }

    private suspend fun isLocalPortOpen(port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 250)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun parseKeyValues(text: String): Map<String, String> =
        text.lines().mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }.toMap()
}
