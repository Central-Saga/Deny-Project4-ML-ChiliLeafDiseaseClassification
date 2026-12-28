package com.example.chilileafdisease.domain

/**
 * Tipe hasil klasifikasi penyakit daun cabai berbasis `sealed interface` di paket `domain/`
 * dengan 3 cabang eksplisit (`Confident`, `Uncertain`, `Failure`) agar seluruh jalur konsumsi
 * pada lapisan UI/ViewModel bersifat *exhaustive* dan aman terhadap kondisi abstain/gagal.
 */
sealed interface ClassificationResult {
    data class Confident(
        val prediction: PredictionResult,
        val guidance: String
    ) : ClassificationResult

    data class Uncertain(
        val prediction: PredictionResult,
        val threshold: Float,
        val guidance: String
    ) : ClassificationResult

    data class Failure(
        val errorCode: String,
        val message: String
    ) : ClassificationResult
}
