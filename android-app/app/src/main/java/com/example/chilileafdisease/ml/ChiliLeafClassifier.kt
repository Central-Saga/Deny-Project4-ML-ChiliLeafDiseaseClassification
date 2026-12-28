package com.example.chilileafdisease.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import com.example.chilileafdisease.core.DefaultDispatcher
import com.example.chilileafdisease.domain.AbstainPolicy
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.domain.PredictionResult
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * Metadata tensor & kebijakan ambang yang dibaca dari `assets/model_manifest.json`
 * (serta `assets/normalization.json`), sehingga seluruh alokasi buffer input/output
 * dan threshold abstain diturunkan dari kontrak tanpa hardcode.
 */
internal data class ModelContractMetadata(
    val inputShape: IntArray,
    val outputClassCount: Int,
    val confidenceThreshold: Float
) {
    val inputHeight: Int get() = inputShape[1]
    val inputWidth: Int get() = inputShape[2]
    val inputChannels: Int get() = inputShape[3]
    val inputElementCount: Int get() = ChiliLeafClassifier.computeTensorElementCount(inputShape)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ModelContractMetadata) return false
        return inputShape.contentEquals(other.inputShape) &&
            outputClassCount == other.outputClassCount &&
            confidenceThreshold == other.confidenceThreshold
    }

    override fun hashCode(): Int {
        var result = inputShape.contentHashCode()
        result = 31 * result + outputClassCount
        result = 31 * result + confidenceThreshold.hashCode()
        return result
    }
}

/**
 * Satu-satunya adapter SDK LiteRT di paket `ml/` yang mengimplementasikan [LeafClassifierEngine]
 * dan [Closeable]. Seluruh inisialisasi interpreter, pembacaan metadata kontrak/buffer,
 * praproses, dan inferensi berjalan di luar main thread melalui `withContext(defaultDispatcher)`
 * dengan sinkronisasi [Mutex].
 */
@Singleton
class ChiliLeafClassifier internal constructor(
    private val context: Context?,
    private val defaultDispatcher: CoroutineDispatcher,
    private val testInferenceOverride: ((Bitmap, Int) -> PredictionResult)?
) : LeafClassifierEngine, Closeable {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
    ) : this(
        context = context,
        defaultDispatcher = defaultDispatcher,
        testInferenceOverride = null
    )

    internal constructor(
        defaultDispatcher: CoroutineDispatcher,
        inferenceRunner: (Bitmap, Int) -> PredictionResult
    ) : this(
        context = null,
        defaultDispatcher = defaultDispatcher,
        testInferenceOverride = inferenceRunner
    )

    companion object {
        internal const val MODEL_NAME = "model.tflite"
        internal const val LABELS_FILE = "labels.txt"
        internal const val MANIFEST_FILE = "model_manifest.json"
        internal const val NORMALIZATION_FILE = "normalization.json"
        internal const val IMAGE_SIZE = 224
        internal const val NUM_CHANNELS = 3
        internal const val NUM_CLASSES = 4

        internal fun computeTensorElementCount(shape: IntArray): Int {
            require(shape.isNotEmpty()) {
                "Tensor shape tidak boleh kosong."
            }
            var total = 1
            for (dim in shape) {
                require(dim > 0) {
                    "Dimensi tensor harus positif, ditemukan $dim."
                }
                total = Math.multiplyExact(total, dim)
            }
            return total
        }

        internal fun parseContractMetadata(
            manifestJson: String,
            normalizationJson: String? = null,
            labelCount: Int? = null
        ): ModelContractMetadata {
            val inputShape = extractInputShape(manifestJson, normalizationJson)
            require(inputShape.size == 4 && inputShape[3] == 3) {
                "Input tensor harus berformat NHWC 3-channel RGB, ditemukan ${inputShape.contentToString()}."
            }

            val outputClassCount = extractOutputClassCount(manifestJson, labelCount)
            require(outputClassCount > 0) {
                "Jumlah kelas output harus positif."
            }
            if (labelCount != null) {
                require(outputClassCount == labelCount) {
                    "Metadata output ($outputClassCount) tidak cocok dengan jumlah label ($labelCount)."
                }
            }

            val threshold = extractConfidenceThreshold(manifestJson)
            return ModelContractMetadata(
                inputShape = inputShape,
                outputClassCount = outputClassCount,
                confidenceThreshold = threshold
            )
        }

        private fun extractInputShape(
            manifestJson: String,
            normalizationJson: String?
        ): IntArray {
            val inputsShapeRegex = Regex(
                """"inputs"\s*:\s*\[\s*\{[\s\S]*?"shape"\s*:\s*\[\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*\]"""
            )
            inputsShapeRegex.find(manifestJson)?.let { match ->
                return intArrayOf(
                    match.groupValues[1].toInt(),
                    match.groupValues[2].toInt(),
                    match.groupValues[3].toInt(),
                    match.groupValues[4].toInt()
                )
            }
            val source = normalizationJson ?: manifestJson
            val sizeMatch = Regex(""""input_size"\s*:\s*\[\s*(\d+)\s*,\s*(\d+)\s*\]""").find(source)
            val channelsMatch = Regex(""""channels"\s*:\s*(\d+)""").find(source)
            require(sizeMatch != null && channelsMatch != null) {
                "Metadata input tensor tidak ditemukan di model_manifest.json / normalization.json."
            }
            return intArrayOf(
                1,
                sizeMatch.groupValues[1].toInt(),
                sizeMatch.groupValues[2].toInt(),
                channelsMatch.groupValues[1].toInt()
            )
        }

        private fun extractOutputClassCount(manifestJson: String, labelCount: Int?): Int {
            val outputsShapeRegex = Regex(
                """"outputs"\s*:\s*\[\s*\{[\s\S]*?"shape"\s*:\s*\[\s*\d+\s*,\s*(\d+)\s*\]"""
            )
            outputsShapeRegex.find(manifestJson)?.let { match ->
                val count = match.groupValues[1].toInt()
                if (count > 0) return count
            }
            Regex(""""num_classes"\s*:\s*(\d+)""").find(manifestJson)?.let { match ->
                val count = match.groupValues[1].toInt()
                if (count > 0) return count
            }
            return requireNotNull(labelCount) {
                "Jumlah kelas output tidak ditemukan di metadata model_manifest.json."
            }
        }

        private fun extractConfidenceThreshold(manifestJson: String): Float {
            val match = Regex(""""(?:confidence_threshold|abstain_threshold)"\s*:\s*([0-9]+(?:\.[0-9]+)?)""")
                .find(manifestJson)
            val threshold = match?.groupValues?.get(1)?.toFloatOrNull()
                ?: AbstainPolicy.DEFAULT_CONFIDENCE_THRESHOLD
            require(threshold.isFinite() && threshold > 0f && threshold <= 1f) {
                "confidence_threshold di model_manifest.json tidak valid: $threshold"
            }
            return threshold
        }

        internal fun validateLabels(
            labels: List<String>,
            expectedCount: Int = NUM_CLASSES
        ): List<String> {
            require(labels.size == expectedCount) {
                "Model membutuhkan tepat $expectedCount label, ditemukan ${labels.size}."
            }
            require(labels.none { it.isBlank() }) {
                "Label tidak boleh kosong."
            }
            require(labels.toSet().size == labels.size) {
                "Label tidak boleh duplikat."
            }
            return labels
        }

        internal fun parseLabels(rawText: String): List<String> {
            return rawText.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        internal fun buildPrediction(
            labels: List<String>,
            probabilities: FloatArray
        ): PredictionResult {
            require(probabilities.isNotEmpty()) {
                "Output prediksi kosong."
            }
            require(probabilities.size == labels.size) {
                "Jumlah output model (${probabilities.size}) tidak sesuai label (${labels.size})."
            }
            require(probabilities.all { it.isFinite() }) {
                "Output model mengandung nilai tidak valid (NaN/Infinity)."
            }

            var bestIndex = 0
            for (index in 1 until probabilities.size) {
                if (probabilities[index] > probabilities[bestIndex]) {
                    bestIndex = index
                }
            }

            val scores = labels.indices.associate { index ->
                labels[index] to probabilities[index]
            }

            return PredictionResult(
                label = labels[bestIndex],
                confidence = probabilities[bestIndex],
                scores = scores
            )
        }

        internal fun computeLetterboxRect(
            srcWidth: Int,
            srcHeight: Int,
            targetWidth: Int = IMAGE_SIZE,
            targetHeight: Int = targetWidth
        ): FloatArray {
            require(srcWidth > 0 && srcHeight > 0 && targetWidth > 0 && targetHeight > 0) {
                "Ukuran gambar tidak valid."
            }
            val scale = min(
                targetWidth.toFloat() / srcWidth,
                targetHeight.toFloat() / srcHeight
            )
            val width = srcWidth * scale
            val height = srcHeight * scale
            return floatArrayOf(
                (targetWidth - width) / 2f,
                (targetHeight - height) / 2f,
                (targetWidth + width) / 2f,
                (targetHeight + height) / 2f
            )
        }

        internal fun allocateInputTensor(
            pixels: IntArray,
            inputShape: IntArray
        ): FloatArray {
            require(inputShape.size == 4 && inputShape[3] == 3) {
                "Input tensor harus NHWC 3-channel, ditemukan ${inputShape.contentToString()}."
            }
            val expectedPixels = Math.multiplyExact(inputShape[1], inputShape[2])
            require(pixels.size == expectedPixels) {
                "Jumlah piksel harus $expectedPixels, ditemukan ${pixels.size}."
            }
            val totalElements = computeTensorElementCount(inputShape)
            val input = FloatArray(totalElements)
            var index = 0
            for (pixel in pixels) {
                input[index++] = ((pixel shr 16) and 0xFF).toFloat()
                input[index++] = ((pixel shr 8) and 0xFF).toFloat()
                input[index++] = (pixel and 0xFF).toFloat()
            }
            return input
        }

        internal fun pixelsToInputTensor(
            pixels: IntArray,
            targetSize: Int = IMAGE_SIZE
        ): FloatArray = allocateInputTensor(
            pixels = pixels,
            inputShape = intArrayOf(1, targetSize, targetSize, NUM_CHANNELS)
        )
    }

    private data class RuntimeSession(
        val labels: List<String>,
        val metadata: ModelContractMetadata,
        val model: CompiledModel,
        val inputBuffers: List<TensorBuffer>,
        val outputBuffers: List<TensorBuffer>
    )

    private val inferenceMutex = Mutex()

    @Volatile
    private var session: RuntimeSession? = null

    @Volatile
    private var cachedThreshold: Float? = null

    override val confidenceThreshold: Float
        get() {
            cachedThreshold?.let { return it }
            val appContext = context ?: return AbstainPolicy.DEFAULT_CONFIDENCE_THRESHOLD
            val loaded = try {
                val manifestText = appContext.assets.open(MANIFEST_FILE)
                    .bufferedReader()
                    .use { it.readText() }
                parseContractMetadata(manifestText).confidenceThreshold
            } catch (_: Exception) {
                AbstainPolicy.DEFAULT_CONFIDENCE_THRESHOLD
            }
            cachedThreshold = loaded
            return loaded
        }

    @Synchronized
    private fun getOrCreateSession(): RuntimeSession {
        session?.let { return it }
        val appContext = requireNotNull(context) {
            "Context aplikasi diperlukan untuk memuat model LiteRT."
        }
        val rawLabels = parseLabels(
            appContext.assets.open(LABELS_FILE)
                .bufferedReader()
                .use { it.readText() }
        )
        val manifestText = appContext.assets.open(MANIFEST_FILE)
            .bufferedReader()
            .use { it.readText() }
        val normText = try {
            appContext.assets.open(NORMALIZATION_FILE)
                .bufferedReader()
                .use { it.readText() }
        } catch (_: Exception) {
            null
        }
        val metadata = parseContractMetadata(
            manifestJson = manifestText,
            normalizationJson = normText,
            labelCount = rawLabels.size
        )
        val loadedLabels = validateLabels(rawLabels, expectedCount = metadata.outputClassCount)
        cachedThreshold = metadata.confidenceThreshold

        val compiled = CompiledModel.create(
            appContext.assets,
            MODEL_NAME,
            CompiledModel.Options.CPU
        )
        val inputs = compiled.createInputBuffers()
        val outputs = compiled.createOutputBuffers()
        require(inputs.size == 1 && outputs.size == 1) {
            "Model harus memiliki 1 input dan 1 output."
        }
        return RuntimeSession(loadedLabels, metadata, compiled, inputs, outputs).also {
            session = it
        }
    }

    override suspend fun classify(
        bitmap: Bitmap,
        exifOrientation: Int
    ): PredictionResult = withContext(defaultDispatcher) {
        inferenceMutex.withLock {
            testInferenceOverride?.let { runner ->
                return@withLock runner(bitmap, exifOrientation)
            }
            val activeSession = getOrCreateSession()
            val orientedBitmap = orientBitmap(bitmap, exifOrientation)
            val input = try {
                preprocessImage(orientedBitmap, activeSession.metadata)
            } finally {
                if (orientedBitmap !== bitmap) {
                    orientedBitmap.recycle()
                }
            }

            require(input.size == activeSession.metadata.inputElementCount) {
                "Ukuran input buffer (${input.size}) tidak cocok dengan metadata tensor (${activeSession.metadata.inputElementCount})."
            }

            activeSession.inputBuffers[0].writeFloat(input)
            activeSession.model.run(activeSession.inputBuffers, activeSession.outputBuffers)

            val rawProbabilities = activeSession.outputBuffers[0].readFloat()
            require(rawProbabilities.size == activeSession.metadata.outputClassCount) {
                "Ukuran output buffer (${rawProbabilities.size}) tidak cocok dengan metadata kelas (${activeSession.metadata.outputClassCount})."
            }
            buildPrediction(activeSession.labels, rawProbabilities)
        }
    }

    internal fun preprocessImage(bitmap: Bitmap): FloatArray =
        preprocessImage(
            bitmap = bitmap,
            metadata = ModelContractMetadata(
                inputShape = intArrayOf(1, IMAGE_SIZE, IMAGE_SIZE, NUM_CHANNELS),
                outputClassCount = NUM_CLASSES,
                confidenceThreshold = confidenceThreshold
            )
        )

    internal fun preprocessImage(
        bitmap: Bitmap,
        metadata: ModelContractMetadata
    ): FloatArray {
        require(bitmap.width > 0 && bitmap.height > 0) {
            "Ukuran gambar tidak valid."
        }

        val targetWidth = metadata.inputWidth
        val targetHeight = metadata.inputHeight

        val resized = Bitmap.createBitmap(
            targetWidth,
            targetHeight,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(resized)
        canvas.drawColor(Color.WHITE)

        val rect = computeLetterboxRect(
            srcWidth = bitmap.width,
            srcHeight = bitmap.height,
            targetWidth = targetWidth,
            targetHeight = targetHeight
        )
        val destination = RectF(rect[0], rect[1], rect[2], rect[3])

        val paint = Paint(
            Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
        )

        val source = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: error("Gagal menyalin gambar.")
        } else {
            bitmap
        }

        try {
            canvas.drawBitmap(source, null, destination, paint)
        } finally {
            if (source !== bitmap) {
                source.recycle()
            }
        }

        val pixels = IntArray(Math.multiplyExact(targetWidth, targetHeight))
        resized.getPixels(
            pixels,
            0,
            targetWidth,
            0,
            0,
            targetWidth,
            targetHeight
        )
        resized.recycle()

        return allocateInputTensor(pixels, metadata.inputShape)
    }

    private fun orientBitmap(bitmap: Bitmap, exifOrientation: Int): Bitmap {
        val matrix = Matrix()
        var transformNeeded = true
        when (exifOrientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(90f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(270f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> transformNeeded = false
        }
        if (!transformNeeded) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    @Synchronized
    override fun close() {
        val active = session ?: return
        session = null
        active.inputBuffers.forEach { it.close() }
        active.outputBuffers.forEach { it.close() }
        active.model.close()
    }
}
