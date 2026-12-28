package com.example.chilileafdisease.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.chilileafdisease.domain.ImageReadResult
import java.io.File

/**
 * Helper decode gambar 2-tahap (`inJustDecodeBounds = true` + validasi batas byte & dimensi +
 * `inSampleSize`) agar seluruh jalur decode bitmap di lapisan `data/` bebas dari OOM/input korup.
 */
object BoundedBitmapDecoder {

    fun decodeBoundedBytes(
        bytes: ByteArray,
        maxSidePx: Int = ImageInputValidator.MAX_DECODE_SIDE_PX,
        maxBytes: Int = ImageInputValidator.MAX_IMAGE_BYTES
    ): ImageReadResult<Bitmap> {
        val validated = ImageInputValidator.validateEncodedImage(bytes, maxBytes)
        if (validated !is ImageReadResult.Success) {
            return when (validated) {
                is ImageReadResult.Empty -> validated
                is ImageReadResult.Failure -> validated
                is ImageReadResult.Success -> error("Unreachable")
            }
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val dimCheck = ImageInputValidator.validateDimensions(bounds.outWidth, bounds.outHeight)
        if (dimCheck is ImageReadResult.Failure) {
            return dimCheck
        }

        val sampleSize = ImageInputValidator.computeInSampleSize(
            width = bounds.outWidth,
            height = bounds.outHeight,
            maxSide = maxSidePx
        )
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply {
                inJustDecodeBounds = false
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return ImageReadResult.Failure(
            code = ImageReadResult.FailureCode.CORRUPTED_STREAM,
            userMessage = "Gagal membaca piksel gambar."
        )

        return ImageReadResult.Success(decoded)
    }

    fun decodeBoundedFile(
        file: File,
        maxSidePx: Int = ImageInputValidator.MAX_DECODE_SIDE_PX,
        maxBytes: Int = ImageInputValidator.MAX_IMAGE_BYTES
    ): ImageReadResult<Bitmap> {
        if (!file.exists() || !file.isFile) {
            return ImageReadResult.Empty("File gambar tidak ditemukan.")
        }
        val length = file.length()
        if (length <= 0L) {
            return ImageReadResult.Empty("File gambar kosong.")
        }
        if (length > maxBytes.toLong()) {
            return ImageReadResult.Failure(
                code = ImageReadResult.FailureCode.OVERSIZED_PAYLOAD,
                userMessage = "Ukuran gambar melebihi batas maksimum profil."
            )
        }
        val readResult = file.inputStream().use { stream ->
            ImageInputValidator.readBoundedBytes(stream, maxBytes)
        }
        return when (readResult) {
            is ImageReadResult.Empty -> readResult
            is ImageReadResult.Failure -> readResult
            is ImageReadResult.Success -> decodeBoundedBytes(readResult.value, maxSidePx, maxBytes)
        }
    }
}
