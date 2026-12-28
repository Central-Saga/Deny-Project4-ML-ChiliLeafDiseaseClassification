package com.example.chilileafdisease.audit

import android.content.SharedPreferences
import com.example.chilileafdisease.InMemorySharedPreferences
import com.example.chilileafdisease.MainDispatcherRule
import com.example.chilileafdisease.TestDispatcherProvider
import com.example.chilileafdisease.core.AppLogger
import com.example.chilileafdisease.createTestInspectionViewModel
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.data.ImageInputValidator
import com.example.chilileafdisease.domain.HistoryRecord
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.domain.RetryController
import com.example.chilileafdisease.ml.ChiliLeafClassifier
import com.example.chilileafdisease.ui.InspectionUiState
import com.example.chilileafdisease.ui.InspectionViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AuditStorageRecoveryAndDiagnosticsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testRepo(
        prefs: SharedPreferences = InMemorySharedPreferences(),
        photoDir: File = tempFolder.newFolder(),
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined
    ): HistoryRepository = HistoryRepository(prefs, photoDir, TestDispatcherProvider(dispatcher))

    private fun newViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        sink: (String) -> Unit = {}
    ): InspectionViewModel {
        val repo = testRepo(dispatcher = dispatcher)
        return createTestInspectionViewModel(
            historyStore = repo,
            dispatcher = dispatcher,
            logger = AppLogger { _, msg -> sink(msg) }
        )
    }

    private fun prediction(label: String, confidence: Float) =
        PredictionResult(label, confidence, mapOf(label to confidence))

    @Test
    fun audit_AND_10_06() = runTest {
        val viewModel = newViewModel(StandardTestDispatcher(testScheduler))
        viewModel.submitClassification(
            inputId = "storage_full_case",
            loader = { ImageReadResult.Success("payload") },
            classifyBlock = { prediction("Fresh Leaf", 0.95f) },
            historySaveBlock = { _, _ -> error("Penyimpanan penuh") }
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as InspectionUiState.Result
        assertFalse(state.historySaved)
        assertEquals("Analisis berhasil, tetapi riwayat gagal disimpan", state.statusMessage)
        assertTrue(state.reportText.contains("PANDUAN PENANGANAN AWAL"))
    }

    @Test
    fun audit_AND_10_07() = runTest {
        val prefs = InMemorySharedPreferences()
        val repo = testRepo(prefs, tempFolder.newFolder("recover_photos"))
        prefs.edit().putString(HistoryRepository.KEY_DETECTIONS, "{\"schema_version\":1,\"records\":[{\"lab").commit()

        assertTrue(repo.getHistory().isEmpty())
        repo.recordDetection("Anthracnose", 0.91, "scan_recover.jpg", 1000L)
        val recovered = repo.getHistory()
        assertEquals(1, recovered.size)
        assertEquals("Anthracnose", recovered[0].label)
    }

    @Test
    fun audit_AND_10_09() = runTest {
        val photoDir = tempFolder.newFolder("delete_photos")
        val repo = testRepo(InMemorySharedPreferences(), photoDir)
        val keepFile = File(photoDir, "scan_keep.jpg").apply { writeText("keep") }
        val dropFile = File(photoDir, "scan_drop.jpg").apply { writeText("drop") }
        repo.recordDetection("Fresh Leaf", 0.9, keepFile.name, 1000L)
        repo.recordDetection("Anthracnose", 0.8, dropFile.name, 2000L)

        assertTrue(repo.deleteRecord(2000L, dropFile.name))
        assertFalse(dropFile.exists())
        assertTrue(keepFile.exists())
        assertEquals(listOf("Fresh Leaf"), repo.getHistory().map { it.label })
        assertFalse(repo.deleteRecord(9999L))
    }

    @Test
    fun audit_AND_11_04() = runTest {
        val prefs = InMemorySharedPreferences()
        val photoDir = tempFolder.newFolder("reopen_photos")
        testRepo(prefs, photoDir).recordDetection("Leaf Curl Disease", 0.87, "scan_a.jpg", 5000L)

        val reopened = testRepo(prefs, photoDir).getHistory()
        assertEquals(1, reopened.size)
        assertEquals(HistoryRecord("Leaf Curl Disease", 0.87, 5000L, "scan_a.jpg"), reopened[0])
    }

    @Test
    fun audit_AND_11_05() = runTest {
        val prefs = InMemorySharedPreferences()
        val repo = testRepo(prefs, tempFolder.newFolder("migrate_photos"))
        val legacy = "[{\"label\":\"Cercospora Leaf Spot\",\"confidence\":0.9,\"timestamp\":100,\"photo_file\":\"scan_old.jpg\"}]"
        prefs.edit().putString(HistoryRepository.KEY_DETECTIONS, legacy).commit()

        repo.recordDetection("Fresh Leaf", 0.95, "scan_new.jpg", 200L)

        val raw = prefs.getString(HistoryRepository.KEY_DETECTIONS, null).orEmpty()
        assertTrue(raw.contains("\"schema_version\":${HistoryRepository.SCHEMA_VERSION}"))
        val migrated = repo.getHistory()
        assertEquals(listOf("Fresh Leaf", "Cercospora Leaf Spot"), migrated.map { it.label })
        assertEquals("scan_old.jpg", migrated[1].photoFileName)
    }

    @Test
    fun audit_AND_11_06() = runTest {
        val photoDir = tempFolder.newFolder("atomic_photos")
        val backing = InMemorySharedPreferences()
        val seeded = testRepo(backing, photoDir)
        val photo = File(photoDir, "scan_atomic.jpg").apply { writeText("img") }
        seeded.recordDetection("Anthracnose", 0.9, photo.name, 10L)

        val failingRepo = testRepo(CommitFailingPrefs(backing), photoDir)
        assertFalse(failingRepo.deleteRecord(10L, photo.name))
        assertTrue(photo.exists())
        assertEquals(1, seeded.getHistory().size)

        val serialized = HistoryRepository.serializeRecords(
            listOf(HistoryRecord("Fresh Leaf", Double.NaN, -5L, "../x.jpg"))
        )
        val parsed = HistoryRepository.deserializeRecords(serialized)
        assertEquals(0.0, parsed[0].confidence, 0.0)
        assertEquals("x.jpg", parsed[0].photoFileName)
    }

    @Test
    fun audit_AND_12_04() = runTest {
        val viewModel = newViewModel(StandardTestDispatcher(testScheduler))
        viewModel.submitClassification<String>(
            inputId = "first_bad",
            loader = { ImageReadResult.Failure(ImageReadResult.FailureCode.CORRUPTED_STREAM, "File rusak.") },
            classifyBlock = { prediction("Fresh Leaf", 0.9f) }
        )
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is InspectionUiState.Error)

        viewModel.submitClassification(
            inputId = "second_good",
            loader = { ImageReadResult.Success("ok") },
            classifyBlock = { prediction("Leaf Curl Disease", 0.93f) }
        )
        advanceUntilIdle()
        val result = viewModel.uiState.value as InspectionUiState.Result
        assertEquals("second_good", result.inputId)
        assertEquals("Leaf Curl Disease", result.prediction.label)
    }

    @Test
    fun audit_AND_12_05() {
        val controller = RetryController()
        val invocations = AtomicInteger(0)

        val outcome = controller.tryExecute { invocations.incrementAndGet() }

        assertTrue(outcome.isSuccess)
        assertEquals(1, invocations.get())
        assertEquals(1, controller.attempts)
    }

    @Test
    fun audit_AND_12_06() {
        val controller = RetryController(maxAttempts = 3)
        val invocations = AtomicInteger(0)
        repeat(3) { controller.tryExecute { invocations.incrementAndGet(); error("gagal") } }

        val blocked = controller.tryExecute { invocations.incrementAndGet() }

        assertFalse(controller.canRetry())
        assertTrue(blocked.isFailure)
        assertEquals(3, invocations.get())
        assertEquals(RetryController.MAX_RETRY_ATTEMPTS, controller.attempts)
        controller.reset()
        assertTrue(controller.canRetry())
    }

    @Test
    fun audit_AND_12_07() = runTest {
        val viewModel = newViewModel(StandardTestDispatcher(testScheduler))
        val gate = CompletableDeferred<Unit>()
        viewModel.submitClassification(
            inputId = "stale_request",
            loader = { ImageReadResult.Success("payload") },
            classifyBlock = {
                gate.await()
                prediction("Anthracnose", 0.9f)
            }
        )
        advanceUntilIdle()
        viewModel.onActionCancelled("Pemilihan gambar dibatalkan. Silakan pilih gambar lain.")
        val shown = viewModel.uiState.value as InspectionUiState.Error
        assertTrue(shown.statusMessage.contains("Silakan pilih gambar lain"))

        viewModel.resetToIdle()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(InspectionUiState.Idle, viewModel.uiState.value)
    }

    @Test
    fun audit_AND_12_08() {
        val viewModel = newViewModel(StandardTestDispatcher())
        viewModel.runClassificationPipeline<String>(
            bitmapLoader = {
                throw IllegalStateException(
                    "java.io.FileNotFoundException: /data/user/0/com.example.chilileafdisease/cache/camera_images/x.jpg\n\tat com.example.Foo.bar(Foo.kt:10)"
                )
            },
            classifyBlock = { prediction("Fresh Leaf", 0.9f) },
            historySaveBlock = { _, _ -> Unit }
        )

        val err = viewModel.uiState.value as InspectionUiState.Error
        assertFalse(err.detailMessage.contains("/data/"))
        assertFalse(err.detailMessage.contains("Exception"))
        assertFalse(err.detailMessage.contains("at com.example"))
        assertTrue(err.detailMessage.contains("Gambar tidak dapat diproses"))
    }

    @Test
    fun audit_AND_12_09() {
        val manifest = AuditRepoFiles.appFile("src/main/AndroidManifest.xml").readText()
        val labels = listOf("Anthracnose", "Cercospora Leaf Spot", "Fresh Leaf", "Leaf Curl Disease")
        val result = ChiliLeafClassifier.buildPrediction(labels, floatArrayOf(0.05f, 0.1f, 0.8f, 0.05f))

        assertFalse(manifest.contains("android.permission.INTERNET"))
        assertEquals("Fresh Leaf", result.label)
        assertEquals(0.8f, result.confidence, 1e-6f)
        assertEquals(4, result.scores.size)
    }

    @Test
    fun audit_AND_13_08() = runTest {
        val sinkEntries = Collections.synchronizedList(mutableListOf<String>())
        val viewModel = newViewModel(StandardTestDispatcher(testScheduler)) { sinkEntries.add(it) }
        val sentinel = listOf("LEAF", "SENTINEL", (1300 + 8).toString()).joinToString("_")

        viewModel.submitClassification(
            inputId = "diag_case",
            loader = { ImageReadResult.Success("payload") },
            classifyBlock = { error("Model gagal token=$sentinel") }
        )
        advanceUntilIdle()

        assertEquals(1, sinkEntries.size)
        assertTrue(sinkEntries.none { it.contains(sentinel) })
        val err = viewModel.uiState.value as InspectionUiState.Error
        assertFalse(err.detailMessage.contains(sentinel))
    }

    @Test
    fun audit_AND_15_06() {
        val sample = ImageInputValidator.computeInSampleSize(4000, 3000)

        assertEquals(4, sample)
        assertTrue(4000 / sample <= ImageInputValidator.MAX_DECODE_SIDE_PX)
        assertEquals(1, ImageInputValidator.computeInSampleSize(800, 600))
        assertThrows(IllegalArgumentException::class.java) {
            ImageInputValidator.computeInSampleSize(0, 100)
        }
    }

    @Test
    fun audit_AND_15_07() = runTest {
        val repo = testRepo(InMemorySharedPreferences(), tempFolder.newFolder("cap_photos"))
        repeat(HistoryRepository.MAX_RECORDS + 10) { i ->
            repo.recordDetection("Fresh Leaf", 0.9, "", i.toLong())
        }

        val history = repo.getHistory()
        assertEquals(HistoryRepository.MAX_RECORDS, history.size)
        assertEquals((HistoryRepository.MAX_RECORDS + 9).toLong(), history.first().timestamp)
    }

    @Test
    fun audit_AND_15_08() = runTest {
        val cameraDir = tempFolder.newFolder("camera_images")
        val repo = testRepo(InMemorySharedPreferences(), tempFolder.newFolder("hp"))
        repeat(8) { i ->
            File(cameraDir, "chili_leaf_$i.jpg").apply {
                writeText("x")
                setLastModified(1_000_000L + i * 1000L)
            }
        }

        val deleted = repo.cleanupTempCameraFiles(cameraDir, maxKeep = 5)

        assertEquals(3, deleted)
        assertEquals(5, cameraDir.listFiles()?.size ?: -1)
        assertTrue(File(cameraDir, "chili_leaf_7.jpg").exists())
        assertFalse(File(cameraDir, "chili_leaf_0.jpg").exists())
    }

    @Test
    fun audit_AND_19_05() {
        val manifest = AuditRepoFiles.appFile("src/main/AndroidManifest.xml").readText()
        val activeUsesPerm = Regex("""<uses-permission\b[^>]*>""")
            .findAll(manifest)
            .map { it.value }
            .filterNot { it.contains("""tools:node="remove"""") }
            .toList()

        assertFalse(manifest.contains("android.permission.INTERNET"))
        assertTrue(activeUsesPerm.none { it.contains("ACCESS_NETWORK_STATE") })
        assertFalse(manifest.contains("usesCleartextTraffic=\"true\""))
    }

    @Test
    fun audit_AND_19_06() {
        val manifest = AuditRepoFiles.appFile("src/main/AndroidManifest.xml").readText()
        val exportedTrue = Regex("android:exported=\"true\"").findAll(manifest).count()

        assertEquals(1, exportedTrue)
        assertTrue(Regex("\\.MainActivity\"\\s+android:exported=\"false\"").containsMatchIn(manifest))
        assertTrue(Regex("FileProvider\"[\\s\\S]*?android:exported=\"false\"").containsMatchIn(manifest))
        assertTrue(manifest.contains("android:grantUriPermissions=\"true\""))
    }

    @Test
    fun audit_AND_19_07() {
        assertEquals("passwd", HistoryRepository.sanitizeFileName("../../etc/passwd"))
        assertEquals("scan.jpg", HistoryRepository.sanitizeFileName("  /sdcard/DCIM/scan.jpg "))
        assertEquals("", HistoryRepository.sanitizeFileName("   "))
    }

    @Test
    fun audit_AND_19_08() = runTest {
        val base = tempFolder.newFolder("private_base")
        val photoDir = File(base, HistoryRepository.PHOTO_DIR_NAME).apply { mkdirs() }
        File(base, "outside_secret.txt").writeText("secret")
        File(photoDir, "scan_inside.jpg").writeText("img")
        val repo = testRepo(InMemorySharedPreferences(), photoDir)

        assertNull(repo.resolvePhotoFile("../outside_secret.txt"))
        assertEquals("scan_inside.jpg", repo.resolvePhotoFile("scan_inside.jpg")?.name)
        assertEquals("history_photos", HistoryRepository.PHOTO_DIR_NAME)
    }

    @Test
    fun audit_AND_20_10() {
        val workflow = AuditRepoFiles.repoFile(".github/workflows/android-ci.yml").readText()

        assertTrue(workflow.contains("testDebugUnitTest"))
        assertTrue(workflow.contains("connectedDebugAndroidTest"))
        assertTrue(workflow.contains("test-results/testDebugUnitTest"))
    }

    /** SharedPreferences yang selalu gagal commit untuk menguji tidak ada sukses palsu. */
    private class CommitFailingPrefs(private val delegate: SharedPreferences) : SharedPreferences by delegate {
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = this
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float) = this
            override fun putBoolean(key: String?, value: Boolean) = this
            override fun remove(key: String?) = this
            override fun clear() = this
            override fun commit(): Boolean = false
            override fun apply() = Unit
        }
    }
}
