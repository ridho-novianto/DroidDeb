/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.droiddeb.app.DroidDebApp
import com.droiddeb.app.core.DesktopEnvironment
import com.droiddeb.app.ui.components.DroidDebBrandLogo
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes
import com.droiddeb.app.ui.theme.DroidDebTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Fullscreen Portable Linux Desktop Display rendered directly inside DroidDeb on the phone screen
 * (supports both Root and Non-Root modes, Bluetooth/USB OTG wireless keyboard & mouse, right-click,
 * scroll wheel, and dynamic resolution scaling — never leaves DroidDeb for an external browser).
 */
class DesktopDisplayActivity : ComponentActivity() {

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var displayWebView: WebView? = null
    private var isLandscape = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableImmersiveFullscreen()

        // Intercept Back / Escape / Mouse Right-Click so wireless mouse right-click & Esc
        // stay inside XFCE4/LXQt/VS Code instead of accidentally closing the desktop!
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Inject Escape key into active desktop canvas; users exit via the top-right DD pill.
                displayWebView?.evaluateJavascript(
                    "document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',keyCode:27,bubbles:true}));",
                    null
                )
            }
        })

        val deName = intent.getStringExtra(EXTRA_DE_NAME) ?: "XFCE4"
        val displayUrl = intent.getStringExtra(EXTRA_DISPLAY_URL) ?: LOCAL_LOOPBACK_DISPLAY_URL

        setContent {
            DroidDebTheme {
                PortableDesktopScreen(
                    deName = deName,
                    displayUrl = displayUrl,
                    onWebViewReady = { wv -> displayWebView = wv },
                    onToggleSoftKeyboard = { toggleSoftKeyboard() },
                    onLaunchVsCode = { launchVsCodeOnDesktop() },
                    onToggleRotation = { toggleOrientation() },
                    onMinimize = { finish() },
                    onStopAndExit = { stopDesktopAndExit() }
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveFullscreen()
            displayWebView?.requestFocus()
        }
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent?): Boolean {
        // Keep wireless mouse pointer/scroll/right-click routed directly into desktop canvas
        if (ev != null && (ev.source and android.view.InputDevice.SOURCE_MOUSE) != 0) {
            displayWebView?.requestFocus()
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Route hardware wireless keyboard shortcuts directly to the desktop view
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                displayWebView?.evaluateJavascript(
                    "document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',keyCode:27,bubbles:true}));",
                    null
                )
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        displayWebView?.destroy()
        displayWebView = null
        activityScope.cancel()
        super.onDestroy()
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun toggleSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        val target = displayWebView ?: window.decorView
        target.requestFocus()
        @Suppress("DEPRECATION")
        imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
    }

    private fun toggleOrientation() {
        isLandscape = !isLandscape
        requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun launchVsCodeOnDesktop() {
        val app = application as DroidDebApp
        val engine = app.container.containerEngine
        val settings = app.container.settingsRepository.settings.value
        activityScope.launch {
            val suOk = engine.detectSuAvailable()
            val backend = engine.resolveBackend(settings.executionMode, suOk)
            engine.launchVsCodeOnAndroidX11(backend, settings)
        }
    }

    private fun stopDesktopAndExit() {
        val app = application as DroidDebApp
        val engine = app.container.containerEngine
        val settings = app.container.settingsRepository.settings.value
        activityScope.launch {
            val suOk = engine.detectSuAvailable()
            val backend = engine.resolveBackend(settings.executionMode, suOk)
            engine.stopDesktopGui(backend, settings, DesktopEnvironment.XFCE4)
            engine.stopDesktopGui(backend, settings, DesktopEnvironment.LXQT)
            withContext(Dispatchers.Main) { finish() }
        }
    }

    companion object {
        const val EXTRA_DE_NAME = "extra_de_name"
        const val EXTRA_DISPLAY_URL = "extra_display_url"
        const val LOCAL_LOOPBACK_DISPLAY_URL =
            "http://127.0.0.1:6080/vnc.html?autoconnect=1&resize=remote&reconnect=1&reconnect_delay=1000&show_dot=true"

        fun launch(context: Context, deLabel: String) {
            val intent = Intent(context, DesktopDisplayActivity::class.java).apply {
                putExtra(EXTRA_DE_NAME, deLabel)
                putExtra(EXTRA_DISPLAY_URL, LOCAL_LOOPBACK_DISPLAY_URL)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PortableDesktopScreen(
    deName: String,
    displayUrl: String,
    onWebViewReady: (WebView) -> Unit,
    onToggleSoftKeyboard: () -> Unit,
    onLaunchVsCode: () -> Unit,
    onToggleRotation: () -> Unit,
    onMinimize: () -> Unit,
    onStopAndExit: () -> Unit
) {
    var bridgeReady by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Starting $deName desktop on local Android display...") }
    var menuExpanded by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableStateOf(0) }

    // Wait cleanly until the local loopback display bridge (127.0.0.1:6080) is accepting connections
    LaunchedEffect(reloadNonce) {
        bridgeReady = false
        for (attempt in 1..45) {
            val open = withContext(Dispatchers.IO) {
                try {
                    Socket().use { s ->
                        s.connect(InetSocketAddress("127.0.0.1", 6080), 400)
                        true
                    }
                } catch (_: Exception) {
                    false
                }
            }
            if (open) {
                bridgeReady = true
                break
            }
            statusText = "Booting $deName portable display... (${attempt}s)\nSupports Bluetooth & USB OTG Wireless Keyboard + Mouse"
            delay(1000L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DroidDebColors.BgMain)
    ) {
        if (bridgeReady) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(Color.parseColor("#0B0A0C"))
                        isFocusable = true
                        isFocusableInTouchMode = true
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.builtInZoomControls = false
                        settings.displayZoomControls = false
                        settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                // Hide noVNC sidebar chrome so the Linux desktop fills 100% of the phone screen
                                view?.evaluateJavascript(
                                    """
                                    (function(){
                                      var bar = document.getElementById('noVNC_control_bar_anchor');
                                      if (bar) bar.style.display = 'none';
                                      var status = document.getElementById('noVNC_status');
                                      if (status) status.style.fontSize = '12px';
                                      window.addEventListener('contextmenu', function(e){ e.preventDefault(); });
                                    })();
                                    """.trimIndent(),
                                    null
                                )
                                view?.requestFocus()
                            }
                        }
                        loadUrl(displayUrl)
                        onWebViewReady(this)
                    }
                },
                update = { wv ->
                    if (reloadNonce > 0 && wv.tag != reloadNonce) {
                        wv.tag = reloadNonce
                        wv.loadUrl(displayUrl)
                    }
                }
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    color = DroidDebColors.DebianCrimsonBright,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(40.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "DroidDeb Portable Desktop ($deName)",
                    style = MaterialTheme.typography.titleMedium,
                    color = DroidDebColors.TextPrimary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = DroidDebColors.TextSecondary
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FloatingActionChip(
                        icon = Icons.Outlined.Refresh,
                        label = "Retry",
                        onClick = { reloadNonce++ }
                    )
                    FloatingActionChip(
                        icon = Icons.Outlined.Close,
                        label = "Back to Dashboard",
                        onClick = onMinimize
                    )
                }
            }
        }

        // Compact floating Debian Crimson control pill at top-right (non-intrusive for portable desktop)
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 10.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (menuExpanded) {
                FloatingActionChip(Icons.Outlined.Keyboard, "KB", onToggleSoftKeyboard)
                FloatingActionChip(Icons.Outlined.Code, "VS Code", onLaunchVsCode)
                FloatingActionChip(Icons.Outlined.ScreenRotation, "Rotate", onToggleRotation)
                FloatingActionChip(Icons.Outlined.Refresh, "Reload") { reloadNonce++ }
                FloatingActionChip(Icons.Outlined.Stop, "Stop", onStopAndExit)
                FloatingActionChip(Icons.Outlined.Close, "Dashboard", onMinimize)
            }
            Box(
                modifier = Modifier
                    .clip(DroidDebShapes.Control)
                    .background(
                        if (menuExpanded) DroidDebColors.DebianCrimson
                        else DroidDebColors.SurfaceCard.copy(alpha = 0.78f)
                    )
                    .border(
                        1.dp,
                        if (menuExpanded) DroidDebColors.DebianCrimson else DroidDebColors.BorderSubtle,
                        DroidDebShapes.Control
                    )
                    .clickable { menuExpanded = !menuExpanded }
                    .padding(4.dp),
                contentAlignment = Alignment.Center
            ) {
                if (menuExpanded) {
                    Text(
                        text = "×",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = DroidDebColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                } else {
                    DroidDebBrandLogo(size = 24.dp)
                }
            }
        }
    }
}

@Composable
private fun FloatingActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(DroidDebShapes.Control)
            .background(DroidDebColors.SurfaceCard.copy(alpha = 0.92f))
            .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = DroidDebColors.DebianCrimsonBright,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = DroidDebColors.TextPrimary
        )
    }
}
