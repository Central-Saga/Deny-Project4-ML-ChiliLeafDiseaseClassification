package com.example.chilileafdisease.domain

import android.graphics.Bitmap
import android.net.Uri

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
 * Kontrak main-safe pembacaan bitmap dari URI yang diimplementasikan di lapisan `data/`
 * sehingga ViewModel tidak pernah memegang `Context` atau `ContentResolver`.
 */
fun interface ImageSourceReader {
    suspend fun readBitmap(uri: Uri): ImageReadResult<Bitmap>
}

/**
 * Kontrak main-safe pembuatan URI foto sementara kamera di lapisan `data/`.
 */
fun interface CameraPhotoStorage {
    suspend fun createTempPhotoUri(): Uri
}
