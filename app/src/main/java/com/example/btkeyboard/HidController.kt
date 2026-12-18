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
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.tabs.TabLayout
import java.util.Random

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
    private var panelKeyboard: View? = null
    private var panelTouchpad: View? = null
    private var devicesContainer: LinearLayout? = null
    private var etHumanText: EditText? = null
    private var tvTypingStatus: TextView? = null
    private var btnStartHumanType: View? = null
    private var btnPauseTyping: View? = null
    private var btnStopTyping: View? = null

    private var btnToggleTypos: Button? = null
    private var btnToggleWords: Button? = null
    private var btnTogglePauses: Button? = null
    private var btnToggleFlow: Button? = null
    private var btnSpeedSetting: Button? = null
    private var btnTypoRateSetting: Button? = null
    private var btnWordRateSetting: Button? = null
    private var btnAutoAdjust: Button? = null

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
    private var autoModeEnabled = false
    private var speedIndex = 0
    private var typoRateIndex = 1
    private var wordRateIndex = 1

    private val autoHandler = Handler(Looper.getMainLooper())
    private var autoAdjustRunnable: Runnable? = null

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
        statusBanner = findViewById(R.id.statusBanner)
        panelDevices = findViewById(R.id.panelDevices)
        panelKeyboard = findViewById(R.id.panelKeyboard)
        panelTouchpad = findViewById(R.id.panelTouchpad)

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

        if (autoModeEnabled) {
            startAutoLoop()
        }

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
        autoModeEnabled = prefs.getBoolean("auto_mode", false)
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
            .putBoolean("auto_mode", autoModeEnabled)
            .putInt("speed_idx", speedIndex)
            .putInt("typo_rate_idx", typoRateIndex)
            .putInt("word_rate_idx", wordRateIndex)
            .apply()
    }

    private fun applyAutoProfile(rng: Random = Random()) {
        when (rng.nextInt(4)) {
            0 -> { // Slow / thinking
                speedIndex = 1 // 8-14 WPM
                typoRateIndex = 1 // 3%
                wordRateIndex = 0 // 0%
                charTyposEnabled = true
                wordTyposEnabled = false
                humanPausesEnabled = true
                realismFlowEnabled = true
            }
            1 -> { // Steady human
                speedIndex = 0 // 12-20 WPM
                typoRateIndex = 1 // 3%
                wordRateIndex = 1 // 7%
                charTyposEnabled = true
                wordTyposEnabled = true
                humanPausesEnabled = true
                realismFlowEnabled = true
            }
            2 -> { // Fast burst
                speedIndex = 3 // 25-35 WPM
                typoRateIndex = 2 // 6%
                wordRateIndex = 2 // 14%
                charTyposEnabled = true
                wordTyposEnabled = true
                humanPausesEnabled = true
                realismFlowEnabled = true
            }
            else -> { // Slight fatigue / drift
                speedIndex = 2 // 18-26 WPM
                typoRateIndex = 1 // 3%
                wordRateIndex = 1 // 7%
                charTyposEnabled = true
                wordTyposEnabled = true
                humanPausesEnabled = true
                realismFlowEnabled = true
            }
        }
        saveSettings()
        refreshControlButtonsUi()
    }

    private fun startAutoLoop() {
        stopAutoLoop()
        val rng = Random()
        autoAdjustRunnable = object : Runnable {
            override fun run() {
                if (!autoModeEnabled) return
                applyAutoProfile(rng)

                if (hid.isTypingRunning() && !hid.isTypingPaused()) {
                    val selectedSpeed = speedOptions[speedIndex]
                    hid.updateAutoSpeedRange(selectedSpeed.minDelayMs, selectedSpeed.maxDelayMs)
                }

                val nextMs = 4500L + rng.nextInt(7500)
                autoHandler.postDelayed(this, nextMs)
            }
        }
        autoHandler.postDelayed(autoAdjustRunnable!!, 5000L)
    }

    private fun stopAutoLoop() {
        autoAdjustRunnable?.let { autoHandler.removeCallbacks(it) }
        autoAdjustRunnable = null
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
        val tabs = findViewById<TabLayout>(R.id.tabs)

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
        if (devicesContainer != null) return
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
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

        for (device in paired) {
            val state = hid.stateOf(device)
            val stateLabel = when (state) {
                BluetoothProfile.STATE_CONNECTED -> "Connected (Tap to disconnect)"
                BluetoothProfile.STATE_CONNECTING -> "Connecting..."
                BluetoothProfile.STATE_DISCONNECTING -> "Disconnecting..."
                else -> "Disconnected (Tap to connect)"
            }
            val btn = Button(this).apply {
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
                    topMargin = (6 * resources.displayMetrics.density).toInt()
                }
            )
        }
    }

    private fun updateToggleButtonUi(btn: Button?, label: String, enabled: Boolean) {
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

        btnAutoAdjust?.text = if (autoModeEnabled) "AUTO: ON (Dynamic)" else "AUTO: OFF"
        btnAutoAdjust?.alpha = if (autoModeEnabled) 1.0f else 0.7f

        val allowManual = !autoModeEnabled
        val manualAlpha = if (allowManual) 1.0f else 0.65f
        listOf(
            btnToggleTypos,
            btnToggleWords,
            btnTogglePauses,
            btnToggleFlow,
            btnSpeedSetting,
            btnTypoRateSetting,
            btnWordRateSetting
        ).forEach { btn ->
            btn?.isEnabled = allowManual
            if (!allowManual) btn?.alpha = manualAlpha
        }
    }

    private fun resolveKeyboardLinearLayout(): LinearLayout? {
        val kbView = panelKeyboard ?: return null
        if (kbView is ScrollView) {
            return kbView.getChildAt(0) as? LinearLayout
        }
        return kbView as? LinearLayout
    }

    private fun setupBehaviorToggleButtons() {
        val targetLinear = resolveKeyboardLinearLayout() ?: return
        if (targetLinear.findViewWithTag<View>("human_controls_wrapper") != null) return

        val pad = (6 * resources.displayMetrics.density).toInt()
        val wrapper = LinearLayout(this).apply {
            tag = "human_controls_wrapper"
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad, 0, pad)
        }

        val rowLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        val topRowLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = pad
        }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row4 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row5 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val leftLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = pad
        }
        val rightLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val fullLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        btnToggleTypos = Button(this).apply {
            setOnClickListener {
                charTyposEnabled = !charTyposEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Typos ${if (charTyposEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleWords = Button(this).apply {
            setOnClickListener {
                wordTyposEnabled = !wordTyposEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Words ${if (wordTyposEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnTogglePauses = Button(this).apply {
            setOnClickListener {
                humanPausesEnabled = !humanPausesEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Pauses ${if (humanPausesEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleFlow = Button(this).apply {
            setOnClickListener {
                realismFlowEnabled = !realismFlowEnabled
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Flow ${if (realismFlowEnabled) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
        }

        btnSpeedSetting = Button(this).apply {
            setOnClickListener {
                speedIndex = (speedIndex + 1) % speedOptions.size
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Speed: ${speedOptions[speedIndex].label}", Toast.LENGTH_SHORT).show()
            }
        }

        btnTypoRateSetting = Button(this).apply {
            setOnClickListener {
                typoRateIndex = (typoRateIndex + 1) % typoRateOptions.size
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Typo rate: ${typoRateOptions[typoRateIndex]}%", Toast.LENGTH_SHORT).show()
            }
        }

        btnWordRateSetting = Button(this).apply {
            setOnClickListener {
                wordRateIndex = (wordRateIndex + 1) % wordRateOptions.size
                saveSettings()
                refreshControlButtonsUi()
                Toast.makeText(this@MainActivity, "Word typo rate: ${wordRateOptions[wordRateIndex]}%", Toast.LENGTH_SHORT).show()
            }
        }

        btnAutoAdjust = Button(this).apply {
            setOnClickListener {
                autoModeEnabled = !autoModeEnabled
                saveSettings()
                if (autoModeEnabled) {
                    applyAutoProfile()
                    startAutoLoop()
                    if (hid.isTypingRunning() && !hid.isTypingPaused()) {
                        val s = speedOptions[speedIndex]
                        hid.updateAutoSpeedRange(s.minDelayMs, s.maxDelayMs)
                    }
                    Toast.makeText(this@MainActivity, "Auto human mode ON", Toast.LENGTH_SHORT).show()
                } else {
                    stopAutoLoop()
                    refreshControlButtonsUi()
                    Toast.makeText(this@MainActivity, "Auto mode OFF (Manual)", Toast.LENGTH_SHORT).show()
                }
            }
        }

        row1.addView(btnToggleTypos, leftLp)
        row1.addView(btnToggleWords, rightLp)
        row2.addView(btnTogglePauses, leftLp)
        row2.addView(btnToggleFlow, rightLp)
        row3.addView(btnTypoRateSetting, leftLp)
        row3.addView(btnWordRateSetting, rightLp)
        row4.addView(btnSpeedSetting, fullLp)
        row5.addView(btnAutoAdjust, fullLp)

        wrapper.addView(row1, rowLp)
        wrapper.addView(row2, topRowLp)
        wrapper.addView(row3, topRowLp)
        wrapper.addView(row4, topRowLp)
        wrapper.addView(row5, topRowLp)

        refreshControlButtonsUi()

        targetLinear.addView(
            wrapper,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    private fun setupHumanTyping() {
        etHumanText = findViewById(R.id.etHumanText)
        tvTypingStatus = findViewById(R.id.tvTypingStatus)
        btnStartHumanType = findViewById(R.id.btnStartHumanType)
        btnPauseTyping = findViewById(R.id.btnPauseTyping)
        btnStopTyping = findViewById(R.id.btnStopTyping)

        setupBehaviorToggleButtons()

        btnStopTyping?.isEnabled = false
        btnPauseTyping?.isEnabled = false

        hid.typingProgressListener = object : HidController.TypingProgressListener {
            override fun onTypingProgress(sent: Int, total: Int, isRunning: Boolean, isPaused: Boolean) {
                val modeTag = if (autoModeEnabled) " [AUTO]" else ""
                val statusText = when {
                    !isRunning -> "Idle ($sent/$total)$modeTag"
                    isPaused -> "Paused ($sent/$total)$modeTag"
                    else -> "Human typing... ($sent/$total)$modeTag"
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
            if (autoModeEnabled) {
                applyAutoProfile()
                startAutoLoop()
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
                enableRealismFlow = realismFlowEnabled,
                enableAutoSpeed = autoModeEnabled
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
        stopAutoLoop()
        hid.stopTyping()
        hid.stop()
        super.onDestroy()
    }
}
