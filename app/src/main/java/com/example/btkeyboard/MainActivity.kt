package com.example.btkeyboard

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout

@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity(), HidController.Listener {

    private data class SpeedOption(
        val label: String,
        val minDelayMs: Long,
        val maxDelayMs: Long
    )

    private lateinit var hid: HidController
    private var btAdapter: BluetoothAdapter? = null

    private var statusBanner: TextView? = null
    private var panelDevices: ViewGroup? = null
    private var devicesContainer: LinearLayout? = null
    private var etHumanText: EditText? = null
    private var tvTypingStatus: TextView? = null
    private var btnStartHumanType: MaterialButton? = null
    private var btnPauseTyping: MaterialButton? = null
    private var btnStopTyping: MaterialButton? = null

    private var btnToggleTypos: MaterialButton? = null
    private var btnToggleWords: MaterialButton? = null
    private var btnTogglePauses: MaterialButton? = null
    private var btnToggleFlow: MaterialButton? = null
    private var btnSpeedSetting: MaterialButton? = null
    private var btnTypoRateSetting: MaterialButton? = null
    private var btnWordRateSetting: MaterialButton? = null

    private var lastStatus: HidController.Status = HidController.Status.REGISTERING
    private var lastStatusMessage: String = "Registering HID..."

    private val speedOptions = listOf(
        SpeedOption("12-20 WPM", 500L, 1100L),
        SpeedOption("8-14 WPM", 780L, 1550L),
        SpeedOption("18-26 WPM", 340L, 760L),
        SpeedOption("25-35 WPM", 240L, 520L)
    )
    private val typoRateOptions = listOf(0, 3, 6, 10)
    private val wordRateOptions = listOf(0, 7, 14, 22)

    private var charTyposEnabled = true
    private var wordTyposEnabled = true
    private var humanPausesEnabled = true
    private var realismFlowEnabled = true
    private var speedIndex = 0
    private var typoRateIndex = 1
    private var wordRateIndex = 1

    private val prefs by lazy {
        getSharedPreferences("human_typing_prefs", Context.MODE_PRIVATE)
    }

    private val requestBtPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            hid.start()
        } else {
            Toast.makeText(
                this,
                "Bluetooth permissions are required for HID Keyboard/Mouse",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (btAdapter?.isEnabled == true) {
            ensurePermissionsAndStart()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        loadSavedSettings()

        btAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        statusBanner = findViewById(resources.getIdentifier("statusBanner", "id", packageName))
        statusBanner?.setOnClickListener {
            if (btAdapter?.isEnabled != true) {
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } else if (hid.needsStart || lastStatus == HidController.Status.ERROR) {
                hid.restart()
            } else {
                hid.start()
            }
        }

        hid = HidController(this, this)

        setupTabs()
        setupDevicesPanel()
        setupHumanTyping()

        if (btAdapter != null && btAdapter?.isEnabled != true) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else {
            ensurePermissionsAndStart()
        }
    }

    private fun loadSavedSettings() {
        charTyposEnabled = prefs.getBoolean("char_typos", true)
        wordTyposEnabled = prefs.getBoolean("word_typos", true)
        humanPausesEnabled = prefs.getBoolean("human_pauses", true)
        realismFlowEnabled = prefs.getBoolean("realism_flow", true)
        speedIndex = prefs.getInt("speed_idx", 0).coerceIn(0, speedOptions.lastIndex)
        typoRateIndex = prefs.getInt("typo_rate_idx", 1).coerceIn(0, typoRateOptions.lastIndex)
        wordRateIndex = prefs.getInt("word_rate_idx", 1).coerceIn(0, wordRateOptions.lastIndex)
    }

    private fun saveSettings() {
        prefs.edit()
            .putBoolean("char_typos", charTyposEnabled)
            .putBoolean("word_typos", wordTyposEnabled)
            .putBoolean("human_pauses", humanPausesEnabled)
            .putBoolean("realism_flow", realismFlowEnabled)
            .putInt("speed_idx", speedIndex)
            .putInt("typo_rate_idx", typoRateIndex)
            .putInt("word_rate_idx", wordRateIndex)
            .apply()
    }

    private fun ensurePermissionsAndStart() {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }

        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            hid.start()
        } else {
            requestBtPermissions.launch(missing.toTypedArray())
        }
    }

    private fun setupTabs() {
        val tabs = findViewById<TabLayout?>(resources.getIdentifier("tabs", "id", packageName)) ?: return
        panelDevices = findViewById(resources.getIdentifier("panelDevices", "id", packageName))
        val panelKeyboard = findViewById<View?>(resources.getIdentifier("panelKeyboard", "id", packageName))
        val panelTouchpad = findViewById<View?>(resources.getIdentifier("panelTouchpad", "id", packageName))

        if (tabs.tabCount == 0) {
            tabs.addTab(tabs.newTab().setText("Devices"))
            tabs.addTab(tabs.newTab().setText("Keyboard"))
            tabs.addTab(tabs.newTab().setText("Touchpad"))
        }

        fun showTab(position: Int) {
            panelDevices?.visibility = if (position == 0) View.VISIBLE else View.GONE
            panelKeyboard?.visibility = if (position == 1) View.VISIBLE else View.GONE
            panelTouchpad?.visibility = if (position == 2) View.VISIBLE else View.GONE
            if (position == 0) {
                refreshPairedDevicesList()
            }
        }

        showTab(tabs.selectedTabPosition.coerceAtLeast(0))

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                showTab(tab?.position ?: 0)
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit
            override fun onTabReselected(tab: TabLayout.Tab?) {
                showTab(tab?.position ?: 0)
            }
        })
    }

    private fun setupDevicesPanel() {
        val hostGroup = panelDevices ?: return
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        hostGroup.addView(
            listLayout,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        devicesContainer = listLayout
        refreshPairedDevicesList()
    }

    private fun refreshPairedDevicesList() {
        val container = devicesContainer ?: return
        container.removeAllViews()

        val paired: List<BluetoothDevice> = try {
            btAdapter?.bondedDevices?.toList().orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }

        val infoText = TextView(this).apply {
            text = if (paired.isEmpty()) {
                "No paired Bluetooth devices found. Pair your PC in Bluetooth settings first."
            } else {
                "Tap a paired device to connect/disconnect HID:"
            }
        }
        container.addView(infoText)

        for (device in paired) {
            val state = hid.stateOf(device)
            val stateLabel = when (state) {
                BluetoothProfile.STATE_CONNECTED -> "Connected (Tap to disconnect)"
                BluetoothProfile.STATE_CONNECTING -> "Connecting..."
                BluetoothProfile.STATE_DISCONNECTING -> "Disconnecting..."
                else -> "Disconnected (Tap to connect)"
            }
            val btn = MaterialButton(this).apply {
                text = "${device.displayName()} — $stateLabel"
                setOnClickListener {
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        hid.disconnect(device)
                    } else {
                        hid.connect(device)
                    }
                }
            }
            container.addView(
                btn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * resources.displayMetrics.density).toInt()
                }
            )
        }
    }

    private fun updateToggleButtonUi(btn: MaterialButton?, label: String, enabled: Boolean) {
        btn ?: return
        btn.text = "$label: ${if (enabled) "ON" else "OFF"}"
        btn.alpha = if (enabled) 1.0f else 0.55f
    }

    private fun refreshControlButtonsUi() {
        updateToggleButtonUi(btnToggleTypos, "Typos", charTyposEnabled)
        updateToggleButtonUi(btnToggleWords, "Words", wordTyposEnabled)
        updateToggleButtonUi(btnTogglePauses, "Pauses", humanPausesEnabled)
        updateToggleButtonUi(btnToggleFlow, "Flow", realismFlowEnabled)

        btnSpeedSetting?.text = "Speed: ${speedOptions[speedIndex].label}"
        btnTypoRateSetting?.text = "Typo Rate: ${typoRateOptions[typoRateIndex]}%"
        btnWordRateSetting?.text = "Word Rate: ${wordRateOptions[wordRateIndex]}%"
    }

    private fun setupBehaviorToggleButtons() {
        val targetContainer = findViewById<ViewGroup?>(resources.getIdentifier("panelKeyboard", "id", packageName))
            ?: (btnStartHumanType?.parent as? ViewGroup)
            ?: return

        val pad = (6 * resources.displayMetrics.density).toInt()
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad, 0, pad)
        }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            topMargin = pad
        }
        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            topMargin = pad
        }
        val row4 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            topMargin = pad
        }

        val leftLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = pad
        }
        val rightLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val fullLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        btnToggleTypos = MaterialButton(this).apply {
            setOnClickListener {
                charTyposEnabled = !charTyposEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Typos ${if (charTyposEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleWords = MaterialButton(this).apply {
            setOnClickListener {
                wordTyposEnabled = !wordTyposEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Words ${if (wordTyposEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnTogglePauses = MaterialButton(this).apply {
            setOnClickListener {
                humanPausesEnabled = !humanPausesEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Pauses ${if (humanPausesEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleFlow = MaterialButton(this).apply {
            setOnClickListener {
                realismFlowEnabled = !realismFlowEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Flow ${if (realismFlowEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnSpeedSetting = MaterialButton(this).apply {
            setOnClickListener {
                speedIndex = (speedIndex + 1) % speedOptions.size
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Speed: ${speedOptions[speedIndex].label}", Toast.LENGTH_SHORT).show()
            }
        }

        btnTypoRateSetting = MaterialButton(this).apply {
            setOnClickListener {
                typoRateIndex = (typoRateIndex + 1) % typoRateOptions.size
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Typo rate: ${typoRateOptions[typoRateIndex]}%", Toast.LENGTH_SHORT).show()
            }
        }

        btnWordRateSetting = MaterialButton(this).apply {
            setOnClickListener {
                wordRateIndex = (wordRateIndex + 1) % wordRateOptions.size
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Word typo rate: ${wordRateOptions[wordRateIndex]}%", Toast.LENGTH_SHORT).show()
            }
        }

        row1.addView(btnToggleTypos, leftLp)
        row1.addView(btnToggleWords, rightLp)
        row2.addView(btnTogglePauses, leftLp)
        row2.addView(btnToggleFlow, rightLp)
        row3.addView(btnTypoRateSetting, leftLp)
        row3.addView(btnWordRateSetting, rightLp)
        row4.addView(btnSpeedSetting, fullLp)

        wrapper.addView(row1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        wrapper.addView(row2, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        wrapper.addView(row3, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        wrapper.addView(row4, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        refreshControlButtonsUi()

        targetContainer.addView(
            wrapper,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
    }

    private fun setupHumanTyping() {
        etHumanText = findViewById(resources.getIdentifier("etHumanText", "id", packageName))
        tvTypingStatus = findViewById(resources.getIdentifier("tvTypingStatus", "id", packageName))
        btnStartHumanType = findViewById(resources.getIdentifier("btnStartHumanType", "id", packageName))
        btnPauseTyping = findViewById(resources.getIdentifier("btnPauseTyping", "id", packageName))
        btnStopTyping = findViewById(resources.getIdentifier("btnStopTyping", "id", packageName))

        setupBehaviorToggleButtons()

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

        btnStartHumanType?.setOnClickListener {
            if (!hid.isConnected) {
                Toast.makeText(this, "Connect device first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val textToType = etHumanText?.text?.toString().orEmpty()
            if (textToType.isEmpty()) {
                Toast.makeText(this, "Paste or type text first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val selectedSpeed = speedOptions[speedIndex]
            hid.startHumanTyping(
                text = textToType,
                extraModifiers = 0,
                minDelayMs = selectedSpeed.minDelayMs,
                maxDelayMs = selectedSpeed.maxDelayMs,
                typoChancePercent = typoRateOptions[typoRateIndex],
                wordTypoChancePercent = wordRateOptions[wordRateIndex],
                enableCharTypos = charTyposEnabled,
                enableWordTypos = wordTyposEnabled,
                enableHumanPauses = humanPausesEnabled,
                enableRealismFlow = realismFlowEnabled
            )
        }

        btnPauseTyping?.setOnClickListener {
            hid.pauseOrResumeTyping()
        }

        btnStopTyping?.setOnClickListener {
            hid.stopTyping()
        }
    }

    private fun applyBannerStyle(status: HidController.Status, message: String) {
        lastStatus = status
        lastStatusMessage = message
        statusBanner?.text = message
        val bgColor = when (status) {
            HidController.Status.CONNECTED -> 0xFF1B5E20.toInt()
            HidController.Status.CONNECTING, HidController.Status.REGISTERING -> 0xFF0D47A1.toInt()
            HidController.Status.DISCONNECTED -> 0xFF455A64.toInt()
            HidController.Status.ERROR -> 0xFFB71C1C.toInt()
        }
        statusBanner?.setBackgroundColor(bgColor)
    }

    override fun onStatus(status: HidController.Status, message: String) {
        applyBannerStyle(status, message)
    }

    override fun onDevicesChanged() {
        val paired: Set<BluetoothDevice> = try {
            btAdapter?.bondedDevices ?: emptySet()
        } catch (_: SecurityException) {
            emptySet()
        }
        val connectedDevice = paired.firstOrNull { hid.stateOf(it) == BluetoothProfile.STATE_CONNECTED }
        if (connectedDevice != null) {
            applyBannerStyle(
                HidController.Status.CONNECTED,
                "Connected to ${connectedDevice.displayName()}"
            )
        } else if (lastStatus == HidController.Status.CONNECTED) {
            applyBannerStyle(HidController.Status.DISCONNECTED, "Disconnected")
        }
        refreshPairedDevicesList()
    }

    override fun onDestroy() {
        hid.stopTyping()
        hid.stop()
        super.onDestroy()
    }
}
