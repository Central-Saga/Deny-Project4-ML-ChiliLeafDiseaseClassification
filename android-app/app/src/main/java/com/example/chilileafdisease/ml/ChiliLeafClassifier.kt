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
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.domain.PredictionResult
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * Implementasi [LeafClassifierEngine] berbasis LiteRT di lapisan `ml/`.
 * Seluruh inisialisasi interpreter, praproses, dan inferensi berjalan di luar main thread
 * melalui `withContext(defaultDispatcher)` dengan sinkronisasi [Mutex].
 */
@Singleton
class ChiliLeafClassifier internal constructor(
    private val context: Context?,
    private val defaultDispatcher: CoroutineDispatcher,
    private val testInferenceOverride: ((Bitmap, Int) -> PredictionResult)?
) : LeafClassifierEngine {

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
        internal const val IMAGE_SIZE = 224
        internal const val NUM_CHANNELS = 3
        internal const val NUM_CLASSES = 4

        internal fun validateLabels(labels: List<String>): List<String> {
            require(labels.size == NUM_CLASSES) {
                "Model membutuhkan tepat $NUM_CLASSES label, ditemukan ${labels.size}."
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
                "Jumlah output model tidak sesuai label."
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
            targetSize: Int = IMAGE_SIZE
        ): FloatArray {
            require(srcWidth > 0 && srcHeight > 0) {
                "Ukuran gambar tidak valid."
            }
            val scale = min(
                targetSize.toFloat() / srcWidth,
                targetSize.toFloat() / srcHeight
            )
            val width = srcWidth * scale
            val height = srcHeight * scale
            return floatArrayOf(
                (targetSize - width) / 2f,
                (targetSize - height) / 2f,
                (targetSize + width) / 2f,
                (targetSize + height) / 2f
            )
        }

        internal fun pixelsToInputTensor(
            pixels: IntArray,
            targetSize: Int = IMAGE_SIZE
        ): FloatArray {
            require(pixels.size == targetSize * targetSize) {
                "Jumlah piksel harus ${targetSize * targetSize}, ditemukan ${pixels.size}."
            }
            val input = FloatArray(targetSize * targetSize * NUM_CHANNELS)
            var index = 0
            for (pixel in pixels) {
                input[index++] = ((pixel shr 16) and 0xFF).toFloat()
                input[index++] = ((pixel shr 8) and 0xFF).toFloat()
                input[index++] = (pixel and 0xFF).toFloat()
            }
            return input
        }
    }

    private data class RuntimeSession(
        val labels: List<String>,
        val model: CompiledModel,
        val inputBuffers: List<TensorBuffer>,
        val outputBuffers: List<TensorBuffer>
    )

    private val inferenceMutex = Mutex()

    @Volatile
    private var session: RuntimeSession? = null

    @Synchronized
    private fun getOrCreateSession(): RuntimeSession {
        session?.let { return it }
        val appContext = requireNotNull(context) {
            "Context aplikasi diperlukan untuk memuat model LiteRT."
        }
        val loadedLabels = validateLabels(
            parseLabels(
                appContext.assets.open(LABELS_FILE)
                    .bufferedReader()
                    .use { it.readText() }
            )
        )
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
        return RuntimeSession(loadedLabels, compiled, inputs, outputs).also {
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
                preprocessImage(orientedBitmap)
            } finally {
                if (orientedBitmap !== bitmap) {
                    orientedBitmap.recycle()
                }
            }

            activeSession.inputBuffers[0].writeFloat(input)
            activeSession.model.run(activeSession.inputBuffers, activeSession.outputBuffers)

            buildPrediction(activeSession.labels, activeSession.outputBuffers[0].readFloat())
        }
    }

    internal fun preprocessImage(bitmap: Bitmap): FloatArray {
        require(bitmap.width > 0 && bitmap.height > 0) {
            "Ukuran gambar tidak valid."
        }

        val resized = Bitmap.createBitmap(
            IMAGE_SIZE,
            IMAGE_SIZE,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(resized)
        canvas.drawColor(Color.WHITE)

        val rect = computeLetterboxRect(bitmap.width, bitmap.height, IMAGE_SIZE)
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

        val pixels = IntArray(IMAGE_SIZE * IMAGE_SIZE)

        resized.getPixels(
            pixels,
            0,
            IMAGE_SIZE,
            0,
            0,
            IMAGE_SIZE,
            IMAGE_SIZE
        )

        resized.recycle()

        return pixelsToInputTensor(pixels, IMAGE_SIZE)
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
