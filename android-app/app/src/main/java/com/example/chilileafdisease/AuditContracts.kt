package com.example.chilileafdisease

import android.graphics.Bitmap
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Antarmuka engine klasifikasi penyakit daun cabai agar alur prediksi dapat diuji
 * secara deterministik di JVM menggunakan fake tanpa memuat interpreter LiteRT asli.
 */
interface LeafClassifierEngine : AutoCloseable {
    fun classify(
        bitmap: Bitmap,
        exifOrientation: Int = ExifInterface.ORIENTATION_NORMAL
    ): ChiliLeafClassifier.PredictionResult
}

/**
 * Hasil pembacaan input gambar bertipe yang membedakan secara eksplisit antara
 * sukses, input kosong, dan kegagalan baca/validasi.
 */
sealed interface ImageReadResult<out T> {
    data class Success<T>(val value: T) : ImageReadResult<T>
    data class Empty(val reason: String) : ImageReadResult<Nothing>
    data class Failure(
        val code: FailureCode,
        val userMessage: String
    ) : ImageReadResult<Nothing>

    enum class FailureCode {
        OVERSIZED_PAYLOAD,
        UNSUPPORTED_FORMAT,
        INVALID_DIMENSIONS,
        CORRUPTED_STREAM,
        IO_ERROR,
        MODEL_UNAVAILABLE,
        NUMERIC_INVALID,
        TIMEOUT
    }
}

/**
 * Kebijakan validasi input gambar sesuai profil kontrak Android ML.
 * Menolak input tidak valid sebelum decode penuh atau alokasi tensor float [1, 224, 224, 3].
 */
object ImageInputValidator {
    const val MAX_IMAGE_BYTES: Int = 10 * 1024 * 1024 // 10 MiB
    const val MIN_DIMENSION_PX: Int = 16
    const val MAX_DIMENSION_PX: Int = 8192
    const val MAX_DECODE_SIDE_PX: Int = 1024

    private val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
    private val PNG_MAGIC = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    private val WEBP_RIFF = byteArrayOf(0x52, 0x49, 0x46, 0x46)
    private val WEBP_TAG = byteArrayOf(0x57, 0x45, 0x42, 0x50)

    /**
     * Membaca stream dengan batas maksimum [maxBytes] agar payload terlalu besar
     * tidak menghabiskan memori. Membedakan stream kosong ([ImageReadResult.Empty])
     * dari kegagalan batas/IO ([ImageReadResult.Failure]).
     */
    fun readBoundedBytes(
        stream: InputStream?,
        maxBytes: Int = MAX_IMAGE_BYTES
    ): ImageReadResult<ByteArray> {
        if (stream == null) {
            return ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.IO_ERROR,
                userMessage = "Gambar tidak dapat dibuka. Silakan pilih file lain."
            )
        }
        return try {
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val read = stream.read(chunk)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    return ImageReadResult.Failure(
                        code = ImageReadResult.FailureCode.OVERSIZED_PAYLOAD,
                        userMessage = "Ukuran gambar melebihi batas maksimum ${maxBytes / (1024 * 1024)} MB."
                    )
                }
                buffer.write(chunk, 0, read)
            }
            val bytes = buffer.toByteArray()
            if (bytes.isEmpty()) {
                ImageReadResult.Empty("File gambar kosong. Silakan pilih foto daun cabai yang valid.")
            } else {
                ImageReadResult.Success(bytes)
            }
        } catch (_: Exception) {
            ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.IO_ERROR,
                userMessage = "Gagal membaca file gambar. Silakan coba kembali."
            )
        }
    }

    /**
     * Memvalidasi magic header berkas gambar (JPEG/PNG/WebP) dan batas ukuran
     * sebelum melakukan decode atau alokasi tensor penuh.
     */
    fun validateEncodedImage(
        bytes: ByteArray,
        maxBytes: Int = MAX_IMAGE_BYTES
    ): ImageReadResult<ByteArray> {
        if (bytes.isEmpty()) {
            return ImageReadResult.Empty("File gambar kosong. Silakan pilih gambar lain.")
        }
        if (bytes.size > maxBytes) {
            return ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.OVERSIZED_PAYLOAD,
                userMessage = "Ukuran gambar melebihi batas maksimum profil."
            )
        }
        if (!hasSupportedImageHeader(bytes)) {
            return ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.UNSUPPORTED_FORMAT,
                userMessage = "Format gambar tidak didukung. Gunakan file JPEG, PNG, atau WebP."
            )
        }
        return ImageReadResult.Success(bytes)
    }

    /**
     * Memvalidasi dimensi gambar hasil decode bounds sebelum alokasi piksel/tensor penuh.
     */
    fun validateDimensions(width: Int, height: Int): ImageReadResult<Pair<Int, Int>> {
        if (width <= 0 || height <= 0) {
            return ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.INVALID_DIMENSIONS,
                userMessage = "Dimensi gambar tidak valid atau file rusak."
            )
        }
        if (width < MIN_DIMENSION_PX || height < MIN_DIMENSION_PX) {
            return ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.INVALID_DIMENSIONS,
                userMessage = "Resolusi gambar terlalu kecil. Gunakan foto daun yang lebih jelas."
            )
        }
        if (width > MAX_DIMENSION_PX || height > MAX_DIMENSION_PX) {
            return ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.OVERSIZED_PAYLOAD,
                userMessage = "Resolusi gambar melebihi batas maksimum perangkat."
            )
        }
        return ImageReadResult.Success(Pair(width, height))
    }

    /**
     * Menghitung faktor downsampling pangkat dua agar sisi terpanjang <= [maxSide].
     */
    fun computeInSampleSize(
        width: Int,
        height: Int,
        maxSide: Int = MAX_DECODE_SIDE_PX
    ): Int {
        require(width > 0 && height > 0 && maxSide > 0) {
            "Dimensi dan batas sisi harus positif."
        }
        var sampleSize = 1
        while (width / sampleSize > maxSide || height / sampleSize > maxSide) {
            sampleSize *= 2
        }
        return sampleSize
    }

    fun hasSupportedImageHeader(bytes: ByteArray): Boolean =
        hasJpegHeader(bytes) || hasPngHeader(bytes) || hasWebpHeader(bytes)

    private fun hasJpegHeader(bytes: ByteArray): Boolean =
        bytes.size >= JPEG_MAGIC.size &&
            JPEG_MAGIC.indices.all { bytes[it] == JPEG_MAGIC[it] }

    private fun hasPngHeader(bytes: ByteArray): Boolean =
        bytes.size >= PNG_MAGIC.size &&
            PNG_MAGIC.indices.all { bytes[it] == PNG_MAGIC[it] }

    private fun hasWebpHeader(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            WEBP_RIFF.indices.all { bytes[it] == WEBP_RIFF[it] } &&
            WEBP_TAG.indices.all { bytes[8 + it] == WEBP_TAG[it] }
}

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
        prediction: ChiliLeafClassifier.PredictionResult,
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
}

/**
 * Sanitasi pesan error untuk UI dan redaksi sink diagnostik agar pengguna tidak pernah
 * melihat stack trace, path internal perangkat, atau penanda sensitif.
 */
object DiagnosticRedactor {
    private val UNIX_PATH_REGEX = Regex("""/(?:data|storage|sdcard|mnt|proc|etc|Users|home)/[^\s"'<>]+""")
    private val WINDOWS_PATH_REGEX = Regex("""[A-Za-z]:\\[^\s"'<>]+""")
    private val STACK_TRACE_REGEX = Regex("""(?m)^\s*at\s+[A-Za-z0-9_.$]+\([^\n]+\)$""")
    private val SENSITIVE_KV_REGEX = Regex("""(?i)(token|secret|password|apikey|api_key|bearer|sentinel|marker)\s*[:=]\s*[^\s,;]+""")

    fun redact(raw: String, additionalSensitiveMarkers: Collection<String> = emptyList()): String {
        var sanitized = raw
        for (marker in additionalSensitiveMarkers) {
            if (marker.isNotBlank()) {
                sanitized = sanitized.replace(marker, "[REDACTED]")
            }
        }
        sanitized = SENSITIVE_KV_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}=[REDACTED]"
        }
        sanitized = UNIX_PATH_REGEX.replace(sanitized, "[PATH_REDACTED]")
        sanitized = WINDOWS_PATH_REGEX.replace(sanitized, "[PATH_REDACTED]")
        sanitized = STACK_TRACE_REGEX.replace(sanitized, "")
        return sanitized.trim()
    }

    fun sanitizeForUi(throwable: Throwable?): String {
        val rawMessage = throwable?.message?.trim().orEmpty()
        if (rawMessage.isEmpty()) {
            return "Gambar tidak dapat diproses. Pastikan file gambar valid dan coba kembali."
        }
        val lower = rawMessage.lowercase(Locale.ROOT)
        val looksInternal =
            UNIX_PATH_REGEX.containsMatchIn(rawMessage) ||
                WINDOWS_PATH_REGEX.containsMatchIn(rawMessage) ||
                STACK_TRACE_REGEX.containsMatchIn(rawMessage) ||
                lower.contains("exception") ||
                lower.contains("java.lang.") ||
                lower.contains("android.") ||
                lower.contains("com.example.") ||
                lower.contains("stacktrace")

        if (looksInternal) {
            return "Gambar tidak dapat diproses. Pastikan file gambar valid dan coba kembali."
        }
        return "Gambar tidak dapat diproses: ${redact(rawMessage)}"
    }
}

/**
 * Pengendali percobaan ulang (retry) deterministik:
 * 1 aksi pengguna = 1 percobaan baru, berhenti otomatis saat mencapai [maxAttempts].
 */
class RetryController(
    val maxAttempts: Int = MAX_RETRY_ATTEMPTS
) {
    companion object {
        const val MAX_RETRY_ATTEMPTS: Int = 3
    }

    var attempts: Int = 0
        private set

    fun canRetry(): Boolean = attempts < maxAttempts

    fun <T> tryExecute(action: () -> T): Result<T> {
        if (!canRetry()) {
            return Result.failure(
                IllegalStateException("Batas percobaan ulang ($maxAttempts kali) telah tercapai.")
            )
        }
        attempts++
        return runCatching(action)
    }

    fun reset() {
        attempts = 0
    }
}

/**
 * Penjaga navigasi & deep-link agar argumen tidak valid ditolak aman
 * dan tombol Back selalu konsisten tanpa macet.
 */
object NavigationGuard {
    enum class Route {
        HOME,
        DETECT,
        HISTORY,
        GUIDE
    }

    private val ALLOWED_ROUTES = mapOf(
        "home" to Route.HOME,
        "detect" to Route.DETECT,
        "history" to Route.HISTORY,
        "guide" to Route.GUIDE
    )

    fun resolveDeepLink(rawUri: String?): Route? {
        if (rawUri.isNullOrBlank()) return null
        val trimmed = rawUri.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("chilileaf://")) return null
        if (trimmed.contains("..") || trimmed.contains("\\") || trimmed.contains("?")) return null
        val host = lower.removePrefix("chilileaf://").trimEnd('/')
        return ALLOWED_ROUTES[host]
    }

    class BackStackController(initial: Route = Route.HOME) {
        private val stack = ArrayDeque<Route>().apply { addLast(initial) }

        val current: Route
            get() = stack.last()

        val size: Int
            get() = stack.size

        fun navigateTo(route: Route) {
            if (stack.lastOrNull() != route) {
                stack.addLast(route)
            }
        }

        fun popBack(): Route {
            if (stack.size > 1) {
                stack.removeLast()
            }
            return stack.last()
        }
    }
}

/**
 * Utilitas verifikasi integritas kontrak model (SHA-256) untuk audit perangkat.
 */
object ContractDigestVerifier {
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { b ->
            String.format(Locale.US, "%02x", b)
        }
    }
}
