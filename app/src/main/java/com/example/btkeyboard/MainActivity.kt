package com.example.btkeyboard

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import java.io.BufferedReader
import java.io.InputStreamReader

class MainActivity : AppCompatActivity(), HidController.Listener {

    private lateinit var hid: HidController
    private lateinit var banner: TextView
    private lateinit var emptyText: TextView
    private lateinit var devicesAdapter: DeviceAdapter
    private lateinit var keyInput: KeyCaptureEditText
    private lateinit var panels: List<View>

    private var tvSelectedFile: TextView? = null
    private var tvTypingStatus: TextView? = null
    private var btnPickFile: View? = null
    private var btnStartHumanType: View? = null
    private var btnPauseTyping: View? = null
    private var btnStopTyping: View? = null

    private var selectedFileText: String = ""
    private var selectedFileName: String = ""

    private val mods = ModifierState()
    private val modButtons = LinkedHashMap<Int, MaterialButton>()
    private val modLabels = mapOf(
        HidMod.CTRL to "Ctrl", HidMod.SHIFT to "Shift", HidMod.ALT to "Alt", HidMod.GUI to "Win"
    )

    private var askedPermissions = false
    private var askedEnableBt = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            startHidIfPossible(allowEnablePrompt = true)
        }
    private val enableBtLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            startHidIfPossible(allowEnablePrompt = false)
        }
    private val discoverableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            try {
                val content = contentResolver.openInputStream(uri)?.use { input ->
                    BufferedReader(InputStreamReader(input)).readText()
                }.orEmpty()
                if (content.isBlank()) {
                    Toast.makeText(this, "Selected file is empty", Toast.LENGTH_SHORT).show()
                    return@registerForActivityResult
                }
                selectedFileText = content
                selectedFileName = uri.lastPathSegment ?: "text_file.txt"
                tvSelectedFile?.text = "File: $selectedFileName (${selectedFileText.length} chars)"
                Toast.makeText(this, "Loaded: $selectedFileName", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Cannot read file: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_ON -> startHidIfPossible(allowEnablePrompt = false)
                        BluetoothAdapter.STATE_OFF -> { hid.restart(); refreshDevices() }
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> refreshDevices()
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        hid = HidController(this, this)
        banner = findViewById(R.id.statusBanner)
        banner.setOnClickListener { onBannerClick() }

        panels = listOf(
            findViewById(R.id.panelDevices),
            findViewById(R.id.panelKeyboard),
            findViewById(R.id.panelTouchpad)
        )

        keyInput = findViewById(R.id.keyInput)

        setupTabs()
        setupDevices()
        setupKeyboard()
        setupHumanTyping()
        setupTouchpad()

        ContextCompat.registerReceiver(
            this, systemReceiver,
            IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        if (Permissions.missing(this).isNotEmpty()) requestPermissions()
        else startHidIfPossible(allowEnablePrompt = true)
    }

    override fun onResume() {
        super.onResume()
        if (Permissions.hasCore(this) && hid.needsStart) startHidIfPossible(allowEnablePrompt = false)
        refreshDevices()
    }

    override fun onDestroy() {
        hid.stopTyping()
        try { unregisterReceiver(systemReceiver) } catch (e: IllegalArgumentException) { /* ignore */ }
        hid.stop()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ permissions / startup

    private fun requestPermissions() {
        val missing = Permissions.missing(this)
        if (missing.isEmpty()) { startHidIfPossible(allowEnablePrompt = true); return }
        val permanentlyDenied = askedPermissions && missing.none { shouldShowRequestPermissionRationale(it) }
        if (permanentlyDenied) {
            Toast.makeText(this, "Enable Nearby devices / Bluetooth permission in App settings", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            )
            return
        }
        askedPermissions = true
        permissionLauncher.launch(missing.toTypedArray())
    }

    private fun startHidIfPossible(allowEnablePrompt: Boolean) {
        if (!Permissions.hasCore(this)) {
            onStatus(HidController.Status.ERROR, "Bluetooth permission required. Tap here to grant it.")
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            onStatus(HidController.Status.ERROR, "This device has no Bluetooth adapter.")
            return
        }
        if (!adapter.isEnabled) {
            onStatus(HidController.Status.ERROR, "Bluetooth is turned off. Turn it on, then tap here to retry.")
            if (allowEnablePrompt && !askedEnableBt) {
                askedEnableBt = true
                try {
                    enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                } catch (e: Exception) { /* user can enable manually */ }
            }
            return
        }
        hid.start()
        refreshDevices()
    }

    private fun onBannerClick() {
        when {
            !Permissions.hasCore(this) -> requestPermissions()
            hid.isConnected -> { /* nothing */ }
            else -> { hid.restart(); refreshDevices() }
        }
    }

    // ------------------------------------------------------------------ HidController.Listener

    override fun onStatus(status: HidController.Status, message: String) {
        banner.text = message
        val color = when (status) {
            HidController.Status.CONNECTED -> R.color.status_green
            HidController.Status.CONNECTING, HidController.Status.REGISTERING -> R.color.status_orange
            HidController.Status.ERROR -> R.color.status_red
            HidController.Status.DISCONNECTED -> R.color.status_grey
        }
        banner.setBackgroundColor(ContextCompat.getColor(this, color))
    }

    override fun onDevicesChanged() {
        if (::devicesAdapter.isInitialized) devicesAdapter.refreshStates()
    }

    // ------------------------------------------------------------------ tabs

    private fun setupTabs() {
        val tabs = findViewById<TabLayout>(R.id.tabs)
        tabs.addTab(tabs.newTab().setText("Devices"))
        tabs.addTab(tabs.newTab().setText("Keyboard"))
        tabs.addTab(tabs.newTab().setText("Touchpad"))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = showPanel(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        showPanel(0)
    }

    private fun showPanel(index: Int) {
        panels.forEachIndexed { i, p -> p.visibility = if (i == index) View.VISIBLE else View.GONE }
        if (!::keyInput.isInitialized) return
        val imm = getSystemService(InputMethodManager::class.java)
        if (index == 1) {
            keyInput.requestFocus()
            keyInput.post { imm?.showSoftInput(keyInput, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            keyInput.windowToken?.let { token ->
                imm?.hideSoftInputFromWindow(token, 0)
            }
        }
    }

    // ------------------------------------------------------------------ devices

    private fun setupDevices() {
        emptyText = findViewById(R.id.emptyText)
        val list = findViewById<RecyclerView>(R.id.deviceList)
        list.layoutManager = LinearLayoutManager(this)
        devicesAdapter = DeviceAdapter(
            stateOf = { hid.stateOf(it) },
            onClick = { toggleConnection(it) }
        )
        list.adapter = devicesAdapter

        findViewById<View>(R.id.btnPair).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "Cannot open Bluetooth settings", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btnDiscoverable).setOnClickListener { makeDiscoverable() }
    }

    private fun toggleConnection(device: BluetoothDevice) {
        when (hid.stateOf(device)) {
            BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING -> hid.disconnect(device)
            BluetoothProfile.STATE_DISCONNECTING -> { /* wait */ }
            else -> hid.connect(device)
        }
    }

    private fun makeDiscoverable() {
        if (!Permissions.hasAdvertise(this)) { requestPermissions(); return }
        try {
            discoverableLauncher.launch(
                Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
            )
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot make device discoverable", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshDevices() {
        val bonded: List<BluetoothDevice> =
            if (!Permissions.hasCore(this)) emptyList()
            else try {
                getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices?.toList().orEmpty()
            } catch (e: SecurityException) {
                emptyList()
            }
        val sorted = bonded.sortedWith(
            compareByDescending<BluetoothDevice> {
                it.bluetoothClass?.majorDeviceClass == android.bluetooth.BluetoothClass.Device.Major.COMPUTER
            }.thenBy { it.displayName().lowercase() }
        )
        devicesAdapter.submit(sorted)
        emptyText.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ keyboard

    private fun setupKeyboard() {
        keyInput = findViewById(R.id.keyInput)
        keyInput.listener = object : KeyCaptureEditText.Listener {
            override fun onText(text: String) {
                hid.typeText(text, mods.current())
                afterKeyUse()
            }

            override fun onBackspace(count: Int) {
                val m = mods.current()
                repeat(count) { hid.pressKey(m, HidKeys.BACKSPACE) }
                afterKeyUse()
            }

            override fun onKeyCode(androidKeyCode: Int) {
                AsciiToHid.fromAndroidKeyCode(androidKeyCode)?.let {
                    hid.pressKey(mods.current(), it)
                    afterKeyUse()
                }
            }
        }

        // Modifier toggles
        val ids = mapOf(
            HidMod.CTRL to R.id.btnCtrl, HidMod.SHIFT to R.id.btnShift,
            HidMod.ALT to R.id.btnAlt, HidMod.GUI to R.id.btnWin
        )
        for ((bit, id) in ids) {
            val b = findViewById<MaterialButton>(id)
            modButtons[bit] = b
            b.setOnClickListener { mods.tap(bit); updateModUi() }
            b.setOnLongClickListener { mods.lock(bit); updateModUi(); true }
        }
        updateModUi()

        // Special keys
        val row = findViewById<LinearLayout>(R.id.specialKeys)
        val keys = listOf(
            "Esc" to HidKeys.ESCAPE, "Tab" to HidKeys.TAB, "Backspace" to HidKeys.BACKSPACE,
            "Enter" to HidKeys.ENTER, "Delete" to HidKeys.DELETE,
            "Up" to HidKeys.UP, "Down" to HidKeys.DOWN, "Left" to HidKeys.LEFT, "Right" to HidKeys.RIGHT,
            "Home" to HidKeys.HOME, "End" to HidKeys.END, "PgUp" to HidKeys.PAGE_UP, "PgDn" to HidKeys.PAGE_DOWN
        )
        for ((label, usage) in keys) {
            val b = makeKeyButton(label)
            b.setOnTouchListener(RepeatTouchListener {
                hid.pressKey(mods.current(), usage)
                afterKeyUse()
            })
            row.addView(b)
        }
        // Start menu = Win key tapped alone
        val start = makeKeyButton("Start")
        start.setOnClickListener { hid.tapModifier(HidMod.GUI) }
        row.addView(start)
    }

    private fun setupHumanTyping() {
        tvSelectedFile = findViewById(resources.getIdentifier("tvSelectedFile", "id", packageName))
        tvTypingStatus = findViewById(resources.getIdentifier("tvTypingStatus", "id", packageName))
        btnPickFile = findViewById(resources.getIdentifier("btnPickFile", "id", packageName))
        btnStartHumanType = findViewById(resources.getIdentifier("btnStartHumanType", "id", packageName))
        btnPauseTyping = findViewById(resources.getIdentifier("btnPauseTyping", "id", packageName))
        btnStopTyping = findViewById(resources.getIdentifier("btnStopTyping", "id", packageName))

        btnStopTyping?.isEnabled = false
        btnPauseTyping?.isEnabled = false

        hid.typingProgressListener = object : HidController.TypingProgressListener {
            override fun onTypingProgress(sent: Int, total: Int, isRunning: Boolean, isPaused: Boolean) {
                val statusText = when {
                    !isRunning -> "Idle ($sent/$total)"
                    isPaused -> "Paused ($sent/$total)"
                    else -> "Human typing... ($sent/$total)"
                }
                tvTypingStatus?.text = statusText
                btnStopTyping?.isEnabled = isRunning
                btnPauseTyping?.isEnabled = isRunning
            }

            override fun onTypingFinished(stoppedByUser: Boolean) {
                Toast.makeText(
                    this@MainActivity,
                    if (stoppedByUser) "Typing stopped" else "Typing finished",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        btnPickFile?.setOnClickListener {
            filePickerLauncher.launch("text/*")
        }

        btnStartHumanType?.setOnClickListener {
            if (!hid.isConnected) {
                Toast.makeText(this, "Connect device first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val textToType = if (selectedFileText.isNotEmpty()) {
                selectedFileText
            } else {
                keyInput.text?.toString().orEmpty()
            }
            if (textToType.isEmpty()) {
                Toast.makeText(this, "Pick a text file or type text first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            hid.startHumanTyping(
                text = textToType,
                extraModifiers = mods.current(),
                minDelayMs = 55L,
                maxDelayMs = 155L,
                typoChancePercent = 3
            )
        }

        btnPauseTyping?.setOnClickListener {
            hid.pauseOrResumeTyping()
        }

        btnStopTyping?.setOnClickListener {
            hid.stopTyping()
        }
    }

    private fun makeKeyButton(label: String): MaterialButton {
        val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        b.text = label
        b.setAllCaps(false)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52))
        lp.marginEnd = dp(6)
        b.layoutParams = lp
        return b
    }

    private fun afterKeyUse() {
        if (mods.consumeOnce()) updateModUi()
    }

    private fun updateModUi() {
        for ((bit, btn) in modButtons) {
            val st = mods.state(bit)
            val colorRes = when (st) {
                ModifierState.ONCE -> R.color.mod_once
                ModifierState.LOCKED -> R.color.mod_lock
                else -> R.color.mod_off
            }
            btn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
            btn.setTextColor(0xFFFFFFFF.toInt())
            btn.text = (modLabels[bit] ?: "") + if (st == ModifierState.LOCKED) " 🔒" else ""
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------ touchpad

    private fun setupTouchpad() {
        val pad = findViewById<TouchpadView>(R.id.touchpad)
        pad.listener = object : TouchpadView.Listener {
            override fun onMove(dx: Int, dy: Int) = hid.mouseMove(dx, dy)
            override fun onScroll(ticks: Int) = hid.mouseScroll(ticks)
            override fun onTap() = hid.mouseClick(HidController.BUTTON_LEFT)
            override fun onTwoFingerTap() = hid.mouseClick(HidController.BUTTON_RIGHT)
        }
        bindMouseButton(R.id.btnLeft, HidController.BUTTON_LEFT)
        bindMouseButton(R.id.btnRight, HidController.BUTTON_RIGHT)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindMouseButton(id: Int, mask: Int) {
        findViewById<View>(id).setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    hid.mouseButtonDown(mask)
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    hid.mouseButtonUp(mask)
                    v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    hid.mouseButtonUp(mask)
                }
            }
            true
        }
    }
}
