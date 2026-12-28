package com.example.chilileafdisease.domain

import android.graphics.Bitmap
import kotlinx.coroutines.flow.Flow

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
 * Kontrak penyimpanan riwayat deteksi yang 100% main-safe (`suspend` / `Flow`)
 * dan diimplementasikan oleh repository di lapisan `data/`.
 */
interface HistoryStore {
    fun observeHistory(): Flow<List<HistoryRecord>>

    suspend fun getHistory(): List<HistoryRecord>

    suspend fun saveDetection(
        label: String,
        confidence: Double,
        bitmap: Bitmap,
        timestamp: Long = System.currentTimeMillis()
    ): HistoryRecord

    suspend fun recordDetection(
        label: String,
        confidence: Double,
        photoFileName: String = "",
        timestamp: Long = System.currentTimeMillis()
    ): HistoryRecord

    suspend fun loadPhotoThumbnail(photoFileName: String): Bitmap?

    suspend fun deleteRecord(timestamp: Long, photoFileName: String = ""): Boolean

    suspend fun clearHistory(): Boolean
}
