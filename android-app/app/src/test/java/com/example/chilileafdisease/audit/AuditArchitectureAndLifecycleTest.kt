package com.example.chilileafdisease.audit

import android.graphics.Bitmap
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.example.chilileafdisease.GuideActivity
import com.example.chilileafdisease.HomeActivity
import com.example.chilileafdisease.InMemorySharedPreferences
import com.example.chilileafdisease.MainActivity
import com.example.chilileafdisease.TestDispatcherProvider
import com.example.chilileafdisease.createTestInspectionViewModel
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.data.ImageInputValidator
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.ui.InspectionUiState
import com.example.chilileafdisease.ui.InspectionViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditArchitectureAndLifecycleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        engine: LeafClassifierEngine = FakeLeafEngine("Fresh Leaf", 0.95f)
    ): InspectionViewModel {
        val repo = HistoryRepository(InMemorySharedPreferences(), tempFolder.newFolder(), TestDispatcherProvider(dispatcher))
        return createTestInspectionViewModel(
            historyStore = repo,
            dispatcher = dispatcher,
            engine = engine
        )
    }

    @Test
    fun audit_AND_01_10() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                assertNotNull(content)
                assertTrue(content.childCount > 0)
                assertTrue(containsComposeView(content))
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                assertNotNull(content)
                assertTrue(containsComposeView(content))
            }
        }
        ActivityScenario.launch(GuideActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                assertNotNull(content)
                assertTrue(containsComposeView(content))
            }
        }
    }

    private fun containsComposeView(group: ViewGroup): Boolean {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is ComposeView) return true
            if (child is ViewGroup && containsComposeView(child)) return true
        }
        return false
    }

    @Test
    fun audit_AND_02_10() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeEngine = FakeLeafEngine("Cercospora Leaf Spot", 0.91f)
        val viewModel = createViewModel(dispatcher, fakeEngine)

        viewModel.submitClassification(
            inputId = "jvm_input_001",
            loader = { ImageReadResult.Success("synthetic_token") },
            classifyBlock = { fakeEngine.predictWithoutBitmap() }
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is InspectionUiState.Result)
        val result = state as InspectionUiState.Result
        assertEquals("Cercospora Leaf Spot", result.prediction.label)
        assertEquals(1, fakeEngine.predictCalls.get())
    }

    @Test
    fun audit_AND_03_08() {
        val invalidBytes = "NOT_AN_IMAGE_PAYLOAD".toByteArray()
        val result = ImageInputValidator.validateEncodedImage(invalidBytes)

        assertTrue(result is ImageReadResult.Failure)
        val failure = result as ImageReadResult.Failure
        assertEquals(ImageReadResult.FailureCode.UNSUPPORTED_FORMAT, failure.code)
        assertTrue(failure.userMessage.isNotBlank())
    }

    @Test
    fun audit_AND_03_09() {
        val emptyResult = ImageInputValidator.readBoundedBytes(ByteArrayInputStream(ByteArray(0)))
        val nullStreamResult = ImageInputValidator.readBoundedBytes(null)

        assertTrue(emptyResult is ImageReadResult.Empty)
        assertTrue(nullStreamResult is ImageReadResult.Failure)
        assertEquals(
            ImageReadResult.FailureCode.IO_ERROR,
            (nullStreamResult as ImageReadResult.Failure).code
        )
    }

    @Test
    fun audit_AND_03_10() {
        val smallLimit = 1024
        val oversized = ByteArray(smallLimit + 512) { 0x55 }
        val bounded = ImageInputValidator.readBoundedBytes(
            ByteArrayInputStream(oversized),
            maxBytes = smallLimit
        )

        assertTrue(bounded is ImageReadResult.Failure)
        val failure = bounded as ImageReadResult.Failure
        assertEquals(ImageReadResult.FailureCode.OVERSIZED_PAYLOAD, failure.code)
        assertEquals(10 * 1024 * 1024, ImageInputValidator.MAX_IMAGE_BYTES)
    }

    @Test
    fun audit_AND_04_10() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sentinelLabel = "SENTINEL_FAKE_CLASS_04_10"
        val sentinelEngine = FakeLeafEngine(sentinelLabel, 0.88f)
        val viewModel = createViewModel(dispatcher, sentinelEngine)

        viewModel.submitClassification(
            inputId = "sentinel_req",
            loader = { ImageReadResult.Success(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)) },
            classifyBlock = { bitmap -> viewModel.injectedClassifierEngine().classify(bitmap) }
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as InspectionUiState.Result
        assertEquals(sentinelLabel, state.prediction.label)
        assertEquals(0.88f, state.prediction.confidence, 1e-5f)
        assertEquals(1, sentinelEngine.predictCalls.get())
    }

    @Test
    fun audit_AND_06_05() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)

        assertEquals(InspectionUiState.Idle, viewModel.uiState.value)
        viewModel.submitClassification(
            inputId = "old_input",
            loader = { ImageReadResult.Success("token") },
            classifyBlock = {
                PredictionResult("Fresh Leaf", 0.94f, mapOf("Fresh Leaf" to 0.94f))
            }
        )
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is InspectionUiState.Result)

        viewModel.resetToIdle()
        assertEquals(InspectionUiState.Idle, viewModel.uiState.value)
        assertEquals(null, viewModel.lastSubmittedInputId)
    }

    @Test
    fun audit_AND_06_06() {
        val viewModel = createViewModel(StandardTestDispatcher(), FakeLeafEngine("Anthracnose", 0.92f))

        val first = viewModel.injectedClassifierEngine()
        val second = viewModel.injectedClassifierEngine()

        assertTrue(first === second)
        assertEquals(1, viewModel.classifierLoadCount)
    }

    @Test
    fun audit_AND_06_07() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)

        viewModel.submitClassification(
            inputId = "leaf_photo_42",
            loader = { ImageReadResult.Success("token_42") },
            classifyBlock = {
                PredictionResult("Leaf Curl Disease", 0.93f, mapOf("Leaf Curl Disease" to 0.93f))
            }
        )
        advanceUntilIdle()

        val result = viewModel.uiState.value as InspectionUiState.Result
        assertEquals("leaf_photo_42", result.inputId)
        assertEquals("leaf_photo_42", viewModel.lastSubmittedInputId)
        assertEquals("Leaf Curl Disease", result.prediction.label)
    }

    @Test
    fun audit_AND_06_08() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)

        viewModel.submitClassification(
            inputId = "bad_input",
            loader = {
                ImageReadResult.Failure(
                    ImageReadResult.FailureCode.CORRUPTED_STREAM,
                    "File gambar rusak."
                )
            },
            classifyBlock = { error("Should not run") }
        )
        advanceUntilIdle()

        val errState = viewModel.uiState.value
        assertTrue(errState is InspectionUiState.Error)
        assertFalse(errState is InspectionUiState.Result)

        viewModel.resetToIdle()
        assertEquals(InspectionUiState.Idle, viewModel.uiState.value)
    }

    @Test
    fun audit_AND_06_09() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)

        viewModel.submitClassification(
            inputId = "active_leaf_99",
            loader = { ImageReadResult.Success("token_99") },
            classifyBlock = {
                PredictionResult("Anthracnose", 0.90f, mapOf("Anthracnose" to 0.90f))
            }
        )
        assertTrue(viewModel.uiState.value is InspectionUiState.Loading)

        advanceUntilIdle()
        val finalState = viewModel.uiState.value as InspectionUiState.Result
        assertEquals("active_leaf_99", finalState.inputId)
        assertEquals("Anthracnose", finalState.prediction.label)
        assertTrue(finalState.reportText.contains("Anthracnose"))
    }

    private class FakeLeafEngine(
        private val label: String,
        private val confidence: Float
    ) : LeafClassifierEngine {
        val predictCalls = AtomicInteger(0)

        fun predictWithoutBitmap(): PredictionResult {
            predictCalls.incrementAndGet()
            return PredictionResult(
                label = label,
                confidence = confidence,
                scores = mapOf(label to confidence)
            )
        }

        override suspend fun classify(
            bitmap: Bitmap,
            exifOrientation: Int
        ): PredictionResult = predictWithoutBitmap()

        override fun close() = Unit
    }
}
