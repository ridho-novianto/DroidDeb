/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.droiddeb.app.DroidDebApp
import com.droiddeb.app.core.AiChatMessage
import com.droiddeb.app.core.CopyrightInfo
import com.droiddeb.app.core.DesktopEnvironment
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.ExecutionMode
import com.droiddeb.app.core.LocalAiCatalog
import com.droiddeb.app.core.NavSection
import com.droiddeb.app.core.ResolvedBackend
import com.droiddeb.app.core.ServiceHealth
import com.droiddeb.app.core.ServiceItem
import com.droiddeb.app.core.SettingsRepository
import com.droiddeb.app.core.ShellLine
import com.droiddeb.app.core.ShellTarget
import com.droiddeb.app.service.DroidDebForegroundService
import com.droiddeb.app.web.EmbeddedWebControlServer
import com.droiddeb.app.web.WebControlDelegate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DroidDebViewModel(application: Application) : AndroidViewModel(application), WebControlDelegate {

    private val appContext = application
    private val container = (application as DroidDebApp).container
    private val engine = container.containerEngine
    private val settingsRepo = container.settingsRepository
    private val metrics = container.metricsCollector
    private val hardwareMonitor = container.hardwareMonitor
    private val logStore = container.logStore

    private val webServer = EmbeddedWebControlServer(
        settingsRepository = settingsRepo,
        logStore = logStore,
        delegate = this
    )

    private val _uiState = MutableStateFlow(DroidDebUiState(settings = settingsRepo.settings.value))
    val uiState: StateFlow<DroidDebUiState> = _uiState.asStateFlow()

    @Volatile
    private var cachedCustomDaemons: List<com.droiddeb.app.core.ContainerEngine.CustomDaemonInfo> = emptyList()

    @Volatile
    private var launchAutoStartHandled = false

    init {
        observeStreams()
        if (settingsRepo.settings.value.autoStartOnBoot) {
            webServer.start(settingsRepo.settings.value.webControlPort)
        }
        refreshAll(runDoctor = true)
        startTelemetryTicker()
    }

    private fun observeStreams() {
        viewModelScope.launch {
            settingsRepo.settings.collect { nextSettings ->
                _uiState.update { state ->
                    val backend = engine.resolveBackend(nextSettings.executionMode, state.suAvailable)
                    state.copy(
                        settings = nextSettings,
                        resolvedBackend = backend,
                        network = metrics.collectNetworkInfo(
                            nextSettings.effectiveSshPort(backend),
                            nextSettings.webControlPort,
                            state.hardware
                        )
                    )
                }
                rebuildDerivedLists()
            }
        }
        viewModelScope.launch {
            logStore.logs.collect { entries ->
                _uiState.update { it.copy(logs = entries) }
            }
        }
        viewModelScope.launch {
            DroidDebForegroundService.isRunning.collect { running ->
                _uiState.update { it.copy(foregroundServiceRunning = running) }
                rebuildDerivedLists()
            }
        }
        viewModelScope.launch {
            DroidDebForegroundService.sshdPid.collect { pid ->
                _uiState.update { it.copy(sshdPid = pid, sshdRunning = pid != null) }
                rebuildDerivedLists()
            }
        }
        viewModelScope.launch {
            DroidDebForegroundService.wakeLockHeld.collect { held ->
                _uiState.update { it.copy(wakeLockHeld = held) }
            }
        }
        viewModelScope.launch {
            webServer.isRunning.collect { running ->
                _uiState.update { it.copy(webControlRunning = running) }
                rebuildDerivedLists()
            }
        }
    }

    private fun startTelemetryTicker() {
        viewModelScope.launch {
            while (isActive) {
                val state = _uiState.value
                val tel = metrics.collectTelemetry()
                val hw = hardwareMonitor.collect()
                val net = metrics.collectNetworkInfo(
                    state.settings.effectiveSshPort(state.resolvedBackend),
                    state.settings.webControlPort,
                    hw
                )
                val x11Ready = engine.detectX11SocketDirectory() != null
                _uiState.update {
                    it.copy(
                        telemetry = tel,
                        telemetryHistory = it.telemetryHistory.append(tel),
                        hardware = hw,
                        network = net,
                        x11SocketDetected = x11Ready
                    )
                }
                rebuildDerivedLists()
                delay(3500L)
            }
        }
    }

    fun selectSection(section: NavSection) {
        _uiState.update { it.copy(activeSection = section) }
    }

    fun refreshAll(runDoctor: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val currentSettings = settingsRepo.settings.value
            val tel = metrics.collectTelemetry()
            val hw = hardwareMonitor.collect()
            val suOk = engine.detectSuAvailable(forceRecheck = false)
            val prootOk = engine.detectProotPath() != null
            val launcherOk = engine.isLauncherBinaryReady()
            val backend = engine.resolveBackend(currentSettings.executionMode, suOk)
            val snapshot = engine.inspectRuntimeSnapshot(backend, currentSettings)
            cachedCustomDaemons = engine.listCustomDaemons(backend)
            val sshPid = DroidDebForegroundService.sshdPid.value ?: snapshot.sshdPid
            val guiPid = snapshot.desktopGuiPid
            val aiPid = engine.queryLocalAiPid(backend)
            val x11Ready = engine.detectX11SocketDirectory() != null
            val net = metrics.collectNetworkInfo(
                currentSettings.effectiveSshPort(backend),
                currentSettings.webControlPort,
                hw
            )

            var diagnostics = _uiState.value.diagnostics
            var integrity = _uiState.value.integrityReport
            if (runDoctor || diagnostics.isEmpty()) {
                val (checks, rep) = engine.runDoctorDiagnostics(
                    telemetry = tel,
                    hardware = hw,
                    settings = currentSettings,
                    webControlRunning = webServer.isRunning.value,
                    precomputedSnapshot = snapshot
                )
                diagnostics = checks
                integrity = rep
            }

            _uiState.update {
                it.copy(
                    telemetry = tel,
                    hardware = hw,
                    network = net,
                    suAvailable = suOk,
                    prootAvailable = prootOk,
                    launcherBinaryReady = launcherOk,
                    resolvedBackend = backend,
                    rootfsStatus = snapshot.rootfsStatus,
                    bookwormInstalled = snapshot.bookwormInstalled,
                    trixieInstalled = snapshot.trixieInstalled,
                    sshdPid = sshPid,
                    sshdRunning = sshPid != null,
                    desktopGuiPid = guiPid,
                    desktopGuiRunning = guiPid != null,
                    localAiPid = aiPid,
                    localAiRunning = aiPid != null,
                    x11SocketDetected = x11Ready,
                    diagnostics = diagnostics,
                    integrityReport = integrity,
                    isBusy = false
                )
            }
            rebuildDerivedLists()

            if (!launchAutoStartHandled) {
                launchAutoStartHandled = true
                if (currentSettings.autoStartOnBoot && snapshot.rootfsStatus.rootfsExists && !DroidDebForegroundService.isRunning.value) {
                    logStore.info("AutoStart", "Auto-starting Mobile SSH Server on launch...")
                    DroidDebForegroundService.startServer(appContext)
                }
            }
        }
    }

    fun setExecutionMode(mode: ExecutionMode) {
        settingsRepo.update { it.copy(executionMode = mode) }
        logStore.info("Mode", "Execution mode changed to ${mode.label}")
        refreshAll(runDoctor = true)
    }

    fun toggleSuperuserMode(enableRoot: Boolean) {
        val target = if (enableRoot) ExecutionMode.ROOT else ExecutionMode.NON_ROOT
        setExecutionMode(target)
    }

    fun setDebianSuite(suite: String) {
        val clean = if (suite == "trixie") "trixie" else "bookworm"
        settingsRepo.update { it.copy(debianSuite = clean) }
        logStore.info("Rootfs", "Active Debian suite switched to $clean")
        refreshAll(runDoctor = true)
    }

    fun downloadAndInstallDebian(suite: String = _uiState.value.settings.debianSuite) {
        if (_uiState.value.installProgress.inProgress) return
        viewModelScope.launch {
            setDebianSuite(suite)
            val state = _uiState.value
            val result = engine.downloadAndInstallDebian(
                backend = state.resolvedBackend,
                settings = state.settings.copy(debianSuite = suite),
                suite = suite,
                debianArch = state.telemetry.debianArch,
                onProgress = { progress ->
                    _uiState.update { it.copy(installProgress = progress) }
                }
            )
            result.onSuccess { msg ->
                logStore.info("Rootfs", msg)
            }.onFailure { err ->
                logStore.error("Rootfs", "Download/install error: ${err.message}")
            }
            refreshAll(runDoctor = true)
        }
    }

    fun importLocalTarball(uri: Uri) {
        if (_uiState.value.installProgress.inProgress) return
        viewModelScope.launch {
            val state = _uiState.value
            val result = engine.importLocalRootfsTarball(
                uri = uri,
                backend = state.resolvedBackend,
                settings = state.settings,
                suite = state.settings.debianSuite,
                debianArch = state.telemetry.debianArch,
                onProgress = { progress ->
                    _uiState.update { it.copy(installProgress = progress) }
                }
            )
            result.onSuccess { msg ->
                logStore.info("Rootfs", msg)
            }.onFailure { err ->
                logStore.error("Rootfs", "Import error: ${err.message}")
            }
            refreshAll(runDoctor = true)
        }
    }

    fun applyAndroidCompatLayer() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            val result = engine.applyAndroidCompatOnly(
                backend = state.resolvedBackend,
                settings = state.settings,
                debianArch = state.telemetry.debianArch
            )
            result.onSuccess { msg ->
                logStore.info("Rootfs", msg)
            }.onFailure { err ->
                logStore.error("Rootfs", "Compat apply failed: ${err.message}")
            }
            refreshAll(runDoctor = true)
        }
    }

    fun updateSshPort(portText: String) {
        val parsed = portText.trim().toIntOrNull() ?: return
        val backend = _uiState.value.resolvedBackend
        val applied = if (backend == ResolvedBackend.ROOT) {
            if (parsed in 1..65535) {
                settingsRepo.update { it.copy(rootSshPort = parsed) }
                logStore.info("MobileServer", "Root SSH port updated to $parsed")
                true
            } else {
                false
            }
        } else {
            if (parsed in 1024..65535) {
                settingsRepo.update { it.copy(nonRootSshPort = parsed) }
                logStore.info("MobileServer", "Non-Root SSH port updated to $parsed")
                true
            } else {
                false
            }
        }
        if (applied) restartMobileServerIfRunning("SSH port changed")
    }

    fun startMobileServer() {
        DroidDebForegroundService.startServer(appContext)
        logStore.info("MobileServer", "Requested ForegroundService & sshd start")
    }

    fun stopMobileServer() {
        DroidDebForegroundService.stopServer(appContext)
        logStore.info("MobileServer", "Requested ForegroundService & sshd stop")
    }

    fun updateSshPassword(password: String) {
        val clean = password.trim()
        if (clean.isEmpty() || clean.contains(':') || clean.contains('\n')) {
            logStore.warn("MobileServer", "SSH password rejected (must be non-empty, without ':' or newline)")
            return
        }
        settingsRepo.update { it.copy(sshPassword = clean) }
        logStore.info(
            "MobileServer",
            "SSH password updated for ${_uiState.value.settings.containerUser} & root"
        )
        restartMobileServerIfRunning("SSH password changed")
    }

    fun toggleRootSshLogin(enabled: Boolean) {
        settingsRepo.update { it.copy(rootSshLogin = enabled) }
        logStore.info(
            "MobileServer",
            "PermitRootLogin ${if (enabled) "ENABLED" else "DISABLED"}"
        )
        restartMobileServerIfRunning("PermitRootLogin changed")
    }

    /** Stops and re-starts sshd so credential/config changes take effect immediately. */
    private fun restartMobileServerIfRunning(reason: String) {
        if (!DroidDebForegroundService.isRunning.value) return
        logStore.info("MobileServer", "$reason — restarting sshd to apply")
        DroidDebForegroundService.restartServer(appContext)
    }

    fun toggleAutoStartOnBoot(enabled: Boolean) {
        settingsRepo.update { it.copy(autoStartOnBoot = enabled) }
        logStore.info(
            "MobileServer",
            "Auto-start Mobile Server on boot ${if (enabled) "ENABLED" else "DISABLED"}"
        )
    }

    /** Repairs rootfs permissions + OpenSSH config/password without starting sshd. */
    fun repairSshServer() {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            logStore.info("MobileServer", "Repairing SSH (ownership, host keys, password, config)...")
            val res = engine.provisionSshServer(state.resolvedBackend, state.settings)
            if (res.isSuccess) {
                logStore.info("MobileServer", "SSH repaired successfully. Start the Mobile Server to listen.")
            } else {
                val tail = res.stderr.ifBlank { res.stdout }.lines()
                    .filter { it.isNotBlank() }
                    .takeLast(6)
                    .joinToString(" | ")
                logStore.error("MobileServer", "SSH repair failed: $tail")
            }
            _uiState.update { it.copy(isBusy = false) }
            refreshAll(runDoctor = true)
        }
    }

    fun toggleWakeLock(enabled: Boolean) {
        settingsRepo.update { it.copy(wakeLockEnabled = enabled) }
        DroidDebForegroundService.updateWakeLock(appContext, enabled)
        logStore.info("WakeLock", "WakeLock preference set to ${if (enabled) "ENABLED" else "DISABLED"}")
    }

    fun setDesktopEnvironment(de: DesktopEnvironment) {
        settingsRepo.update { it.copy(desktopEnvironment = de) }
        logStore.info("DesktopGUI", "Selected desktop environment: ${de.label}")
    }

    fun setDesktopUseTermuxX11(useTermuxX11: Boolean) {
        settingsRepo.update { it.copy(desktopUseTermuxX11 = useTermuxX11) }
        logStore.info(
            "DesktopGUI",
            "Desktop display engine set to ${if (useTermuxX11) "Termux:X11 (:0)" else "Built-in Fullscreen Phone Display"}"
        )
    }

    fun updateX11Config(display: String, pulse: String) {
        val cleanDisplay = display.trim().ifBlank { ":0" }
        val cleanPulse = pulse.trim().ifBlank { "127.0.0.1:4713" }
        settingsRepo.update { it.copy(x11Display = cleanDisplay, pulseServer = cleanPulse) }
        logStore.info("DesktopGUI", "Updated local Android X11 DISPLAY=$cleanDisplay, PULSE_SERVER=$cleanPulse")
    }

    fun startDesktopGui(
        de: DesktopEnvironment = _uiState.value.settings.desktopEnvironment,
        openOnPhoneScreen: Boolean = true
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, lastDesktopError = null, desktopProgressText = "Preparing ${de.label}...") }
            val state = _uiState.value
            val (res, pid) = engine.startDesktopGui(
                backend = state.resolvedBackend,
                settings = state.settings,
                de = de,
                onStage = { stage ->
                    _uiState.update { it.copy(desktopProgressText = stage) }
                }
            )
            val running = pid != null
            val errMsg = when {
                !res.isSuccess -> res.stderr.ifBlank { "Failed to start ${de.label}" }
                !running -> "${de.label} exited immediately — check Logs or tap Install Desktop"
                else -> null
            }
            if (errMsg != null) {
                logStore.error("DesktopGUI", errMsg)
            }
            _uiState.update {
                it.copy(
                    desktopGuiRunning = running,
                    desktopGuiPid = pid,
                    desktopProgressText = null,
                    lastDesktopError = errMsg,
                    isBusy = false
                )
            }
            rebuildDerivedLists()

            if (running && openOnPhoneScreen) {
                if (state.settings.desktopUseTermuxX11 && hardwareMonitor.launchAppPackage("com.termux.x11")) {
                    logStore.info("DesktopGUI", "Opened Termux:X11 direct Android X11 display")
                } else {
                    logStore.info("DesktopGUI", "Opening fullscreen portable DesktopDisplayActivity on phone screen")
                    DesktopDisplayActivity.launch(appContext, de.cliValue.uppercase())
                }
            }
        }
    }

    fun startLocalAi(modelId: String) {
        if (_uiState.value.isBusy) return
        val model = LocalAiCatalog.findById(modelId) ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    localAiModelId = model.id,
                    localAiError = null,
                    localAiBusyText = "Starting ${model.name}..."
                )
            }
            val state = _uiState.value
            val (res, pid) = engine.startLocalAiModel(
                backend = state.resolvedBackend,
                settings = state.settings,
                model = model,
                onStage = { stage ->
                    _uiState.update { it.copy(localAiBusyText = stage) }
                }
            )
            val running = pid != null
            val err = if (!running) res.stderr.ifBlank { "Local AI failed to start" } else null
            _uiState.update {
                it.copy(
                    localAiRunning = running,
                    localAiPid = pid,
                    localAiBusyText = null,
                    localAiError = err,
                    isBusy = false
                )
            }
            rebuildDerivedLists()
        }
    }

    fun stopLocalAi() {
        viewModelScope.launch {
            val state = _uiState.value
            engine.stopLocalAiServer(state.resolvedBackend)
            _uiState.update {
                it.copy(localAiRunning = false, localAiPid = null, localAiBusyText = null)
            }
            rebuildDerivedLists()
        }
    }

    fun sendLocalAiPrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty() || _uiState.value.aiChatLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    aiChatMessages = (it.aiChatMessages + AiChatMessage(isUser = true, text = clean)).takeLast(40),
                    aiChatLoading = true,
                    localAiError = null
                )
            }
            val reply = engine.sendLocalAiChat(clean)
            reply.fold(
                onSuccess = { text ->
                    _uiState.update {
                        it.copy(
                            aiChatMessages = (it.aiChatMessages + AiChatMessage(isUser = false, text = text)).takeLast(40),
                            aiChatLoading = false
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            aiChatLoading = false,
                            localAiError = "Chat error: ${err.message}"
                        )
                    }
                }
            )
        }
    }

    fun clearAiChat() {
        _uiState.update { it.copy(aiChatMessages = emptyList()) }
    }

    fun cleanContainerStorage() {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            logStore.info("Storage", "Cleaning APT cache & temporary files inside Debian...")
            engine.cleanContainerStorage(state.resolvedBackend, state.settings)
            _uiState.update { it.copy(isBusy = false) }
            refreshAll()
        }
    }

    fun openPortablePhoneDesktop() {
        val state = _uiState.value
        if (state.settings.desktopUseTermuxX11 && hardwareMonitor.launchAppPackage("com.termux.x11")) {
            return
        }
        DesktopDisplayActivity.launch(appContext, state.settings.desktopEnvironment.cliValue.uppercase())
    }

    fun installDesktopEnvironment(de: DesktopEnvironment = _uiState.value.settings.desktopEnvironment) {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            logStore.info("DesktopGUI", "Installing/repairing ${de.label} + X11/TigerVNC/noVNC...")
            val res = engine.provisionDesktopEnvironment(state.resolvedBackend, state.settings.copy(desktopEnvironment = de))
            if (res.isSuccess) {
                logStore.info("DesktopGUI", "${de.label} installed/repaired. Tap Launch to start!")
            } else {
                val tail = res.stderr.ifBlank { res.stdout }.lines().filter { it.isNotBlank() }.takeLast(6).joinToString(" | ")
                logStore.error("DesktopGUI", "Desktop provisioning failed: $tail")
            }
            _uiState.update { it.copy(isBusy = false) }
            refreshAll(runDoctor = true)
        }
    }

    fun installCodingStack() {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            logStore.info("CodingStack", "Installing Git, GCC/Make, Python3, Node.js/npm & OpenCode CLI...")
            val res = engine.provisionCodingStack(state.resolvedBackend, state.settings)
            if (res.isSuccess) {
                logStore.info("CodingStack", "Coding stack & OpenCode CLI installed successfully!")
            } else {
                val tail = res.stderr.ifBlank { res.stdout }.lines().filter { it.isNotBlank() }.takeLast(6).joinToString(" | ")
                logStore.error("CodingStack", "Coding stack install failed: $tail")
            }
            _uiState.update { it.copy(isBusy = false) }
            refreshAll(runDoctor = true)
        }
    }

    fun installVsCode() {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            logStore.info("VSCode", "Installing Visual Studio Code + container wrapper...")
            val res = engine.provisionVsCode(state.resolvedBackend, state.settings)
            if (res.isSuccess) {
                logStore.info("VSCode", "VS Code installed! Launch with code-droiddeb or tap Launch VS Code.")
            } else {
                val tail = res.stderr.ifBlank { res.stdout }.lines().filter { it.isNotBlank() }.takeLast(6).joinToString(" | ")
                logStore.error("VSCode", "VS Code install failed: $tail")
            }
            _uiState.update { it.copy(isBusy = false) }
            refreshAll(runDoctor = true)
        }
    }

    fun openBuiltInWebDesktop() {
        openExternalUrl("http://127.0.0.1:6080/vnc.html?autoconnect=1&resize=scale")
    }

    fun stopDesktopGui() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            engine.stopDesktopGui(state.resolvedBackend, state.settings, state.settings.desktopEnvironment)
            _uiState.update { it.copy(desktopGuiRunning = false, desktopGuiPid = null, isBusy = false) }
            rebuildDerivedLists()
        }
    }

    fun launchVsCodeLocalAndroid() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val state = _uiState.value
            val res = engine.launchVsCodeOnAndroidX11(state.resolvedBackend, state.settings)
            if (!res.isSuccess) {
                logStore.warn("DesktopGUI", "VS Code launch returned ${res.exitCode}: ${res.stderr}")
            }
            _uiState.update { it.copy(isBusy = false) }
        }
    }

    fun openTailscaleApp() {
        if (!hardwareMonitor.launchAppPackage("com.tailscale.ipn")) {
            logStore.warn("Tailscale", "Tailscale Android app not installed. Opening Play Store / download page...")
            openExternalUrl("https://tailscale.com/download/android")
        }
    }

    fun openTermuxX11App() {
        if (!hardwareMonitor.launchAppPackage("com.termux.x11")) {
            logStore.warn("DesktopGUI", "Termux:X11 not installed. Opening Termux:X11 releases...")
            openExternalUrl("https://github.com/termux/termux-x11/releases")
        }
    }

    fun requestUsbPermission(deviceName: String) {
        val requested = hardwareMonitor.requestUsbPermission(deviceName)
        logStore.info("USB", if (requested) "Requested Android USB OTG permission for $deviceName" else "USB device not found")
        refreshAll()
    }

    fun openAndroidSettings(action: String) {
        runCatching {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
        }.onFailure {
            runCatching {
                appContext.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
        }
    }

    fun startWebControl() {
        val port = _uiState.value.settings.webControlPort
        webServer.start(port)
    }

    fun stopWebControl() {
        webServer.stop()
    }

    fun updateWebControlPort(portText: String) {
        val port = portText.trim().toIntOrNull() ?: return
        if (port in 1024..65535) {
            val wasRunning = webServer.isRunning.value
            if (wasRunning) webServer.stop()
            settingsRepo.update { it.copy(webControlPort = port) }
            if (wasRunning) webServer.start(port)
            logStore.info("WebControl", "Web Control port updated to $port")
        }
    }

    fun updateWebControlToken(newToken: String) {
        val trimmed = newToken.trim()
        if (trimmed.length >= 4) {
            settingsRepo.update { it.copy(webControlToken = trimmed) }
            logStore.info("WebControl", "Web Dashboard password updated")
        } else {
            logStore.warn("WebControl", "Web Dashboard password must be at least 4 characters")
        }
    }

    fun resetWebPasswordToDefault() {
        settingsRepo.update { it.copy(webControlToken = SettingsRepository.DEFAULT_WEB_PASSWORD) }
        logStore.info("WebControl", "Web Dashboard password reset to default '${SettingsRepository.DEFAULT_WEB_PASSWORD}'")
    }

    fun regenerateWebToken() {
        settingsRepo.regenerateToken()
        logStore.info("WebControl", "Generated a new secure Web Control token")
    }

    fun clearLogs() {
        logStore.clear()
    }

    fun selectShellTarget(target: ShellTarget) {
        _uiState.update { it.copy(shellTarget = target) }
    }

    fun clearShellHistory() {
        _uiState.update { it.copy(shellHistory = emptyList()) }
    }

    fun executeQuickShell(rawCommand: String) {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return
        if (cmd.equals("clear", ignoreCase = true)) {
            clearShellHistory()
            return
        }

        viewModelScope.launch {
            val state = _uiState.value
            val now = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val prompt = when (state.shellTarget) {
                ShellTarget.CONTAINER_USER -> "${state.settings.containerUser}@droiddeb:~$ $cmd"
                ShellTarget.CONTAINER_ROOT -> "root@droiddeb:~# $cmd"
                ShellTarget.ANDROID_HOST -> "android(${state.resolvedBackend.cliValue})$ $cmd"
            }

            appendShellLines(listOf(ShellLine(timestamp = now, text = prompt, isCommand = true)))
            _uiState.update { it.copy(shellRunning = true) }

            val result = engine.runQuickShellCommand(
                target = state.shellTarget,
                commandLine = cmd,
                backend = state.resolvedBackend,
                settings = state.settings
            )

            val doneTs = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val outputLines = buildList {
                if (result.stdout.isNotBlank()) {
                    result.stdout.lines().forEach { line ->
                        add(ShellLine(timestamp = doneTs, text = line))
                    }
                }
                if (result.stderr.isNotBlank()) {
                    result.stderr.lines().forEach { line ->
                        add(ShellLine(timestamp = doneTs, text = line, isError = true))
                    }
                }
                if (!result.isSuccess) {
                    add(ShellLine(timestamp = doneTs, text = "[exit code ${result.exitCode}]", isError = true))
                } else if (result.stdout.isBlank() && result.stderr.isBlank()) {
                    add(ShellLine(timestamp = doneTs, text = "(completed, exit 0)"))
                }
            }

            appendShellLines(outputLines)
            _uiState.update { it.copy(shellRunning = false) }
        }
    }

    private fun appendShellLines(lines: List<ShellLine>) {
        _uiState.update { current ->
            val combined = (current.shellHistory + lines).takeLast(250)
            current.copy(shellHistory = combined)
        }
    }

    fun getSetupCommands(): Map<String, String> {
        val state = _uiState.value
        return engine.buildSetupCommands(state.resolvedBackend, state.settings, state.telemetry.debianArch)
    }

    private fun rebuildDerivedLists() {
        _uiState.update { state ->
            val sshPort = state.settings.effectiveSshPort(state.resolvedBackend)
            val services = listOf(
                ServiceItem(
                    id = "sshd",
                    name = "OpenSSH Server",
                    description = "Debian SSH daemon (${state.resolvedBackend.cliValue})",
                    port = sshPort,
                    pid = state.sshdPid,
                    health = when {
                        state.sshdRunning -> ServiceHealth.RUNNING
                        state.foregroundServiceRunning -> ServiceHealth.WARNING
                        else -> ServiceHealth.STOPPED
                    },
                    detail = if (state.sshdRunning) "PID ${state.sshdPid} • :$sshPort" else "Port :$sshPort"
                ),
                ServiceItem(
                    id = "web",
                    name = "Laptop Web Control",
                    description = "Token-protected HTTP dashboard for laptop browser",
                    port = state.settings.webControlPort,
                    health = if (state.webControlRunning) ServiceHealth.RUNNING else ServiceHealth.STOPPED,
                    detail = if (state.webControlRunning) "LAN/Tailscale :${state.settings.webControlPort}" else "Port :${state.settings.webControlPort}"
                ),
                ServiceItem(
                    id = "gui",
                    name = "Portable Desktop (${state.settings.desktopEnvironment.cliValue.uppercase()})",
                    description = if (state.settings.desktopUseTermuxX11) "Termux:X11 (${state.settings.x11Display})" else "Built-in fullscreen phone display",
                    pid = state.desktopGuiPid,
                    health = when {
                        state.desktopGuiRunning -> ServiceHealth.RUNNING
                        state.settings.desktopUseTermuxX11 && !state.x11SocketDetected -> ServiceHealth.WARNING
                        else -> ServiceHealth.STOPPED
                    },
                    detail = when {
                        state.desktopGuiRunning && state.settings.desktopUseTermuxX11 -> "Termux:X11 ${state.settings.x11Display}"
                        state.desktopGuiRunning -> "Phone Screen Active"
                        !state.lastDesktopError.isNullOrBlank() -> state.lastDesktopError.take(80)
                        state.settings.desktopUseTermuxX11 -> if (state.x11SocketDetected) "Termux:X11 Ready" else "Open Termux:X11"
                        else -> "Built-in Ready"
                    }
                ),
                ServiceItem(
                    id = "tailscale",
                    name = "Tailscale Mesh VPN",
                    description = "Encrypted remote access from any network",
                    health = if (state.hardware.tailscaleConnected) ServiceHealth.RUNNING else ServiceHealth.STOPPED,
                    detail = state.hardware.tailscaleIp ?: if (state.hardware.tailscaleInstalled) "App Ready" else "Not Installed"
                ),
                ServiceItem(
                    id = "local_ai",
                    name = "Local AI (llama.cpp)",
                    description = "Offline LLM server & OpenAI API on :${LocalAiCatalog.AI_SERVER_PORT}",
                    port = LocalAiCatalog.AI_SERVER_PORT,
                    pid = state.localAiPid,
                    health = if (state.localAiRunning) ServiceHealth.RUNNING else ServiceHealth.STOPPED,
                    detail = if (state.localAiRunning) {
                        "${LocalAiCatalog.findById(state.localAiModelId)?.name ?: state.localAiModelId} · :${LocalAiCatalog.AI_SERVER_PORT}"
                    } else {
                        state.localAiBusyText ?: "Port :${LocalAiCatalog.AI_SERVER_PORT}"
                    }
                )
            )

            val (bannerMsg, bannerHealth) = when {
                state.installProgress.inProgress -> "${state.installProgress.stage} ${state.installProgress.detail}" to ServiceHealth.WARNING
                !state.rootfsStatus.rootfsExists -> "Debian ${state.settings.debianSuite} belum terpasang — buka tab Debian lalu klik 1-Click Download & Install." to ServiceHealth.WARNING
                state.sshdRunning && state.hardware.tailscaleConnected -> "Semua sistem sehat • SSH :$sshPort aktif (LAN & Tailscale ${state.hardware.tailscaleIp})." to ServiceHealth.RUNNING
                state.sshdRunning -> "DroidDeb Mobile Server aktif di SSH :$sshPort (${state.resolvedBackend.cliValue})." to ServiceHealth.RUNNING
                else -> "Debian ${state.settings.debianSuite} (${state.telemetry.debianArch}) siap dijalankan • Standby." to ServiceHealth.RUNNING
            }

            state.copy(
                services = services,
                statusBannerMessage = bannerMsg,
                statusBannerHealth = bannerHealth
            )
        }
    }

    // --- WebControlDelegate implementation ---

    override fun buildStatusJson(): String {
        val s = _uiState.value
        val sshPort = s.settings.effectiveSshPort(s.resolvedBackend)
        val tempJson = s.telemetry.temperatureCelsius?.toString() ?: "null"
        val batTempJson = s.telemetry.batteryTempCelsius?.toString() ?: "null"
        val tsIp = s.hardware.tailscaleIp?.let { "\"${EmbeddedWebControlServer.jsonEscape(it)}\"" } ?: "null"
        val usbIp = s.hardware.usbTetheringIp?.let { "\"${EmbeddedWebControlServer.jsonEscape(it)}\"" } ?: "null"
        val wifiIp = s.hardware.wifiIp?.let { "\"${EmbeddedWebControlServer.jsonEscape(it)}\"" } ?: "null"
        val servicesJson = s.services.joinToString(",") { svc ->
            """{"id":"${svc.id}","name":"${EmbeddedWebControlServer.jsonEscape(svc.name)}","description":"${EmbeddedWebControlServer.jsonEscape(svc.description)}","health":"${svc.health.name}","detail":"${EmbeddedWebControlServer.jsonEscape(svc.detail)}","port":${svc.port ?: "null"},"pid":${svc.pid ?: "null"}}"""
        }
        val usbJson = s.hardware.usbDevices.joinToString(",") { dev ->
            """{"name":"${EmbeddedWebControlServer.jsonEscape(dev.displayName)}","vid":${dev.vendorId},"pid":${dev.productId},"granted":${dev.hasPermission}}"""
        }
        val daemonsJson = cachedCustomDaemons.joinToString(",") { d ->
            """{"name":"${EmbeddedWebControlServer.jsonEscape(d.name)}","command":"${EmbeddedWebControlServer.jsonEscape(d.command)}","pid":${d.pid ?: "null"},"running":${d.running}}"""
        }
        val freeStoGb = (s.telemetry.storageTotalGb - s.telemetry.storageUsedGb).coerceAtLeast(0f)
        val evaluatedAi = LocalAiCatalog.evaluateForDevice(s.telemetry.memoryTotalMb, freeStoGb, s.telemetry.primaryAbi)
        val aiModelsJson = evaluatedAi.joinToString(",") { ev ->
            """{"id":"${ev.model.id}","name":"${EmbeddedWebControlServer.jsonEscape(ev.model.name)}","params":"${EmbeddedWebControlServer.jsonEscape(ev.model.params)}","category":"${EmbeddedWebControlServer.jsonEscape(ev.model.category)}","sizeMb":${ev.model.sizeMb},"minRamMb":${ev.model.minRamMb},"tier":"${ev.tier.name}","tierLabel":"${ev.tier.label}","reason":"${EmbeddedWebControlServer.jsonEscape(ev.reason)}","summary":"${EmbeddedWebControlServer.jsonEscape(ev.model.summary)}"}"""
        }
        val aiHwSummary = LocalAiCatalog.hardwareSummary(
            s.telemetry.memoryTotalMb,
            freeStoGb,
            s.telemetry.primaryAbi,
            Runtime.getRuntime().availableProcessors()
        )
        return """
            {
              "product": "${EmbeddedWebControlServer.jsonEscape(CopyrightInfo.PRODUCT_NAME)}",
              "copyright": "${EmbeddedWebControlServer.jsonEscape(CopyrightInfo.NOTICE_LINE)}",
              "deviceModel": "${EmbeddedWebControlServer.jsonEscape(s.telemetry.deviceModel)}",
              "androidVersion": "${EmbeddedWebControlServer.jsonEscape(s.telemetry.androidVersion)}",
              "uptime": "${EmbeddedWebControlServer.jsonEscape(s.telemetry.uptimeFormatted)}",
              "cpuCores": ${Runtime.getRuntime().availableProcessors()},
              "primaryAbi": "${EmbeddedWebControlServer.jsonEscape(s.telemetry.primaryAbi)}",
              "mode": "${s.settings.executionMode.cliValue}",
              "backend": "${s.resolvedBackend.cliValue}",
              "suite": "${s.settings.debianSuite}",
              "arch": "${s.telemetry.debianArch}",
              "localIp": "${EmbeddedWebControlServer.jsonEscape(s.network.localIp)}",
              "wifiConnected": ${s.hardware.wifiConnected},
              "wifiIp": $wifiIp,
              "tailscaleConnected": ${s.hardware.tailscaleConnected},
              "tailscaleIp": $tsIp,
              "usbHostSupported": ${s.hardware.usbHostSupported},
              "usbTetheringIp": $usbIp,
              "usbDevices": [$usbJson],
              "customDaemons": [$daemonsJson],
              "bluetoothEnabled": ${s.hardware.bluetoothEnabled},
              "pairedBluetoothCount": ${s.hardware.pairedBluetoothDevices.size},
              "hostname": "${EmbeddedWebControlServer.jsonEscape(s.network.hostname)}",
              "containerUser": "${EmbeddedWebControlServer.jsonEscape(s.settings.containerUser)}",
              "sshPort": $sshPort,
              "rootSshPort": ${s.settings.rootSshPort},
              "nonRootSshPort": ${s.settings.nonRootSshPort},
              "pulseServer": "${EmbeddedWebControlServer.jsonEscape(s.settings.pulseServer)}",
              "webControlPort": ${s.settings.webControlPort},
              "sshdRunning": ${s.sshdRunning},
              "sshdPid": ${s.sshdPid ?: "null"},
              "suAvailable": ${s.suAvailable},
              "autoStartOnBoot": ${s.settings.autoStartOnBoot},
              "rootSshLogin": ${s.settings.rootSshLogin},
              "foregroundServiceRunning": ${s.foregroundServiceRunning},
              "wakeLockEnabled": ${s.settings.wakeLockEnabled},
              "wakeLockHeld": ${s.wakeLockHeld},
              "desktopGuiRunning": ${s.desktopGuiRunning},
              "desktopEnvironment": "${s.settings.desktopEnvironment.cliValue}",
              "desktopUseTermuxX11": ${s.settings.desktopUseTermuxX11},
              "desktopProgressText": ${s.desktopProgressText?.let { "\"${EmbeddedWebControlServer.jsonEscape(it)}\"" } ?: "null"},
              "lastDesktopError": ${s.lastDesktopError?.let { "\"${EmbeddedWebControlServer.jsonEscape(it)}\"" } ?: "null"},
              "localAiRunning": ${s.localAiRunning},
              "localAiPid": ${s.localAiPid ?: "null"},
              "localAiModelId": "${EmbeddedWebControlServer.jsonEscape(s.localAiModelId)}",
              "localAiPort": ${LocalAiCatalog.AI_SERVER_PORT},
              "localAiBusyText": ${s.localAiBusyText?.let { "\"${EmbeddedWebControlServer.jsonEscape(it)}\"" } ?: "null"},
              "localAiError": ${s.localAiError?.let { "\"${EmbeddedWebControlServer.jsonEscape(it)}\"" } ?: "null"},
              "localAiHwSummary": "${EmbeddedWebControlServer.jsonEscape(aiHwSummary)}",
              "aiModels": [$aiModelsJson],
              "x11SocketDetected": ${s.x11SocketDetected},
              "statusBanner": "${EmbeddedWebControlServer.jsonEscape(s.statusBannerMessage)}",
              "rootfs": {
                "installed": ${s.rootfsStatus.rootfsExists},
                "suite": "${s.settings.debianSuite}",
                "bookwormInstalled": ${s.bookwormInstalled},
                "trixieInstalled": ${s.trixieInstalled},
                "hasAidInet": ${s.rootfsStatus.hasAidInet},
                "hasAidNetRaw": ${s.rootfsStatus.hasAidNetRaw},
                "hasAptSandboxFix": ${s.rootfsStatus.hasAptSandboxFix},
                "hasResolvConf": ${s.rootfsStatus.hasResolvConf},
                "hasDefaultUser": ${s.rootfsStatus.hasDefaultUser},
                "installInProgress": ${s.installProgress.inProgress},
                "installStage": "${EmbeddedWebControlServer.jsonEscape(s.installProgress.stage)}",
                "installProgress": ${s.installProgress.progress},
                "installDetail": "${EmbeddedWebControlServer.jsonEscape(s.installProgress.detail)}"
              },
              "services": [$servicesJson],
              "cpuLoadPercent": ${s.telemetry.cpuLoadPercent},
              "temperatureCelsius": $tempJson,
              "batteryTempCelsius": $batTempJson,
              "batteryPercent": ${s.telemetry.batteryPercent},
              "batteryStatus": "${EmbeddedWebControlServer.jsonEscape(s.telemetry.batteryStatus)}",
              "netDownKbPerSec": ${s.telemetry.netDownKbPerSec},
              "netUpKbPerSec": ${s.telemetry.netUpKbPerSec},
              "memoryUsedMb": ${s.telemetry.memoryUsedMb},
              "memoryTotalMb": ${s.telemetry.memoryTotalMb},
              "storageUsedGb": ${s.telemetry.storageUsedGb},
              "storageTotalGb": ${s.telemetry.storageTotalGb}
            }
        """.trimIndent()
    }

    override fun buildLogsJson(): String {
        val entries = logStore.snapshot(100)
        val jsonItems = entries.joinToString(",") { e ->
            """{"timestamp":"${EmbeddedWebControlServer.jsonEscape(e.timestamp)}","level":"${e.level.name}","tag":"${EmbeddedWebControlServer.jsonEscape(e.tag)}","message":"${EmbeddedWebControlServer.jsonEscape(e.message)}"}"""
        }
        return """{"logs":[$jsonItems]}"""
    }

    override fun buildDoctorJson(): String {
        val items = _uiState.value.diagnostics.joinToString(",") { d ->
            """{"id":"${d.id}","title":"${EmbeddedWebControlServer.jsonEscape(d.title)}","value":"${EmbeddedWebControlServer.jsonEscape(d.value)}","severity":"${d.severity.name}"}"""
        }
        return """{"checks":[$items]}"""
    }

    override suspend fun handleAction(action: String): Pair<Boolean, String> = when (action) {
        "server_start" -> {
            startMobileServer()
            true to "Mobile Server (ForegroundService + sshd) started."
        }
        "server_stop" -> {
            stopMobileServer()
            true to "Mobile Server stopped."
        }
        "server_restart" -> {
            DroidDebForegroundService.restartServer(appContext)
            true to "Mobile Server restarting..."
        }
        "gui_start_xfce4" -> {
            startDesktopGui(DesktopEnvironment.XFCE4, openOnPhoneScreen = true)
            true to "XFCE4 launched directly on the Android phone screen."
        }
        "gui_start_lxqt" -> {
            startDesktopGui(DesktopEnvironment.LXQT, openOnPhoneScreen = true)
            true to "LXQt launched directly on the Android phone screen."
        }
        "gui_stop" -> {
            stopDesktopGui()
            true to "Phone Desktop GUI stopped."
        }
        "clear_logs" -> {
            clearLogs()
            true to "Runtime logs cleared."
        }
        "install_bookworm" -> {
            downloadAndInstallDebian("bookworm")
            true to "Started 1-Click download & install for Debian 12 (Bookworm)."
        }
        "install_trixie" -> {
            downloadAndInstallDebian("trixie")
            true to "Started 1-Click download & install for Debian 13 (Trixie)."
        }
        "apply_compat" -> {
            applyAndroidCompatLayer()
            true to "Applying Android compatibility layer..."
        }
        "suite_bookworm" -> {
            setDebianSuite("bookworm")
            true to "Switched active suite to Debian 12 (Bookworm)."
        }
        "suite_trixie" -> {
            setDebianSuite("trixie")
            true to "Switched active suite to Debian 13 (Trixie)."
        }
        "mode_auto" -> {
            setExecutionMode(ExecutionMode.AUTO)
            true to "Execution mode set to Auto."
        }
        "mode_root" -> {
            setExecutionMode(ExecutionMode.ROOT)
            true to "Execution mode set to Root."
        }
        "mode_nonroot" -> {
            setExecutionMode(ExecutionMode.NON_ROOT)
            true to "Execution mode set to Non-Root."
        }
        "wakelock_on" -> {
            toggleWakeLock(true)
            true to "WakeLock enabled."
        }
        "wakelock_off" -> {
            toggleWakeLock(false)
            true to "WakeLock disabled."
        }
        "autostart_on" -> {
            toggleAutoStartOnBoot(true)
            true to "Auto-start on launch & boot enabled."
        }
        "autostart_off" -> {
            toggleAutoStartOnBoot(false)
            true to "Auto-start on launch & boot disabled."
        }
        "install_coding" -> {
            installCodingStack()
            true to "Started 1-Click Coding Stack + OpenCode CLI installation."
        }
        "install_vscode" -> {
            installVsCode()
            true to "Started 1-Click VS Code installation."
        }
        "install_xfce4" -> {
            installDesktopEnvironment(DesktopEnvironment.XFCE4)
            true to "Started 1-Click XFCE4 + X11/VNC installation."
        }
        "install_lxqt" -> {
            installDesktopEnvironment(DesktopEnvironment.LXQT)
            true to "Started 1-Click LXQt + X11/VNC installation."
        }
        "repair_ssh" -> {
            repairSshServer()
            true to "Started SSH & rootfs permission repair."
        }
        "ai_stop" -> {
            stopLocalAi()
            true to "Local AI server stopped."
        }
        "clean_storage" -> {
            cleanContainerStorage()
            true to "Cleaning Debian APT cache & temp files..."
        }
        "doctor_run" -> {
            refreshAll(runDoctor = true)
            true to "Doctor diagnostics refreshed."
        }
        else -> when {
            action.startsWith("set_ssh_pass:") -> {
                val pw = action.removePrefix("set_ssh_pass:").trim()
                if (pw.isEmpty() || pw.contains(':')) {
                    false to "Invalid SSH password."
                } else {
                    updateSshPassword(pw)
                    true to "SSH password updated for root & ${_uiState.value.settings.containerUser}."
                }
            }
            action.startsWith("set_web_pass:") -> {
                val pw = action.removePrefix("set_web_pass:").trim()
                if (pw.length < 4) {
                    false to "Web password must be at least 4 characters."
                } else {
                    updateWebControlToken(pw)
                    true to "Web Dashboard password updated."
                }
            }
            action.startsWith("daemon_stop:") -> {
                val name = action.removePrefix("daemon_stop:").trim()
                val s = _uiState.value
                engine.stopCustomDaemon(s.resolvedBackend, s.settings, name)
                cachedCustomDaemons = engine.listCustomDaemons(s.resolvedBackend)
                true to "Stopped custom daemon '$name'."
            }
            action.startsWith("ai_start:") -> {
                val modelId = action.removePrefix("ai_start:").trim()
                val m = LocalAiCatalog.findById(modelId)
                if (m == null) {
                    false to "Unknown Local AI model: $modelId"
                } else {
                    startLocalAi(modelId)
                    true to "Starting Local AI (${m.name})..."
                }
            }
            action.startsWith("tailscale_container_up:") -> {
                val key = action.removePrefix("tailscale_container_up:").trim()
                val s = _uiState.value
                engine.startTailscaleInContainer(s.resolvedBackend, s.settings, key)
                cachedCustomDaemons = engine.listCustomDaemons(s.resolvedBackend)
                true to "Container Tailscale userspace started (check logs for login URL if no auth key was given)."
            }
            else -> false to "Unknown action: $action"
        }
    }

    override suspend fun handleAiChat(prompt: String): Pair<Boolean, String> {
        if (prompt.isBlank()) return false to "Prompt cannot be empty."
        return engine.sendLocalAiChat(prompt.trim()).fold(
            onSuccess = { reply -> true to reply },
            onFailure = { err -> false to (err.message ?: "Local AI request failed") }
        )
    }

    override suspend fun handleExec(target: String, command: String): String {
        val s = _uiState.value
        val shellTarget = when (target.lowercase()) {
            "container_user", "droiddeb" -> ShellTarget.CONTAINER_USER
            "android_host", "host" -> ShellTarget.ANDROID_HOST
            else -> ShellTarget.CONTAINER_ROOT
        }
        val res = engine.runQuickShellCommand(shellTarget, command, s.resolvedBackend, s.settings)
        return """{"exitCode":${res.exitCode},"stdout":"${EmbeddedWebControlServer.jsonEscape(res.stdout)}","stderr":"${EmbeddedWebControlServer.jsonEscape(res.stderr)}"}"""
    }

    override suspend fun handleStartDaemon(name: String, command: String): Pair<Boolean, String> {
        if (name.isBlank() || command.isBlank()) return false to "Daemon name and command are required."
        val s = _uiState.value
        val res = engine.startCustomDaemon(s.resolvedBackend, s.settings, name, command)
        cachedCustomDaemons = engine.listCustomDaemons(s.resolvedBackend)
        return if (res.isSuccess) true to "Custom daemon '$name' started." else false to res.stderr.ifBlank { "Failed to start daemon." }
    }

    override suspend fun handleUpdateSettings(jsonBody: String): Pair<Boolean, String> {
        return try {
            val obj = JSONObject(jsonBody)
            val prevWebPort = _uiState.value.settings.webControlPort
            var sshChanged = false

            settingsRepo.update { cur ->
                val nextMode = obj.optString("executionMode", "").takeIf { it.isNotBlank() }?.let { ExecutionMode.fromCli(it) } ?: cur.executionMode
                val nextSuite = obj.optString("debianSuite", "").takeIf { it == "bookworm" || it == "trixie" } ?: cur.debianSuite
                val nextRootPort = obj.optInt("rootSshPort", cur.rootSshPort).coerceIn(1, 65535)
                val nextNonRootPort = obj.optInt("nonRootSshPort", cur.nonRootSshPort).coerceIn(1024, 65535)
                val nextSshPass = obj.optString("sshPassword", "").trim().takeIf { it.isNotEmpty() && !it.contains(':') } ?: cur.sshPassword
                val nextRootLogin = if (obj.has("rootSshLogin")) obj.optBoolean("rootSshLogin", cur.rootSshLogin) else cur.rootSshLogin
                val nextWebPort = obj.optInt("webControlPort", cur.webControlPort).coerceIn(1024, 65535)
                val nextWebPass = obj.optString("webControlPassword", "").trim().takeIf { it.length >= 4 } ?: cur.webControlToken
                val nextAutoStart = if (obj.has("autoStartOnBoot")) obj.optBoolean("autoStartOnBoot", cur.autoStartOnBoot) else cur.autoStartOnBoot
                val nextWakeLock = if (obj.has("wakeLockEnabled")) obj.optBoolean("wakeLockEnabled", cur.wakeLockEnabled) else cur.wakeLockEnabled
                val nextDe = obj.optString("desktopEnvironment", "").takeIf { it.isNotBlank() }?.let { DesktopEnvironment.fromCli(it) } ?: cur.desktopEnvironment
                val nextTermuxX11 = if (obj.has("desktopUseTermuxX11")) obj.optBoolean("desktopUseTermuxX11", cur.desktopUseTermuxX11) else cur.desktopUseTermuxX11
                val nextPulse = obj.optString("pulseServer", "").trim().ifBlank { cur.pulseServer }

                if (nextRootPort != cur.rootSshPort || nextNonRootPort != cur.nonRootSshPort || nextSshPass != cur.sshPassword || nextRootLogin != cur.rootSshLogin) {
                    sshChanged = true
                }
                cur.copy(
                    executionMode = nextMode,
                    debianSuite = nextSuite,
                    rootSshPort = nextRootPort,
                    nonRootSshPort = nextNonRootPort,
                    sshPassword = nextSshPass,
                    rootSshLogin = nextRootLogin,
                    webControlPort = nextWebPort,
                    webControlToken = nextWebPass,
                    autoStartOnBoot = nextAutoStart,
                    wakeLockEnabled = nextWakeLock,
                    desktopEnvironment = nextDe,
                    desktopUseTermuxX11 = nextTermuxX11,
                    pulseServer = nextPulse
                )
            }

            val updated = settingsRepo.settings.value
            DroidDebForegroundService.updateWakeLock(appContext, updated.wakeLockEnabled)
            if (sshChanged) restartMobileServerIfRunning("Settings changed from PC Web Console")
            if (updated.webControlPort != prevWebPort && webServer.isRunning.value) {
                webServer.stop()
                webServer.start(updated.webControlPort)
            }
            refreshAll(runDoctor = true)
            true to "All settings saved and applied."
        } catch (e: Exception) {
            false to "Invalid settings payload: ${e.message}"
        }
    }

    override suspend fun handleListFiles(path: String): String {
        val s = _uiState.value
        val result = engine.listContainerDirectory(s.resolvedBackend, s.settings, path)
        return result.fold(
            onSuccess = { entries ->
                val items = entries.joinToString(",") { e ->
                    """{"name":"${EmbeddedWebControlServer.jsonEscape(e.name)}","path":"${EmbeddedWebControlServer.jsonEscape(e.path)}","isDir":${e.isDir},"sizeBytes":${e.sizeBytes},"mode":"${EmbeddedWebControlServer.jsonEscape(e.mode)}"}"""
                }
                """{"path":"${EmbeddedWebControlServer.jsonEscape(path)}","entries":[$items]}"""
            },
            onFailure = { err ->
                """{"error":"${EmbeddedWebControlServer.jsonEscape(err.message ?: "List failed")}"}"""
            }
        )
    }

    override suspend fun handleReadFile(path: String): String {
        val s = _uiState.value
        val result = engine.readContainerTextFile(s.resolvedBackend, s.settings, path)
        return result.fold(
            onSuccess = { content ->
                """{"path":"${EmbeddedWebControlServer.jsonEscape(path)}","content":"${EmbeddedWebControlServer.jsonEscape(content)}"}"""
            },
            onFailure = { err ->
                """{"error":"${EmbeddedWebControlServer.jsonEscape(err.message ?: "Read failed")}"}"""
            }
        )
    }

    override suspend fun handleWriteFile(path: String, content: String): Pair<Boolean, String> {
        val s = _uiState.value
        val result = engine.writeContainerTextFile(s.resolvedBackend, s.settings, path, content)
        return result.fold(
            onSuccess = { msg -> true to msg },
            onFailure = { err -> false to (err.message ?: "Write failed") }
        )
    }

    override fun onCleared() {
        webServer.stop()
        super.onCleared()
    }
}
