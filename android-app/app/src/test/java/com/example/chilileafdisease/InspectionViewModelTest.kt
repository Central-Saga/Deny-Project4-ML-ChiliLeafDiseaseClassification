package com.example.chilileafdisease

import android.graphics.Bitmap
import android.net.Uri
import com.example.chilileafdisease.core.AppLogger
import com.example.chilileafdisease.core.DispatcherProvider
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.domain.CameraPhotoStorage
import com.example.chilileafdisease.domain.HistoryStore
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.ImageSourceReader
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.ui.InspectionUiState
import com.example.chilileafdisease.ui.InspectionViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    private val dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher()
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

internal class TestDispatcherProvider(
    private val dispatcher: CoroutineDispatcher
) : DispatcherProvider {
    override val main: CoroutineDispatcher = dispatcher
    override val default: CoroutineDispatcher = dispatcher
    override val io: CoroutineDispatcher = dispatcher
}

internal fun createTestInspectionViewModel(
    historyStore: HistoryStore,
    dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    engine: LeafClassifierEngine = object : LeafClassifierEngine {
        override suspend fun classify(bitmap: Bitmap, exifOrientation: Int): PredictionResult =
            PredictionResult("Fresh Leaf", 0.95f, mapOf("Fresh Leaf" to 0.95f))

        override fun close() = Unit
    },
    logger: AppLogger = AppLogger { _, _ -> Unit }
): InspectionViewModel {
    return InspectionViewModel(
        historyStore = historyStore,
        imageSourceReader = ImageSourceReader {
            ImageReadResult.Failure(ImageReadResult.FailureCode.IO_ERROR, "Test reader")
        },
        cameraPhotoStorage = CameraPhotoStorage { Uri.EMPTY },
        classifierEngine = engine,
        dispatcherProvider = TestDispatcherProvider(dispatcher),
        appLogger = logger
    )
}

class InspectionViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var repository: HistoryRepository
    private lateinit var viewModel: InspectionViewModel

    @Before
    fun setUp() {
        val prefs = InMemorySharedPreferences()
        val photoDir = tempFolder.newFolder("vm_photos")
        repository = HistoryRepository(prefs, photoDir, TestDispatcherProvider(Dispatchers.Unconfined))
        viewModel = createTestInspectionViewModel(repository)
    }

    @Test
    fun `initial state is Idle and transitions to Result when classification succeeds`() = runTest {
        assertEquals(InspectionUiState.Idle, viewModel.uiState.value)

        val expectedPrediction = PredictionResult(
            label = "Fresh__Leaf",
            confidence = 0.9642f,
            scores = mapOf(
                "Fresh__Leaf" to 0.9642f,
                "Chili__leaf_curl" to 0.0200f,
                "Chili__Cercospora_leaf_spot" to 0.0100f,
                "Chili__Anthracnose" to 0.0058f
            )
        )

        viewModel.submitClassification(
            inputId = "vm_test_001",
            loader = { ImageReadResult.Success("dummy_bitmap_token") },
            classifyBlock = { expectedPrediction },
            historySaveBlock = { result, _ ->
                repository.recordDetection(
                    label = result.label,
                    confidence = result.confidence.toDouble(),
                    photoFileName = "scan_vm.jpg",
                    timestamp = 1761662000000L
                )
            }
        ).join()

        val state = viewModel.uiState.value
        assertTrue(state is InspectionUiState.Result)
        val resultState = state as InspectionUiState.Result
        assertEquals("Fresh__Leaf", resultState.prediction.label)
        assertTrue(resultState.historySaved)
        assertEquals("Analisis berhasil diselesaikan", resultState.statusMessage)
        assertTrue(resultState.reportText.contains("HASIL KLASIFIKASI"))
        assertTrue(resultState.reportText.contains("KONDISI DAUN SEHAT"))

        val savedHistory = repository.getHistory()
        assertEquals(1, savedHistory.size)
        assertEquals("Fresh__Leaf", savedHistory[0].label)
    }

    @Test
    fun `transitions to Error state when image decoding or inference throws`() {
        viewModel.runClassificationPipeline<Any>(
            bitmapLoader = { error("File gambar rusak") },
            classifyBlock = { error("Should not reach") },
            historySaveBlock = { _, _ -> Unit }
        )

        val state = viewModel.uiState.value
        assertTrue(state is InspectionUiState.Error)
        val errorState = state as InspectionUiState.Error
        assertEquals("Gagal melakukan prediksi", errorState.statusMessage)
        assertTrue(errorState.detailMessage.contains("Gambar tidak dapat diproses"))
    }

    @Test
    fun `onActionCancelled preserves Result state when already displaying a prediction`() {
        val prediction = PredictionResult(
            label = "Chili__Anthracnose",
            confidence = 0.91f,
            scores = mapOf("Chili__Anthracnose" to 0.91f)
        )
        viewModel.runClassificationPipeline(
            bitmapLoader = { "token" },
            classifyBlock = { prediction },
            historySaveBlock = { _, _ -> Unit }
        )

        viewModel.onActionCancelled("Pemilihan gambar dibatalkan.")
        val state = viewModel.uiState.value
        assertTrue(state is InspectionUiState.Result)
        assertEquals("Pemilihan gambar dibatalkan.", (state as InspectionUiState.Result).statusMessage)
        assertEquals("Chili__Anthracnose", state.prediction.label)
    }
}
