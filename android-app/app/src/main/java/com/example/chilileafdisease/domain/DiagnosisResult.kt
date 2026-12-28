package com.example.chilileafdisease.domain

/**
 * Hasil klasifikasi penyakit daun cabai tingkat domain.
 */
data class PredictionResult(
    val label: String,
    val confidence: Float,
    val scores: Map<String, Float>
)

/**
 * Kebijakan abstain selaras dengan `ml-contract/model_manifest.json` (`confidence_threshold = 0.70`).
 */
object AbstainPolicy {
    const val DEFAULT_CONFIDENCE_THRESHOLD: Float = 0.70f
    const val UNCERTAIN_LABEL: String = "UNCERTAIN"
    const val POLICY_VERSION: String = "1.0.0"

    data class Decision(
        val effectiveLabel: String,
        val rawTopLabel: String,
        val confidence: Float,
        val isAbstained: Boolean,
        val userGuidance: String
    )

    fun evaluate(
        prediction: PredictionResult,
        threshold: Float = DEFAULT_CONFIDENCE_THRESHOLD
    ): Decision {
        require(prediction.confidence.isFinite()) {
            "Confidence harus bernilai finite."
        }
        val abstained = prediction.confidence < threshold
        return if (abstained) {
            Decision(
                effectiveLabel = UNCERTAIN_LABEL,
                rawTopLabel = prediction.label,
                confidence = prediction.confidence,
                isAbstained = true,
                userGuidance = "Hasil belum cukup yakin. Ulangi pemotretan daun cabai tunggal dengan fokus tajam dan pencahayaan cukup, jangan langsung menyemprot pestisida, dan konsultasikan ke penyuluh pertanian."
            )
        } else {
            Decision(
                effectiveLabel = prediction.label,
                rawTopLabel = prediction.label,
                confidence = prediction.confidence,
                isAbstained = false,
                userGuidance = TreatmentAdvisor.getShortAdvice(prediction.label)
            )
        }
    }

    fun toClassificationResult(
        prediction: PredictionResult,
        threshold: Float = DEFAULT_CONFIDENCE_THRESHOLD
    ): ClassificationResult {
        if (!prediction.confidence.isFinite()) {
            return ClassificationResult.Failure(
                errorCode = "INVALID_CONFIDENCE",
                message = "Confidence hasil inferensi tidak valid."
            )
        }
        val decision = evaluate(prediction, threshold)
        return if (decision.isAbstained) {
            ClassificationResult.Uncertain(
                prediction = prediction,
                threshold = threshold,
                guidance = decision.userGuidance
            )
        } else {
            ClassificationResult.Confident(
                prediction = prediction,
                guidance = decision.userGuidance
            )
        }
    }
}
