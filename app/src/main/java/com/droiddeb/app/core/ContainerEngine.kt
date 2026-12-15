/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.content.Context
import android.net.Uri
import android.os.Build
import android.system.Os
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
    private val integrityChecker: IntegrityChecker,
    val rootfsInstaller: RootfsInstaller
) {
    val scriptsDir: File = File(context.filesDir, "scripts")
    val nonRootBaseDir: File = File(context.filesDir, "nonroot")
    val stateDirNonRoot: File = File(context.filesDir, "run")
    val nativeLauncherFile: File = File(context.applicationInfo.nativeLibraryDir, "libdroiddeb_launcher.so")

    @Volatile
    private var cachedSuAvailable: Boolean? = null

    @Volatile
    private var cachedRootX11Dir: String? = null

    private val autoHealedRootfses: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    private val nonRootProcesses = java.util.concurrent.ConcurrentHashMap<String, Process>()
    private val cachedProotProfiles = java.util.concurrent.ConcurrentHashMap<String, ProotProfile>()

    @Volatile
    var lastProotDiagnostic: String? = null
        private set

    private data class ProotProfile(
        val name: String,
        val killOnExit: Boolean,
        val bindDevShm: Boolean,
        val bindSys: Boolean,
        val bindFakeProc: Boolean,
        val bindSdcard: Boolean,
        val noSeccomp: Boolean,
        val useLoader: Boolean
    )

    data class ContainerRuntimeSnapshot(
        val rootfsStatus: RootfsCompatStatus,
        val bookwormInstalled: Boolean,
        val trixieInstalled: Boolean,
        val sshdPid: Int?,
        val desktopGuiPid: Int?
    )

    fun ensureScriptsDeployed() {
        scriptsDir.mkdirs()
        nonRootBaseDir.mkdirs()
        stateDirNonRoot.mkdirs()

        val bundled = listOf("bootstrap-rootfs.sh", "droiddeb-ctl.sh", "droiddeb-provision.sh", "setup-dev-env.sh")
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

    suspend fun detectSuAvailable(forceRecheck: Boolean = false): Boolean {
        if (!forceRecheck) {
            cachedSuAvailable?.let { return it }
        }
        val result = commandRunner.run(listOf("su", "-c", "id -u"), timeoutSeconds = 5L)
        val ok = result.isSuccess && result.stdout.lines().any { it.trim() == "0" }
        cachedSuAvailable = ok
        return ok
    }

    /**
     * Collects rootfs compat, bookworm/trixie presence, sshd PID, and desktop GUI PID
     * in a SINGLE batched su call (Root mode) or direct Java File reads (Non-Root mode)
     * so Magisk/KernelSU never spams "granted superuser rights" toasts.
     */
    suspend fun inspectRuntimeSnapshot(
        backend: ResolvedBackend,
        settings: AppSettings
    ): ContainerRuntimeSnapshot = withContext(Dispatchers.IO) {
        val activePath = settings.effectiveRootfsPath(backend, settings.debianSuite)
        val bookwormPath = settings.effectiveRootfsPath(backend, "bookworm")
        val trixiePath = settings.effectiveRootfsPath(backend, "trixie")
        val stateDir = stateDirFor(backend)
        val sshPidFile = "$stateDir/sshd.pid"
        val guiPidFile = "$stateDir/gui-${settings.desktopEnvironment.cliValue}.pid"

        if (backend == ResolvedBackend.ROOT) {
            val escActive = CommandRunner.shellEscape(activePath)
            val escBook = CommandRunner.shellEscape(bookwormPath)
            val escTrix = CommandRunner.shellEscape(trixiePath)
            val escSshPid = CommandRunner.shellEscape(sshPidFile)
            val escGuiPid = CommandRunner.shellEscape(guiPidFile)
            val script = """
                echo "EXISTS=$( [ -d $escActive/etc ] && echo 1 || echo 0 )"
                echo "BOOKWORM=$( [ -d $escBook/etc ] && echo 1 || echo 0 )"
                echo "TRIXIE=$( [ -d $escTrix/etc ] && echo 1 || echo 0 )"
                echo "AID_INET=$( grep -q '^aid_inet:x:3003:' $escActive/etc/group 2>/dev/null && echo 1 || echo 0 )"
                echo "AID_NET_RAW=$( grep -q '^aid_net_raw:x:3004:' $escActive/etc/group 2>/dev/null && echo 1 || echo 0 )"
                echo "APT_FIX=$( grep -q 'APT::Sandbox::User' $escActive/etc/apt/apt.conf.d/99droiddeb-sandbox 2>/dev/null && echo 1 || echo 0 )"
                echo "RESOLV=$( [ -s $escActive/etc/resolv.conf ] && echo 1 || echo 0 )"
                echo "USER=$( grep -q "^${settings.containerUser}:" $escActive/etc/passwd 2>/dev/null && echo 1 || echo 0 )"
                SSHP=""; if [ -f $escSshPid ]; then P=$(cat $escSshPid 2>/dev/null); kill -0 "${'$'}P" 2>/dev/null && SSHP="${'$'}P"; fi; echo "SSHPID=${'$'}SSHP"
                GUIP=""; if [ -f $escGuiPid ]; then P=$(cat $escGuiPid 2>/dev/null); kill -0 "${'$'}P" 2>/dev/null && GUIP="${'$'}P"; fi; echo "GUIPID=${'$'}GUIP"
                XDIR=""; for xd in /data/data/com.termux/files/usr/tmp/.X11-unix /data/user/0/com.termux/files/usr/tmp/.X11-unix /data/local/tmp/.X11-unix /tmp/.X11-unix; do if [ -S "${'$'}xd/X0" ]; then XDIR="${'$'}xd"; break; fi; done; echo "X11DIR=${'$'}XDIR"
            """.trimIndent()
            val res = commandRunner.run(listOf("sh", "-c", script), asRoot = true, timeoutSeconds = 8L)
            val map = parseKeyValues(res.stdout)
            cachedRootX11Dir = map["X11DIR"]?.takeIf { it.isNotBlank() }
            ContainerRuntimeSnapshot(
                rootfsStatus = RootfsCompatStatus(
                    rootfsExists = map["EXISTS"] == "1",
                    suite = settings.debianSuite,
                    hasAidInet = map["AID_INET"] == "1",
                    hasAidNetRaw = map["AID_NET_RAW"] == "1",
                    hasAptSandboxFix = map["APT_FIX"] == "1",
                    hasResolvConf = map["RESOLV"] == "1",
                    hasDefaultUser = map["USER"] == "1"
                ),
                bookwormInstalled = map["BOOKWORM"] == "1",
                trixieInstalled = map["TRIXIE"] == "1",
                sshdPid = map["SSHPID"]?.toIntOrNull(),
                desktopGuiPid = map["GUIPID"]?.toIntOrNull()
            )
        } else {
            val rootfsStatus = inspectRootfs(backend, settings)
            ContainerRuntimeSnapshot(
                rootfsStatus = rootfsStatus,
                bookwormInstalled = File(bookwormPath, "etc").isDirectory,
                trixieInstalled = File(trixiePath, "etc").isDirectory,
                sshdPid = querySshServerPid(backend, settings),
                desktopGuiPid = queryDesktopGuiPid(backend, settings, settings.desktopEnvironment)
            )
        }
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
        cachedRootX11Dir?.let { return it }
        val candidates = listOf(
            "/data/data/com.termux/files/usr/tmp/.X11-unix",
            "/data/user/0/com.termux/files/usr/tmp/.X11-unix",
            "/data/local/tmp/.X11-unix",
            "/tmp/.X11-unix",
            File(context.cacheDir, ".X11-unix").absolutePath
        )
        return candidates.firstOrNull { File(it, "X0").exists() }
    }

    private suspend fun detectX11SocketDirectoryLive(backend: ResolvedBackend): String? {
        if (backend == ResolvedBackend.ROOT) {
            val probe = commandRunner.run(
                command = listOf(
                    "sh", "-c",
                    "for xd in /data/data/com.termux/files/usr/tmp/.X11-unix /data/user/0/com.termux/files/usr/tmp/.X11-unix /data/local/tmp/.X11-unix /tmp/.X11-unix; do if [ -S \"\$xd/X0\" ]; then echo \"\$xd\"; break; fi; done"
                ),
                asRoot = true,
                timeoutSeconds = 5L
            )
            val found = probe.stdout.trim().takeIf { it.isNotBlank() }
            cachedRootX11Dir = found
            return found
        }
        return detectX11SocketDirectory()
    }

    suspend fun isSuiteInstalled(backend: ResolvedBackend, settings: AppSettings, suite: String): Boolean =
        withContext(Dispatchers.IO) {
            val path = settings.effectiveRootfsPath(backend, suite)
            if (backend == ResolvedBackend.ROOT) {
                val res = commandRunner.run(
                    listOf("sh", "-c", "[ -d ${CommandRunner.shellEscape(path)}/etc ] && echo 1 || echo 0"),
                    asRoot = true,
                    timeoutSeconds = 5L
                )
                res.stdout.trim() == "1"
            } else {
                File(path, "etc").isDirectory
            }
        }

    suspend fun inspectRootfs(backend: ResolvedBackend, settings: AppSettings): RootfsCompatStatus =
        withContext(Dispatchers.IO) {
            val rootfsPath = settings.effectiveRootfsPath(backend, settings.debianSuite)
            val isRoot = backend == ResolvedBackend.ROOT

            if (isRoot) {
                val esc = CommandRunner.shellEscape(rootfsPath)
                val script = """
                    echo "EXISTS=$( [ -d $esc/etc ] && echo 1 || echo 0 )"
                    echo "AID_INET=$( grep -q '^aid_inet:x:3003:' $esc/etc/group 2>/dev/null && echo 1 || echo 0 )"
                    echo "AID_NET_RAW=$( grep -q '^aid_net_raw:x:3004:' $esc/etc/group 2>/dev/null && echo 1 || echo 0 )"
                    echo "APT_FIX=$( grep -q 'APT::Sandbox::User' $esc/etc/apt/apt.conf.d/99droiddeb-sandbox 2>/dev/null && echo 1 || echo 0 )"
                    echo "RESOLV=$( [ -s $esc/etc/resolv.conf ] && echo 1 || echo 0 )"
                    echo "USER=$( grep -q "^${settings.containerUser}:" $esc/etc/passwd 2>/dev/null && echo 1 || echo 0 )"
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

    suspend fun downloadAndInstallDebian(
        backend: ResolvedBackend,
        settings: AppSettings,
        suite: String,
        debianArch: String,
        onProgress: (RootfsInstallProgress) -> Unit
    ): Result<String> {
        val targetPath = settings.effectiveRootfsPath(backend, suite)
        return rootfsInstaller.downloadAndInstall(
            suite = suite,
            debianArch = debianArch,
            targetRootfsPath = targetPath,
            asRoot = backend == ResolvedBackend.ROOT,
            defaultUser = settings.containerUser,
            onProgress = onProgress
        )
    }

    suspend fun importLocalRootfsTarball(
        uri: Uri,
        backend: ResolvedBackend,
        settings: AppSettings,
        suite: String,
        debianArch: String,
        onProgress: (RootfsInstallProgress) -> Unit
    ): Result<String> {
        val targetPath = settings.effectiveRootfsPath(backend, suite)
        return rootfsInstaller.importLocalTarball(
            uri = uri,
            suite = suite,
            debianArch = debianArch,
            targetRootfsPath = targetPath,
            asRoot = backend == ResolvedBackend.ROOT,
            defaultUser = settings.containerUser,
            onProgress = onProgress
        )
    }

    suspend fun applyAndroidCompatOnly(
        backend: ResolvedBackend,
        settings: AppSettings,
        debianArch: String = "arm64"
    ): Result<String> {
        val rootfs = settings.effectiveRootfsPath(backend, settings.debianSuite)
        return rootfsInstaller.applyAndroidCompatNative(
            rootfsPath = rootfs,
            suite = settings.debianSuite,
            debianArch = debianArch,
            defaultUser = settings.containerUser,
            asRoot = backend == ResolvedBackend.ROOT
        )
    }

    private suspend fun buildContainerExecArgs(
        backend: ResolvedBackend,
        settings: AppSettings,
        user: String,
        displayVal: String?,
        innerCommand: String,
        bindX11Socket: Boolean = false
    ): Result<List<String>> {
        val rootfs = settings.effectiveRootfsPath(backend, settings.debianSuite)
        val x11Dir = if (bindX11Socket) detectX11SocketDirectory() else null

        if (backend == ResolvedBackend.ROOT) {
            if (!isLauncherBinaryReady()) {
                return Result.failure(IllegalStateException("Native launcher not executable: ${nativeLauncherFile.absolutePath}"))
            }
            val cmd = mutableListOf(
                nativeLauncherFile.absolutePath,
                "-r", rootfs,
                "-H", "droiddeb",
                "-s", "256M",
                "-R", "64M"
            )
            if (x11Dir != null) {
                cmd.addAll(listOf("-b", "$x11Dir:/tmp/.X11-unix"))
            }
            if (scriptsDir.isDirectory) {
                cmd.addAll(listOf("-b", "${scriptsDir.absolutePath}:/opt/droiddeb:ro"))
            }
            if (File("/dev/bus/usb").isDirectory) {
                cmd.addAll(listOf("-b", "/dev/bus/usb:/dev/bus/usb"))
            }
            if (File("/sdcard").isDirectory) {
                cmd.addAll(listOf("-b", "/sdcard:/mnt/sdcard"))
            }
            if (!displayVal.isNullOrBlank()) {
                cmd.addAll(
                    listOf(
                        "-e", "DISPLAY=$displayVal",
                        "-e", "PULSE_SERVER=${settings.pulseServer}",
                        "-e", "XDG_RUNTIME_DIR=/tmp/runtime-$user"
                    )
                )
            }
            cmd.addAll(
                listOf(
                    "-e", "DROIDDEB_BACKEND=root",
                    "-e", "USER=$user",
                    "-e", "LOGNAME=$user",
                    "-e", "TMPDIR=/tmp"
                )
            )
            if (user != "root") {
                cmd.addAll(listOf("-u", "1000:1000", "-w", "/home/$user"))
            } else {
                cmd.addAll(listOf("-w", "/root"))
            }
            cmd.addAll(listOf("--", "/bin/sh", "-c", innerCommand))
            return Result.success(cmd)
        } else {
            val proot = detectProotPath()
                ?: return Result.failure(IllegalStateException("PRoot binary not found. Reinstall DroidDeb APK or switch to Root mode."))
            val profile = resolveWorkingProotProfile(proot, rootfs)
                ?: return Result.failure(
                    IllegalStateException(
                        "PRoot could not start on this device: ${lastProotDiagnostic ?: "check rootfs installation"}"
                    )
                )
            return Result.success(
                assembleProotCommand(
                    proot = proot,
                    rootfs = rootfs,
                    profile = profile,
                    user = user,
                    displayVal = displayVal,
                    pulseServer = settings.pulseServer,
                    x11Dir = x11Dir,
                    innerCommand = innerCommand
                )
            )
        }
    }

    private fun assembleProotCommand(
        proot: String,
        rootfs: String,
        profile: ProotProfile,
        user: String,
        displayVal: String?,
        pulseServer: String,
        x11Dir: String?,
        innerCommand: String
    ): List<String> {
        val containerHome = if (user == "root") "/root" else "/home/$user"
        val rootfsDir = File(rootfs)
        val rootfsTmp = File(rootfsDir, "tmp").apply { mkdirs() }
        runCatching { Os.chmod(rootfsTmp.absolutePath, 0b111_111_111) }
        File(rootfsDir, "dev/shm").mkdirs()
        File(rootfsDir, "run").mkdirs()
        File(rootfsDir, "opt/droiddeb").mkdirs()
        File(rootfsDir, "mnt/sdcard").mkdirs()
        File(rootfsDir, containerHome.removePrefix("/")).mkdirs()

        val cmd = mutableListOf(proot, "--link2symlink")
        if (profile.killOnExit) cmd.add("--kill-on-exit")
        cmd.addAll(listOf("-0", "-r", rootfs, "-b", "/dev"))
        if (profile.bindDevShm) cmd.addAll(listOf("-b", "${rootfsTmp.absolutePath}:/dev/shm"))
        cmd.addAll(listOf("-b", "/proc"))
        if (profile.bindSys && File("/sys").canRead()) cmd.addAll(listOf("-b", "/sys"))
        if (profile.bindFakeProc) {
            for ((fakePath, targetProc) in prepareProotFakeProcBinds()) {
                cmd.addAll(listOf("-b", "$fakePath:$targetProc"))
            }
        }
        if (x11Dir != null) cmd.addAll(listOf("-b", "$x11Dir:/tmp/.X11-unix"))
        if (scriptsDir.isDirectory) cmd.addAll(listOf("-b", "${scriptsDir.absolutePath}:/opt/droiddeb"))
        if (profile.bindSdcard && File("/sdcard").let { it.isDirectory && it.canRead() }) {
            cmd.addAll(listOf("-b", "/sdcard:/mnt/sdcard"))
        }
        cmd.addAll(listOf("-w", containerHome))

        cmd.addAll(
            listOf(
                "/usr/bin/env", "-i",
                "HOME=$containerHome",
                "USER=$user",
                "LOGNAME=$user",
                "TMPDIR=/tmp",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "TERM=xterm-256color",
                "LANG=C.UTF-8",
                "DROIDDEB_BACKEND=nonroot",
                "MOZ_FAKE_NO_SANDBOX=1"
            )
        )
        if (!displayVal.isNullOrBlank()) {
            cmd.addAll(
                listOf(
                    "DISPLAY=$displayVal",
                    "PULSE_SERVER=$pulseServer",
                    "XDG_RUNTIME_DIR=/tmp/runtime-$user"
                )
            )
        }
        cmd.addAll(listOf("/bin/sh", "-c", innerCommand))
        return cmd
    }

    private suspend fun resolveWorkingProotProfile(proot: String, rootfs: String): ProotProfile? {
        cachedProotProfiles[rootfs]?.let { return it }
        if (!File(rootfs, "bin/sh").exists() && !File(rootfs, "usr/bin/sh").exists()) {
            lastProotDiagnostic = "Debian rootfs missing at $rootfs (tap 1-Click Install Debian first)"
            return null
        }

        val candidates = listOf(
            ProotProfile("full-noseccomp", killOnExit = true, bindDevShm = true, bindSys = true, bindFakeProc = true, bindSdcard = true, noSeccomp = true, useLoader = true),
            ProotProfile("full-seccomp", killOnExit = true, bindDevShm = true, bindSys = true, bindFakeProc = true, bindSdcard = false, noSeccomp = false, useLoader = true),
            ProotProfile("safe-noseccomp", killOnExit = false, bindDevShm = false, bindSys = false, bindFakeProc = true, bindSdcard = false, noSeccomp = true, useLoader = true),
            ProotProfile("safe-seccomp", killOnExit = false, bindDevShm = false, bindSys = false, bindFakeProc = false, bindSdcard = false, noSeccomp = false, useLoader = true),
            ProotProfile("minimal-noloader", killOnExit = false, bindDevShm = false, bindSys = false, bindFakeProc = false, bindSdcard = false, noSeccomp = true, useLoader = false)
        )

        var lastErr = "no profile succeeded"
        for (p in candidates) {
            val testCmd = assembleProotCommand(
                proot = proot,
                rootfs = rootfs,
                profile = p,
                user = "root",
                displayVal = null,
                pulseServer = "127.0.0.1:4713",
                x11Dir = null,
                innerCommand = "echo PROOT_OK"
            )
            val res = commandRunner.run(
                command = testCmd,
                env = buildNonRootHostEnv(p),
                asRoot = false,
                timeoutSeconds = 12L
            )
            if (res.isSuccess && res.stdout.contains("PROOT_OK")) {
                cachedProotProfiles[rootfs] = p
                lastProotDiagnostic = "PRoot OK (${p.name})"
                logStore.info("PRoot", "Non-Root PRoot verified on ${Build.HARDWARE}/${Build.SUPPORTED_ABIS.firstOrNull()}: profile=${p.name}")
                return p
            }
            val snippet = (res.stderr.ifBlank { res.stdout }).lines().filter { it.isNotBlank() }.takeLast(2).joinToString(" | ")
            lastErr = "[${p.name} rc=${res.exitCode}] $snippet"
            logStore.warn("PRoot", "Profile ${p.name} failed: $lastErr")
        }
        lastProotDiagnostic = lastErr
        logStore.error("PRoot", "All Non-Root PRoot profiles failed: $lastErr")
        return null
    }

    private fun prepareProotFakeProcBinds(): List<Pair<String, String>> {
        val dir = File(context.filesDir, "proot-fakeproc").apply { mkdirs() }
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val cpuLines = buildString {
            append("cpu  1000 0 1000 100000 0 0 0 0 0 0\n")
            for (i in 0 until cores) {
                append("cpu$i 100 0 100 10000 0 0 0 0 0 0\n")
            }
            append("intr 0\nctxt 1000\nbtime 1700000000\nprocesses 100\nprocs_running 1\nprocs_blocked 0\n")
        }
        val candidates = listOf(
            Triple("/proc/stat", "stat", cpuLines),
            Triple("/proc/loadavg", "loadavg", "0.15 0.12 0.10 1/120 100\n"),
            Triple("/proc/uptime", "uptime", "3600.00 3500.00\n"),
            Triple("/proc/vmstat", "vmstat", "nr_free_pages 50000\npgfault 1000\n"),
            Triple(
                "/proc/version",
                "version",
                "Linux version 6.1.0-droiddeb (gcc) #1 SMP PREEMPT Android ${Build.VERSION.RELEASE}\n"
            )
        )
        val binds = mutableListOf<Pair<String, String>>()
        for ((procPath, fileName, fallbackContent) in candidates) {
            val readable = runCatching {
                val f = File(procPath)
                f.canRead() && f.readText().isNotBlank()
            }.getOrDefault(false)
            if (!readable) {
                val fakeFile = File(dir, fileName)
                if (!fakeFile.exists() || fakeFile.length() == 0L) {
                    runCatching { fakeFile.writeText(fallbackContent) }
                }
                if (fakeFile.isFile) {
                    binds.add(fakeFile.absolutePath to procPath)
                }
            }
        }
        return binds
    }

    private fun stateDirFor(backend: ResolvedBackend): String =
        if (backend == ResolvedBackend.ROOT) "/data/local/droiddeb/run" else stateDirNonRoot.absolutePath

    private fun buildNonRootHostEnv(profile: ProotProfile? = null): Map<String, String> {
        val activeProfile = profile ?: cachedProotProfiles.values.firstOrNull()
        val libDir = context.applicationInfo.nativeLibraryDir
        val tmpDir = context.cacheDir.apply { mkdirs() }.absolutePath
        return buildMap {
            put("TMPDIR", tmpDir)
            put("PROOT_TMP_DIR", tmpDir)
            if (activeProfile == null || activeProfile.noSeccomp) {
                put("PROOT_NO_SECCOMP", "1")
            }
            put("LD_LIBRARY_PATH", libDir)
            if (activeProfile == null || activeProfile.useLoader) {
                val loader = File(libDir, "libproot_loader.so")
                if (loader.exists()) put("PROOT_LOADER", loader.absolutePath)
                val loader32 = File(libDir, "libproot_loader32.so")
                if (loader32.exists()) put("PROOT_LOADER_32", loader32.absolutePath)
            }
        }
    }

    private fun extractProcessPid(process: Process): Int? {
        runCatching {
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            return field.getInt(process)
        }
        val match = Regex("""pid=(\d+)""").find(process.toString())
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private suspend fun launchDetachedProcess(
        key: String,
        backend: ResolvedBackend,
        args: List<String>,
        stateDir: String,
        pidFile: String,
        logFile: String,
        logTag: String
    ): Pair<CommandResult, Int?> {
        return if (backend == ResolvedBackend.NON_ROOT) {
            withContext(Dispatchers.IO) {
                try {
                    File(stateDir).mkdirs()
                    val logF = File(logFile).apply { writeText("") }
                    val pb = ProcessBuilder(args).apply {
                        environment().putAll(buildNonRootHostEnv())
                        redirectInput(File("/dev/null"))
                        redirectOutput(ProcessBuilder.Redirect.to(logF))
                        redirectErrorStream(true)
                    }
                    val proc = pb.start()
                    nonRootProcesses[key] = proc
                    val pid = extractProcessPid(proc)
                    if (pid != null) {
                        runCatching { File(pidFile).writeText("$pid\n") }
                    }
                    CommandResult(0, pid?.toString().orEmpty(), "") to pid
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    logStore.error(logTag, "Failed to launch non-root process: $msg")
                    CommandResult(127, "", msg) to null
                }
            }
        } else {
            val escapedCmd = args.joinToString(" ") { CommandRunner.shellEscape(it) }
            val launchScript = "mkdir -p ${CommandRunner.shellEscape(stateDir)} && " +
                ": > ${CommandRunner.shellEscape(logFile)} && " +
                "( trap '' HUP; exec $escapedCmd </dev/null >> ${CommandRunner.shellEscape(logFile)} 2>&1 ) & " +
                "echo \$! > ${CommandRunner.shellEscape(pidFile)} && cat ${CommandRunner.shellEscape(pidFile)}"
            val res = commandRunner.run(
                command = listOf("sh", "-c", launchScript),
                asRoot = true,
                timeoutSeconds = 20L,
                logTag = logTag
            )
            res to res.stdout.lines().lastOrNull()?.trim()?.toIntOrNull()
        }
    }

    private suspend fun queryManagedPid(key: String, backend: ResolvedBackend, pidFile: String): Int? {
        if (backend == ResolvedBackend.NON_ROOT) {
            val proc = nonRootProcesses[key]
            if (proc != null) {
                if (CommandRunner.isProcessAlive(proc)) return extractProcessPid(proc) ?: 1
                nonRootProcesses.remove(key)
            }
        }
        val escPid = CommandRunner.shellEscape(pidFile)
        val res = commandRunner.run(
            command = listOf("sh", "-c", "if [ -f $escPid ]; then P=\$(cat $escPid 2>/dev/null); [ -n \"\$P\" ] && kill -0 \"\$P\" 2>/dev/null && echo \"\$P\"; fi"),
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 5L
        )
        return res.stdout.trim().toIntOrNull()
    }

    private suspend fun stopManagedProcess(key: String, backend: ResolvedBackend, pidFile: String): CommandResult {
        if (backend == ResolvedBackend.NON_ROOT) {
            nonRootProcesses.remove(key)?.let { proc ->
                runCatching { proc.destroy() }
                runCatching {
                    if (CommandRunner.isProcessAlive(proc)) CommandRunner.destroyForciblyCompat(proc)
                }
            }
        }
        val escPid = CommandRunner.shellEscape(pidFile)
        return commandRunner.run(
            command = listOf(
                "sh", "-c",
                "if [ -f $escPid ]; then P=\$(cat $escPid 2>/dev/null); [ -n \"\$P\" ] && (kill -TERM -\$P \$P 2>/dev/null || kill \$P 2>/dev/null || true; sleep 1; kill -9 \$P 2>/dev/null || true); rm -f $escPid; fi"
            ),
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 10L
        )
    }

    private suspend fun runContainerCommand(
        backend: ResolvedBackend,
        args: List<String>,
        timeoutSeconds: Long = 45L,
        logTag: String? = null
    ): CommandResult = commandRunner.run(
        command = args,
        env = if (backend == ResolvedBackend.NON_ROOT) buildNonRootHostEnv() else emptyMap(),
        asRoot = backend == ResolvedBackend.ROOT,
        timeoutSeconds = timeoutSeconds,
        logTag = logTag
    )

    private suspend fun runProvisioner(
        backend: ResolvedBackend,
        settings: AppSettings,
        action: String,
        noInstall: Boolean = false,
        timeoutSeconds: Long = 600L,
        logTag: String? = null
    ): CommandResult {
        val user = settings.containerUser
        val envPrefix = "DROIDDEB_USER=${CommandRunner.shellEscape(user)} " +
            "DROIDDEB_SSH_PASSWORD=${CommandRunner.shellEscape(settings.sshPassword)} " +
            "DROIDDEB_ROOT_LOGIN=${CommandRunner.shellEscape(if (settings.rootSshLogin) "yes" else "no")} " +
            "DROIDDEB_DESKTOP=${CommandRunner.shellEscape(settings.desktopEnvironment.cliValue)} "
        val flag = if (noInstall) " --no-install" else ""
        val inner = envPrefix +
            "/bin/bash /opt/droiddeb/droiddeb-provision.sh $action " +
            "--user ${CommandRunner.shellEscape(user)} " +
            "--de ${CommandRunner.shellEscape(settings.desktopEnvironment.cliValue)}$flag"
        val args = buildContainerExecArgs(backend, settings, "root", null, inner).getOrElse { err ->
            return CommandResult(1, "", err.message ?: "Cannot build container command")
        }
        return runContainerCommand(
            backend = backend,
            args = args,
            timeoutSeconds = timeoutSeconds,
            logTag = logTag
        )
    }

    /** Repairs rootfs permissions and configures OpenSSH + password login. */
    suspend fun provisionSshServer(backend: ResolvedBackend, settings: AppSettings): CommandResult =
        runProvisioner(backend, settings, "ssh", timeoutSeconds = 1500L, logTag = "MobileServer")

    /** Installs/repairs XFCE4 or LXQt plus TigerVNC/noVNC fallback & /usr/local/bin/droiddeb-start-gui. */
    suspend fun provisionDesktopEnvironment(backend: ResolvedBackend, settings: AppSettings): CommandResult =
        runProvisioner(backend, settings, "desktop", timeoutSeconds = 3600L, logTag = "DesktopGUI")

    /** Installs CLI coding stack (Git, GCC/Make, Python3, Node.js/npm) + OpenCode CLI. */
    suspend fun provisionCodingStack(backend: ResolvedBackend, settings: AppSettings): CommandResult =
        runProvisioner(backend, settings, "coding", timeoutSeconds = 2400L, logTag = "CodingStack")

    /** Installs official VS Code + container-safe code-droiddeb wrapper. */
    suspend fun provisionVsCode(backend: ResolvedBackend, settings: AppSettings): CommandResult =
        runProvisioner(backend, settings, "vscode", timeoutSeconds = 2400L, logTag = "VSCode")

    /** Builds universal portable llama-server (llama.cpp) inside Debian for offline Local AI. */
    suspend fun provisionLocalAiEngine(backend: ResolvedBackend, settings: AppSettings): CommandResult =
        runProvisioner(backend, settings, "ai", timeoutSeconds = 3600L, logTag = "LocalAI")

    /** Reclaims APT cache and temp files inside Debian (helpful on 8 GB storage phones). */
    suspend fun cleanContainerStorage(backend: ResolvedBackend, settings: AppSettings): CommandResult =
        runProvisioner(backend, settings, "clean", noInstall = true, timeoutSeconds = 60L, logTag = "Storage")

    /** Makes the Termux:X11 socket reachable by the container user (root mode only). */
    suspend fun prepareX11HostAccess(backend: ResolvedBackend, x11Dir: String) {
        if (backend != ResolvedBackend.ROOT) return
        val esc = CommandRunner.shellEscape(x11Dir)
        commandRunner.run(
            command = listOf("sh", "-c", "chmod 0777 $esc 2>/dev/null; chmod 0777 $esc/X* 2>/dev/null; true"),
            asRoot = true,
            timeoutSeconds = 5L
        )
    }

    private suspend fun readLogTail(backend: ResolvedBackend, path: String, lines: Int = 15): String {
        if (backend == ResolvedBackend.NON_ROOT) {
            return runCatching {
                val f = File(path)
                if (f.isFile) f.readLines().takeLast(lines).joinToString("\n").trim() else ""
            }.getOrDefault("")
        }
        val esc = CommandRunner.shellEscape(path)
        val res = commandRunner.run(
            command = listOf("sh", "-c", "[ -f $esc ] && tail -n $lines $esc || true"),
            asRoot = true,
            timeoutSeconds = 5L
        )
        return res.stdout.trim()
    }

    suspend fun startSshServer(backend: ResolvedBackend, settings: AppSettings): Pair<CommandResult, Int?> {
        val port = settings.effectiveSshPort(backend)
        val stateDir = stateDirFor(backend)
        val pidFile = "$stateDir/sshd.pid"
        val logFile = "$stateDir/sshd.log"

        // Prevent double-start
        querySshServerPid(backend, settings)?.let { existing ->
            logStore.info("MobileServer", "sshd already running (PID $existing) — preventing double-start.")
            return CommandResult(0, "Already running PID $existing", "") to existing
        }

        logStore.info("MobileServer", "Provisioning sshd (permissions, host keys, password, config)...")
        val provision = runProvisioner(backend, settings, "ssh", timeoutSeconds = 1500L)
        if (!provision.isSuccess) {
            val detail = (provision.stderr.ifBlank { provision.stdout }).lines()
                .filter { it.isNotBlank() }
                .takeLast(6)
                .joinToString(" | ")
            logStore.error("MobileServer", "SSH provisioning failed: $detail")
            return CommandResult(provision.exitCode, provision.stdout, "SSH provisioning failed: $detail") to null
        }

        val inner = "mkdir -p /run/sshd && exec /usr/sbin/sshd -D -e -p $port -f /etc/ssh/droiddeb_sshd_config"
        val argsResult = buildContainerExecArgs(backend, settings, "root", null, inner)
        val args = argsResult.getOrElse { err ->
            logStore.error("MobileServer", err.message ?: "Cannot build container command")
            return CommandResult(1, "", err.message ?: "Error") to null
        }

        logStore.info("MobileServer", "Starting sshd via ${backend.cliValue} on port $port...")
        val (res, _) = launchDetachedProcess(
            key = "sshd",
            backend = backend,
            args = args,
            stateDir = stateDir,
            pidFile = pidFile,
            logFile = logFile,
            logTag = "MobileServer"
        )

        var listening = false
        for (attempt in 0 until 15) {
            if (isLocalPortOpen(port)) {
                listening = true
                break
            }
            if (attempt >= 2 && querySshServerPid(backend, settings) == null) break
            kotlinx.coroutines.delay(1000L)
        }

        val pid = querySshServerPid(backend, settings)
        if (pid == null || !listening) {
            val tail = readLogTail(backend, logFile)
            logStore.error(
                "MobileServer",
                "sshd failed to listen on :$port" + if (tail.isNotBlank()) " — $tail" else ""
            )
            return CommandResult(
                if (res.isSuccess) 1 else res.exitCode,
                res.stdout,
                "sshd failed to start on port $port. $tail".trim()
            ) to pid
        }
        logStore.info("MobileServer", "sshd is listening on :$port (PID ${pid ?: "-"})")
        return res to pid
    }

    suspend fun stopSshServer(backend: ResolvedBackend, settings: AppSettings): CommandResult {
        val pidFile = "${stateDirFor(backend)}/sshd.pid"
        logStore.info("MobileServer", "Stopping sshd (${backend.cliValue})...")
        return stopManagedProcess("sshd", backend, pidFile)
    }

    suspend fun querySshServerPid(backend: ResolvedBackend, settings: AppSettings): Int? {
        val pidFile = "${stateDirFor(backend)}/sshd.pid"
        return queryManagedPid("sshd", backend, pidFile)
    }

    suspend fun startDesktopGui(
        backend: ResolvedBackend,
        settings: AppSettings,
        de: DesktopEnvironment = settings.desktopEnvironment,
        onStage: (String) -> Unit = {}
    ): Pair<CommandResult, Int?> {
        val useTermuxX11 = settings.desktopUseTermuxX11
        val x11Dir = if (useTermuxX11) detectX11SocketDirectoryLive(backend) else null

        if (useTermuxX11 && x11Dir == null) {
            val msg = "No live Termux:X11 X0 socket found. Start 'termux-x11 :0 &' in Termux first, or switch Display Engine to Built-in Phone Display."
            logStore.warn("DesktopGUI", msg)
            return CommandResult(1, "", msg) to null
        }
        if (x11Dir != null) {
            prepareX11HostAccess(backend, x11Dir)
            logStore.info("DesktopGUI", "Using live Termux:X11 socket at $x11Dir")
        }

        onStage("Checking ${backend.cliValue} runtime & ${de.label} packages...")
        val wmPanelExpr = if (de == DesktopEnvironment.LXQT) {
            "command -v startlxqt >/dev/null 2>&1 && command -v openbox >/dev/null 2>&1 && command -v lxqt-panel >/dev/null 2>&1"
        } else {
            "command -v startxfce4 >/dev/null 2>&1 && command -v xfwm4 >/dev/null 2>&1 && command -v xfce4-panel >/dev/null 2>&1"
        }
        val verifyExpr = if (useTermuxX11) {
            "$wmPanelExpr && [ -x /usr/local/bin/droiddeb-start-gui ]"
        } else {
            "$wmPanelExpr && command -v Xtigervnc >/dev/null 2>&1 && [ -x /usr/local/bin/droiddeb-start-gui ]"
        }
        val checkArgsRes = buildContainerExecArgs(backend, settings, "root", null, verifyExpr, bindX11Socket = false)
        if (checkArgsRes.isFailure) {
            val err = checkArgsRes.exceptionOrNull()?.message ?: "Container runtime unavailable"
            logStore.error("DesktopGUI", err)
            return CommandResult(1, "", err) to null
        }
        val isInstalled = runContainerCommand(backend, checkArgsRes.getOrThrow(), timeoutSeconds = 15L).isSuccess

        if (!isInstalled) {
            onStage("Installing ${de.label} + Xtigervnc inside Debian (first time takes 2–5 min)...")
            logStore.info("DesktopGUI", "${de.label} components missing — running automatic first-time installation...")
            val prov = provisionDesktopEnvironment(backend, settings.copy(desktopEnvironment = de))
            if (!prov.isSuccess) {
                val tail = prov.stderr.ifBlank { prov.stdout }.lines().filter { it.isNotBlank() }.takeLast(6).joinToString(" | ")
                return CommandResult(prov.exitCode, prov.stdout, "Desktop auto-install failed: $tail") to null
            }
        } else {
            onStage("Syncing X11 configs & helper script...")
            runProvisioner(backend, settings.copy(desktopEnvironment = de), "desktop", noInstall = true, timeoutSeconds = 90L)
        }
        autoHealedRootfses.add(settings.effectiveRootfsPath(backend, settings.debianSuite))

        // Stop any stale session cleanly
        stopDesktopGui(backend, settings, de)

        val stateDir = stateDirFor(backend)
        val pidFile = "$stateDir/gui-${de.cliValue}.pid"
        val logFile = "$stateDir/gui-${de.cliValue}.log"
        val user = settings.containerUser
        val guiMode = if (useTermuxX11) "x11" else "builtin"
        val displayVal = when {
            useTermuxX11 -> settings.x11Display
            backend == ResolvedBackend.NON_ROOT -> "127.0.0.1:1"
            else -> ":1"
        }
        val inner = "export DISPLAY=$displayVal PULSE_SERVER=${settings.pulseServer} " +
            "XDG_RUNTIME_DIR=/tmp/runtime-$user; " +
            "exec /usr/local/bin/droiddeb-start-gui ${de.cliValue} $guiMode"

        val args = buildContainerExecArgs(
            backend = backend,
            settings = settings,
            user = user,
            displayVal = displayVal,
            innerCommand = inner,
            bindX11Socket = useTermuxX11
        ).getOrElse { err ->
            return CommandResult(1, "", err.message ?: "Error") to null
        }

        onStage("Starting Xtigervnc & ${de.label} (${backend.cliValue})...")
        logStore.info("DesktopGUI", "Launching ${de.label} ($guiMode · ${backend.cliValue})...")
        val guiKey = "gui-${de.cliValue}"
        val (res, _) = launchDetachedProcess(
            key = guiKey,
            backend = backend,
            args = args,
            stateDir = stateDir,
            pidFile = pidFile,
            logFile = logFile,
            logTag = "DesktopGUI"
        )

        // Wait for direct local VNC framebuffer (:5901) — no slow Python websockify needed!
        val maxWaitSec = if (backend == ResolvedBackend.NON_ROOT) 30 else 20
        var ready = false
        for (attempt in 0 until maxWaitSec) {
            if (!useTermuxX11) {
                if (isLocalPortOpen(5901)) {
                    ready = true
                    break
                }
                if (attempt >= 2 && queryDesktopGuiPid(backend, settings, de) == null) {
                    break
                }
            } else {
                if (attempt >= 2) {
                    ready = queryDesktopGuiPid(backend, settings, de) != null
                    break
                }
            }
            kotlinx.coroutines.delay(1000L)
        }

        val pid = queryDesktopGuiPid(backend, settings, de)
        val tail = readLogTail(backend, logFile, 16)
        if (pid == null || (!useTermuxX11 && !ready)) {
            logStore.error("DesktopGUI", "${de.label} failed to become ready — $tail")
            return CommandResult(
                if (res.isSuccess) 1 else res.exitCode,
                res.stdout,
                "Desktop ${de.cliValue} failed: $tail".trim()
            ) to null
        }
        logStore.info("DesktopGUI", "${de.label} READY (PID $pid, mode=$guiMode, backend=${backend.cliValue})")
        return res to pid
    }

    suspend fun stopDesktopGui(
        backend: ResolvedBackend,
        settings: AppSettings,
        de: DesktopEnvironment = settings.desktopEnvironment
    ): CommandResult {
        val pidFile = "${stateDirFor(backend)}/gui-${de.cliValue}.pid"
        val res = stopManagedProcess("gui-${de.cliValue}", backend, pidFile)
        if (backend == ResolvedBackend.ROOT) {
            commandRunner.run(
                command = listOf("sh", "-c", "pkill -f 'Xtigervnc :1' 2>/dev/null || true; pkill -f 'websockify.*6080' 2>/dev/null || true"),
                asRoot = true,
                timeoutSeconds = 6L
            )
        } else {
            val rootfs = settings.effectiveRootfsPath(backend, settings.debianSuite)
            runCatching { File(rootfs, "tmp/.X1-lock").delete() }
            runCatching { File(rootfs, "tmp/.X11-unix/X1").delete() }
        }
        return res
    }

    suspend fun queryDesktopGuiPid(
        backend: ResolvedBackend,
        settings: AppSettings,
        de: DesktopEnvironment = settings.desktopEnvironment
    ): Int? {
        val pidFile = "${stateDirFor(backend)}/gui-${de.cliValue}.pid"
        return queryManagedPid("gui-${de.cliValue}", backend, pidFile)
    }

    suspend fun launchVsCodeOnAndroidX11(backend: ResolvedBackend, settings: AppSettings): CommandResult {
        val checkArgs = buildContainerExecArgs(backend, settings, "root", null, "[ -x /usr/local/bin/code-droiddeb ]").getOrNull()
        val hasVsCode = checkArgs != null &&
            runContainerCommand(backend, checkArgs, timeoutSeconds = 10L).isSuccess
        if (!hasVsCode) {
            logStore.info("VSCode", "VS Code not installed yet — running automatic first-time installation...")
            val prov = provisionVsCode(backend, settings)
            if (!prov.isSuccess) return prov
        }
        val useTermuxX11 = settings.desktopUseTermuxX11
        val x11Dir = if (useTermuxX11) detectX11SocketDirectoryLive(backend) else null
        if (x11Dir != null) prepareX11HostAccess(backend, x11Dir)
        val fallbackDisplay = when {
            useTermuxX11 && x11Dir != null -> settings.x11Display
            backend == ResolvedBackend.NON_ROOT -> "127.0.0.1:1"
            else -> ":1"
        }
        val inner = "ACTIVE_DISP=\"$fallbackDisplay\"; " +
            "[ -s /tmp/droiddeb-active-display ] && ACTIVE_DISP=\"\$(cat /tmp/droiddeb-active-display)\"; " +
            "DISPLAY=\"\$ACTIVE_DISP\" nohup code-droiddeb </dev/null >/tmp/vscode-droiddeb.log 2>&1 &"
        val args = buildContainerExecArgs(
            backend = backend,
            settings = settings,
            user = settings.containerUser,
            displayVal = fallbackDisplay,
            innerCommand = inner,
            bindX11Socket = useTermuxX11
        ).getOrElse { err ->
            return CommandResult(1, "", err.message ?: "Error")
        }
        return runContainerCommand(
            backend = backend,
            args = args,
            timeoutSeconds = 20L,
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
        if (trimmed.isEmpty()) return CommandResult(0, "", "")

        logStore.info("QuickShell", "[${target.label}/${backend.cliValue}] $trimmed")
        return when (target) {
            ShellTarget.ANDROID_HOST -> {
                commandRunner.run(
                    command = listOf("sh", "-c", trimmed),
                    env = if (backend == ResolvedBackend.NON_ROOT) buildNonRootHostEnv() else emptyMap(),
                    asRoot = backend == ResolvedBackend.ROOT,
                    timeoutSeconds = 60L
                )
            }
            ShellTarget.CONTAINER_ROOT -> {
                val args = buildContainerExecArgs(backend, settings, "root", null, trimmed).getOrElse { err ->
                    return CommandResult(1, "", err.message ?: "Container exec error")
                }
                runContainerCommand(backend = backend, args = args, timeoutSeconds = 90L)
            }
            ShellTarget.CONTAINER_USER -> {
                val rootfsKey = settings.effectiveRootfsPath(backend, settings.debianSuite)
                if (autoHealedRootfses.add(rootfsKey)) {
                    runProvisioner(backend, settings, "base", noInstall = true, timeoutSeconds = 60L)
                }
                val args = buildContainerExecArgs(backend, settings, settings.containerUser, null, trimmed).getOrElse { err ->
                    return CommandResult(1, "", err.message ?: "Container exec error")
                }
                runContainerCommand(backend = backend, args = args, timeoutSeconds = 90L)
            }
        }
    }

    // --- Unrestricted PC Web Dashboard Helpers: File Manager, Custom Daemons & Container Tailscale ---

    data class ContainerFileEntry(
        val name: String,
        val path: String,
        val isDir: Boolean,
        val sizeBytes: Long,
        val mode: String
    )

    data class CustomDaemonInfo(
        val name: String,
        val command: String,
        val pid: Int?,
        val running: Boolean
    )

    suspend fun listContainerDirectory(
        backend: ResolvedBackend,
        settings: AppSettings,
        containerPath: String
    ): Result<List<ContainerFileEntry>> {
        val clean = sanitizeContainerPath(containerPath)
        val esc = CommandRunner.shellEscape(clean)
        val inner = "cd $esc 2>/dev/null || exit 1; " +
            "for f in .* *; do " +
            "[ \"\$f\" = '.' ] || [ \"\$f\" = '..' ] || [ ! -e \"\$f\" ] && continue; " +
            "t=f; [ -d \"\$f\" ] && t=d; " +
            "sz=\$(stat -c '%s' \"\$f\" 2>/dev/null || echo 0); " +
            "md=\$(stat -c '%A' \"\$f\" 2>/dev/null || echo '---------'); " +
            "printf '%s\t%s\t%s\t%s\n' \"\$t\" \"\$sz\" \"\$md\" \"\$f\"; " +
            "done"
        val args = buildContainerExecArgs(backend, settings, "root", null, inner).getOrElse { return Result.failure(it) }
        val res = runContainerCommand(backend, args, timeoutSeconds = 12L)
        if (!res.isSuccess) return Result.failure(IllegalStateException(res.stderr.ifBlank { "Cannot open directory $clean" }))

        val entries = res.stdout.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 4) return@mapNotNull null
            val isDir = parts[0] == "d"
            val sz = parts[1].toLongOrNull() ?: 0L
            val mode = parts[2]
            val name = parts[3]
            val full = if (clean == "/") "/$name" else "$clean/$name"
            ContainerFileEntry(name = name, path = full, isDir = isDir, sizeBytes = sz, mode = mode)
        }.sortedWith(compareByDescending<ContainerFileEntry> { it.isDir }.thenBy { it.name.lowercase() })

        return Result.success(entries)
    }

    suspend fun readContainerTextFile(
        backend: ResolvedBackend,
        settings: AppSettings,
        containerPath: String
    ): Result<String> {
        val clean = sanitizeContainerPath(containerPath)
        val esc = CommandRunner.shellEscape(clean)
        val inner = "[ -f $esc ] && head -c 262144 $esc || { echo 'Not a readable file' >&2; exit 1; }"
        val args = buildContainerExecArgs(backend, settings, "root", null, inner).getOrElse { return Result.failure(it) }
        val res = runContainerCommand(backend, args, timeoutSeconds = 12L)
        return if (res.isSuccess) Result.success(res.stdout) else Result.failure(IllegalStateException(res.stderr.ifBlank { "Read failed" }))
    }

    suspend fun writeContainerTextFile(
        backend: ResolvedBackend,
        settings: AppSettings,
        containerPath: String,
        content: String
    ): Result<String> {
        val clean = sanitizeContainerPath(containerPath)
        val b64 = android.util.Base64.encodeToString(content.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val esc = CommandRunner.shellEscape(clean)
        val inner = "mkdir -p \"\$(dirname $esc)\" && printf '%s' '$b64' | base64 -d > $esc"
        val args = buildContainerExecArgs(backend, settings, "root", null, inner).getOrElse { return Result.failure(it) }
        val res = runContainerCommand(backend, args, timeoutSeconds = 12L)
        return if (res.isSuccess) {
            logStore.info("FileManager", "Saved $clean (${content.length} chars)")
            Result.success("Saved $clean")
        } else {
            Result.failure(IllegalStateException(res.stderr.ifBlank { "Write failed" }))
        }
    }

    suspend fun startCustomDaemon(
        backend: ResolvedBackend,
        settings: AppSettings,
        name: String,
        command: String
    ): CommandResult {
        val safeName = name.lowercase().replace(Regex("[^a-z0-9_-]"), "").take(24).ifBlank { "service" }
        val stateDir = "${stateDirFor(backend)}/daemons"
        val pidFile = "$stateDir/$safeName.pid"
        val cmdFile = "$stateDir/$safeName.cmd"
        val logFile = "$stateDir/$safeName.log"

        stopCustomDaemon(backend, settings, safeName)
        val args = buildContainerExecArgs(backend, settings, "root", null, command).getOrElse {
            return CommandResult(1, "", it.message ?: "Error")
        }
        if (backend == ResolvedBackend.NON_ROOT) {
            runCatching {
                File(stateDir).mkdirs()
                File(cmdFile).writeText(command)
            }
        } else {
            commandRunner.run(
                command = listOf("sh", "-c", "mkdir -p ${CommandRunner.shellEscape(stateDir)} && printf '%s' ${CommandRunner.shellEscape(command)} > ${CommandRunner.shellEscape(cmdFile)}"),
                asRoot = true,
                timeoutSeconds = 6L
            )
        }
        logStore.info("Daemon", "Starting custom daemon '$safeName': $command")
        val (res, _) = launchDetachedProcess(
            key = "daemon-$safeName",
            backend = backend,
            args = args,
            stateDir = stateDir,
            pidFile = pidFile,
            logFile = logFile,
            logTag = "Daemon"
        )
        return res
    }

    suspend fun stopCustomDaemon(backend: ResolvedBackend, settings: AppSettings, name: String): CommandResult {
        val safeName = name.lowercase().replace(Regex("[^a-z0-9_-]"), "").take(24)
        val pidFile = "${stateDirFor(backend)}/daemons/$safeName.pid"
        return stopManagedProcess("daemon-$safeName", backend, pidFile)
    }

    suspend fun listCustomDaemons(backend: ResolvedBackend): List<CustomDaemonInfo> {
        val stateDir = "${stateDirFor(backend)}/daemons"
        val escDir = CommandRunner.shellEscape(stateDir)
        val res = commandRunner.run(
            command = listOf(
                "sh", "-c",
                "[ -d $escDir ] || exit 0; " +
                    "for f in $escDir/*.cmd; do " +
                    "[ -f \"\$f\" ] || continue; " +
                    "n=\$(basename \"\$f\" .cmd); " +
                    "c=\$(cat \"\$f\" 2>/dev/null | tr '\\n' ' '); " +
                    "p=''; if [ -f \"$escDir/\$n.pid\" ]; then cand=\$(cat \"$escDir/\$n.pid\" 2>/dev/null); kill -0 \"\$cand\" 2>/dev/null && p=\"\$cand\"; fi; " +
                    "printf '%s\t%s\t%s\n' \"\$n\" \"\$p\" \"\$c\"; " +
                    "done"
            ),
            asRoot = backend == ResolvedBackend.ROOT,
            timeoutSeconds = 6L
        )
        return res.stdout.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val pid = parts[1].toIntOrNull()
            CustomDaemonInfo(name = parts[0], command = parts[2], pid = pid, running = pid != null)
        }
    }

    suspend fun startLocalAiModel(
        backend: ResolvedBackend,
        settings: AppSettings,
        model: LocalAiModel,
        onStage: (String) -> Unit = {}
    ): Pair<CommandResult, Int?> {
        onStage("Checking llama-server binary...")
        val checkArgs = buildContainerExecArgs(backend, settings, "root", null, "[ -x /usr/local/bin/llama-server ]")
            .getOrElse { return CommandResult(1, "", it.message ?: "Container runtime unavailable") to null }
        val hasEngine = runContainerCommand(backend, checkArgs, timeoutSeconds = 12L).isSuccess
        if (!hasEngine) {
            onStage("Building llama.cpp locally (first time takes ~3–6 min)...")
            val prov = provisionLocalAiEngine(backend, settings)
            if (!prov.isSuccess) {
                val tail = prov.stderr.ifBlank { prov.stdout }.lines().filter { it.isNotBlank() }.takeLast(5).joinToString(" | ")
                return CommandResult(prov.exitCode, prov.stdout, "Local AI engine build failed: $tail") to null
            }
        }

        val modelPath = "/var/lib/droiddeb-ai/${model.filename}"
        val checkModelArgs = buildContainerExecArgs(backend, settings, "root", null, "[ -s ${CommandRunner.shellEscape(modelPath)} ]")
            .getOrElse { return CommandResult(1, "", it.message ?: "Error") to null }
        val hasModel = runContainerCommand(backend, checkModelArgs, timeoutSeconds = 10L).isSuccess
        if (!hasModel) {
            onStage("Downloading ${model.name} (~${model.sizeMb} MB)...")
            logStore.info("LocalAI", "Downloading ${model.name} (${model.sizeMb} MB)...")
            val dlCmd = "mkdir -p /var/lib/droiddeb-ai && curl -fL -C - ${CommandRunner.shellEscape(model.downloadUrl)} -o ${CommandRunner.shellEscape(modelPath)}"
            val dlArgs = buildContainerExecArgs(backend, settings, "root", null, dlCmd)
                .getOrElse { return CommandResult(1, "", it.message ?: "Error") to null }
            val dlRes = runContainerCommand(backend, dlArgs, timeoutSeconds = 1800L, logTag = "LocalAI")
            if (!dlRes.isSuccess) {
                val tail = dlRes.stderr.ifBlank { dlRes.stdout }.lines().filter { it.isNotBlank() }.takeLast(4).joinToString(" | ")
                return CommandResult(dlRes.exitCode, dlRes.stdout, "Model download failed: $tail") to null
            }
        }

        stopLocalAiServer(backend)
        onStage("Starting llama-server on :${LocalAiCatalog.AI_SERVER_PORT} (${model.name})...")

        val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6)
        val ctxSize = if (model.sizeMb <= 500) 2048 else 2048
        val stateDir = stateDirFor(backend)
        val pidFile = "$stateDir/local-ai.pid"
        val logFile = "$stateDir/local-ai.log"
        val inner = "exec /usr/local/bin/llama-server " +
            "-m ${CommandRunner.shellEscape(modelPath)} " +
            "--host 0.0.0.0 --port ${LocalAiCatalog.AI_SERVER_PORT} " +
            "--ctx-size $ctxSize --threads $threads --no-mmap"
        val args = buildContainerExecArgs(backend, settings, "root", null, inner)
            .getOrElse { return CommandResult(1, "", it.message ?: "Error") to null }

        val (res, _) = launchDetachedProcess(
            key = "local-ai",
            backend = backend,
            args = args,
            stateDir = stateDir,
            pidFile = pidFile,
            logFile = logFile,
            logTag = "LocalAI"
        )

        var ready = false
        for (attempt in 0 until 45) {
            if (isLocalPortOpen(LocalAiCatalog.AI_SERVER_PORT)) {
                ready = true
                break
            }
            if (attempt >= 3 && queryLocalAiPid(backend) == null) break
            kotlinx.coroutines.delay(1000L)
        }
        val pid = queryLocalAiPid(backend)
        if (pid == null || !ready) {
            val tail = readLogTail(backend, logFile, 12)
            logStore.error("LocalAI", "llama-server failed to start — $tail")
            return CommandResult(1, "", "Local AI failed: $tail".trim()) to null
        }
        logStore.info("LocalAI", "${model.name} running on :${LocalAiCatalog.AI_SERVER_PORT} (PID $pid)")
        return res to pid
    }

    suspend fun stopLocalAiServer(backend: ResolvedBackend): CommandResult {
        val pidFile = "${stateDirFor(backend)}/local-ai.pid"
        return stopManagedProcess("local-ai", backend, pidFile)
    }

    suspend fun queryLocalAiPid(backend: ResolvedBackend): Int? {
        val pidFile = "${stateDirFor(backend)}/local-ai.pid"
        return queryManagedPid("local-ai", backend, pidFile)
    }

    suspend fun sendLocalAiChat(prompt: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val url = java.net.URL("http://127.0.0.1:${LocalAiCatalog.AI_SERVER_PORT}/v1/chat/completions")
            val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 120_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val payload = """
                {
                  "model": "local",
                  "temperature": 0.6,
                  "max_tokens": 512,
                  "messages": [
                    {"role": "system", "content": "You are a concise, helpful local offline AI assistant running inside DroidDeb on Android."},
                    {"role": "user", "content": "${com.droiddeb.app.web.EmbeddedWebControlServer.jsonEscape(prompt)}"}
                  ]
                }
            """.trimIndent()
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("HTTP $code: $body"))
            }
            val obj = org.json.JSONObject(body)
            val reply = obj.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content", "")
                .orEmpty()
                .trim()
            Result.success(reply.ifBlank { "(empty response)" })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun startTailscaleInContainer(
        backend: ResolvedBackend,
        settings: AppSettings,
        authKey: String = ""
    ): CommandResult {
        val upCmd = if (authKey.isNotBlank()) {
            "tailscale up --authkey=${CommandRunner.shellEscape(authKey)}"
        } else {
            "tailscale up"
        }
        val cmd = "command -v tailscaled >/dev/null 2>&1 || (curl -fsSL https://tailscale.com/install.sh | sh); " +
            "mkdir -p /var/lib/tailscale /var/run/tailscale; " +
            "pgrep tailscaled >/dev/null 2>&1 || (tailscaled --tun=userspace-networking --socks5-server=localhost:1055 --statedir=/var/lib/tailscale >/tmp/tailscaled.log 2>&1 &); " +
            "sleep 2; $upCmd"
        return startCustomDaemon(backend, settings, "tailscale", cmd)
    }

    private fun sanitizeContainerPath(raw: String): String {
        val trimmed = raw.trim().ifBlank { "/" }
        val normalized = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return normalized.replace(Regex("/+"), "/")
    }

    suspend fun runDoctorDiagnostics(
        telemetry: SystemTelemetry,
        hardware: HardwareConnectivityState,
        settings: AppSettings,
        webControlRunning: Boolean,
        precomputedSnapshot: ContainerRuntimeSnapshot? = null
    ): Pair<List<DiagnosticCheck>, IntegrityReport> {
        val suOk = detectSuAvailable(forceRecheck = false)
        val prootPath = detectProotPath()
        val launcherReady = isLauncherBinaryReady()
        val backend = resolveBackend(settings.executionMode, suOk)
        val rootfsStatus = precomputedSnapshot?.rootfsStatus ?: inspectRootfs(backend, settings)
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
                detail = "Supports Android 7.0+ (API 24+) across arm64-v8a, armeabi-v7a, x86_64, and x86 (Unisoc, MediaTek, Snapdragon, Exynos).",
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
                value = lastProotDiagnostic ?: prootPath ?: "Not Found",
                detail = if (prootPath != null) "Bundled Non-Root PRoot (${prootPath})." else "Reinstall DroidDeb APK for bundled PRoot.",
                severity = if (prootPath != null) DiagnosticSeverity.PASS else DiagnosticSeverity.WARN
            ),
            DiagnosticCheck(
                id = "rootfs",
                title = "Debian ${settings.debianSuite} (${telemetry.debianArch}) Rootfs",
                value = if (rootfsStatus.rootfsExists) "Installed" else "Not Installed (Use 1-Click Download)",
                detail = settings.effectiveRootfsPath(backend, settings.debianSuite),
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
                detail = "aid_inet (3003), aid_net_raw (3004), APT::Sandbox::User \"root\";, /etc/resolv.conf.",
                severity = if (rootfsStatus.hasAidInet && rootfsStatus.hasAptSandboxFix && rootfsStatus.hasResolvConf) {
                    DiagnosticSeverity.PASS
                } else {
                    DiagnosticSeverity.WARN
                }
            ),
            DiagnosticCheck(
                id = "tailscale",
                title = "Tailscale Mesh VPN",
                value = when {
                    hardware.tailscaleConnected -> "Connected (${hardware.tailscaleIp})"
                    hardware.tailscaleInstalled -> "App Installed (Disconnected)"
                    else -> "Not Connected"
                },
                detail = "Reach SSH & Web Control from anywhere over Tailscale 100.x.y.z.",
                severity = if (hardware.tailscaleConnected) DiagnosticSeverity.PASS else DiagnosticSeverity.INFO
            ),
            DiagnosticCheck(
                id = "hardware",
                title = "Hardware Connectivity (Wi-Fi / USB OTG / Bluetooth)",
                value = "Wi-Fi ${if (hardware.wifiConnected) "ON" else "OFF"} • USB ${hardware.usbDevices.size} dev • BT ${if (hardware.bluetoothEnabled) "ON" else "OFF"}",
                detail = "USB Host: ${if (hardware.usbHostSupported) "Supported" else "N/A"} | USB Tether: ${hardware.usbTetheringIp ?: "Off"}",
                severity = DiagnosticSeverity.INFO
            ),
            DiagnosticCheck(
                id = "x11",
                title = "Local Android X11 Socket (/tmp/.X11-unix)",
                value = x11Dir ?: "Inactive",
                detail = if (x11Dir != null) "Ready for direct XFCE4/LXQt & VS Code display on Android." else "Start Termux:X11 before launching Desktop GUI.",
                severity = if (x11Dir != null) DiagnosticSeverity.PASS else DiagnosticSeverity.INFO
            ),
            DiagnosticCheck(
                id = "ports",
                title = "Service Ports (SSH :$sshPort / Web :${settings.webControlPort})",
                value = "SSH ${if (sshListening) "OPEN" else "IDLE"} | Web ${if (webListening || webControlRunning) "OPEN" else "IDLE"}",
                detail = "SSH defaults: 2222 (non-root) or 22 (root); Web Control: 8800.",
                severity = DiagnosticSeverity.INFO
            ),
            DiagnosticCheck(
                id = "integrity",
                title = "APK Signature & SHA-256 Integrity",
                value = if (integrity.signatureVerified) "Verified" else if (integrity.isDebugBuild) "Debug Build" else "Signed",
                detail = integrity.statusSummary,
                severity = if (integrity.signatureVerified) DiagnosticSeverity.PASS else DiagnosticSeverity.INFO
            )
        )

        return checks to integrity
    }

    fun buildSetupCommands(backend: ResolvedBackend, settings: AppSettings, debianArch: String = "arm64"): Map<String, String> {
        val rootfs = settings.effectiveRootfsPath(backend, settings.debianSuite)
        val sshPort = settings.effectiveSshPort(backend)
        return mapOf(
            "bootstrap" to "sh ${File(scriptsDir, "bootstrap-rootfs.sh").absolutePath} --rootfs $rootfs --suite ${settings.debianSuite} --arch $debianArch",
            "codingStack" to "apt-get update && apt-get install -y git build-essential python3 nodejs npm openssh-server iproute2 procps sudo tmux ripgrep && npm install -g opencode-ai",
            "desktopStack" to "bash /opt/droiddeb/setup-dev-env.sh --de ${settings.desktopEnvironment.cliValue} --vscode --user ${settings.containerUser}",
            "desktopRepair" to "bash /opt/droiddeb/droiddeb-provision.sh desktop --de ${settings.desktopEnvironment.cliValue} --user ${settings.containerUser}",
            "sshRepair" to "DROIDDEB_SSH_PASSWORD=${CommandRunner.shellEscape(settings.sshPassword)} " +
                "DROIDDEB_ROOT_LOGIN=${CommandRunner.shellEscape(if (settings.rootSshLogin) "yes" else "no")} " +
                "bash /opt/droiddeb/droiddeb-provision.sh ssh --user ${settings.containerUser}",
            "tailscaleInstall" to "curl -fsSL https://tailscale.com/install.sh | sh && tailscaled --tun=userspace-networking --socks5-server=localhost:1055 & tailscale up",
            "adbUsbForward" to "adb forward tcp:$sshPort tcp:$sshPort && adb forward tcp:${settings.webControlPort} tcp:${settings.webControlPort}",
            "opencode" to "opencode"
        )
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
