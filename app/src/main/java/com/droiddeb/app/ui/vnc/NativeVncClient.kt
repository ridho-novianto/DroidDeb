/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.vnc

import android.graphics.Bitmap
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue

enum class VncConnectionState {
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    ERROR
}

data class VncUiSnapshot(
    val state: VncConnectionState = VncConnectionState.CONNECTING,
    val statusText: String = "Connecting to local X11 display...",
    val fbWidth: Int = 1280,
    val fbHeight: Int = 720,
    val frameVersion: Long = 0L,
    val desktopName: String = ""
)

/**
 * Pure Kotlin RFB 3.3 / 3.8 (VNC) client connecting directly to local loopback Xtigervnc (127.0.0.1:5901).
 * Eliminates Android WebView ES2022 incompatibilities and Python websockify overhead in Non-Root PRoot.
 */
class NativeVncClient(
    private val host: String = "127.0.0.1",
    private val port: Int = 5901
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendQueue = LinkedBlockingQueue<ByteArray>(256)

    private val _snapshot = MutableStateFlow(VncUiSnapshot())
    val snapshot: StateFlow<VncUiSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var socket: Socket? = null
    private var readerJob: Job? = null
    private var writerJob: Job? = null

    private val fbLock = Any()
    private var fbWidth: Int = 1280
    private var fbHeight: Int = 720
    private var pixels: IntArray = IntArray(fbWidth * fbHeight) { 0xFF141218.toInt() }
    private var bitmap: Bitmap = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888).apply {
        eraseColor(0xFF141218.toInt())
    }

    fun withBitmap(block: (Bitmap) -> Unit) {
        synchronized(fbLock) {
            if (!bitmap.isRecycled) {
                block(bitmap)
            }
        }
    }

    fun start() {
        stopConnectionOnly()
        readerJob = scope.launch {
            var attempt = 0
            while (isActive) {
                attempt++
                _snapshot.value = _snapshot.value.copy(
                    state = VncConnectionState.CONNECTING,
                    statusText = "Connecting to portable Linux display (${host}:${port})... #$attempt"
                )
                try {
                    runSession()
                } catch (e: Exception) {
                    if (!isActive) break
                    val msg = e.message ?: e.javaClass.simpleName
                    _snapshot.value = _snapshot.value.copy(
                        state = VncConnectionState.CONNECTING,
                        statusText = "Waiting for X11 desktop ($msg)..."
                    )
                } finally {
                    closeSocketQuietly()
                }
                if (isActive) delay(800L)
            }
        }
    }

    fun reconnect() {
        start()
    }

    fun close() {
        stopConnectionOnly()
        scope.cancel()
        synchronized(fbLock) {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun stopConnectionOnly() {
        readerJob?.cancel()
        writerJob?.cancel()
        readerJob = null
        writerJob = null
        sendQueue.clear()
        closeSocketQuietly()
    }

    private fun closeSocketQuietly() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    private fun runSession() {
        val sock = Socket()
        sock.tcpNoDelay = true
        sock.receiveBufferSize = 512 * 1024
        sock.connect(InetSocketAddress(host, port), 1500)
        sock.soTimeout = 0
        socket = sock

        val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 256 * 1024))
        val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 32 * 1024))

        // 1. ProtocolVersion handshake
        val verBytes = ByteArray(12)
        input.readFully(verBytes)
        val serverVer = String(verBytes, Charsets.US_ASCII)
        val use38 = serverVer.startsWith("RFB 003.008") || serverVer.startsWith("RFB 003.007")
        val clientVer = if (use38) "RFB 003.008\n" else "RFB 003.003\n"
        output.write(clientVer.toByteArray(Charsets.US_ASCII))
        output.flush()

        // 2. Security handshake (-SecurityTypes None == 1)
        if (use38) {
            val count = input.readUnsignedByte()
            if (count == 0) {
                val reasonLen = input.readInt().coerceIn(0, 4096)
                val reason = ByteArray(reasonLen)
                input.readFully(reason)
                throw IllegalStateException("VNC rejected: ${String(reason)}")
            }
            val types = ByteArray(count)
            input.readFully(types)
            if (!types.any { it.toInt() == 1 }) {
                throw IllegalStateException("VNC server does not allow SecurityType None")
            }
            output.writeByte(1)
            output.flush()
            val secResult = input.readInt()
            if (secResult != 0) {
                throw IllegalStateException("VNC security handshake failed ($secResult)")
            }
        } else {
            val secType = input.readInt()
            if (secType != 1) {
                throw IllegalStateException("Unsupported RFB 3.3 security type $secType")
            }
        }

        // 3. ClientInit (shared = 1)
        output.writeByte(1)
        output.flush()

        // 4. ServerInit
        val w = input.readUnsignedShort().coerceIn(320, 4096)
        val h = input.readUnsignedShort().coerceIn(240, 4096)
        val serverPixelFmt = ByteArray(16)
        input.readFully(serverPixelFmt)
        val nameLen = input.readInt().coerceIn(0, 4096)
        val nameBytes = ByteArray(nameLen)
        input.readFully(nameBytes)
        val desktopName = String(nameBytes, Charsets.UTF_8)

        allocateFramebuffer(w, h)

        // 5. SetPixelFormat -> 32bpp little-endian 0x00RRGGBB (exact Android ARGB_8888 layout!)
        output.write(buildSetPixelFormat32Bpp())
        // 6. SetEncodings -> Raw (0), CopyRect (1), DesktopSize (-223)
        output.write(buildSetEncodings(intArrayOf(0, 1, -223)))
        // 7. Request initial full framebuffer
        output.write(buildFbUpdateRequest(incremental = false, x = 0, y = 0, w = w, h = h))
        output.flush()

        sendQueue.clear()
        writerJob?.cancel()
        writerJob = scope.launch {
            try {
                while (isActive && !sock.isClosed) {
                    val pkt = sendQueue.take()
                    output.write(pkt)
                    // Drain queued bursts before flushing for low-latency input
                    while (true) {
                        val next = sendQueue.poll() ?: break
                        output.write(next)
                    }
                    output.flush()
                }
            } catch (_: Exception) {
            }
        }

        _snapshot.value = VncUiSnapshot(
            state = VncConnectionState.CONNECTED,
            statusText = "Connected ($w×$h)",
            fbWidth = w,
            fbHeight = h,
            frameVersion = _snapshot.value.frameVersion + 1L,
            desktopName = desktopName
        )

        var rawBuf = ByteArray(w * h * 4)

        // 8. Main RFB message loop
        while (scope.isActive && !sock.isClosed) {
            val msgType = input.readUnsignedByte()
            when (msgType) {
                0 -> { // FramebufferUpdate
                    input.readUnsignedByte() // padding
                    val numRects = input.readUnsignedShort()
                    var dirty = false
                    var needFullRefresh = false

                    for (r in 0 until numRects) {
                        val rx = input.readUnsignedShort()
                        val ry = input.readUnsignedShort()
                        val rw = input.readUnsignedShort()
                        val rh = input.readUnsignedShort()
                        val encoding = input.readInt()

                        when (encoding) {
                            0 -> { // Raw 32-bit little-endian [B, G, R, X]
                                val byteCount = rw * rh * 4
                                if (rawBuf.size < byteCount) {
                                    rawBuf = ByteArray(byteCount)
                                }
                                input.readFully(rawBuf, 0, byteCount)
                                applyRawRect(rx, ry, rw, rh, rawBuf)
                                dirty = true
                            }
                            1 -> { // CopyRect
                                val srcX = input.readUnsignedShort()
                                val srcY = input.readUnsignedShort()
                                applyCopyRect(srcX, srcY, rx, ry, rw, rh)
                                dirty = true
                            }
                            -223 -> { // DesktopSize pseudo-encoding
                                val nw = rw.coerceIn(320, 4096)
                                val nh = rh.coerceIn(240, 4096)
                                allocateFramebuffer(nw, nh)
                                needFullRefresh = true
                                dirty = true
                            }
                            else -> {
                                throw IllegalStateException("Unexpected RFB encoding $encoding")
                            }
                        }
                    }

                    if (dirty) {
                        val curW: Int
                        val curH: Int
                        synchronized(fbLock) {
                            curW = fbWidth
                            curH = fbHeight
                        }
                        _snapshot.value = _snapshot.value.copy(
                            state = VncConnectionState.CONNECTED,
                            fbWidth = curW,
                            fbHeight = curH,
                            frameVersion = _snapshot.value.frameVersion + 1L
                        )
                    }

                    val reqW: Int
                    val reqH: Int
                    synchronized(fbLock) {
                        reqW = fbWidth
                        reqH = fbHeight
                    }
                    enqueue(buildFbUpdateRequest(incremental = !needFullRefresh, x = 0, y = 0, w = reqW, h = reqH))
                }
                1 -> { // SetColourMapEntries
                    input.readUnsignedByte()
                    input.readUnsignedShort()
                    val numColors = input.readUnsignedShort()
                    skipFully(input, numColors * 6)
                }
                2 -> { // Bell
                    // Ignore
                }
                3 -> { // ServerCutText
                    skipFully(input, 3)
                    val len = input.readInt().coerceIn(0, 1024 * 1024)
                    skipFully(input, len)
                }
                else -> {
                    throw IllegalStateException("Unknown RFB message type $msgType")
                }
            }
        }
    }

    private fun skipFully(input: DataInputStream, count: Int) {
        var remaining = count
        val scratch = ByteArray(minOf(4096, maxOf(1, count)))
        while (remaining > 0) {
            val chunk = minOf(remaining, scratch.size)
            input.readFully(scratch, 0, chunk)
            remaining -= chunk
        }
    }

    private fun allocateFramebuffer(w: Int, h: Int) {
        synchronized(fbLock) {
            if (fbWidth == w && fbHeight == h && !bitmap.isRecycled) return
            fbWidth = w
            fbHeight = h
            pixels = IntArray(w * h) { 0xFF141218.toInt() }
            if (!bitmap.isRecycled) bitmap.recycle()
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                eraseColor(0xFF141218.toInt())
            }
        }
    }

    private fun applyRawRect(rx: Int, ry: Int, rw: Int, rh: Int, raw: ByteArray) {
        synchronized(fbLock) {
            if (rw <= 0 || rh <= 0 || bitmap.isRecycled) return
            val clampedW = minOf(rw, fbWidth - rx).coerceAtLeast(0)
            val clampedH = minOf(rh, fbHeight - ry).coerceAtLeast(0)
            if (clampedW == 0 || clampedH == 0) return

            for (row in 0 until clampedH) {
                val srcRowOffset = row * rw * 4
                val dstRowOffset = (ry + row) * fbWidth + rx
                for (col in 0 until clampedW) {
                    val i = srcRowOffset + col * 4
                    val b = raw[i].toInt() and 0xFF
                    val g = raw[i + 1].toInt() and 0xFF
                    val r = raw[i + 2].toInt() and 0xFF
                    pixels[dstRowOffset + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            bitmap.setPixels(pixels, ry * fbWidth + rx, fbWidth, rx, ry, clampedW, clampedH)
        }
    }

    private fun applyCopyRect(srcX: Int, srcY: Int, dstX: Int, dstY: Int, rw: Int, rh: Int) {
        synchronized(fbLock) {
            if (rw <= 0 || rh <= 0 || bitmap.isRecycled) return
            val clampedW = minOf(rw, fbWidth - dstX, fbWidth - srcX).coerceAtLeast(0)
            val clampedH = minOf(rh, fbHeight - dstY, fbHeight - srcY).coerceAtLeast(0)
            if (clampedW == 0 || clampedH == 0) return

            val temp = IntArray(clampedW * clampedH)
            for (row in 0 until clampedH) {
                System.arraycopy(pixels, (srcY + row) * fbWidth + srcX, temp, row * clampedW, clampedW)
            }
            for (row in 0 until clampedH) {
                System.arraycopy(temp, row * clampedW, pixels, (dstY + row) * fbWidth + dstX, clampedW)
            }
            bitmap.setPixels(pixels, dstY * fbWidth + dstX, fbWidth, dstX, dstY, clampedW, clampedH)
        }
    }

    fun sendPointerEvent(x: Int, y: Int, buttonMask: Int) {
        val cx = x.coerceIn(0, (fbWidth - 1).coerceAtLeast(0))
        val cy = y.coerceIn(0, (fbHeight - 1).coerceAtLeast(0))
        val pkt = ByteArray(6)
        pkt[0] = 5
        pkt[1] = (buttonMask and 0xFF).toByte()
        pkt[2] = ((cx shr 8) and 0xFF).toByte()
        pkt[3] = (cx and 0xFF).toByte()
        pkt[4] = ((cy shr 8) and 0xFF).toByte()
        pkt[5] = (cy and 0xFF).toByte()
        enqueue(pkt)
    }

    fun sendScroll(x: Int, y: Int, scrollUp: Boolean) {
        val mask = if (scrollUp) 8 else 16
        sendPointerEvent(x, y, mask)
        sendPointerEvent(x, y, 0)
    }

    fun sendKeySym(keySym: Int, down: Boolean) {
        val pkt = ByteArray(8)
        pkt[0] = 4
        pkt[1] = if (down) 1 else 0
        pkt[2] = 0
        pkt[3] = 0
        pkt[4] = ((keySym ushr 24) and 0xFF).toByte()
        pkt[5] = ((keySym ushr 16) and 0xFF).toByte()
        pkt[6] = ((keySym ushr 8) and 0xFF).toByte()
        pkt[7] = (keySym and 0xFF).toByte()
        enqueue(pkt)
    }

    fun sendAndroidKeyEvent(event: KeyEvent): Boolean {
        val isDown = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            KeyEvent.ACTION_MULTIPLE -> {
                val chars = event.characters ?: return false
                for (ch in chars) {
                    val sym = ch.code
                    sendKeySym(sym, true)
                    sendKeySym(sym, false)
                }
                return true
            }
            else -> return false
        }
        val sym = mapAndroidKeyToX11KeySym(event) ?: return false
        sendKeySym(sym, isDown)
        return true
    }

    private fun enqueue(packet: ByteArray) {
        if (!sendQueue.offer(packet)) {
            sendQueue.poll()
            sendQueue.offer(packet)
        }
    }

    private fun buildSetPixelFormat32Bpp(): ByteArray {
        val b = ByteArray(20)
        b[0] = 0 // SetPixelFormat
        b[4] = 32 // bits-per-pixel
        b[5] = 24 // depth
        b[6] = 0  // little-endian
        b[7] = 1  // true-color
        b[8] = 0; b[9] = 255.toByte()  // red-max 255
        b[10] = 0; b[11] = 255.toByte() // green-max 255
        b[12] = 0; b[13] = 255.toByte() // blue-max 255
        b[14] = 16 // red-shift
        b[15] = 8  // green-shift
        b[16] = 0  // blue-shift
        return b
    }

    private fun buildSetEncodings(encodings: IntArray): ByteArray {
        val b = ByteArray(4 + encodings.size * 4)
        b[0] = 2 // SetEncodings
        b[2] = ((encodings.size shr 8) and 0xFF).toByte()
        b[3] = (encodings.size and 0xFF).toByte()
        for (i in encodings.indices) {
            val v = encodings[i]
            val off = 4 + i * 4
            b[off] = ((v ushr 24) and 0xFF).toByte()
            b[off + 1] = ((v ushr 16) and 0xFF).toByte()
            b[off + 2] = ((v ushr 8) and 0xFF).toByte()
            b[off + 3] = (v and 0xFF).toByte()
        }
        return b
    }

    private fun buildFbUpdateRequest(incremental: Boolean, x: Int, y: Int, w: Int, h: Int): ByteArray {
        val b = ByteArray(10)
        b[0] = 3 // FramebufferUpdateRequest
        b[1] = if (incremental) 1 else 0
        b[2] = ((x shr 8) and 0xFF).toByte()
        b[3] = (x and 0xFF).toByte()
        b[4] = ((y shr 8) and 0xFF).toByte()
        b[5] = (y and 0xFF).toByte()
        b[6] = ((w shr 8) and 0xFF).toByte()
        b[7] = (w and 0xFF).toByte()
        b[8] = ((h shr 8) and 0xFF).toByte()
        b[9] = (h and 0xFF).toByte()
        return b
    }

    companion object {
        fun mapAndroidKeyToX11KeySym(event: KeyEvent): Int? {
            val special = when (event.keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 0xFF0D
                KeyEvent.KEYCODE_DEL -> 0xFF08 // BackSpace
                KeyEvent.KEYCODE_FORWARD_DEL -> 0xFFFF // Delete
                KeyEvent.KEYCODE_TAB -> 0xFF09
                KeyEvent.KEYCODE_ESCAPE -> 0xFF1B
                KeyEvent.KEYCODE_DPAD_LEFT -> 0xFF51
                KeyEvent.KEYCODE_DPAD_UP -> 0xFF52
                KeyEvent.KEYCODE_DPAD_RIGHT -> 0xFF53
                KeyEvent.KEYCODE_DPAD_DOWN -> 0xFF54
                KeyEvent.KEYCODE_MOVE_HOME -> 0xFF50
                KeyEvent.KEYCODE_MOVE_END -> 0xFF57
                KeyEvent.KEYCODE_PAGE_UP -> 0xFF55
                KeyEvent.KEYCODE_PAGE_DOWN -> 0xFF56
                KeyEvent.KEYCODE_INSERT -> 0xFF63
                KeyEvent.KEYCODE_SHIFT_LEFT -> 0xFFE1
                KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xFFE2
                KeyEvent.KEYCODE_CTRL_LEFT -> 0xFFE3
                KeyEvent.KEYCODE_CTRL_RIGHT -> 0xFFE4
                KeyEvent.KEYCODE_ALT_LEFT -> 0xFFE9
                KeyEvent.KEYCODE_ALT_RIGHT -> 0xFFEA
                KeyEvent.KEYCODE_META_LEFT -> 0xFFEB
                KeyEvent.KEYCODE_META_RIGHT -> 0xFFEC
                KeyEvent.KEYCODE_CAPS_LOCK -> 0xFFE5
                KeyEvent.KEYCODE_F1 -> 0xFFBE
                KeyEvent.KEYCODE_F2 -> 0xFFBF
                KeyEvent.KEYCODE_F3 -> 0xFFC0
                KeyEvent.KEYCODE_F4 -> 0xFFC1
                KeyEvent.KEYCODE_F5 -> 0xFFC2
                KeyEvent.KEYCODE_F6 -> 0xFFC3
                KeyEvent.KEYCODE_F7 -> 0xFFC4
                KeyEvent.KEYCODE_F8 -> 0xFFC5
                KeyEvent.KEYCODE_F9 -> 0xFFC6
                KeyEvent.KEYCODE_F10 -> 0xFFC7
                KeyEvent.KEYCODE_F11 -> 0xFFC8
                KeyEvent.KEYCODE_F12 -> 0xFFC9
                else -> null
            }
            if (special != null) return special

            val uni = event.unicodeChar
            if (uni in 0x20..0x7E) return uni
            if (uni >= 0xA0) return 0x01000000 or uni
            // Fallback when Ctrl/Alt masks unicodeChar (e.g. Ctrl+C)
            val baseUni = event.getUnicodeChar(0)
            if (baseUni in 0x20..0x7E) return baseUni
            return null
        }
    }
}
