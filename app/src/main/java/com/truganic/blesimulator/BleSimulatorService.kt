package com.truganic.blesimulator

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.*

/**
 * Foreground service that acts as a BLE Peripheral (GATT Server).
 *
 * Replicates the PC simulator's behavior:
 * - Advertises as "LogisticsSim"
 * - Hosts a GATT service with a single characteristic (read + notify)
 * - Cycles through CSV data rows every 2 seconds
 * - Broadcasts payload: "AssetID,Temp,Humidity,Status"
 *
 * Uses the same UUIDs as the PC (bleno) version for full compatibility.
 */
class BleSimulatorService : Service() {

    companion object {
        private const val TAG = "BleSimService"

        // --- SAME UUIDs as the PC simulator ---
        val SERVICE_UUID: UUID = UUID.fromString("A07498CA-AD5B-474E-940D-16F1FBE7E8CD")
        val CHARACTERISTIC_UUID: UUID = UUID.fromString("51FF12BB-3ED8-46E5-B4F9-D64E2FEC021B")

        // Standard Client Characteristic Configuration Descriptor (CCCD)
        // Required for notifications to work properly
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val UPDATE_INTERVAL_MS = 2000L // 2 seconds, same as PC simulator

        const val NOTIFICATION_CHANNEL_ID = "ble_sim_channel"
        const val NOTIFICATION_ID = 1001

        // Actions for communicating with the Activity
        const val ACTION_STATUS_UPDATE = "com.truganic.blesimulator.STATUS_UPDATE"
        const val ACTION_DATA_UPDATE = "com.truganic.blesimulator.DATA_UPDATE"
        const val EXTRA_STATUS = "status"
        const val EXTRA_DATA = "data"
        const val EXTRA_ROW_INDEX = "row_index"
        const val EXTRA_TOTAL_ROWS = "total_rows"
        const val EXTRA_CONNECTED_DEVICE = "connected_device"
    }

    // BLE components
    private var bluetoothManager: BluetoothManager? = null
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var gattServer: BluetoothGattServer? = null
    private var logisticsCharacteristic: BluetoothGattCharacteristic? = null

    // Data management
    private lateinit var csvDataManager: CsvDataManager
    private var updateHandler: Handler? = null
    private var updateRunnable: Runnable? = null

    // State tracking
    private var isAdvertising = false
    private var isRunning = false
    private val connectedDevices = mutableSetOf<BluetoothDevice>()
    private val subscribedDevices = mutableSetOf<BluetoothDevice>()

    // Binder for Activity communication
    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        fun getService(): BleSimulatorService = this@BleSimulatorService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Service created")

        csvDataManager = CsvDataManager(this)
        csvDataManager.loadData()

        bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager?.adapter

        updateHandler = Handler(Looper.getMainLooper())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "Service starting...")
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Initializing..."))
        startSimulator()
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "Service destroying...")
        stopSimulator()
        super.onDestroy()
    }

    // ─── PUBLIC API FOR ACTIVITY ────────────────────────────────────────

    fun isSimulatorRunning(): Boolean = isRunning
    fun isCurrentlyAdvertising(): Boolean = isAdvertising
    fun getConnectedDeviceCount(): Int = connectedDevices.size
    fun getDataManager(): CsvDataManager = csvDataManager
    fun getSubscribedDeviceCount(): Int = subscribedDevices.size

    // ─── SIMULATOR LIFECYCLE ────────────────────────────────────────────

    @SuppressLint("MissingPermission")
    private fun startSimulator() {
        if (isRunning) return

        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) {
            broadcastStatus("Bluetooth is not available or disabled!")
            Log.e(TAG, "Bluetooth not available")
            return
        }

        advertiser = bluetoothAdapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            broadcastStatus("BLE Advertising not supported on this device!")
            Log.e(TAG, "BLE Advertiser not available")
            return
        }

        // Setup GATT server first, then start advertising
        setupGattServer()
        startAdvertising()

        isRunning = true
        broadcastStatus("Simulator Active")
        Log.i(TAG, "Simulator started successfully")
    }

    @SuppressLint("MissingPermission")
    private fun stopSimulator() {
        isRunning = false

        // Stop periodic updates
        updateRunnable?.let { updateHandler?.removeCallbacks(it) }
        updateRunnable = null

        // Stop advertising
        try {
            advertiser?.stopAdvertising(advertiseCallback)
            isAdvertising = false
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping advertising: ${e.message}")
        }

        // Close GATT server
        try {
            gattServer?.close()
            gattServer = null
        } catch (e: Exception) {
            Log.w(TAG, "Error closing GATT server: ${e.message}")
        }

        connectedDevices.clear()
        subscribedDevices.clear()
        broadcastStatus("Simulator Stopped")
        Log.i(TAG, "Simulator stopped")
    }

    // ─── GATT SERVER SETUP ──────────────────────────────────────────────

    @SuppressLint("MissingPermission")
    private fun setupGattServer() {
        gattServer = bluetoothManager?.openGattServer(this, gattServerCallback)
        if (gattServer == null) {
            Log.e(TAG, "Failed to open GATT server")
            broadcastStatus("Failed to create GATT server!")
            return
        }

        // Create the Logistics Service
        val service = BluetoothGattService(
            SERVICE_UUID,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )

        // Create the Logistics Characteristic (Read + Notify)
        logisticsCharacteristic = BluetoothGattCharacteristic(
            CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or
                    BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )

        // Add CCCD descriptor for notifications
        val cccdDescriptor = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or
                    BluetoothGattDescriptor.PERMISSION_WRITE
        )
        logisticsCharacteristic!!.addDescriptor(cccdDescriptor)

        service.addCharacteristic(logisticsCharacteristic!!)
        gattServer?.addService(service)

        Log.i(TAG, "GATT Server configured with Service: $SERVICE_UUID")
    }

    // ─── BLE ADVERTISING ────────────────────────────────────────────────

    @SuppressLint("MissingPermission")
    private fun startAdvertising() {
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0) // Advertise indefinitely
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()

        // Main advertising packet (31-byte limit):
        //   Flags: 3 bytes + Device Name "LogisticsSim": 14 bytes = 17 bytes (OK)
        // Service UUID goes in scan response to avoid exceeding the limit
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .setIncludeTxPowerLevel(false)
            .build()

        // Scan response packet (separate 31-byte limit):
        //   128-bit UUID: 18 bytes + TX Power: 3 bytes = 21 bytes (OK)
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(true)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        try {
            // Set local name to match PC simulator
            bluetoothAdapter?.name = "LogisticsSim"
            advertiser?.startAdvertising(settings, data, scanResponse, advertiseCallback)
            Log.i(TAG, "BLE Advertising started as 'LogisticsSim'")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start advertising: ${e.message}", e)
            broadcastStatus("Advertising Error: ${e.message}")
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            isAdvertising = true
            Log.i(TAG, "[BLE] Service Active. Waiting for connections...")
            broadcastStatus("Advertising... Waiting for connections")
            updateNotification("Advertising as 'LogisticsSim'")
        }

        override fun onStartFailure(errorCode: Int) {
            isAdvertising = false
            val errorMsg = when (errorCode) {
                ADVERTISE_FAILED_ALREADY_STARTED -> "Already advertising"
                ADVERTISE_FAILED_DATA_TOO_LARGE -> "Data too large"
                ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "Feature unsupported"
                ADVERTISE_FAILED_INTERNAL_ERROR -> "Internal error"
                ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "Too many advertisers"
                else -> "Unknown error ($errorCode)"
            }
            Log.e(TAG, "[BLE] Advertising Error: $errorMsg")
            broadcastStatus("Advertising Failed: $errorMsg")
        }
    }

    // ─── GATT SERVER CALLBACKS ──────────────────────────────────────────

    private val gattServerCallback = object : BluetoothGattServerCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedDevices.add(device)
                    Log.i(TAG, "[BLE] Device connected: ${device.address}")
                    broadcastStatus("Device connected: ${device.address}")
                    updateNotification("Connected: ${device.address}")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connectedDevices.remove(device)
                    subscribedDevices.remove(device)
                    Log.i(TAG, "[BLE] Device disconnected: ${device.address}")

                    if (subscribedDevices.isEmpty()) {
                        stopPeriodicUpdates()
                    }

                    broadcastStatus(if (connectedDevices.isEmpty()) {
                        "Advertising... Waiting for connections"
                    } else {
                        "${connectedDevices.size} device(s) connected"
                    })
                    updateNotification(if (connectedDevices.isEmpty()) {
                        "Advertising as 'LogisticsSim'"
                    } else {
                        "${connectedDevices.size} device(s) connected"
                    })
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == CHARACTERISTIC_UUID) {
                val payload = csvDataManager.getCurrentPayload()
                Log.i(TAG, "[Read] Sending: $payload")
                gattServer?.sendResponse(
                    device, requestId,
                    BluetoothGatt.GATT_SUCCESS,
                    0, payload.toByteArray(Charsets.UTF_8)
                )
                broadcastDataUpdate(payload)
            } else {
                gattServer?.sendResponse(
                    device, requestId,
                    BluetoothGatt.GATT_FAILURE,
                    0, null
                )
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                val value = if (subscribedDevices.contains(device)) {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                } else {
                    BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                }
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                if (Arrays.equals(value, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                    // Client subscribed to notifications
                    subscribedDevices.add(device)
                    Log.i(TAG, "[BLE] Client Subscribed (Notifications ON): ${device.address}")
                    broadcastStatus("Client subscribed: ${device.address}")
                    startPeriodicUpdates()
                } else {
                    // Client unsubscribed
                    subscribedDevices.remove(device)
                    Log.i(TAG, "[BLE] Client Unsubscribed: ${device.address}")
                    broadcastStatus("Client unsubscribed: ${device.address}")
                    if (subscribedDevices.isEmpty()) {
                        stopPeriodicUpdates()
                    }
                }

                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice?, status: Int) {
            Log.d(TAG, "Notification sent to ${device?.address}, status=$status")
        }
    }

    // ─── PERIODIC DATA UPDATES (NOTIFICATION CYCLING) ───────────────────

    private fun startPeriodicUpdates() {
        if (updateRunnable != null) return // Already running

        Log.i(TAG, "Starting periodic updates every ${UPDATE_INTERVAL_MS}ms")

        updateRunnable = object : Runnable {
            @SuppressLint("MissingPermission")
            override fun run() {
                if (!isRunning || subscribedDevices.isEmpty()) {
                    Log.d(TAG, "Stopping periodic updates (no subscribers)")
                    return
                }

                // Advance to next row (same as PC simulator)
                val row = csvDataManager.getNextRow()
                val payload = row?.toBlePayload() ?: "No Data"

                Log.i(TAG, "[Notify] Broadcasting: $payload")

                // Update the characteristic value
                logisticsCharacteristic?.value = payload.toByteArray(Charsets.UTF_8)

                // Notify all subscribed devices
                for (device in subscribedDevices.toSet()) {
                    try {
                        gattServer?.notifyCharacteristicChanged(
                            device,
                            logisticsCharacteristic!!,
                            false
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to notify device ${device.address}: ${e.message}")
                    }
                }

                // Broadcast to UI
                broadcastDataUpdate(payload)

                // Schedule next update
                updateHandler?.postDelayed(this, UPDATE_INTERVAL_MS)
            }
        }

        updateHandler?.postDelayed(updateRunnable!!, UPDATE_INTERVAL_MS)
    }

    private fun stopPeriodicUpdates() {
        updateRunnable?.let { updateHandler?.removeCallbacks(it) }
        updateRunnable = null
        Log.i(TAG, "Periodic updates stopped")
    }

    // ─── BROADCASTS TO UI ───────────────────────────────────────────────

    private fun broadcastStatus(status: String) {
        val intent = Intent(ACTION_STATUS_UPDATE).apply {
            putExtra(EXTRA_STATUS, status)
            putExtra(EXTRA_CONNECTED_DEVICE, connectedDevices.size)
            setPackage(packageName)
        }
        sendBroadcast(intent)
    }

    private fun broadcastDataUpdate(payload: String) {
        val intent = Intent(ACTION_DATA_UPDATE).apply {
            putExtra(EXTRA_DATA, payload)
            putExtra(EXTRA_ROW_INDEX, csvDataManager.currentRowIndex)
            putExtra(EXTRA_TOTAL_ROWS, csvDataManager.totalRows)
            setPackage(packageName)
        }
        sendBroadcast(intent)
    }

    // ─── NOTIFICATION ───────────────────────────────────────────────────

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            "BLE Simulator",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "BLE Sensor Simulator service status"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("BLE Sensor Simulator")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }
}
