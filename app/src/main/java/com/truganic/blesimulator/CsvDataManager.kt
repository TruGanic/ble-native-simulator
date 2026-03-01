package com.truganic.blesimulator

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Manages loading and cycling through sensor data from the bundled CSV file.
 * Mirrors the PC simulator's CSV loading and row-cycling logic.
 */
class CsvDataManager(private val context: Context) {

    companion object {
        private const val TAG = "CsvDataManager"
        private const val CSV_FILE = "sensor_data.csv"
    }

    private val dataRows = mutableListOf<LogisticsData>()
    private var currentIndex = 0

    val totalRows: Int get() = dataRows.size
    val currentRowIndex: Int get() = currentIndex

    /**
     * Load the CSV file from assets. Call this once at startup.
     */
    fun loadData(): Boolean {
        return try {
            val inputStream = context.assets.open(CSV_FILE)
            val reader = BufferedReader(InputStreamReader(inputStream))

            // Read and parse header
            val headerLine = reader.readLine() ?: return false
            val headers = headerLine.split(",").map { it.trim() }
            Log.d(TAG, "CSV Headers: $headers")

            // Read data rows
            var line = reader.readLine()
            while (line != null) {
                if (line.isNotBlank()) {
                    val row = parseCsvRow(line)
                    if (row != null) {
                        dataRows.add(row)
                    }
                }
                line = reader.readLine()
            }
            reader.close()

            Log.i(TAG, "Successfully loaded ${dataRows.size} rows from $CSV_FILE")
            if (dataRows.isNotEmpty()) {
                Log.d(TAG, "Sample Row: ${dataRows[0]}")
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error loading CSV: ${e.message}", e)
            false
        }
    }

    /**
     * Parse a single CSV row into a LogisticsData object.
     * CSV format: Timestamp,Asset_ID,Latitude,Longitude,Inventory_Level,
     * Shipment_Status,Temperature,Humidity,Traffic_Status,Waiting_Time,
     * User_Transaction_Amount,User_Purchase_Frequency,Logistics_Delay_Reason,
     * Asset_Utilization,Demand_Forecast,Logistics_Delay
     */
    private fun parseCsvRow(line: String): LogisticsData? {
        val cols = line.split(",").map { it.trim() }
        if (cols.size < 16) {
            Log.w(TAG, "Skipping malformed row (${cols.size} columns): $line")
            return null
        }
        return LogisticsData(
            timestamp = cols[0],
            assetId = cols[1],
            latitude = cols[2],
            longitude = cols[3],
            inventoryLevel = cols[4],
            shipmentStatus = cols[5],
            temperature = cols[6],
            humidity = cols[7],
            trafficStatus = cols[8],
            waitingTime = cols[9],
            userTransactionAmount = cols[10],
            userPurchaseFrequency = cols[11],
            logisticsDelayReason = cols[12],
            logisticsDelay = cols[13],
            assetUtilization = cols[14],
            demandForecast = cols[15]
        )
    }

    /**
     * Get the current row data without advancing.
     */
    fun getCurrentRow(): LogisticsData? {
        if (dataRows.isEmpty()) return null
        return dataRows[currentIndex]
    }

    /**
     * Advance to the next row and return it (circular).
     * This mirrors the PC simulator's cycling behavior.
     */
    fun getNextRow(): LogisticsData? {
        if (dataRows.isEmpty()) return null
        currentIndex = (currentIndex + 1) % dataRows.size
        return dataRows[currentIndex]
    }

    /**
     * Reset the index to the beginning.
     */
    fun reset() {
        currentIndex = 0
    }

    /**
     * Get the BLE payload for the current row.
     * Format: "AssetID,Temperature,Humidity,ShipmentStatus"
     */
    fun getCurrentPayload(): String {
        val row = getCurrentRow() ?: return "No Data"
        return row.toBlePayload()
    }
}
