package com.example.chilileafdisease.audit

import android.graphics.Bitmap
import com.example.chilileafdisease.InMemorySharedPreferences
import com.example.chilileafdisease.MainDispatcherRule
import com.example.chilileafdisease.TestDispatcherProvider
import com.example.chilileafdisease.createTestInspectionViewModel
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.ml.ChiliLeafClassifier
import com.example.chilileafdisease.ui.InspectionUiState
import com.example.chilileafdisease.ui.InspectionViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditConcurrencyAndStateTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): InspectionViewModel {
        val repo = HistoryRepository(InMemorySharedPreferences(), tempFolder.newFolder(), TestDispatcherProvider(dispatcher))
        return createTestInspectionViewModel(repo, dispatcher)
    }

    @Test
    fun audit_AND_05_05() = runTest {
        val callerThreadName = Thread.currentThread().name
        val workerThreadName = AtomicReference<String>("")
        val doneLatch = CountDownLatch(1)
        val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "chili-audit-worker-thread")
        }
        val dispatcher = workerExecutor.asCoroutineDispatcher()
        try {
            val viewModel = newViewModel(dispatcher)
            viewModel.submitClassification(
                inputId = "off_main_decode",
                loader = {
                    workerThreadName.set(Thread.currentThread().name)
                    ImageReadResult.Success("decoded_payload")
                },
                classifyBlock = {
                    val result = PredictionResult(
                        label = "Fresh Leaf",
                        confidence = 0.96f,
                        scores = mapOf("Fresh Leaf" to 0.96f)
                    )
                    doneLatch.countDown()
                    result
                }
            )
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
            assertTrue(workerThreadName.get().startsWith("chili-audit-worker-thread"))
            assertNotEquals(callerThreadName, workerThreadName.get())
        } finally {
            dispatcher.close()
            workerExecutor.shutdownNow()
        }
    }

    @Test
    fun audit_AND_05_06() = runTest {
        val callerThreadName = Thread.currentThread().name
        val dispatchCount = AtomicInteger(0)
        val executedThreadName = AtomicReference<String>("")
        val mlExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "chili-ml-injected-dispatcher")
        }
        val delegateDispatcher = mlExecutor.asCoroutineDispatcher()
        val trackingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount.incrementAndGet()
                delegateDispatcher.dispatch(context, block)
            }
        }
        try {
            val classifier = ChiliLeafClassifier(trackingDispatcher) { _, _ ->
                executedThreadName.set(Thread.currentThread().name)
                PredictionResult(
                    label = "Anthracnose",
                    confidence = 0.94f,
                    scores = mapOf("Anthracnose" to 0.94f)
                )
            }
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val result = classifier.classify(bitmap)

            assertTrue(dispatchCount.get() >= 1)
            assertTrue(executedThreadName.get().startsWith("chili-ml-injected-dispatcher"))
            assertNotEquals(callerThreadName, executedThreadName.get())
            assertEquals("Anthracnose", result.label)
            assertEquals(0.94f, result.confidence, 1e-6f)
        } finally {
            delegateDispatcher.close()
            mlExecutor.shutdownNow()
        }
    }

    @Test
    fun audit_AND_05_07() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = newViewModel(dispatcher)
        val gateA = CompletableDeferred<Unit>()
        val startedA = CompletableDeferred<Unit>()

        val jobA = viewModel.submitClassification(
            inputId = "input_A",
            loader = { ImageReadResult.Success("payload_A") },
            classifyBlock = {
                startedA.complete(Unit)
                gateA.await()
                PredictionResult(
                    label = "Anthracnose",
                    confidence = 0.81f,
                    scores = mapOf("Anthracnose" to 0.81f)
                )
            }
        )
        advanceUntilIdle()
        assertTrue(startedA.isCompleted)

        val jobB = viewModel.submitClassification(
            inputId = "input_B",
            loader = { ImageReadResult.Success("payload_B") },
            classifyBlock = {
                PredictionResult(
                    label = "Fresh Leaf",
                    confidence = 0.97f,
                    scores = mapOf("Fresh Leaf" to 0.97f)
                )
            }
        )

        gateA.complete(Unit)
        advanceUntilIdle()

        assertTrue(jobA.isCancelled)
        assertTrue(jobB.isCompleted)
        val state = viewModel.uiState.value as InspectionUiState.Result
        assertEquals("input_B", state.inputId)
        assertEquals("Fresh Leaf", state.prediction.label)
    }

    @Test
    fun audit_AND_05_08() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = newViewModel(dispatcher)
        val gate = CompletableDeferred<Unit>()

        viewModel.submitClassification(
            inputId = "leaving_screen_input",
            loader = { ImageReadResult.Success("payload") },
            classifyBlock = {
                gate.await()
                PredictionResult(
                    label = "Leaf Curl Disease",
                    confidence = 0.92f,
                    scores = mapOf("Leaf Curl Disease" to 0.92f)
                )
            }
        )
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is InspectionUiState.Loading)

        viewModel.clearForTest()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.isViewModelCleared())
        assertFalse(viewModel.uiState.value is InspectionUiState.Result)
    }

    @Test
    fun audit_AND_05_09() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = newViewModel(dispatcher)

        repeat(4) { idx ->
            viewModel.submitClassification(
                inputId = "req_$idx",
                loader = { ImageReadResult.Success("payload_$idx") },
                classifyBlock = {
                    PredictionResult(
                        label = "Cercospora Leaf Spot",
                        confidence = 0.89f,
                        scores = mapOf("Cercospora Leaf Spot" to 0.89f)
                    )
                }
            )
            advanceUntilIdle()
        }

        assertTrue(viewModel.getPeakConcurrentInferences() <= InspectionViewModel.MAX_CONCURRENT_INFERENCES)
        assertTrue(viewModel.getPeakQueuedRequests() <= InspectionViewModel.MAX_QUEUED_REQUESTS)
        assertEquals("req_3", (viewModel.uiState.value as InspectionUiState.Result).inputId)
    }

    @Test
    fun audit_AND_05_10() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = newViewModel(dispatcher)
        val releaseA = CompletableDeferred<Unit>()

        val jobA = viewModel.submitClassification(
            inputId = "failing_A",
            loader = { ImageReadResult.Success("payload_A") },
            classifyBlock = {
                releaseA.await()
                error("Late failure from cancelled request A")
            }
        )
        advanceUntilIdle()
        assertTrue(jobA.isActive)

        val jobB = viewModel.submitClassification(
            inputId = "healthy_B",
            loader = { ImageReadResult.Success("payload_B") },
            classifyBlock = {
                PredictionResult(
                    label = "Fresh Leaf",
                    confidence = 0.95f,
                    scores = mapOf("Fresh Leaf" to 0.95f)
                )
            }
        )

        releaseA.complete(Unit)
        advanceUntilIdle()

        assertTrue(jobA.isCancelled)
        assertTrue(jobB.isCompleted)
        val finalState = viewModel.uiState.value
        assertTrue(finalState is InspectionUiState.Result)
        assertEquals("healthy_B", (finalState as InspectionUiState.Result).inputId)
        assertEquals("Fresh Leaf", finalState.prediction.label)
    }

    @Test
    fun cancellationExceptionIsPropagatedAndNeverTurnsIntoErrorState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = newViewModel(dispatcher)

        val job = viewModel.submitClassification(
            inputId = "cancelled_during_save",
            loader = { ImageReadResult.Success("payload") },
            classifyBlock = {
                PredictionResult("Fresh Leaf", 0.96f, mapOf("Fresh Leaf" to 0.96f))
            },
            historySaveBlock = { _, _ ->
                throw CancellationException("Parent scope cancelled")
            }
        )
        advanceUntilIdle()

        assertTrue(job.isCancelled)
        assertFalse(viewModel.uiState.value is InspectionUiState.Error)
        assertFalse(viewModel.uiState.value is InspectionUiState.Result)
    }
}
