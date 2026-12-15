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
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.HapticFeedbackConstants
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
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Mouse
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Native Fullscreen Portable Linux Desktop Display rendered directly inside DroidDeb via pure
 * Kotlin RFB/VNC over local loopback (127.0.0.1:5901).
 *
 * Touchscreen behaves like a native laptop touchscreen / RDP / Spacedesk:
 * - Single tap = Left Click at exact finger point
 * - Double tap = Double Click
 * - Long press (450ms) or 2-finger tap = Right Click (with haptic + visual ring)
 * - 1-finger drag = Drag windows / select text
 * - 2-finger drag = Smooth Scroll Wheel
 * - 2-finger pinch = Zoom 1.0x–3.0x + Pan
 * - Optional Trackpad Mode toggle + full Bluetooth & USB OTG Wireless Mouse & Keyboard support.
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
                    onResetZoom = { canvasView?.resetZoom() },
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
    onResetZoom: () -> Unit,
    onLaunchVsCode: () -> Unit,
    onToggleRotation: () -> Unit,
    onReconnect: () -> Unit,
    onMinimize: () -> Unit,
    onStopAndExit: () -> Unit
) {
    val snapshot by vncClient.snapshot.collectAsState()
    var menuExpanded by remember { mutableStateOf(false) }
    var trackpadMode by remember { mutableStateOf(false) }
    var canvasRef by remember { mutableStateOf<NativeDesktopCanvasView?>(null) }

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
                NativeDesktopCanvasView(ctx, vncClient).also {
                    canvasRef = it
                    onCanvasReady(it)
                }
            },
            update = { view ->
                view.trackpadMode = trackpadMode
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
                FloatingActionChip(
                    icon = if (trackpadMode) Icons.Outlined.Mouse else Icons.Outlined.TouchApp,
                    label = if (trackpadMode) "Trackpad" else "Touchscreen"
                ) {
                    trackpadMode = !trackpadMode
                    canvasRef?.trackpadMode = trackpadMode
                }
                FloatingActionChip(Icons.Outlined.FitScreen, "1:1 Fit") {
                    onResetZoom()
                    menuExpanded = false
                }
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
 * Hardware-accelerated native View rendering the Linux desktop Bitmap with laptop-touchscreen &
 * RDP/Spacedesk-grade touch gestures, pinch-to-zoom, pan, long-press right-click, 2-finger scroll,
 * optional Trackpad mode, and full Bluetooth / USB OTG wireless mouse & keyboard support.
 */
private class NativeDesktopCanvasView(
    context: Context,
    private val vncClient: NativeVncClient
) : View(context) {

    var trackpadMode: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint().apply { color = 0xFF0B0A0C.toInt() }
    private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val cursorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD70A53.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88D70A53.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val srcRect = Rect()
    private val dstRect = RectF()

    // Zoom & pan state (1.0x = exact fit, up to 3.0x for tapping small menus on phone screen)
    private var zoomScale: Float = 1f
    private var panX: Float = 0f
    private var panY: Float = 0f

    // Logical pointer position in framebuffer coordinates
    private var fbCursorX: Float = 640f
    private var fbCursorY: Float = 360f
    private var showPointerDot: Boolean = false
    private var activeButtonMask: Int = 0

    // Touch gesture tracking (RDP / Spacedesk / Laptop Touchscreen)
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var downTimeMs: Long = 0L
    private var prevTouchX: Float = 0f
    private var prevTouchY: Float = 0f
    private var isDraggingOneFinger: Boolean = false
    private var longPressTriggered: Boolean = false
    private var multiTouchUsed: Boolean = false

    // 2-finger gesture tracking (pinch zoom, pan, scroll, 2-finger tap right-click)
    private var prevTwoFingerDist: Float = 0f
    private var prevTwoFingerMidX: Float = 0f
    private var prevTwoFingerMidY: Float = 0f
    private var twoFingerScrollAccum: Float = 0f
    private var twoFingerMovedTotal: Float = 0f
    private var twoFingerStartTimeMs: Long = 0L

    // Double-tap tracking
    private var lastTapTimeMs: Long = 0L
    private var lastTapFbX: Int = -1
    private var lastTapFbY: Int = -1

    // Visual ripple on right-click
    private var rippleX: Float = -1f
    private var rippleY: Float = -1f
    private var rippleUntilMs: Long = 0L

    private val touchSlopPx = 14f * resources.displayMetrics.density

    private val longPressRunnable = Runnable {
        if (!isDraggingOneFinger && !multiTouchUsed) {
            longPressTriggered = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val fx = fbCursorX.toInt()
            val fy = fbCursorY.toInt()
            vncClient.sendPointerEvent(fx, fy, 4) // Right button down
            vncClient.sendPointerEvent(fx, fy, 0) // Right button up
            showRippleAtFb(fx, fy)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = true
    }

    fun resetZoom() {
        zoomScale = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    private fun showRippleAtFb(fx: Int, fy: Int) {
        val (vx, vy) = fbToView(fx.toFloat(), fy.toFloat())
        rippleX = vx
        rippleY = vy
        rippleUntilMs = System.currentTimeMillis() + 320L
        invalidate()
        mainHandler.postDelayed({ invalidate() }, 340L)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        vncClient.withBitmap { bmp ->
            val bw = bmp.width.coerceAtLeast(1)
            val bh = bmp.height.coerceAtLeast(1)
            computeDstRect(bw, bh)
            srcRect.set(0, 0, bw, bh)
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
        }
        if (showPointerDot) {
            val (vx, vy) = fbToView(fbCursorX, fbCursorY)
            canvas.drawCircle(vx, vy, 5.5f, cursorFillPaint)
            canvas.drawCircle(vx, vy, 5.5f, cursorStrokePaint)
        }
        if (System.currentTimeMillis() < rippleUntilMs && rippleX >= 0f && rippleY >= 0f) {
            canvas.drawCircle(rippleX, rippleY, 24f, ripplePaint)
        }
    }

    private fun computeDstRect(bw: Int, bh: Int) {
        val vw = width.toFloat().coerceAtLeast(1f)
        val vh = height.toFloat().coerceAtLeast(1f)
        val baseScale = minOf(vw / bw.toFloat(), vh / bh.toFloat())
        val effectiveScale = baseScale * zoomScale
        val dw = bw * effectiveScale
        val dh = bh * effectiveScale

        val maxPanX = ((dw - vw) / 2f).coerceAtLeast(0f)
        val maxPanY = ((dh - vh) / 2f).coerceAtLeast(0f)
        panX = panX.coerceIn(-maxPanX, maxPanX)
        panY = panY.coerceIn(-maxPanY, maxPanY)

        val left = (vw - dw) / 2f + panX
        val top = (vh - dh) / 2f + panY
        dstRect.set(left, top, left + dw, top + dh)
    }

    private fun viewToFb(vx: Float, vy: Float): Pair<Int, Int> {
        val snap = vncClient.snapshot.value
        val bw = snap.fbWidth.coerceAtLeast(1)
        val bh = snap.fbHeight.coerceAtLeast(1)
        if (dstRect.width() <= 0f || dstRect.height() <= 0f) {
            computeDstRect(bw, bh)
        }
        val relX = ((vx - dstRect.left) / dstRect.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val relY = ((vy - dstRect.top) / dstRect.height().coerceAtLeast(1f)).coerceIn(0f, 1f)
        return (relX * (bw - 1)).toInt() to (relY * (bh - 1)).toInt()
    }

    private fun fbToView(fx: Float, fy: Float): Pair<Float, Float> {
        val snap = vncClient.snapshot.value
        val bw = (snap.fbWidth - 1).coerceAtLeast(1).toFloat()
        val bh = (snap.fbHeight - 1).coerceAtLeast(1).toFloat()
        val vx = dstRect.left + (fx / bw) * dstRect.width()
        val vy = dstRect.top + (fy / bh) * dstRect.height()
        return vx to vy
    }

    fun triggerRightClickAtLastPointer() {
        val fx = fbCursorX.toInt()
        val fy = fbCursorY.toInt()
        vncClient.sendPointerEvent(fx, fy, 4)
        vncClient.sendPointerEvent(fx, fy, 0)
        showRippleAtFb(fx, fy)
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

        if (isMouse) {
            return handleHardwareMouseTouch(event)
        }

        val snap = vncClient.snapshot.value
        val maxFbX = (snap.fbWidth - 1).coerceAtLeast(1).toFloat()
        val maxFbY = (snap.fbHeight - 1).coerceAtLeast(1).toFloat()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacks(longPressRunnable)
                downX = event.x
                downY = event.y
                prevTouchX = event.x
                prevTouchY = event.y
                downTimeMs = System.currentTimeMillis()
                isDraggingOneFinger = false
                longPressTriggered = false
                multiTouchUsed = false
                showPointerDot = true

                if (!trackpadMode) {
                    val (fx, fy) = viewToFb(event.x, event.y)
                    fbCursorX = fx.toFloat()
                    fbCursorY = fy.toFloat()
                    // Move cursor immediately so hover highlights respond like a laptop touchscreen
                    vncClient.sendPointerEvent(fx, fy, 0)
                }
                mainHandler.postDelayed(longPressRunnable, 450L)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                mainHandler.removeCallbacks(longPressRunnable)
                if (activeButtonMask != 0) {
                    vncClient.sendPointerEvent(fbCursorX.toInt(), fbCursorY.toInt(), 0)
                    activeButtonMask = 0
                }
                multiTouchUsed = true
                if (event.pointerCount == 2) {
                    prevTwoFingerDist = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    prevTwoFingerMidX = (event.getX(0) + event.getX(1)) / 2f
                    prevTwoFingerMidY = (event.getY(0) + event.getY(1)) / 2f
                    twoFingerScrollAccum = 0f
                    twoFingerMovedTotal = 0f
                    twoFingerStartTimeMs = System.currentTimeMillis()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val dist = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    val midX = (event.getX(0) + event.getX(1)) / 2f
                    val midY = (event.getY(0) + event.getY(1)) / 2f
                    val dx = midX - prevTwoFingerMidX
                    val dy = midY - prevTwoFingerMidY
                    val dDist = dist - prevTwoFingerDist
                    twoFingerMovedTotal += hypot(dx, dy) + abs(dDist)

                    if (prevTwoFingerDist > 20f && abs(dDist) > 4f && abs(dDist) > abs(dy) * 0.7f) {
                        // Pinch-to-zoom (1.0x .. 3.0x)
                        val ratio = (dist / prevTwoFingerDist).coerceIn(0.85f, 1.18f)
                        zoomScale = (zoomScale * ratio).coerceIn(1f, 3.0f)
                        if (zoomScale <= 1.03f) {
                            zoomScale = 1f
                            panX = 0f
                            panY = 0f
                        }
                    } else if (zoomScale > 1.05f) {
                        // Two-finger pan when zoomed in
                        panX += dx
                        panY += dy
                    } else {
                        // Two-finger vertical drag -> Smooth Laptop Touchpad Scroll Wheel
                        twoFingerScrollAccum += dy
                        val stepPx = 28f * resources.displayMetrics.density
                        while (abs(twoFingerScrollAccum) >= stepPx) {
                            val scrollUp = twoFingerScrollAccum > 0f
                            vncClient.sendScroll(fbCursorX.toInt(), fbCursorY.toInt(), scrollUp = scrollUp)
                            twoFingerScrollAccum += if (scrollUp) -stepPx else stepPx
                        }
                    }

                    prevTwoFingerDist = dist
                    prevTwoFingerMidX = midX
                    prevTwoFingerMidY = midY
                } else if (!multiTouchUsed && !longPressTriggered) {
                    val moved = hypot(event.x - downX, event.y - downY)
                    if (!isDraggingOneFinger && moved > touchSlopPx) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        isDraggingOneFinger = true
                        if (!trackpadMode) {
                            // Direct Touchscreen 1-finger drag: press & hold left button at start point
                            activeButtonMask = 1
                            vncClient.sendPointerEvent(fbCursorX.toInt(), fbCursorY.toInt(), 1)
                        }
                    }

                    if (isDraggingOneFinger) {
                        if (trackpadMode) {
                            // Relative laptop touchpad cursor glide
                            val dx = (event.x - prevTouchX) * 1.45f
                            val dy = (event.y - prevTouchY) * 1.45f
                            fbCursorX = (fbCursorX + dx).coerceIn(0f, maxFbX)
                            fbCursorY = (fbCursorY + dy).coerceIn(0f, maxFbY)
                            vncClient.sendPointerEvent(fbCursorX.toInt(), fbCursorY.toInt(), activeButtonMask)
                        } else {
                            // Direct touchscreen drag (moves windows / selects text smoothly)
                            val (fx, fy) = viewToFb(event.x, event.y)
                            fbCursorX = fx.toFloat()
                            fbCursorY = fy.toFloat()
                            vncClient.sendPointerEvent(fx, fy, activeButtonMask)
                        }
                    }
                    prevTouchX = event.x
                    prevTouchY = event.y
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount == 2 &&
                    twoFingerMovedTotal < touchSlopPx * 1.8f &&
                    (System.currentTimeMillis() - twoFingerStartTimeMs) < 350L
                ) {
                    // Quick 2-finger tap -> Right Click!
                    val fx = fbCursorX.toInt()
                    val fy = fbCursorY.toInt()
                    vncClient.sendPointerEvent(fx, fy, 4)
                    vncClient.sendPointerEvent(fx, fy, 0)
                    showRippleAtFb(fx, fy)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                if (event.actionMasked == MotionEvent.ACTION_UP && !multiTouchUsed && !longPressTriggered) {
                    if (isDraggingOneFinger) {
                        if (activeButtonMask != 0) {
                            vncClient.sendPointerEvent(fbCursorX.toInt(), fbCursorY.toInt(), 0)
                            activeButtonMask = 0
                        }
                    } else {
                        // Crisp tap -> Left Click (with automatic Double-Tap detection!)
                        val fx: Int
                        val fy: Int
                        if (trackpadMode) {
                            fx = fbCursorX.toInt()
                            fy = fbCursorY.toInt()
                        } else {
                            val mapped = viewToFb(event.x, event.y)
                            fx = mapped.first
                            fy = mapped.second
                            fbCursorX = fx.toFloat()
                            fbCursorY = fy.toFloat()
                        }
                        val now = System.currentTimeMillis()
                        val isDoubleTap = (now - lastTapTimeMs) < 360L &&
                            hypot((fx - lastTapFbX).toFloat(), (fy - lastTapFbY).toFloat()) < 48f
                        val clickX = if (isDoubleTap && lastTapFbX >= 0) lastTapFbX else fx
                        val clickY = if (isDoubleTap && lastTapFbY >= 0) lastTapFbY else fy
                        vncClient.sendPointerEvent(clickX, clickY, 0)
                        vncClient.sendPointerEvent(clickX, clickY, 1)
                        vncClient.sendPointerEvent(clickX, clickY, 0)
                        lastTapTimeMs = now
                        lastTapFbX = clickX
                        lastTapFbY = clickY
                    }
                } else if (activeButtonMask != 0) {
                    vncClient.sendPointerEvent(fbCursorX.toInt(), fbCursorY.toInt(), 0)
                    activeButtonMask = 0
                }
                isDraggingOneFinger = false
                longPressTriggered = false
            }
        }

        invalidate()
        return true
    }

    private fun handleHardwareMouseTouch(event: MotionEvent): Boolean {
        val (fx, fy) = viewToFb(event.x, event.y)
        fbCursorX = fx.toFloat()
        fbCursorY = fy.toFloat()
        showPointerDot = true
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
        invalidate()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val (fx, fy) = viewToFb(event.x, event.y)
        fbCursorX = fx.toFloat()
        fbCursorY = fy.toFloat()
        showPointerDot = true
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
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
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
