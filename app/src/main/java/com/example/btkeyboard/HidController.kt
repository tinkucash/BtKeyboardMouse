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
        if (hid != null && registered) { publish(); return }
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
            if (!h.connect(device)) {
                emit(Status.ERROR, "Connect request was rejected. Make sure Bluetooth is on at the PC and the devices are paired. Tap to retry.")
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
        states.clear()
        val list = try { hid?.connectedDevices } catch (e: Exception) { null }
        list?.forEach { states[it.address] = BluetoothProfile.STATE_CONNECTED }
        host = list?.firstOrNull()
    }

    private fun publish() {
        val connected = host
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
                    if (host?.address == d.address) host = null
                    resetOutput()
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
            // Host sends keyboard LED state (Caps/Num/Scroll lock) as an output report. Nothing to do.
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
            if (host?.address == d.address) host = null
            resetOutput()
            publish()
        }
    }

    // ------------------------------------------------------------------ keyboard

    /** Press + release one key with the given modifier bitmask. */
    fun pressKey(modifiers: Int, usage: Int) {
        sendHandler.post {
            val d = host ?: return@post
            sendKeyboard(d, modifiers, usage)
            sendKeyboard(d, 0, 0)
        }
    }

    /** Types text (US layout). Characters without a key are skipped. */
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

    /** Press and release a modifier alone (e.g. Win key -> Start menu). */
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

    /** Positive = scroll up (away from user), negative = scroll down. */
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
}
