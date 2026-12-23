package com.example.chilileafdisease.domain

import android.graphics.Bitmap

/**
 * Model data domain untuk satu catatan riwayat deteksi penyakit daun cabai.
 */
data class HistoryRecord(
    val label: String,
    val confidence: Double,
    val timestamp: Long,
    val photoFileName: String = ""
)

/**
 * Kontrak penyimpanan riwayat deteksi yang diimplementasikan di lapisan `data/`.
 */
interface HistoryStore {
    fun getHistory(): List<HistoryRecord>

    fun saveDetection(
        label: String,
        confidence: Double,
        bitmap: Bitmap,
        timestamp: Long = System.currentTimeMillis()
    ): HistoryRecord

    fun recordDetection(
        label: String,
        confidence: Double,
        photoFileName: String = "",
        timestamp: Long = System.currentTimeMillis()
    ): HistoryRecord

    fun loadPhotoThumbnail(photoFileName: String): Bitmap?

    fun deleteRecord(timestamp: Long, photoFileName: String = ""): Boolean

    fun clearHistory(): Boolean
}
