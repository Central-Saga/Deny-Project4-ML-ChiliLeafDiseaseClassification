package com.example.chilileafdisease

import com.example.chilileafdisease.audit.AuditRepoFiles
import com.example.chilileafdisease.data.BoundedBitmapDecoder
import com.example.chilileafdisease.data.ImageInputValidator
import com.example.chilileafdisease.domain.AbstainPolicy
import com.example.chilileafdisease.domain.ClassificationResult
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.ml.ChiliLeafClassifier
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Verifikasi perilaku Issue #42:
 * - `AND-02.06`: `ClassificationResult` sealed di `domain/` (>= 3 cabang) + pemetaan `AbstainPolicy`.
 * - `DEV-03.03` & `AND-20.03`: Parsing metadata tensor & ambang confidence dari `model_manifest.json`,
 *   alokasi buffer dinamis dari `inputShape`, dan `close()` idempoten.
 * - `IMG-03.02`: Bounded decode menolak payload melebihi batas ukuran atau format tidak valid
 *   sebelum decode penuh.
 */
class MlAdapterAndSafeDecodeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun classificationResult_isSealedWithThreeBranchesAndMapsPolicyOutcomes() {
        val confidentPred = PredictionResult(
            label = "Fresh Leaf",
            confidence = 0.92f,
            scores = mapOf("Fresh Leaf" to 0.92f)
        )
        val uncertainPred = PredictionResult(
            label = "Anthracnose",
            confidence = 0.55f,
            scores = mapOf("Anthracnose" to 0.55f)
        )
        val nanPred = PredictionResult(
            label = "Anthracnose",
            confidence = Float.NaN,
            scores = mapOf("Anthracnose" to Float.NaN)
        )

        val confident = AbstainPolicy.toClassificationResult(confidentPred, threshold = 0.70f)
        val uncertain = AbstainPolicy.toClassificationResult(uncertainPred, threshold = 0.70f)
        val failure = AbstainPolicy.toClassificationResult(nanPred, threshold = 0.70f)

        assertTrue(confident is ClassificationResult.Confident)
        assertTrue(uncertain is ClassificationResult.Uncertain)
        assertTrue(failure is ClassificationResult.Failure)
        assertEquals(0.70f, (uncertain as ClassificationResult.Uncertain).threshold, 1e-6f)
        assertEquals("INVALID_CONFIDENCE", (failure as ClassificationResult.Failure).errorCode)
    }

    @Test
    fun classifierMetadata_parsesRealManifestDerivesDynamicBufferSizeAndClosesIdempotently() {
        val manifestText = AuditRepoFiles.repoFile("ml-contract/model_manifest.json").readText()
        val normText = AuditRepoFiles.repoFile("ml-contract/normalization.json").readText()

        val metadata = ChiliLeafClassifier.parseContractMetadata(
            manifestJson = manifestText,
            normalizationJson = normText,
            labelCount = 4
        )
        assertArrayEquals(intArrayOf(1, 224, 224, 3), metadata.inputShape)
        assertEquals(150528, metadata.inputElementCount)
        assertEquals(4, metadata.outputClassCount)
        assertEquals(0.70f, metadata.confidenceThreshold, 1e-6f)

        val customShape = intArrayOf(1, 4, 6, 3)
        val customPixels = IntArray(24) { 0x00112233 }
        val tensor = ChiliLeafClassifier.allocateInputTensor(customPixels, customShape)
        assertEquals(72, tensor.size)
        assertEquals(0x11.toFloat(), tensor[0], 0f)
        assertEquals(0x22.toFloat(), tensor[1], 0f)
        assertEquals(0x33.toFloat(), tensor[2], 0f)

        assertThrows(IllegalArgumentException::class.java) {
            ChiliLeafClassifier.allocateInputTensor(IntArray(10), customShape)
        }

        val classifier = ChiliLeafClassifier(
            defaultDispatcher = StandardTestDispatcher(),
            inferenceRunner = { _, _ ->
                PredictionResult("Fresh Leaf", 0.95f, mapOf("Fresh Leaf" to 0.95f))
            }
        )
        classifier.close()
        classifier.close()
        assertEquals(0.70f, classifier.confidenceThreshold, 1e-6f)
    }

    @Test
    fun boundedBitmapDecoder_rejectsOversizedAndInvalidFilesBeforeFullDecode() {
        val oversizedFile = File(tempFolder.root, "oversized.jpg")
        oversizedFile.writeBytes(ByteArray(2048) { 0x01 })

        val oversizedResult = BoundedBitmapDecoder.decodeBoundedFile(
            file = oversizedFile,
            maxSidePx = 300,
            maxBytes = 1024
        )
        assertTrue(oversizedResult is ImageReadResult.Failure)
        assertEquals(
            ImageReadResult.FailureCode.OVERSIZED_PAYLOAD,
            (oversizedResult as ImageReadResult.Failure).code
        )

        val invalidHeaderResult = BoundedBitmapDecoder.decodeBoundedBytes(
            bytes = "not-an-image".toByteArray(),
            maxSidePx = 300
        )
        assertTrue(invalidHeaderResult is ImageReadResult.Failure)
        assertEquals(
            ImageReadResult.FailureCode.UNSUPPORTED_FORMAT,
            (invalidHeaderResult as ImageReadResult.Failure).code
        )

        assertEquals(4, ImageInputValidator.computeInSampleSize(1200, 900, maxSide = 300))
    }
}
