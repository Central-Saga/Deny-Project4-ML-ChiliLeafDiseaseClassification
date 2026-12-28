package com.example.chilileafdisease.domain

import android.graphics.Bitmap
import android.media.ExifInterface

/**
 * Antarmuka engine klasifikasi penyakit daun cabai yang 100% main-safe (`suspend`)
 * agar lapisan UI/domain sepenuhnya terpisah dari implementasi LiteRT pada paket `ml/`.
 */
interface LeafClassifierEngine : AutoCloseable {
    suspend fun classify(
        bitmap: Bitmap,
        exifOrientation: Int = ExifInterface.ORIENTATION_NORMAL
    ): PredictionResult
}
