package com.example.chilileafdisease.audit

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.chilileafdisease.ChiliLeafClassifier
import com.example.chilileafdisease.DiagnosticRedactor
import com.example.chilileafdisease.HistoryRepository
import com.example.chilileafdisease.HomeActivity
import com.example.chilileafdisease.ImageInputValidator
import com.example.chilileafdisease.ImageReadResult
import com.example.chilileafdisease.InMemorySharedPreferences
import com.example.chilileafdisease.InspectionUiState
import com.example.chilileafdisease.InspectionViewModel
import com.example.chilileafdisease.MainActivity
import com.example.chilileafdisease.NavigationGuard
import com.example.chilileafdisease.R
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditInputValidationAndA11yTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): InspectionViewModel {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = HistoryRepository(InMemorySharedPreferences(), tempFolder.newFolder())
        return InspectionViewModel(
            application = app,
            historyRepository = repo,
            backgroundExecutor = Executor { it.run() },
            workerDispatcher = dispatcher,
            diagnosticSink = {}
        )
    }

    @Test
    fun audit_AND_07_03() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)
        val classifyCalls = AtomicInteger(0)

        viewModel.submitClassification(
            inputId = "empty_input",
            loader = { ImageInputValidator.validateEncodedImage(ByteArray(0)) },
            classifyBlock = {
                classifyCalls.incrementAndGet()
                ChiliLeafClassifier.PredictionResult("Fresh Leaf", 0.9f, mapOf("Fresh Leaf" to 0.9f))
            }
        )
        advanceUntilIdle()

        assertEquals(0, classifyCalls.get())
        val state = viewModel.uiState.value
        assertTrue(state is InspectionUiState.Error)
        assertTrue((state as InspectionUiState.Error).detailMessage.isNotBlank())
    }

    @Test
    fun audit_AND_07_04() {
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)

        val jpegCheck = ImageInputValidator.validateEncodedImage(jpegBytes)
        val pngCheck = ImageInputValidator.validateEncodedImage(pngBytes)
        val dimCheck = ImageInputValidator.validateDimensions(640, 480)

        assertTrue(jpegCheck is ImageReadResult.Success)
        assertTrue(pngCheck is ImageReadResult.Success)
        assertTrue(dimCheck is ImageReadResult.Success)
    }

    @Test
    fun audit_AND_07_05() {
        val oversizedDim = ImageInputValidator.validateDimensions(12000, 12000)
        val tinyDim = ImageInputValidator.validateDimensions(4, 4)
        val oversizedPayload = ImageInputValidator.validateEncodedImage(
            ByteArray(2048) { 0xFF.toByte() },
            maxBytes = 1024
        )

        assertTrue(oversizedDim is ImageReadResult.Failure)
        assertTrue(tinyDim is ImageReadResult.Failure)
        assertTrue(oversizedPayload is ImageReadResult.Failure)
        assertEquals(
            ImageReadResult.FailureCode.OVERSIZED_PAYLOAD,
            (oversizedPayload as ImageReadResult.Failure).code
        )
    }

    @Test
    fun audit_AND_07_06() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)

        viewModel.submitClassification(
            inputId = "valid_before_cancel",
            loader = { ImageReadResult.Success("token") },
            classifyBlock = {
                ChiliLeafClassifier.PredictionResult("Fresh Leaf", 0.95f, mapOf("Fresh Leaf" to 0.95f))
            }
        )
        advanceUntilIdle()

        viewModel.onActionCancelled("Pemilihan gambar dibatalkan.")
        val state = viewModel.uiState.value
        assertTrue(state is InspectionUiState.Result)
        assertEquals("Pemilihan gambar dibatalkan.", (state as InspectionUiState.Result).statusMessage)
        assertEquals("Fresh Leaf", state.prediction.label)
    }

    @Test
    fun audit_AND_07_07() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)

        viewModel.submitClassification(
            inputId = "tap_1",
            loader = { ImageReadResult.Success("payload_1") },
            classifyBlock = {
                ChiliLeafClassifier.PredictionResult("Anthracnose", 0.85f, mapOf("Anthracnose" to 0.85f))
            }
        )
        viewModel.submitClassification(
            inputId = "tap_2",
            loader = { ImageReadResult.Success("payload_2") },
            classifyBlock = {
                ChiliLeafClassifier.PredictionResult("Fresh Leaf", 0.96f, mapOf("Fresh Leaf" to 0.96f))
            }
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as InspectionUiState.Result
        assertEquals("tap_2", state.inputId)
        assertEquals("Fresh Leaf", state.prediction.label)
    }

    @Test
    fun audit_AND_07_10() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)
        val decodeCalls = AtomicInteger(0)
        val tensorAllocations = AtomicInteger(0)

        val invalidBytes = "CORRUPT_HEADER_DATA".toByteArray()
        viewModel.submitClassification(
            inputId = "rejected_corrupt",
            loader = {
                when (val validated = ImageInputValidator.validateEncodedImage(invalidBytes)) {
                    is ImageReadResult.Success -> {
                        decodeCalls.incrementAndGet()
                        ImageReadResult.Success(validated.value)
                    }
                    is ImageReadResult.Empty -> validated
                    is ImageReadResult.Failure -> validated
                }
            },
            classifyBlock = {
                tensorAllocations.incrementAndGet()
                ChiliLeafClassifier.PredictionResult("Fresh Leaf", 0.9f, mapOf("Fresh Leaf" to 0.9f))
            }
        )
        advanceUntilIdle()

        assertEquals(0, decodeCalls.get())
        assertEquals(0, tensorAllocations.get())
        assertTrue(viewModel.uiState.value is InspectionUiState.Error)
    }

    @Test
    fun audit_AND_08_02() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val goDetect = activity.findViewById<Button>(R.id.btnGoDetect)
                val navHome = activity.findViewById<View>(R.id.navHome)
                assertTrue(goDetect.text.toString().isNotBlank())
                assertTrue(!navHome.contentDescription.isNullOrBlank())
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                assertEquals(0, countImagesWithoutDescription(root))
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val selectBtn = activity.findViewById<Button>(R.id.btnSelectImage)
                val cameraBtn = activity.findViewById<Button>(R.id.btnTakePhoto)
                assertTrue(selectBtn.text.toString().isNotBlank())
                assertTrue(cameraBtn.text.toString().isNotBlank())
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                assertEquals(0, countImagesWithoutDescription(root))
            }
        }
    }

    @Test
    fun audit_AND_09_03() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = createViewModel(dispatcher)
        val classifyCalls = AtomicInteger(0)
        val nav = NavigationGuard.BackStackController(NavigationGuard.Route.HOME)

        nav.navigateTo(NavigationGuard.Route.DETECT)
        viewModel.submitClassification(
            inputId = "leaf_return_test",
            loader = { ImageReadResult.Success("token") },
            classifyBlock = {
                classifyCalls.incrementAndGet()
                ChiliLeafClassifier.PredictionResult("Anthracnose", 0.93f, mapOf("Anthracnose" to 0.93f))
            }
        )
        advanceUntilIdle()

        nav.navigateTo(NavigationGuard.Route.GUIDE)
        val returnedRoute = nav.popBack()

        assertEquals(NavigationGuard.Route.DETECT, returnedRoute)
        assertEquals(1, classifyCalls.get())
        assertEquals("Anthracnose", (viewModel.uiState.value as InspectionUiState.Result).prediction.label)
    }

    @Test
    fun audit_AND_09_04() {
        val nav = NavigationGuard.BackStackController(NavigationGuard.Route.HOME)
        nav.navigateTo(NavigationGuard.Route.DETECT)
        nav.navigateTo(NavigationGuard.Route.HISTORY)

        assertEquals(NavigationGuard.Route.HISTORY, nav.current)
        assertEquals(NavigationGuard.Route.DETECT, nav.popBack())
        assertEquals(NavigationGuard.Route.HOME, nav.popBack())
        assertEquals(NavigationGuard.Route.HOME, nav.popBack())
        assertEquals(1, nav.size)
    }

    @Test
    fun audit_AND_09_07() {
        assertEquals(NavigationGuard.Route.DETECT, NavigationGuard.resolveDeepLink("chilileaf://detect"))
        assertNull(NavigationGuard.resolveDeepLink("file:///etc/passwd"))
        assertNull(NavigationGuard.resolveDeepLink("javascript:alert(1)"))
        assertNull(NavigationGuard.resolveDeepLink("chilileaf://detect/../admin"))
        assertNull(NavigationGuard.resolveDeepLink("chilileaf://unknown_route"))
        assertNull(NavigationGuard.resolveDeepLink(""))
    }

    @Test
    fun audit_AND_09_08() {
        val privatePayload =
            "File /data/user/0/com.example.chilileafdisease/files/history_photos/scan_1.jpg secret=INTERNAL_PRIVATE_99"
        val redacted = DiagnosticRedactor.redact(privatePayload)

        assertNotNull(redacted)
        assertFalse(redacted.contains("/data/user/0/"))
        assertFalse(redacted.contains("INTERNAL_PRIVATE_99"))
        assertTrue(redacted.contains("[PATH_REDACTED]"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    private fun countImagesWithoutDescription(view: View): Int {
        var missing = 0
        if (view is ImageView && view.contentDescription.isNullOrBlank()) {
            missing++
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                missing += countImagesWithoutDescription(view.getChildAt(i))
            }
        }
        return missing
    }
}
