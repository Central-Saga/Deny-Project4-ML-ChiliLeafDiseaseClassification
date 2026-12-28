package com.example.chilileafdisease.domain

import android.graphics.Bitmap
import android.media.ExifInterface
import kotlinx.coroutines.CancellationException

/**
 * Antarmuka engine klasifikasi penyakit daun cabai yang 100% main-safe (`suspend`)
 * agar lapisan UI/domain sepenuhnya terpisah dari implementasi LiteRT pada paket `ml/`.
 */
interface LeafClassifierEngine : AutoCloseable {
    val confidenceThreshold: Float
        get() = AbstainPolicy.DEFAULT_CONFIDENCE_THRESHOLD

    suspend fun classify(
        bitmap: Bitmap,
        exifOrientation: Int = ExifInterface.ORIENTATION_NORMAL
    ): PredictionResult

    suspend fun classifyOutcome(
        bitmap: Bitmap,
        exifOrientation: Int = ExifInterface.ORIENTATION_NORMAL
    ): ClassificationResult {
        return try {
            val prediction = classify(bitmap, exifOrientation)
            AbstainPolicy.toClassificationResult(prediction, confidenceThreshold)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ClassificationResult.Failure(
                errorCode = e.javaClass.simpleName,
                message = e.message.orEmpty().ifBlank { "Gagal menjalankan klasifikasi model." }
            )
        }
    }
}
