package com.truganic.blesimulator

/**
 * Data class representing a row from the logistics CSV dataset.
 * Matches the CSV columns: Timestamp, Asset_ID, Temperature, Humidity,
 * Inventory_Level, Shipment_Status, etc.
 */
data class LogisticsData(
    val timestamp: String,
    val assetId: String,
    val latitude: String,
    val longitude: String,
    val inventoryLevel: String,
    val shipmentStatus: String,
    val temperature: String,
    val humidity: String,
    val trafficStatus: String,
    val waitingTime: String,
    val userTransactionAmount: String,
    val userPurchaseFrequency: String,
    val logisticsDelayReason: String,
    val assetUtilization: String,
    val demandForecast: String,
    val logisticsDelay: String
) {
    /**
     * Returns the BLE payload string in the same format as the PC simulator:
     * "AssetID,Temperature,Humidity,ShipmentStatus"
     */
    fun toBlePayload(): String {
        return "$assetId,$temperature,$humidity,$shipmentStatus"
    }

    /**
     * Returns a display-friendly summary
     */
    fun toDisplayString(): String {
        return buildString {
            appendLine("Asset: $assetId")
            appendLine("Temp: ${temperature}°C  |  Humidity: ${humidity}%")
            appendLine("Status: $shipmentStatus")
            appendLine("Inventory: $inventoryLevel")
            appendLine("Location: $latitude, $longitude")
            appendLine("Traffic: $trafficStatus")
        }
    }
}
