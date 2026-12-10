package com.example.btkeyboard

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout

@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity(), HidController.Listener {

    private lateinit var hid: HidController
    private var btAdapter: BluetoothAdapter? = null

    private var statusBanner: TextView? = null
    private var etHumanText: EditText? = null
    private var tvTypingStatus: TextView? = null
    private var btnStartHumanType: MaterialButton? = null
    private var btnPauseTyping: MaterialButton? = null
    private var btnStopTyping: MaterialButton? = null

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

        btAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        statusBanner = findViewById(resources.getIdentifier("statusBanner", "id", packageName))

        hid = HidController(this, this)

        setupTabs()
        setupHumanTyping()

        if (btAdapter != null && btAdapter?.isEnabled != true) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else {
            ensurePermissionsAndStart()
        }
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
        val panelDevices = findViewById<android.view.View?>(resources.getIdentifier("panelDevices", "id", packageName))
        val panelKeyboard = findViewById<android.view.View?>(resources.getIdentifier("panelKeyboard", "id", packageName))
        val panelTouchpad = findViewById<android.view.View?>(resources.getIdentifier("panelTouchpad", "id", packageName))

        if (tabs.tabCount == 0) {
            tabs.addTab(tabs.newTab().setText("Devices"))
            tabs.addTab(tabs.newTab().setText("Keyboard"))
            tabs.addTab(tabs.newTab().setText("Touchpad"))
        }

        fun showTab(position: Int) {
            panelDevices?.visibility = if (position == 0) android.view.View.VISIBLE else android.view.View.GONE
            panelKeyboard?.visibility = if (position == 1) android.view.View.VISIBLE else android.view.View.GONE
            panelTouchpad?.visibility = if (position == 2) android.view.View.VISIBLE else android.view.View.GONE
        }

        showTab(tabs.selectedTabPosition.coerceAtLeast(0))

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                showTab(tab?.position ?: 0)
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit
            override fun onTabReselected(tab: TabLayout.Tab?) = Unit
        })
    }

    private fun setupHumanTyping() {
        etHumanText = findViewById(resources.getIdentifier("etHumanText", "id", packageName))
        tvTypingStatus = findViewById(resources.getIdentifier("tvTypingStatus", "id", packageName))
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
            hid.startHumanTyping(
                text = textToType,
                extraModifiers = 0,
                minDelayMs = 55L,
                maxDelayMs = 155L,
                typoChancePercent = 3,
                wordTypoChancePercent = 7
            )
        }

        btnPauseTyping?.setOnClickListener {
            hid.pauseOrResumeTyping()
        }

        btnStopTyping?.setOnClickListener {
            hid.stopTyping()
        }
    }

    override fun onStatus(status: HidController.Status, message: String) {
        statusBanner?.text = message
        val bgColor = when (status) {
            HidController.Status.CONNECTED -> 0xFF1B5E20.toInt()
            HidController.Status.CONNECTING, HidController.Status.REGISTERING -> 0xFF0D47A1.toInt()
            HidController.Status.DISCONNECTED -> 0xFF455A64.toInt()
            HidController.Status.ERROR -> 0xFFB71C1C.toInt()
        }
        statusBanner?.setBackgroundColor(bgColor)
    }

    override fun onDevicesChanged() {
        val paired: Set<BluetoothDevice> = try {
            btAdapter?.bondedDevices ?: emptySet()
        } catch (_: SecurityException) {
            emptySet()
        }
        val connectedDevice = paired.firstOrNull { hid.stateOf(it) == BluetoothProfile.STATE_CONNECTED }
        if (connectedDevice != null) {
            statusBanner?.text = "Connected to ${connectedDevice.displayName()}"
        }
    }

    override fun onDestroy() {
        hid.stopTyping()
        hid.stop()
        super.onDestroy()
    }
}
