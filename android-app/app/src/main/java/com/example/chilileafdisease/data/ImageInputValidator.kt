package com.example.chilileafdisease.data

import com.example.chilileafdisease.domain.ImageReadResult
import java.io.ByteArrayOutputStream
import java.io.InputStream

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
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A
    )
    private val WEBP_RIFF = byteArrayOf(0x52, 0x49, 0x46, 0x46)
    private val WEBP_TAG = byteArrayOf(0x57, 0x45, 0x42, 0x50)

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
