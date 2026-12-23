package com.example.chilileafdisease.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.chilileafdisease.domain.CameraPhotoStorage
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.ImageSourceReader
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Implementasi [ImageSourceReader] dan [CameraPhotoStorage] berbasis Android `Context`
 * di lapisan `data/`, menjaga agar ViewModel bebas dari `Context`/`ContentResolver`.
 */
class LocalImageSource(
    private val context: Context
) : ImageSourceReader, CameraPhotoStorage {

    override fun readBitmap(uri: Uri): ImageReadResult<Bitmap> {
        val rawResult = context.contentResolver.openInputStream(uri).use { stream ->
            ImageInputValidator.readBoundedBytes(stream)
        }
        return when (rawResult) {
            is ImageReadResult.Empty -> rawResult
            is ImageReadResult.Failure -> rawResult
            is ImageReadResult.Success -> when (val validated = ImageInputValidator.validateEncodedImage(rawResult.value)) {
                is ImageReadResult.Empty -> validated
                is ImageReadResult.Failure -> validated
                is ImageReadResult.Success -> decodeOrientedBitmap(validated.value)
            }
        }
    }

    private fun decodeOrientedBitmap(bytes: ByteArray): ImageReadResult<Bitmap> {
        val exifOrientation = try {
            ByteArrayInputStream(bytes).use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val dimCheck = ImageInputValidator.validateDimensions(bounds.outWidth, bounds.outHeight)
        if (dimCheck is ImageReadResult.Failure) {
            return dimCheck
        }

        val sampleSize = ImageInputValidator.computeInSampleSize(bounds.outWidth, bounds.outHeight)
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return ImageReadResult.Failure(
            code = ImageReadResult.FailureCode.CORRUPTED_STREAM,
            userMessage = "Gagal membaca piksel gambar."
        )

        val oriented = ExifOrientationHelper.applyExifOrientation(decoded, exifOrientation)
        return ImageReadResult.Success(oriented)
    }

    override fun createTempPhotoUri(): Uri {
        val photoDirectory = File(context.cacheDir, "camera_images")
        if (!photoDirectory.exists()) {
            check(photoDirectory.mkdirs()) {
                "Gagal membuat folder foto."
            }
        }
        val photoFile = File.createTempFile("chili_leaf_", ".jpg", photoDirectory)
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            photoFile
        )
    }
}
