package com.example.chilileafdisease.audit

import com.example.chilileafdisease.InMemorySharedPreferences
import com.example.chilileafdisease.TestDispatcherProvider
import com.example.chilileafdisease.core.AndroidAppLogger
import com.example.chilileafdisease.createTestInspectionViewModel
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.ui.InspectionUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditLoggingPrivacyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun audit_AND_10_08() = runTest {
        ShadowLog.reset()
        val sentinel = listOf("CHILI", "USER", "PHOTO", "SENTINEL", "98421").joinToString("_")
        val fakeUri = "content://media/external/images/$sentinel.jpg"
        val debugLogger = AndroidAppLogger.createForTest(isDebugEnabled = true)

        debugLogger.d("ChiliAudit", "Processing uri=$fakeUri")
        debugLogger.warn("ChiliAudit", "Failed file /storage/emulated/0/DCIM/$sentinel.jpg")
        debugLogger.e("ChiliAudit", "Decode failure for $sentinel", IllegalStateException("Bad image $fakeUri"))

        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = HistoryRepository(
            InMemorySharedPreferences(),
            tempFolder.newFolder("log_privacy"),
            TestDispatcherProvider(dispatcher)
        )
        val viewModel = createTestInspectionViewModel(
            historyStore = repo,
            dispatcher = dispatcher,
            logger = debugLogger
        )
        viewModel.submitClassification(
            inputId = fakeUri,
            loader = { ImageReadResult.Success("payload") },
            classifyBlock = {
                error("Inference failed for $fakeUri token=$sentinel")
                @Suppress("UNREACHABLE_CODE")
                PredictionResult("Fresh Leaf", 0.9f, mapOf("Fresh Leaf" to 0.9f))
            }
        )
        advanceUntilIdle()

        val logs = ShadowLog.getLogs()
        assertTrue("Debug logger harus mencatat entri yang sudah diredaksi", logs.isNotEmpty())
        val leaked = logs.filter { item ->
            item.tag.contains(sentinel) ||
                item.msg.contains(sentinel) ||
                (item.throwable?.toString()?.contains(sentinel) == true)
        }
        assertEquals(emptyList<ShadowLog.LogItem>(), leaked)
        assertTrue(viewModel.uiState.value is InspectionUiState.Error)
        assertFalse((viewModel.uiState.value as InspectionUiState.Error).detailMessage.contains(sentinel))

        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val nonCoreFiles = pkgRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.path.contains("${File.separator}core${File.separator}") }
            .toList()
        val directLogCalls = nonCoreFiles.filter { f ->
            Regex("""\bLog\.|\bprintln\(""").containsMatchIn(f.readText())
        }.map { it.name }
        assertEquals(emptyList<String>(), directLogCalls)
    }

    @Test
    fun releaseModeDisablesDebugLogsInShadowLog() {
        ShadowLog.reset()
        val releaseLogger = AndroidAppLogger.createForTest(isDebugEnabled = false)

        releaseLogger.d("ChiliAudit", "Debug message")
        releaseLogger.i("ChiliAudit", "Info message")
        releaseLogger.warn("ChiliAudit", "Warn message")
        releaseLogger.e("ChiliAudit", "Error message", IllegalStateException("internal"))

        assertTrue(ShadowLog.getLogs().isEmpty())
        assertEquals(0, ShadowLog.getLogs().size)
    }
}
