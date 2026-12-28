package com.example.chilileafdisease.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.chilileafdisease.core.DefaultDispatcherProvider
import com.example.chilileafdisease.core.DispatcherProvider
import com.example.chilileafdisease.domain.HistoryRecord
import com.example.chilileafdisease.domain.HistoryStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repository tunggal (Single Source of Truth) untuk menyimpan dan membaca riwayat deteksi
 * beserta file foto hasil scan. Diinjeksi oleh Hilt (`@Inject constructor`) dan seluruh
 * fungsi publiknya 100% main-safe (`suspend` pada `dispatchers.io` atau `Flow`).
 */
@Singleton
class HistoryRepository internal constructor(
    private val prefs: SharedPreferences,
    private val photoDirectory: File,
    private val dispatchers: DispatcherProvider
) : HistoryStore {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        dispatchers: DispatcherProvider
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        photoDirectory = File(context.applicationContext.filesDir, PHOTO_DIR_NAME),
        dispatchers = dispatchers
    )

    internal constructor(
        prefs: SharedPreferences,
        photoDirectory: File
    ) : this(
        prefs = prefs,
        photoDirectory = photoDirectory,
        dispatchers = DefaultDispatcherProvider()
    )

    companion object {
        const val PREFS_NAME = "chilileaf_history"
        const val KEY_DETECTIONS = "detections"
        const val PHOTO_DIR_NAME = "history_photos"
        const val SCHEMA_VERSION = 1
        const val MAX_RECORDS = 30

        internal fun serializeRecords(
            records: List<HistoryRecord>,
            schemaVersion: Int = SCHEMA_VERSION
        ): String {
            return buildString {
                append("{\"schema_version\":")
                append(schemaVersion)
                append(",\"records\":[")
                records.forEachIndexed { index, record ->
                    if (index > 0) append(",")
                    val safeConfidence = if (record.confidence.isFinite()) {
                        record.confidence.coerceIn(0.0, 1.0)
                    } else {
                        0.0
                    }
                    val safePhotoName = sanitizeFileName(record.photoFileName)
                    append("{")
                    append("\"label\":\"").append(escapeJson(record.label)).append("\",")
                    append("\"confidence\":").append(
                        String.format(Locale.US, "%.6f", safeConfidence)
                    ).append(",")
                    append("\"timestamp\":").append(record.timestamp.coerceAtLeast(0L)).append(",")
                    append("\"photo_file\":\"").append(escapeJson(safePhotoName)).append("\"")
                    append("}")
                }
                append("]}")
            }
        }

        internal fun deserializeRecords(rawJson: String?): List<HistoryRecord> {
            if (rawJson.isNullOrBlank()) return emptyList()
            val trimmed = rawJson.trim()

            return try {
                val root = SimpleJsonParser(trimmed).parseValue()
                val rawRecords: List<*> = when (root) {
                    is Map<*, *> -> (root["records"] as? List<*>) ?: return emptyList()
                    is List<*> -> root
                    else -> return emptyList()
                }

                val result = mutableListOf<HistoryRecord>()
                for (item in rawRecords) {
                    val map = item as? Map<*, *> ?: continue
                    val rawLabel = (map["label"] as? String)?.trim().orEmpty()
                    if (rawLabel.isEmpty()) continue

                    val rawConfidence = (map["confidence"] as? Number)?.toDouble() ?: 0.0
                    val safeConfidence = if (rawConfidence.isFinite()) {
                        rawConfidence.coerceIn(0.0, 1.0)
                    } else {
                        0.0
                    }

                    val rawTimestamp = (map["timestamp"] as? Number)?.toLong() ?: 0L
                    val safeTimestamp = rawTimestamp.coerceAtLeast(0L)

                    val rawPhoto = (map["photo_file"] as? String).orEmpty()
                    val safePhoto = sanitizeFileName(rawPhoto)

                    result.add(
                        HistoryRecord(
                            label = rawLabel,
                            confidence = safeConfidence,
                            timestamp = safeTimestamp,
                            photoFileName = safePhoto
                        )
                    )
                }
                result
            } catch (_: Exception) {
                emptyList()
            }
        }

        internal fun sanitizeFileName(name: String): String {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return ""
            return File(trimmed).name
        }

        private fun escapeJson(value: String): String {
            return buildString(value.length) {
                for (ch in value) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        '\b' -> append("\\b")
                        '\u000C' -> append("\\f")
                        else -> {
                            if (ch.code < 0x20) {
                                append(String.format(Locale.US, "\\u%04x", ch.code))
                            } else {
                                append(ch)
                            }
                        }
                    }
                }
            }
        }
    }

    private val lock = Any()
    private val historyFlow = MutableStateFlow<List<HistoryRecord>>(emptyList())

    override fun observeHistory(): Flow<List<HistoryRecord>> = historyFlow.asStateFlow()

    override suspend fun getHistory(): List<HistoryRecord> = withContext(dispatchers.io) {
        synchronized(lock) {
            val loaded = readRecordsLocked()
            historyFlow.value = loaded
            loaded
        }
    }

    override suspend fun saveDetection(
        label: String,
        confidence: Double,
        bitmap: Bitmap,
        timestamp: Long
    ): HistoryRecord = withContext(dispatchers.io) {
        synchronized(lock) {
            val photoFileName = saveScanPhotoLocked(bitmap)
            recordDetectionLocked(
                label = label,
                confidence = confidence,
                photoFileName = photoFileName,
                timestamp = timestamp
            )
        }
    }

    override suspend fun recordDetection(
        label: String,
        confidence: Double,
        photoFileName: String,
        timestamp: Long
    ): HistoryRecord = withContext(dispatchers.io) {
        synchronized(lock) {
            recordDetectionLocked(
                label = label,
                confidence = confidence,
                photoFileName = photoFileName,
                timestamp = timestamp
            )
        }
    }

    suspend fun resolvePhotoFile(photoFileName: String): File? = withContext(dispatchers.io) {
        resolvePhotoFileSync(photoFileName)
    }

    override suspend fun loadPhotoThumbnail(photoFileName: String): Bitmap? = withContext(dispatchers.io) {
        val file = resolvePhotoFileSync(photoFileName) ?: return@withContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 300 || bounds.outHeight / sample > 300) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun deleteRecord(timestamp: Long, photoFileName: String): Boolean =
        withContext(dispatchers.io) {
            synchronized(lock) {
                val current = readRecordsLocked()
                val safeTargetPhoto = sanitizeFileName(photoFileName)
                val index = current.indexOfFirst { record ->
                    record.timestamp == timestamp &&
                        (safeTargetPhoto.isEmpty() || record.photoFileName == safeTargetPhoto)
                }
                if (index < 0) return@withContext false

                val removed = current[index]
                val updated = current.filterIndexed { i, _ -> i != index }
                val serialized = serializeRecords(updated, SCHEMA_VERSION)
                val saved = prefs.edit().putString(KEY_DETECTIONS, serialized).commit()
                if (saved) {
                    if (removed.photoFileName.isNotBlank()) {
                        File(photoDirectory, removed.photoFileName).delete()
                    }
                    historyFlow.value = updated
                }
                saved
            }
        }

    suspend fun cleanupTempCameraFiles(cameraDir: File, maxKeep: Int = 5): Int =
        withContext(dispatchers.io) {
            if (!cameraDir.exists() || !cameraDir.isDirectory) return@withContext 0
            val files = cameraDir.listFiles()
                ?.filter { it.isFile }
                ?.sortedByDescending { it.lastModified() }
                ?: return@withContext 0
            var deleted = 0
            for (file in files.drop(maxKeep.coerceAtLeast(0))) {
                if (file.delete()) {
                    deleted++
                }
            }
            deleted
        }

    override suspend fun clearHistory(): Boolean = withContext(dispatchers.io) {
        synchronized(lock) {
            val cleared = prefs.edit().remove(KEY_DETECTIONS).commit()
            if (cleared) {
                if (photoDirectory.exists()) {
                    photoDirectory.listFiles()?.forEach { file ->
                        if (file.isFile) {
                            file.delete()
                        }
                    }
                }
                historyFlow.value = emptyList()
            }
            cleared
        }
    }

    private fun readRecordsLocked(): List<HistoryRecord> {
        val raw = try {
            prefs.getString(KEY_DETECTIONS, null)
        } catch (_: Exception) {
            null
        }
        return deserializeRecords(raw)
    }

    private fun recordDetectionLocked(
        label: String,
        confidence: Double,
        photoFileName: String,
        timestamp: Long
    ): HistoryRecord {
        val previous = readRecordsLocked()
        val safeConfidence = if (confidence.isFinite()) {
            confidence.coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val newRecord = HistoryRecord(
            label = label.trim().ifEmpty { "Tidak diketahui" },
            confidence = safeConfidence,
            timestamp = timestamp.coerceAtLeast(0L),
            photoFileName = sanitizeFileName(photoFileName)
        )

        val keptPrevious = previous.take(MAX_RECORDS - 1)
        val evicted = previous.drop(MAX_RECORDS - 1)

        for (oldRecord in evicted) {
            if (oldRecord.photoFileName.isNotBlank()) {
                File(photoDirectory, oldRecord.photoFileName).delete()
            }
        }

        val updated = buildList(keptPrevious.size + 1) {
            add(newRecord)
            addAll(keptPrevious)
        }

        val serialized = serializeRecords(updated, SCHEMA_VERSION)
        prefs.edit().putString(KEY_DETECTIONS, serialized).apply()
        historyFlow.value = updated
        return newRecord
    }

    private fun resolvePhotoFileSync(photoFileName: String): File? {
        val safeName = sanitizeFileName(photoFileName)
        if (safeName.isEmpty()) return null
        val file = File(photoDirectory, safeName)
        return file.takeIf { it.isFile }
    }

    private fun saveScanPhotoLocked(bitmap: Bitmap): String {
        if (!photoDirectory.exists()) {
            check(photoDirectory.mkdirs()) {
                "Gagal membuat folder foto riwayat."
            }
        }

        val maxSide = maxOf(bitmap.width, bitmap.height)
        val scale = if (maxSide > 720) 720f / maxSide else 1f

        val smallBitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }

        val photoName = "scan_${UUID.randomUUID()}.jpg"
        val file = File(photoDirectory, photoName)

        try {
            val written = FileOutputStream(file).use { stream ->
                smallBitmap.compress(Bitmap.CompressFormat.JPEG, 82, stream)
            }
            if (!written) {
                file.delete()
                error("Gagal menyimpan foto deteksi.")
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally {
            if (smallBitmap !== bitmap) {
                smallBitmap.recycle()
            }
        }

        return photoName
    }
}
