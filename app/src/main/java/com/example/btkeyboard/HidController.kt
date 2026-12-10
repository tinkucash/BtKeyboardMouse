package com.example.btkeyboard

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("MissingPermission")
fun BluetoothDevice.displayName(): String =
    try {
        name?.takeIf { it.isNotBlank() } ?: address
    } catch (e: SecurityException) {
        address
    }

/**
 * Wraps BluetoothHidDevice: registration, connection management and report sending.
 *
 * Threading: all public connection methods and Listener callbacks run on the MAIN thread.
 * All HID reports are sent from one dedicated background thread so key order is preserved
 * and the UI is never blocked. Mouse movement is coalesced to avoid flooding the BT stack.
 */
@SuppressLint("MissingPermission")
class HidController(context: Context, private val listener: Listener) {

    interface Listener {
        fun onStatus(status: Status, message: String)
        fun onDevicesChanged()
    }

    enum class Status { REGISTERING, DISCONNECTED, CONNECTING, CONNECTED, ERROR }

    companion object {
        private const val TAG = "HidController"
        private const val REGISTER_TIMEOUT_MS = 8000L
        const val BUTTON_LEFT = 1
        const val BUTTON_RIGHT = 2
        const val BUTTON_MIDDLE = 4

        private const val MSG_UNSUPPORTED =
            "This phone's Bluetooth stack does not expose the HID Device profile. " +
                "Some MIUI / OEM builds disable it. Tap to retry."
        private const val MSG_REGISTER_FAILED =
            "Could not register as a Bluetooth keyboard/mouse. Try: turn Bluetooth off and on, " +
                "close other HID apps, allow 'Nearby devices' permission, set this app to " +
                "'No restrictions' in battery settings (MIUI), or reboot. Tap to retry."
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sendThread = HandlerThread("hid-sender").apply { start() }
    private val sendHandler = Handler(sendThread.looper)

    private var adapter: BluetoothAdapter? = null
    @Volatile private var hid: BluetoothHidDevice? = null
    @Volatile private var host: BluetoothDevice? = null
    @Volatile private var registered = false
    private var proxyRequested = false
    private val states = HashMap<String, Int>()

    // Mouse state (only touched on the send thread, except the atomics)
    private val pendX = AtomicInteger()
    private val pendY = AtomicInteger()
    private val pendWheel = AtomicInteger()
    private val flushQueued = AtomicBoolean(false)
    private var buttons = 0

    val isConnected: Boolean get() = host != null
    val needsStart: Boolean get() = hid == null && !proxyRequested

    fun stateOf(device: BluetoothDevice): Int =
        states[device.address] ?: BluetoothProfile.STATE_DISCONNECTED

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (hid != null && registered) {
            syncConnected()
            publish()
            return
        }
        if (proxyRequested) return

        val bt = appContext.getSystemService(BluetoothManager::class.java)?.adapter
        adapter = bt
        if (bt == null) { fail("This device has no Bluetooth adapter."); return }
        if (!bt.isEnabled) { fail("Bluetooth is turned off. Turn it on, then tap here to retry."); return }

        emit(Status.REGISTERING, "Registering HID...")

        val existing = hid
        if (existing != null) { registerApp(existing); return }

        proxyRequested = true
        val ok = try {
            bt.getProfileProxy(appContext, proxyListener, BluetoothProfile.HID_DEVICE)
        } catch (e: SecurityException) {
            proxyRequested = false
            fail("Bluetooth permission denied. Tap to grant it.")
            return
        } catch (e: Exception) {
            proxyRequested = false
            fail("Bluetooth error: ${e.message}")
            return
        }
        if (!ok) {
            proxyRequested = false
            fail(MSG_UNSUPPORTED)
        }
    }

    /** Releases the HID registration and starts again. */
    fun restart() {
        release()
        start()
    }

    /** Call from Activity.onDestroy. The controller can't be reused afterwards. */
    fun stop() {
        release()
        sendThread.quitSafely()
    }

    private fun release() {
        mainHandler.removeCallbacks(registerTimeout)
        val h = hid
        if (h != null) {
            try { if (registered) h.unregisterApp() } catch (e: Exception) { Log.w(TAG, "unregister", e) }
            try { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, h) } catch (e: Exception) { Log.w(TAG, "closeProxy", e) }
        }
        hid = null
        registered = false
        host = null
        proxyRequested = false
        states.clear()
        resetOutput()
        listener.onDevicesChanged()
    }

    // ------------------------------------------------------------------ connection

    fun connect(device: BluetoothDevice) {
        val h = hid
        if (h == null || !registered) { fail(MSG_REGISTER_FAILED); return }
        try {
            host?.let { if (it.address != device.address) h.disconnect(it) }
            states[device.address] = BluetoothProfile.STATE_CONNECTING
            publish()
            if (!h.connect(device)) {
                states[device.address] = BluetoothProfile.STATE_DISCONNECTED
                emit(Status.ERROR, "Connect request was rejected. Make sure Bluetooth is on at the PC and the devices are paired. Tap to retry.")
                listener.onDevicesChanged()
            }
        } catch (e: SecurityException) {
            fail("Bluetooth permission denied. Tap to grant it.")
        }
    }

    fun disconnect(device: BluetoothDevice) {
        try { hid?.disconnect(device) } catch (e: SecurityException) { fail("Bluetooth permission denied.") }
    }

    private val proxyListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            mainHandler.post {
                proxyRequested = false
                val h = proxy as BluetoothHidDevice
                hid = h
                registerApp(h)
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            mainHandler.post {
                hid = null
                registered = false
                host = null
                proxyRequested = false
                states.clear()
                resetOutput()
                fail("Bluetooth service disconnected. Tap to retry.")
                listener.onDevicesChanged()
            }
        }
    }

    private val registerTimeout = Runnable {
        if (!registered) fail(MSG_REGISTER_FAILED)
    }

    private fun registerApp(h: BluetoothHidDevice) {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "BT Keyboard & Mouse",
            "Phone as keyboard and mouse",
            "Android",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HidDescriptor.REPORT
        )
        mainHandler.removeCallbacks(registerTimeout)
        val ok = try {
            h.registerApp(sdp, null, null, ContextCompat.getMainExecutor(appContext), callback)
        } catch (e: SecurityException) {
            fail("Bluetooth permission denied. Tap to grant it.")
            return
        } catch (e: Exception) {
            fail("HID registration error: ${e.message}")
            return
        }
        if (!ok) { fail(MSG_REGISTER_FAILED); return }
        mainHandler.postDelayed(registerTimeout, REGISTER_TIMEOUT_MS)
    }

    private fun syncConnected() {
        val currentConnected = try { hid?.connectedDevices.orEmpty() } catch (_: Exception) { emptyList() }
        states.entries.removeAll { (_, st) -> st == BluetoothProfile.STATE_CONNECTED }
        for (dev in currentConnected) {
            states[dev.address] = BluetoothProfile.STATE_CONNECTED
        }
        host = when {
            host != null && currentConnected.any { it.address == host?.address } -> host
            currentConnected.isNotEmpty() -> currentConnected.first()
            else -> null
        }
    }

    private fun publish() {
        val connected = host ?: try { hid?.connectedDevices?.firstOrNull() } catch (_: Exception) { null }
        if (connected != null && host == null) {
            host = connected
            states[connected.address] = BluetoothProfile.STATE_CONNECTED
        }
        val s = states.values
        when {
            connected != null -> emit(Status.CONNECTED, "Connected to ${connected.displayName()}")
            s.any { it == BluetoothProfile.STATE_CONNECTING } -> emit(Status.CONNECTING, "Connecting...")
            s.any { it == BluetoothProfile.STATE_DISCONNECTING } -> emit(Status.CONNECTING, "Disconnecting...")
            registered -> emit(Status.DISCONNECTED, "Disconnected")
            else -> emit(Status.REGISTERING, "Registering HID...")
        }
        listener.onDevicesChanged()
    }

    private fun emit(status: Status, message: String) = listener.onStatus(status, message)

    private fun fail(message: String) {
        registered = false
        emit(Status.ERROR, message)
    }

    // ------------------------------------------------------------------ HID callback

    private val callback = object : BluetoothHidDevice.Callback() {

        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            this@HidController.registered = registered
            mainHandler.removeCallbacks(registerTimeout)
            if (registered) {
                syncConnected()
                publish()
            } else {
                host = null
                fail(MSG_REGISTER_FAILED)
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            val d = device ?: return
            states[d.address] = state
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> host = d
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (host?.address == d.address) {
                        host = null
                        resetOutput()
                    }
                    syncConnected()
                }
            }
            publish()
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            val d = device ?: return
            val reply: ByteArray? = when (id.toInt()) {
                HidDescriptor.REPORT_ID_KEYBOARD ->
                    if (type == BluetoothHidDevice.REPORT_TYPE_OUTPUT) ByteArray(1) else ByteArray(8)
                HidDescriptor.REPORT_ID_MOUSE -> ByteArray(4)
                else -> null
            }
            try {
                if (reply != null) hid?.replyReport(d, type, id, reply)
                else hid?.reportError(d, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
            } catch (e: Exception) {
                Log.w(TAG, "onGetReport reply failed", e)
            }
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            Log.d(TAG, "onSetReport id=$id len=${data?.size}")
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            Log.d(TAG, "onSetProtocol $protocol")
        }

        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {
            Log.d(TAG, "onInterruptData id=$reportId len=${data?.size}")
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice?) {
            val d = device ?: return
            states[d.address] = BluetoothProfile.STATE_DISCONNECTED
            if (host?.address == d.address) {
                host = null
                resetOutput()
            }
            syncConnected()
            publish()
        }
    }

    // ------------------------------------------------------------------ keyboard

    fun pressKey(modifiers: Int, usage: Int) {
        sendHandler.post {
            val d = host ?: return@post
            sendKeyboard(d, modifiers, usage)
            sendKeyboard(d, 0, 0)
        }
    }

    fun typeText(text: CharSequence, extraModifiers: Int) {
        val s = text.toString()
        sendHandler.post {
            val d = host ?: return@post
            for (ch in s) {
                val key = AsciiToHid.lookup(ch) ?: continue
                sendKeyboard(d, extraModifiers or key.modifier, key.usage)
                sendKeyboard(d, 0, 0)
            }
        }
    }

    fun tapModifier(mask: Int) {
        sendHandler.post {
            val d = host ?: return@post
            sendKeyboard(d, mask, 0)
            sendKeyboard(d, 0, 0)
        }
    }

    private fun sendKeyboard(d: BluetoothDevice, modifiers: Int, usage: Int) {
        val r = ByteArray(8)
        r[0] = modifiers.toByte()
        r[2] = usage.toByte()
        try {
            hid?.sendReport(d, HidDescriptor.REPORT_ID_KEYBOARD, r)
        } catch (e: Exception) {
            Log.w(TAG, "sendKeyboard failed", e)
        }
    }

    // ------------------------------------------------------------------ mouse

    fun mouseMove(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        pendX.addAndGet(dx)
        pendY.addAndGet(dy)
        queueFlush()
    }

    fun mouseScroll(ticks: Int) {
        if (ticks == 0) return
        pendWheel.addAndGet(ticks)
        queueFlush()
    }

    fun mouseButtonDown(mask: Int) {
        sendHandler.post { applyButtons(buttons or mask) }
    }

    fun mouseButtonUp(mask: Int) {
        sendHandler.post { applyButtons(buttons and mask.inv()) }
    }

    fun mouseClick(mask: Int) {
        sendHandler.post { applyButtons(buttons or mask) }
        sendHandler.postDelayed({ applyButtons(buttons and mask.inv()) }, 20)
    }

    private fun applyButtons(newButtons: Int) {
        flushMouse()
        buttons = newButtons
        val d = host ?: return
        sendMouse(d, buttons, 0, 0, 0)
    }

    private val flushRunnable = Runnable {
        flushQueued.set(false)
        flushMouse()
    }

    private fun queueFlush() {
        if (flushQueued.compareAndSet(false, true)) sendHandler.post(flushRunnable)
    }

    private fun flushMouse() {
        var x = pendX.getAndSet(0)
        var y = pendY.getAndSet(0)
        var w = pendWheel.getAndSet(0)
        val d = host ?: return
        while (x != 0 || y != 0 || w != 0) {
            val cx = x.coerceIn(-127, 127)
            val cy = y.coerceIn(-127, 127)
            val cw = w.coerceIn(-127, 127)
            sendMouse(d, buttons, cx, cy, cw)
            x -= cx; y -= cy; w -= cw
        }
    }

    private fun sendMouse(d: BluetoothDevice, b: Int, x: Int, y: Int, wheel: Int) {
        val r = byteArrayOf(b.toByte(), x.toByte(), y.toByte(), wheel.toByte())
        try {
            hid?.sendReport(d, HidDescriptor.REPORT_ID_MOUSE, r)
        } catch (e: Exception) {
            Log.w(TAG, "sendMouse failed", e)
        }
    }

    private fun resetOutput() {
        pendX.set(0); pendY.set(0); pendWheel.set(0)
        sendHandler.post { buttons = 0 }
    }

    // ------------------------------------------------------------------ human typing

    @Volatile private var typingActive = false
    @Volatile private var typingPaused = false
    @Volatile private var typingStopRequested = false

    interface TypingProgressListener {
        fun onTypingProgress(sent: Int, total: Int, isRunning: Boolean, isPaused: Boolean)
        fun onTypingFinished(stoppedByUser: Boolean)
    }

    var typingProgressListener: TypingProgressListener? = null

    fun isTypingRunning(): Boolean = typingActive
    fun isTypingPaused(): Boolean = typingPaused

    fun pauseOrResumeTyping() {
        if (!typingActive) return
        typingPaused = !typingPaused
        val d = host
        if (typingPaused && d != null) {
            sendKeyboard(d, 0, 0)
        }
    }

    fun stopTyping() {
        typingStopRequested = true
        typingPaused = false
        val d = host
        if (d != null) {
            sendHandler.post { sendKeyboard(d, 0, 0) }
        }
    }

    /**
     * 12-20 WPM human-like typing with toggleable character typos, word typos,
     * human pauses, and real-human realism (delayed typo catch, shift hesitation,
     * word-start hesitation, fatigue drift, and sentence thinking pauses).
     */
    fun startHumanTyping(
        text: String,
        extraModifiers: Int = 0,
        minDelayMs: Long = 500L,
        maxDelayMs: Long = 1100L,
        typoChancePercent: Int = 3,
        wordTypoChancePercent: Int = 7,
        enableCharTypos: Boolean = true,
        enableWordTypos: Boolean = true,
        enableHumanPauses: Boolean = true,
        enableRealismFlow: Boolean = true
    ) {
        if (text.isEmpty()) return
        stopTyping()

        val rng = java.util.Random()
        val charTypoMap = mapOf(
            'a' to 's', 's' to 'd', 'd' to 'f', 'f' to 'g', 'e' to 'r', 'r' to 't',
            't' to 'y', 'i' to 'o', 'o' to 'p', 'n' to 'm', 'm' to 'n', 'h' to 'j',
            'k' to 'l', 'c' to 'v', 'v' to 'b', 'u' to 'i', 'l' to 'k'
        )
        val commonWrongWords = mapOf(
            "the" to "teh",
            "and" to "adn",
            "with" to "wiht",
            "that" to "taht",
            "this" to "tihs",
            "from" to "form",
            "have" to "hvae",
            "which" to "whcih",
            "would" to "woudl",
            "there" to "tehre",
            "because" to "becuase",
            "people" to "poeple"
        )

        var paceFactor = 1.0
        var charsSincePaceShift = 0
        var fatigueFactor = 1.0

        fun updatePace() {
            charsSincePaceShift++
            if (enableRealismFlow) {
                fatigueFactor = (1.0 + (charsSincePaceShift.coerceAtMost(250) * 0.0005)).coerceAtMost(1.12)
            } else {
                fatigueFactor = 1.0
            }
            if (charsSincePaceShift >= 18 + rng.nextInt(15)) {
                charsSincePaceShift = 0
                paceFactor = if (enableHumanPauses) {
                    0.85 + (rng.nextDouble() * 0.35)
                } else {
                    0.95 + (rng.nextDouble() * 0.10)
                }
            }
        }

        fun scaledDelay(baseMs: Long): Long =
            (baseMs * paceFactor * fatigueFactor).toLong().coerceAtLeast(120L)

        fun sleepInterruptible(durationMs: Long) {
            var remaining = durationMs
            while (remaining > 0L && !typingStopRequested) {
                if (typingPaused) {
                    Thread.sleep(100L)
                    continue
                }
                val step = minOf(50L, remaining)
                Thread.sleep(step)
                remaining -= step
            }
        }

        fun sendCharNow(d: BluetoothDevice, ch: Char) {
            val key = AsciiToHid.lookup(ch) ?: return
            if (enableRealismFlow && (ch.isUpperCase() || key.modifier != 0)) {
                sleepInterruptible((45 + rng.nextInt(85)).toLong())
            }
            sendKeyboard(d, extraModifiers or key.modifier, key.usage)
            sendKeyboard(d, 0, 0)
        }

        fun eraseChars(d: BluetoothDevice, count: Int) {
            repeat(count) {
                if (typingStopRequested) return
                sendKeyboard(d, 0, HidKeys.BACKSPACE)
                sendKeyboard(d, 0, 0)
                sleepInterruptible(scaledDelay((180 + rng.nextInt(160)).toLong()))
            }
        }

        fun makeWrongWord(word: String): String {
            val lower = word.lowercase()
            commonWrongWords[lower]?.let { mapped ->
                return if (word.firstOrNull()?.isUpperCase() == true) {
                    mapped.replaceFirstChar { it.uppercaseChar() }
                } else {
                    mapped
                }
            }
            if (word.length >= 2) {
                val chars = word.toCharArray()
                val idx = rng.nextInt(chars.size)
                val replacement = charTypoMap[chars[idx].lowercaseChar()] ?: 'x'
                chars[idx] = if (chars[idx].isUpperCase()) replacement.uppercaseChar() else replacement
                return String(chars)
            }
            return word + "x"
        }

        val tokens = mutableListOf<Pair<String, Boolean>>()
        val sb = StringBuilder()
        var currentIsWord: Boolean? = null
        for (ch in text) {
            val isWordChar = ch.isLetterOrDigit()
            if (currentIsWord == null) {
                currentIsWord = isWordChar
                sb.append(ch)
            } else if (currentIsWord == isWordChar) {
                sb.append(ch)
            } else {
                tokens.add(sb.toString() to currentIsWord)
                sb.clear()
                sb.append(ch)
                currentIsWord = isWordChar
            }
        }
        if (sb.isNotEmpty() && currentIsWord != null) {
            tokens.add(sb.toString() to currentIsWord)
        }

        sendHandler.post {
            typingStopRequested = false
            typingPaused = false
            typingActive = true

            val total = text.length
            var sent = 0
            mainHandler.post {
                typingProgressListener?.onTypingProgress(0, total, isRunning = true, isPaused = false)
            }

            try {
                for ((segment, isWord) in tokens) {
                    while (typingPaused && !typingStopRequested) {
                        mainHandler.post {
                            typingProgressListener?.onTypingProgress(sent, total, isRunning = true, isPaused = true)
                        }
                        try {
                            Thread.sleep(100L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    if (typingStopRequested) break

                    val d = host
                    if (d == null) {
                        typingStopRequested = true
                        break
                    }

                    val isPureWord = isWord && segment.all { it.isLetter() }
                    if (enableRealismFlow && isPureWord && rng.nextInt(100) < 25) {
                        sleepInterruptible((60 + rng.nextInt(120)).toLong())
                    }

                    val wordLengthFactor = when {
                        !isPureWord -> 1.0
                        segment.length <= 3 -> 0.88
                        segment.length >= 7 -> 1.12
                        else -> 1.0
                    }

                    val doWrongWord = enableWordTypos &&
                        isPureWord &&
                        segment.length >= 2 &&
                        rng.nextInt(100) < wordTypoChancePercent

                    if (doWrongWord) {
                        val wrongWord = makeWrongWord(segment)
                        for (wCh in wrongWord) {
                            if (typingStopRequested) break
                            sendCharNow(d, wCh)
                            sleepInterruptible(scaledDelay((140 + rng.nextInt(180)).toLong()))
                        }
                        if (typingStopRequested) break

                        sleepInterruptible((280 + rng.nextInt(360)).toLong())
                        eraseChars(d, wrongWord.length)
                        if (typingStopRequested) break
                        sleepInterruptible((140 + rng.nextInt(180)).toLong())
                    }

                    var idxInSegment = 0
                    while (idxInSegment < segment.length) {
                        while (typingPaused && !typingStopRequested) {
                            mainHandler.post {
                                typingProgressListener?.onTypingProgress(sent, total, isRunning = true, isPaused = true)
                            }
                            try {
                                Thread.sleep(100L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                        if (typingStopRequested) break

                        val currentHost = host
                        if (currentHost == null) {
                            typingStopRequested = true
                            break
                        }

                        val ch = segment[idxInSegment]
                        val key = AsciiToHid.lookup(ch)
                        if (key != null) {
                            var handledDelayedTypo = false
                            if (enableCharTypos && !doWrongWord && ch.isLetter() && !ch.isUpperCase()) {
                                val roll = rng.nextInt(100)
                                val lower = ch.lowercaseChar()
                                val wrongChar = charTypoMap[lower]

                                if (wrongChar != null && roll < typoChancePercent) {
                                    val wrongKey = AsciiToHid.lookup(wrongChar)
                                    if (wrongKey != null) {
                                        val trailingCount = if (enableRealismFlow && rng.nextInt(100) < 35) {
                                            minOf(2, segment.length - 1 - idxInSegment)
                                        } else {
                                            0
                                        }
                                        sendKeyboard(currentHost, extraModifiers or wrongKey.modifier, wrongKey.usage)
                                        sendKeyboard(currentHost, 0, 0)
                                        sleepInterruptible(scaledDelay((150 + rng.nextInt(160)).toLong()))

                                        val extrasSent = mutableListOf<Char>()
                                        for (t in 1..trailingCount) {
                                            if (typingStopRequested) break
                                            val extraCh = segment[idxInSegment + t]
                                            val extraKey = AsciiToHid.lookup(extraCh)
                                            if (extraKey != null) {
                                                sendCharNow(currentHost, extraCh)
                                                extrasSent.add(extraCh)
                                                sleepInterruptible(scaledDelay((130 + rng.nextInt(140)).toLong()))
                                            }
                                        }
                                        if (typingStopRequested) break

                                        sleepInterruptible((180 + rng.nextInt(260)).toLong())
                                        eraseChars(currentHost, 1 + extrasSent.size)
                                        if (typingStopRequested) break
                                        sleepInterruptible(scaledDelay((90 + rng.nextInt(110)).toLong()))

                                        sendCharNow(currentHost, ch)
                                        for (extraCh in extrasSent) {
                                            if (typingStopRequested) break
                                            sendCharNow(currentHost, extraCh)
                                            sleepInterruptible(scaledDelay((120 + rng.nextInt(130)).toLong()))
                                        }
                                        sent += 1 + extrasSent.size
                                        idxInSegment += 1 + extrasSent.size
                                        handledDelayedTypo = true
                                        updatePace()
                                    }
                                } else if (roll < typoChancePercent + 2) {
                                    sendKeyboard(currentHost, extraModifiers or key.modifier, key.usage)
                                    sendKeyboard(currentHost, 0, 0)
                                    sleepInterruptible(scaledDelay((130 + rng.nextInt(140)).toLong()))
                                    if (typingStopRequested) break
                                    sendKeyboard(currentHost, 0, HidKeys.BACKSPACE)
                                    sendKeyboard(currentHost, 0, 0)
                                    sleepInterruptible(scaledDelay((90 + rng.nextInt(100)).toLong()))
                                }
                            }
                            if (typingStopRequested) break

                            if (!handledDelayedTypo) {
                                sendCharNow(currentHost, ch)
                                updatePace()
                                sent++
                                idxInSegment++
                            }
                        } else {
                            sent++
                            idxInSegment++
                        }

                        val currentSent = sent
                        mainHandler.post {
                            typingProgressListener?.onTypingProgress(
                                currentSent,
                                total,
                                isRunning = true,
                                isPaused = typingPaused
                            )
                        }

                        val baseDelay = if (maxDelayMs > minDelayMs) {
                            minDelayMs + rng.nextInt((maxDelayMs - minDelayMs + 1).toInt())
                        } else {
                            minDelayMs
                        }

                        val wordAdjustedDelay = (baseDelay * wordLengthFactor).toLong()
                        val effectiveDelay = if (enableHumanPauses) {
                            scaledDelay(wordAdjustedDelay)
                        } else {
                            wordAdjustedDelay.coerceAtLeast(120L)
                        }

                        val extraPause = if (enableHumanPauses) {
                            when (ch) {
                                '\n' -> {
                                    val baseLine = (320 + rng.nextInt(450)).toLong()
                                    if (enableRealismFlow && rng.nextInt(100) < 25) {
                                        baseLine + (800 + rng.nextInt(1500)).toLong()
                                    } else {
                                        baseLine
                                    }
                                }
                                '.', '!', '?' -> {
                                    val basePause = (220 + rng.nextInt(260)).toLong()
                                    val mediumPause = if (rng.nextInt(100) < 35) {
                                        basePause + (250 + rng.nextInt(450)).toLong()
                                    } else {
                                        basePause
                                    }
                                    if (enableRealismFlow && rng.nextInt(100) < 20) {
                                        mediumPause + (700 + rng.nextInt(1400)).toLong()
                                    } else {
                                        mediumPause
                                    }
                                }
                                ',', ';', ':' -> (120 + rng.nextInt(150)).toLong()
                                ' ' -> (40 + rng.nextInt(90)).toLong()
                                else -> 0L
                            }
                        } else {
                            0L
                        }

                        sleepInterruptible(effectiveDelay + extraPause)
                    }
                }
            } catch (_: InterruptedException) {
                // stopped
            } finally {
                val stoppedByUser = typingStopRequested
                typingActive = false
                typingPaused = false
                typingStopRequested = false
                mainHandler.post {
                    typingProgressListener?.onTypingProgress(sent, total, isRunning = false, isPaused = false)
                    typingProgressListener?.onTypingFinished(stoppedByUser)
                }
            }
        }
    }
}
