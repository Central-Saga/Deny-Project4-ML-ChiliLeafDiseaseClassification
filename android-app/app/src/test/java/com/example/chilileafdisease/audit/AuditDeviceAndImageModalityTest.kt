package com.example.chilileafdisease.audit

import android.media.ExifInterface
import com.example.chilileafdisease.data.ExifOrientationHelper
import com.example.chilileafdisease.data.ImageInputValidator
import com.example.chilileafdisease.data.SimpleJsonParser
import com.example.chilileafdisease.domain.AbstainPolicy
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.ml.ChiliLeafClassifier
import com.example.chilileafdisease.ml.ContractDigestVerifier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AuditDeviceAndImageModalityTest {

    private val contractDir: File = AuditRepoFiles.repoFile("ml-contract")

    @Suppress("UNCHECKED_CAST")
    private val manifest: Map<String, Any?> by lazy {
        SimpleJsonParser(File(contractDir, "model_manifest.json").readText()).parseValue() as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private val normalization: Map<String, Any?> by lazy {
        SimpleJsonParser(File(contractDir, "normalization.json").readText()).parseValue() as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private val goldenCases: List<Map<String, Any?>> by lazy {
        File(contractDir, "golden/cases.jsonl").readLines()
            .filter { it.isNotBlank() }
            .map { SimpleJsonParser(it).parseValue() as Map<String, Any?> }
    }

    private val labels: List<String> by lazy {
        ChiliLeafClassifier.parseLabels(File(contractDir, "labels.txt").readText())
    }

    @Suppress("UNCHECKED_CAST")
    private fun obj(map: Map<String, Any?>, key: String): Map<String, Any?> = map[key] as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun list(map: Map<String, Any?>, key: String): List<Any?> = map[key] as List<Any?>

    private fun ints(values: List<Any?>): List<Int> = values.map { (it as Number).toInt() }

    @Test
    fun audit_DEV_02_05() {
        val modelFile = File(contractDir, manifest["model_file"] as String)
        val actualSha = ContractDigestVerifier.sha256Hex(modelFile)

        assertTrue(modelFile.isFile)
        assertEquals(manifest["model_sha256"], actualSha)
        assertEquals(ChiliLeafClassifier.MODEL_NAME, manifest["model_file"])
        assertEquals(
            (obj(obj(manifest, "artifacts"), "model")["size_bytes"] as Number).toLong(),
            modelFile.length()
        )
    }

    @Test
    fun audit_DEV_02_07() {
        val labelsFile = File(contractDir, ChiliLeafClassifier.LABELS_FILE)

        assertEquals(manifest["labels_sha256"], ContractDigestVerifier.sha256Hex(labelsFile))
        assertEquals(list(manifest, "labels"), ChiliLeafClassifier.validateLabels(labels))
        assertEquals(ChiliLeafClassifier.NUM_CLASSES, (manifest["num_classes"] as Number).toInt())
    }

    @Test
    fun audit_DEV_02_08() {
        val input = list(manifest, "inputs").single() as Map<*, *>
        @Suppress("UNCHECKED_CAST")
        val shape = ints(input["shape"] as List<Any?>)

        assertEquals(
            listOf(1, ChiliLeafClassifier.IMAGE_SIZE, ChiliLeafClassifier.IMAGE_SIZE, ChiliLeafClassifier.NUM_CHANNELS),
            shape
        )
        assertEquals("float32", input["dtype"])
        assertEquals("NHWC", input["layout"])
        assertEquals("RGB", input["color_space"])
    }

    @Test
    fun audit_DEV_03_05() {
        val output = list(manifest, "outputs").single() as Map<*, *>
        @Suppress("UNCHECKED_CAST")
        val shape = ints(output["shape"] as List<Any?>)

        assertEquals(listOf(1, ChiliLeafClassifier.NUM_CLASSES), shape)
        assertEquals("probabilities", output["semantics"])
        assertEquals("softmax", output["activation"])
        assertEquals(labels, output["classes"])
    }

    @Test
    fun audit_DEV_03_06() {
        assertThrows(IllegalArgumentException::class.java) {
            ChiliLeafClassifier.buildPrediction(labels, floatArrayOf(0.1f, Float.NaN, 0.5f, 0.4f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChiliLeafClassifier.buildPrediction(labels, floatArrayOf(0.1f, Float.POSITIVE_INFINITY, 0.5f, 0.4f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChiliLeafClassifier.buildPrediction(labels, floatArrayOf(0.5f, 0.5f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChiliLeafClassifier.buildPrediction(labels, FloatArray(0))
        }
    }

    @Test
    fun audit_DEV_03_09() {
        val tolerance = (manifest["golden_tolerance"] as Number).toFloat()
        assertTrue(goldenCases.size >= 20)
        for (case in goldenCases) {
            val output = list(case, "expected_output").map { (it as Number).toFloat() }.toFloatArray()
            val prediction = ChiliLeafClassifier.buildPrediction(labels, output)
            assertEquals(case["id"].toString(), case["expected_label"], prediction.label)
            assertEquals(
                (case["expected_confidence"] as Number).toFloat(),
                prediction.confidence,
                tolerance
            )
        }
    }

    @Test
    fun audit_DEV_04_04() {
        val normFile = File(contractDir, "normalization.json")
        val params = obj(manifest, "normalization")

        assertEquals(params["params_sha256"], ContractDigestVerifier.sha256Hex(normFile))
        assertEquals(manifest["preprocessing_version"], normalization["preprocessing_version"])
        assertEquals("letterbox_pad_white", normalization["crop_policy"])
    }

    @Test
    fun audit_DEV_04_05() {
        val pixels = IntArray(ChiliLeafClassifier.IMAGE_SIZE * ChiliLeafClassifier.IMAGE_SIZE) { 0xFF0A141E.toInt() }
        val tensor = ChiliLeafClassifier.pixelsToInputTensor(pixels)
        val pixelRange = list(normalization, "pixel_range").map { (it as Number).toFloat() }

        assertEquals(listOf(0f, 255f), pixelRange)
        assertEquals(1.0, (normalization["scale"] as Number).toDouble(), 0.0)
        assertEquals(listOf(0.0, 0.0, 0.0), list(normalization, "mean").map { (it as Number).toDouble() })
        assertArrayEquals(floatArrayOf(10f, 20f, 30f), tensor.copyOfRange(0, 3), 0f)
        assertTrue(tensor.all { it in pixelRange[0]..pixelRange[1] })
    }

    @Test
    fun audit_DEV_04_06() {
        val wide = ChiliLeafClassifier.computeLetterboxRect(448, 224)
        val tall = ChiliLeafClassifier.computeLetterboxRect(224, 448)

        assertArrayEquals(floatArrayOf(0f, 56f, 224f, 168f), wide, 1e-4f)
        assertArrayEquals(floatArrayOf(56f, 0f, 168f, 224f), tall, 1e-4f)
        assertEquals(listOf(255, 255, 255), ints(list(normalization, "pad_color")))
    }

    @Test
    fun audit_DEV_04_07() {
        val abstain = obj(manifest, "abstain")

        assertEquals(true, abstain["enabled"])
        assertEquals(
            (abstain["confidence_threshold"] as Number).toFloat(),
            AbstainPolicy.DEFAULT_CONFIDENCE_THRESHOLD,
            1e-6f
        )
        assertEquals(abstain["uncertain_label"], AbstainPolicy.UNCERTAIN_LABEL)
    }

    @Test
    fun audit_DEV_04_08() {
        val lowCases = goldenCases.filter { it["abstain"] == true }
        assertTrue(lowCases.size >= 2)
        for (case in lowCases) {
            val output = list(case, "expected_output").map { (it as Number).toFloat() }.toFloatArray()
            val decision = AbstainPolicy.evaluate(ChiliLeafClassifier.buildPrediction(labels, output))
            assertTrue(decision.isAbstained)
            assertEquals(case["expected_decision"], decision.effectiveLabel)
            assertTrue(decision.userGuidance.contains("penyuluh"))
        }
        val confident = AbstainPolicy.evaluate(
            PredictionResult("Fresh Leaf", 0.95f, mapOf("Fresh Leaf" to 0.95f))
        )
        assertFalse(confident.isAbstained)
        assertEquals("Fresh Leaf", confident.effectiveLabel)
    }

    @Test
    fun audit_DEV_06_09() {
        val gradle = AuditRepoFiles.appFile("build.gradle.kts").readText()
        val goldenFile = File(contractDir, "golden/cases.jsonl")

        assertTrue(gradle.contains("syncMlAssets"))
        assertTrue(gradle.contains("\"model.tflite\", \"model_manifest.json\", \"labels.txt\", \"normalization.json\""))
        assertTrue(gradle.contains("SHA-256 mismatch"))
        assertEquals(manifest["golden_sha256"], ContractDigestVerifier.sha256Hex(goldenFile))
    }

    @Test
    fun audit_IMG_02_05() {
        // Gambar 3x2: [1 2 3 / 4 5 6] diputar 90 derajat searah jarum jam -> 2x3 [4 1 / 5 2 / 6 3]
        val pixels = intArrayOf(1, 2, 3, 4, 5, 6)
        val (out, w, h) = ExifOrientationHelper.transposePixels2D(pixels, 3, 2, ExifInterface.ORIENTATION_ROTATE_90)

        assertEquals(2, w)
        assertEquals(3, h)
        assertArrayEquals(intArrayOf(4, 1, 5, 2, 6, 3), out)
        assertEquals(90f, ExifOrientationHelper.getTransformSpec(ExifInterface.ORIENTATION_ROTATE_90).rotationDegrees, 0f)
    }

    @Test
    fun audit_IMG_02_06() {
        val black = IntArray(8 * 4) { 0xFF000000.toInt() }
        val tensor = ExifOrientationHelper.letterboxToRgbFloatArray(black, 8, 4, 224)
        val cornerIdx = 0
        val centerIdx = ((112 * 224) + 112) * 3

        assertEquals(224 * 224 * 3, tensor.size)
        assertArrayEquals(floatArrayOf(255f, 255f, 255f), tensor.copyOfRange(cornerIdx, cornerIdx + 3), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), tensor.copyOfRange(centerIdx, centerIdx + 3), 0f)
    }

    @Test
    fun audit_IMG_02_07() {
        val pixels = IntArray(ChiliLeafClassifier.IMAGE_SIZE * ChiliLeafClassifier.IMAGE_SIZE) { 0xFFFF0000.toInt() }
        val tensor = ChiliLeafClassifier.pixelsToInputTensor(pixels)

        assertEquals("RGB", normalization["color_space"])
        assertEquals(255f, tensor[0], 0f)
        assertEquals(0f, tensor[1], 0f)
        assertEquals(0f, tensor[2], 0f)
    }

    @Test
    fun audit_IMG_02_08() {
        val size = ChiliLeafClassifier.IMAGE_SIZE
        val pixels = IntArray(size * size) { 0xFF000000.toInt() }
        val y = 10
        val x = 20
        pixels[y * size + x] = 0xFF112233.toInt()
        val tensor = ChiliLeafClassifier.pixelsToInputTensor(pixels)
        val base = (y * size + x) * ChiliLeafClassifier.NUM_CHANNELS

        assertEquals(size * size * 3, tensor.size)
        assertEquals("NHWC", normalization["layout"])
        assertArrayEquals(floatArrayOf(17f, 34f, 51f), tensor.copyOfRange(base, base + 3), 0f)
        assertThrows(IllegalArgumentException::class.java) {
            ChiliLeafClassifier.pixelsToInputTensor(IntArray(10))
        }
    }

    @Test
    fun audit_IMG_03_04() {
        val swapped = listOf(
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE
        )
        val kept = listOf(
            ExifInterface.ORIENTATION_NORMAL,
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_FLIP_VERTICAL
        )
        for (o in swapped) {
            assertEquals(Pair(300, 400), ExifOrientationHelper.computeTransformedDimensions(400, 300, o))
        }
        for (o in kept) {
            assertEquals(Pair(400, 300), ExifOrientationHelper.computeTransformedDimensions(400, 300, o))
        }
        assertFalse(ExifOrientationHelper.getTransformSpec(ExifInterface.ORIENTATION_NORMAL).requiresTransform)
    }

    @Test
    fun audit_IMG_03_05() {
        assertTrue(goldenCases.isNotEmpty())
        for (case in goldenCases) {
            val imageFile = File(contractDir, case["input_image"] as String)
            assertTrue(imageFile.path, imageFile.isFile)
            val bytes = imageFile.readBytes()
            assertTrue(ImageInputValidator.validateEncodedImage(bytes) is ImageReadResult.Success)
            assertEquals(case["image_sha256"], ContractDigestVerifier.sha256Hex(imageFile))
        }
    }

    @Test
    fun audit_IMG_03_06() {
        val coveredLabels = goldenCases.map { it["expected_label"] as String }.toSet()
        val caseTypes = goldenCases.map { it["case_type"] as String }

        assertEquals(labels.toSet(), coveredLabels)
        assertTrue(caseTypes.count { it.startsWith("boundary") } >= 2)
        assertTrue(caseTypes.contains("boundary_aspect_landscape"))
        assertTrue(caseTypes.contains("boundary_aspect_portrait"))
    }
}
