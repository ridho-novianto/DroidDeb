/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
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
import androidx.compose.material.icons.outlined.Mouse
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.droiddeb.app.ui.vnc.NativeVncClient
import com.droiddeb.app.ui.vnc.VncConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native Fullscreen Portable Linux Desktop Display rendered directly inside DroidDeb on the phone
 * screen via pure Kotlin RFB/VNC over local loopback (127.0.0.1:5901).
 *
 * Works identically on Android 8.0–15 (Root & Non-Root PRoot), requires ZERO browser, ZERO WebView,
 * and ZERO Python websockify — with full Bluetooth & USB OTG wireless mouse + keyboard support.
 */
class DesktopDisplayActivity : ComponentActivity() {

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var vncClient: NativeVncClient
    private var canvasView: NativeDesktopCanvasView? = null
    private var isLandscape = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableImmersiveFullscreen()

        vncClient = NativeVncClient(host = "127.0.0.1", port = 5901)

        // Intercept Back / Escape so wireless mouse right-click or Esc stays inside Linux desktop
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                vncClient.sendKeySym(0xFF1B, true)
                vncClient.sendKeySym(0xFF1B, false)
            }
        })

        val deName = intent.getStringExtra(EXTRA_DE_NAME) ?: "XFCE4"

        setContent {
            DroidDebTheme {
                NativePortableDesktopScreen(
                    deName = deName,
                    vncClient = vncClient,
                    onCanvasReady = { view -> canvasView = view },
                    onToggleSoftKeyboard = { toggleSoftKeyboard() },
                    onRightClickAtPointer = { canvasView?.triggerRightClickAtLastPointer() },
                    onLaunchVsCode = { launchVsCodeOnDesktop() },
                    onToggleRotation = { toggleOrientation() },
                    onReconnect = { vncClient.reconnect() },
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
            canvasView?.requestFocus()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        if (vncClient.sendAndroidKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        vncClient.close()
        canvasView = null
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
        val target = canvasView ?: window.decorView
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

        fun launch(context: Context, deLabel: String) {
            val intent = Intent(context, DesktopDisplayActivity::class.java).apply {
                putExtra(EXTRA_DE_NAME, deLabel)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

@Composable
private fun NativePortableDesktopScreen(
    deName: String,
    vncClient: NativeVncClient,
    onCanvasReady: (NativeDesktopCanvasView) -> Unit,
    onToggleSoftKeyboard: () -> Unit,
    onRightClickAtPointer: () -> Unit,
    onLaunchVsCode: () -> Unit,
    onToggleRotation: () -> Unit,
    onReconnect: () -> Unit,
    onMinimize: () -> Unit,
    onStopAndExit: () -> Unit
) {
    val snapshot by vncClient.snapshot.collectAsState()
    var menuExpanded by remember { mutableStateOf(false) }

    DisposableEffect(vncClient) {
        vncClient.start()
        onDispose { }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DroidDebColors.BgMain)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                NativeDesktopCanvasView(ctx, vncClient).also(onCanvasReady)
            },
            update = { view ->
                // Trigger fast redraw on each incoming RFB framebuffer update
                if (snapshot.frameVersion >= 0L) {
                    view.invalidate()
                }
            }
        )

        if (snapshot.state != VncConnectionState.CONNECTED) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(DroidDebColors.BgMain.copy(alpha = 0.94f))
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    color = DroidDebColors.DebianCrimsonBright,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(38.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "DroidDeb Portable Desktop ($deName)",
                    style = MaterialTheme.typography.titleMedium,
                    color = DroidDebColors.TextPrimary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = snapshot.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = DroidDebColors.TextSecondary
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FloatingActionChip(Icons.Outlined.Refresh, "Reconnect", onReconnect)
                    FloatingActionChip(Icons.Outlined.Close, "Dashboard", onMinimize)
                }
            }
        }

        // Ultra-compact floating DroidDeb control pill at top-right
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (menuExpanded) {
                FloatingActionChip(Icons.Outlined.Keyboard, "KB", onToggleSoftKeyboard)
                FloatingActionChip(Icons.Outlined.Mouse, "R-Click") {
                    onRightClickAtPointer()
                    menuExpanded = false
                }
                FloatingActionChip(Icons.Outlined.Code, "VS Code", onLaunchVsCode)
                FloatingActionChip(Icons.Outlined.ScreenRotation, "Rotate", onToggleRotation)
                FloatingActionChip(Icons.Outlined.Refresh, "Sync", onReconnect)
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

/**
 * Hardware-accelerated native View rendering the Linux desktop Bitmap at 60 FPS with
 * direct touch, wireless Bluetooth/USB OTG mouse (hover, left/middle/right click, scroll wheel),
 * and soft/hardware keyboard support.
 */
private class NativeDesktopCanvasView(
    context: Context,
    private val vncClient: NativeVncClient
) : View(context) {

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint().apply { color = 0xFF0B0A0C.toInt() }
    private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val cursorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD70A53.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val srcRect = Rect()
    private val dstRect = RectF()

    private var lastFbX: Int = 640
    private var lastFbY: Int = 360
    private var lastViewX: Float = -1f
    private var lastViewY: Float = -1f
    private var showPointerDot: Boolean = false
    private var activeButtonMask: Int = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        vncClient.withBitmap { bmp ->
            val bw = bmp.width.coerceAtLeast(1)
            val bh = bmp.height.coerceAtLeast(1)
            computeFitRect(bw, bh)
            srcRect.set(0, 0, bw, bh)
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
        }
        if (showPointerDot && lastViewX >= 0f && lastViewY >= 0f) {
            canvas.drawCircle(lastViewX, lastViewY, 5.5f, cursorFillPaint)
            canvas.drawCircle(lastViewX, lastViewY, 5.5f, cursorStrokePaint)
        }
    }

    private fun computeFitRect(bw: Int, bh: Int) {
        val vw = width.toFloat().coerceAtLeast(1f)
        val vh = height.toFloat().coerceAtLeast(1f)
        val scale = minOf(vw / bw.toFloat(), vh / bh.toFloat())
        val dw = bw * scale
        val dh = bh * scale
        val left = (vw - dw) / 2f
        val top = (vh - dh) / 2f
        dstRect.set(left, top, left + dw, top + dh)
    }

    private fun mapToFb(vx: Float, vy: Float): Pair<Int, Int> {
        val snap = vncClient.snapshot.value
        val bw = snap.fbWidth.coerceAtLeast(1)
        val bh = snap.fbHeight.coerceAtLeast(1)
        if (dstRect.width() <= 0f || dstRect.height() <= 0f) {
            computeFitRect(bw, bh)
        }
        val relX = ((vx - dstRect.left) / dstRect.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val relY = ((vy - dstRect.top) / dstRect.height().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val fx = (relX * (bw - 1)).toInt()
        val fy = (relY * (bh - 1)).toInt()
        lastFbX = fx
        lastFbY = fy
        lastViewX = vx
        lastViewY = vy
        showPointerDot = true
        return fx to fy
    }

    fun triggerRightClickAtLastPointer() {
        vncClient.sendPointerEvent(lastFbX, lastFbY, 4)
        vncClient.sendPointerEvent(lastFbX, lastFbY, 0)
    }

    private fun buttonStateToMask(buttonState: Int): Int {
        var mask = 0
        if ((buttonState and MotionEvent.BUTTON_PRIMARY) != 0) mask = mask or 1
        if ((buttonState and MotionEvent.BUTTON_TERTIARY) != 0) mask = mask or 2
        if ((buttonState and MotionEvent.BUTTON_SECONDARY) != 0) mask = mask or 4
        return mask
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        requestFocus()
        val isMouse = (event.source and InputDevice.SOURCE_MOUSE) != 0 ||
            event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        val (fx, fy) = mapToFb(event.x, event.y)

        if (isMouse) {
            val mask = buttonStateToMask(event.buttonState)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_MOVE -> {
                    activeButtonMask = if (mask == 0 && event.actionMasked == MotionEvent.ACTION_DOWN) 1 else mask
                    vncClient.sendPointerEvent(fx, fy, activeButtonMask)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_CANCEL -> {
                    activeButtonMask = mask
                    vncClient.sendPointerEvent(fx, fy, activeButtonMask)
                }
            }
        } else {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        // Two-finger tap -> Right Click!
                        vncClient.sendPointerEvent(fx, fy, 4)
                        vncClient.sendPointerEvent(fx, fy, 0)
                    }
                }
                MotionEvent.ACTION_DOWN -> {
                    activeButtonMask = 1
                    vncClient.sendPointerEvent(fx, fy, 1)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1) {
                        vncClient.sendPointerEvent(fx, fy, activeButtonMask)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeButtonMask = 0
                    vncClient.sendPointerEvent(fx, fy, 0)
                }
            }
        }
        invalidate()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val (fx, fy) = mapToFb(event.x, event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> {
                vncClient.sendPointerEvent(fx, fy, buttonStateToMask(event.buttonState))
                invalidate()
                return true
            }
            MotionEvent.ACTION_SCROLL -> {
                val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (vScroll != 0f) {
                    vncClient.sendScroll(fx, fy, scrollUp = vScroll > 0f)
                }
                return true
            }
            MotionEvent.ACTION_BUTTON_PRESS -> {
                activeButtonMask = buttonStateToMask(event.buttonState)
                vncClient.sendPointerEvent(fx, fy, activeButtonMask)
                return true
            }
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                activeButtonMask = buttonStateToMask(event.buttonState)
                vncClient.sendPointerEvent(fx, fy, activeButtonMask)
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (!text.isNullOrEmpty()) {
                    for (ch in text) {
                        val sym = when (ch) {
                            '\n' -> 0xFF0D
                            '\t' -> 0xFF09
                            else -> if (ch.code >= 0xA0) (0x01000000 or ch.code) else ch.code
                        }
                        vncClient.sendKeySym(sym, true)
                        vncClient.sendKeySym(sym, false)
                    }
                }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength.coerceAtLeast(1)) {
                    vncClient.sendKeySym(0xFF08, true)
                    vncClient.sendKeySym(0xFF08, false)
                }
                return true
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
