package com.truganic.blesimulator

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import java.text.SimpleDateFormat
import java.util.*

/**
 * Main Activity for the BLE Sensor Simulator.
 *
 * Provides UI controls to start/stop the simulator and displays
 * real-time status updates including:
 * - BLE advertising status
 * - Connected device info
 * - Current sensor data being broadcast
 * - Event log
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val PERMISSION_REQUEST_CODE = 100
        private const val REQUEST_ENABLE_BT = 101
    }

    // UI Elements
    private lateinit var tvStatus: TextView
    private lateinit var tvConnectionInfo: TextView
    private lateinit var tvPayload: TextView
    private lateinit var tvAssetId: TextView
    private lateinit var tvTemperature: TextView
    private lateinit var tvHumidity: TextView
    private lateinit var tvShipmentStatus: TextView
    private lateinit var tvRowCounter: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvDatasetInfo: TextView
    private lateinit var btnToggle: MaterialButton
    private lateinit var statusDot: android.view.View

    // Service
    private var bleService: BleSimulatorService? = null
    private var isBound = false
    private var isSimulatorRunning = false

    // Log buffer
    private val logBuffer = StringBuilder()
    private val maxLogLines = 50
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    // ─── LIFECYCLE ──────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        loadDatasetInfo()

        btnToggle.setOnClickListener { toggleSimulator() }

        appendLog("App initialized")
        appendLog("Checking permissions...")
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(statusReceiver, IntentFilter().apply {
            addAction(BleSimulatorService.ACTION_STATUS_UPDATE)
            addAction(BleSimulatorService.ACTION_DATA_UPDATE)
        }, Context.RECEIVER_NOT_EXPORTED)

        // Bind to service if running
        Intent(this, BleSimulatorService::class.java).also { intent ->
            bindService(intent, serviceConnection, 0)
        }
    }

    override fun onStop() {
        super.onStop()
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) {}
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
        }
    }

    // ─── UI INITIALIZATION ──────────────────────────────────────────────

    private fun initViews() {
        tvStatus = findViewById(R.id.tvStatus)
        tvConnectionInfo = findViewById(R.id.tvConnectionInfo)
        tvPayload = findViewById(R.id.tvPayload)
        tvAssetId = findViewById(R.id.tvAssetId)
        tvTemperature = findViewById(R.id.tvTemperature)
        tvHumidity = findViewById(R.id.tvHumidity)
        tvShipmentStatus = findViewById(R.id.tvShipmentStatus)
        tvRowCounter = findViewById(R.id.tvRowCounter)
        tvLog = findViewById(R.id.tvLog)
        tvDatasetInfo = findViewById(R.id.tvDatasetInfo)
        btnToggle = findViewById(R.id.btnToggle)
        statusDot = findViewById(R.id.statusDot)
    }

    private fun loadDatasetInfo() {
        val dm = CsvDataManager(this)
        dm.loadData()
        tvDatasetInfo.text = "Dataset: sensor_data.csv (${dm.totalRows} rows)"
        appendLog("Loaded ${dm.totalRows} data rows from CSV")
    }

    // ─── PERMISSIONS ────────────────────────────────────────────────────

    private fun checkAndRequestPermissions(): Boolean {
        val requiredPermissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE)
                != PackageManager.PERMISSION_GRANTED) {
                requiredPermissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
                requiredPermissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        } else {
            // Android 11 and below
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
                requiredPermissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        // Android 13+ notification permission
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                requiredPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (requiredPermissions.isNotEmpty()) {
            appendLog("Requesting ${requiredPermissions.size} permission(s)...")
            ActivityCompat.requestPermissions(
                this,
                requiredPermissions.toTypedArray(),
                PERMISSION_REQUEST_CODE
            )
            return false
        }

        return true
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == PERMISSION_REQUEST_CODE) {
            val allGranted = grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (allGranted) {
                appendLog("All permissions granted ✓")
                startSimulatorService()
            } else {
                appendLog("⚠ Some permissions denied — BLE may not work")
                Toast.makeText(this,
                    "BLE permissions required for the simulator to work",
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    // ─── SIMULATOR CONTROL ──────────────────────────────────────────────

    private fun toggleSimulator() {
        if (isSimulatorRunning) {
            stopSimulatorService()
        } else {
            // Check Bluetooth is enabled
            val btManager = getSystemService(BluetoothManager::class.java)
            val btAdapter = btManager?.adapter
            if (btAdapter == null) {
                appendLog("✗ No Bluetooth adapter found!")
                Toast.makeText(this, "No Bluetooth adapter found", Toast.LENGTH_SHORT).show()
                return
            }
            if (!btAdapter.isEnabled) {
                appendLog("Bluetooth is off — requesting enable...")
                @SuppressLint("MissingPermission")
                val enableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                startActivityForResult(enableIntent, REQUEST_ENABLE_BT)
                return
            }

            // Check BLE Peripheral support
            if (btAdapter.bluetoothLeAdvertiser == null) {
                appendLog("✗ BLE Peripheral mode not supported!")
                Toast.makeText(this,
                    "This device doesn't support BLE Peripheral mode",
                    Toast.LENGTH_LONG).show()
                return
            }

            if (checkAndRequestPermissions()) {
                startSimulatorService()
            }
        }
    }

    @Deprecated("Use ActivityResultLauncher")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_ENABLE_BT) {
            if (resultCode == RESULT_OK) {
                appendLog("Bluetooth enabled ✓")
                if (checkAndRequestPermissions()) {
                    startSimulatorService()
                }
            } else {
                appendLog("✗ Bluetooth not enabled by user")
            }
        }
    }

    private fun startSimulatorService() {
        appendLog("Starting BLE Simulator Service...")
        val intent = Intent(this, BleSimulatorService::class.java)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        isSimulatorRunning = true
        updateToggleButton(true)
    }

    private fun stopSimulatorService() {
        appendLog("Stopping simulator...")
        val intent = Intent(this, BleSimulatorService::class.java)
        stopService(intent)
        isSimulatorRunning = false
        updateToggleButton(false)
        resetDataDisplay()
    }

    // ─── SERVICE CONNECTION ─────────────────────────────────────────────

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as BleSimulatorService.LocalBinder
            bleService = binder.getService()
            isBound = true
            isSimulatorRunning = bleService?.isSimulatorRunning() ?: false
            updateToggleButton(isSimulatorRunning)
            Log.d(TAG, "Bound to BLE service")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bleService = null
            isBound = false
            Log.d(TAG, "Unbound from BLE service")
        }
    }

    // ─── BROADCAST RECEIVER ─────────────────────────────────────────────

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BleSimulatorService.ACTION_STATUS_UPDATE -> {
                    val status = intent.getStringExtra(BleSimulatorService.EXTRA_STATUS) ?: ""
                    val connectedCount = intent.getIntExtra(BleSimulatorService.EXTRA_CONNECTED_DEVICE, 0)

                    runOnUiThread {
                        tvStatus.text = status
                        tvConnectionInfo.text = if (connectedCount > 0) {
                            "$connectedCount device(s) connected"
                        } else {
                            "No connections"
                        }

                        // Update status dot
                        val isActive = status.contains("Active") ||
                                status.contains("Advertising") ||
                                status.contains("connected") ||
                                status.contains("subscribed")
                        statusDot.setBackgroundResource(
                            if (isActive) R.drawable.status_dot_active
                            else R.drawable.status_dot_inactive
                        )

                        appendLog(status)
                    }
                }

                BleSimulatorService.ACTION_DATA_UPDATE -> {
                    val payload = intent.getStringExtra(BleSimulatorService.EXTRA_DATA) ?: ""
                    val rowIndex = intent.getIntExtra(BleSimulatorService.EXTRA_ROW_INDEX, 0)
                    val totalRows = intent.getIntExtra(BleSimulatorService.EXTRA_TOTAL_ROWS, 0)

                    runOnUiThread {
                        updateDataDisplay(payload, rowIndex, totalRows)
                    }
                }
            }
        }
    }

    // ─── UI UPDATES ─────────────────────────────────────────────────────

    private fun updateDataDisplay(payload: String, rowIndex: Int, totalRows: Int) {
        tvPayload.text = payload
        tvRowCounter.text = "Row: ${rowIndex + 1}/$totalRows"

        // Parse the payload: "AssetID,Temp,Humidity,Status"
        val parts = payload.split(",")
        if (parts.size >= 4) {
            tvAssetId.text = parts[0]
            tvTemperature.text = "${parts[1]}°C"
            tvHumidity.text = "${parts[2]}%"
            tvShipmentStatus.text = parts[3]

            // Color-code shipment status
            tvShipmentStatus.setTextColor(ContextCompat.getColor(this, when (parts[3].trim()) {
                "Delayed" -> R.color.accent_red
                "In Transit" -> R.color.accent_orange
                "Delivered" -> R.color.accent_green
                else -> R.color.text_primary
            }))
        }
    }

    private fun resetDataDisplay() {
        tvPayload.text = "--"
        tvAssetId.text = "--"
        tvTemperature.text = "--°C"
        tvHumidity.text = "--%"
        tvShipmentStatus.text = "--"
        tvRowCounter.text = "Row: 0/0"
        tvStatus.text = "Stopped"
        tvConnectionInfo.text = "No connections"
        statusDot.setBackgroundResource(R.drawable.status_dot_inactive)
    }

    private fun updateToggleButton(running: Boolean) {
        if (running) {
            btnToggle.text = "⏹  STOP SIMULATOR"
            btnToggle.setBackgroundColor(ContextCompat.getColor(this, R.color.accent_red))
        } else {
            btnToggle.text = "▶  START SIMULATOR"
            btnToggle.setBackgroundColor(ContextCompat.getColor(this, R.color.accent_green))
        }
    }

    // ─── LOG ────────────────────────────────────────────────────────────

    private fun appendLog(message: String) {
        val timestamp = timeFormat.format(Date())
        val logLine = "[$timestamp] $message"
        Log.d(TAG, logLine)

        logBuffer.appendLine(logLine)

        // Trim old lines
        val lines = logBuffer.lines()
        if (lines.size > maxLogLines) {
            logBuffer.clear()
            logBuffer.append(lines.takeLast(maxLogLines).joinToString("\n"))
        }

        runOnUiThread {
            tvLog.text = logBuffer.toString()
            // Auto-scroll
            val scrollView = tvLog.parent as? android.widget.ScrollView
            scrollView?.post { scrollView.fullScroll(android.widget.ScrollView.FOCUS_DOWN) }
        }
    }
}
