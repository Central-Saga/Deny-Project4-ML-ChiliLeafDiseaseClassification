package com.example.chilileafdisease.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chilileafdisease.core.AppLogger
import com.example.chilileafdisease.core.DiagnosticRedactor
import com.example.chilileafdisease.core.DispatcherProvider
import com.example.chilileafdisease.domain.AbstainPolicy
import com.example.chilileafdisease.domain.CameraPhotoStorage
import com.example.chilileafdisease.domain.ClassificationResult
import com.example.chilileafdisease.domain.HistoryStore
import com.example.chilileafdisease.domain.ImageReadResult
import com.example.chilileafdisease.domain.ImageSourceReader
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.domain.PredictionResult
import com.example.chilileafdisease.domain.TreatmentAdvisor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * State UI eksplisit untuk layar inspeksi penyakit daun cabai ([InspectionScreen]).
 */
sealed interface InspectionUiState {
    data object Idle : InspectionUiState

    data class Loading(
        val statusMessage: String = "Memproses gambar..."
    ) : InspectionUiState

    data class Result(
        val bitmap: Bitmap?,
        val prediction: PredictionResult,
        val reportText: String,
        val statusMessage: String,
        val historySaved: Boolean,
        val inputId: String = ""
    ) : InspectionUiState

    data class Error(
        val statusMessage: String,
        val detailMessage: String = ""
    ) : InspectionUiState
}

/**
 * ViewModel MVVM murni (tanpa `Context`, `Activity`, `View`, atau objek kamera)
 * yang mengelola state inspeksi ([InspectionUiState]), kebijakan *latest-wins* deterministik,
 * pembatalan job lama, batas konkurensi, dan penyimpanan riwayat melalui [HistoryStore].
 */
@HiltViewModel
class InspectionViewModel @Inject constructor(
    private val historyStore: HistoryStore,
    private val imageSourceReader: ImageSourceReader,
    private val cameraPhotoStorage: CameraPhotoStorage,
    private val classifierEngine: LeafClassifierEngine,
    private val dispatcherProvider: DispatcherProvider,
    private val appLogger: AppLogger
) : ViewModel() {

    companion object {
        const val MAX_CONCURRENT_INFERENCES: Int = 1
        const val MAX_QUEUED_REQUESTS: Int = 1
    }

    private val workerDispatcher: CoroutineDispatcher = dispatcherProvider.default

    private val _uiState = MutableStateFlow<InspectionUiState>(InspectionUiState.Idle)
    val uiState: StateFlow<InspectionUiState> = _uiState.asStateFlow()

    @Volatile
    var classifierLoadCount: Int = 1
        private set

    var pendingCameraUri: Uri? = null

    private val latestRequestId = AtomicLong(0L)
    private val cleared = AtomicBoolean(false)
    private val activeInferences = AtomicInteger(0)
    private val peakConcurrentInferences = AtomicInteger(0)
    private val queuedRequests = AtomicInteger(0)
    private val peakQueuedRequests = AtomicInteger(0)
    private val inferenceSemaphore = Semaphore(MAX_CONCURRENT_INFERENCES)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    var lastSubmittedInputId: String? = null
        private set

    fun getPeakConcurrentInferences(): Int = peakConcurrentInferences.get()

    fun getPeakQueuedRequests(): Int = peakQueuedRequests.get()

    fun isViewModelCleared(): Boolean = cleared.get()

    suspend fun createTempCameraUri(): Uri {
        val photoUri = cameraPhotoStorage.createTempPhotoUri()
        pendingCameraUri = photoUri
        return photoUri
    }

    fun classifyImage(uri: Uri): Job {
        return submitClassification(
            inputId = uri.toString(),
            loader = { imageSourceReader.readBitmap(uri) },
            classifyBlock = { bitmap -> classifierEngine.classify(bitmap) },
            historySaveBlock = { result, bitmap ->
                historyStore.saveDetection(
                    label = result.label,
                    confidence = result.confidence.toDouble(),
                    bitmap = bitmap
                )
            }
        )
    }

    fun resetToIdle() {
        latestRequestId.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        lastSubmittedInputId = null
        _uiState.value = InspectionUiState.Idle
    }

    fun <T> submitClassification(
        inputId: String,
        loader: suspend () -> ImageReadResult<T>,
        classifyBlock: suspend (T) -> PredictionResult,
        historySaveBlock: suspend (PredictionResult, T) -> Any? = { _, _ -> Unit }
    ): Job {
        if (cleared.get()) {
            return Job().apply { cancel() }
        }
        val requestId = latestRequestId.incrementAndGet()
        lastSubmittedInputId = inputId
        activeJob?.cancel()
        _uiState.value = InspectionUiState.Loading("Memproses gambar...")

        val job = viewModelScope.launch(workerDispatcher) {
            val currentQueued = queuedRequests.incrementAndGet()
            updatePeak(peakQueuedRequests, currentQueued)
            val dequeued = AtomicBoolean(false)
            try {
                withContext(workerDispatcher) {
                    inferenceSemaphore.withPermit {
                        if (dequeued.compareAndSet(false, true)) {
                            queuedRequests.decrementAndGet()
                        }
                        executeLockedClassification(
                            requestId = requestId,
                            inputId = inputId,
                            loader = loader,
                            classifyBlock = classifyBlock,
                            historySaveBlock = historySaveBlock
                        )
                    }
                }
            } catch (ce: CancellationException) {
                if (dequeued.compareAndSet(false, true)) {
                    queuedRequests.decrementAndGet()
                }
                throw ce
            } catch (e: Exception) {
                val redactedLog = DiagnosticRedactor.redact(
                    "Classification error: ${e.javaClass.simpleName}: ${e.message.orEmpty()}"
                )
                appLogger.warn("InspectionViewModel", redactedLog)
                publishIfLatest(requestId) {
                    InspectionUiState.Error(
                        statusMessage = "Gagal melakukan prediksi",
                        detailMessage = DiagnosticRedactor.sanitizeForUi(e)
                    )
                }
            }
        }
        activeJob = job
        return job
    }

    private suspend fun <T> executeLockedClassification(
        requestId: Long,
        inputId: String,
        loader: suspend () -> ImageReadResult<T>,
        classifyBlock: suspend (T) -> PredictionResult,
        historySaveBlock: suspend (PredictionResult, T) -> Any?
    ) {
        val currentActive = activeInferences.incrementAndGet()
        updatePeak(peakConcurrentInferences, currentActive)
        try {
            if (!isLatestRequest(requestId)) return
            when (val readResult = loader()) {
                is ImageReadResult.Empty -> publishIfLatest(requestId) {
                    InspectionUiState.Error("Input gambar kosong", readResult.reason)
                }
                is ImageReadResult.Failure -> publishIfLatest(requestId) {
                    InspectionUiState.Error("Gagal melakukan prediksi", readResult.userMessage)
                }
                is ImageReadResult.Success -> {
                    if (!isLatestRequest(requestId)) return
                    val prediction = classifyBlock(readResult.value)
                    if (!isLatestRequest(requestId)) return
                    val outcome = AbstainPolicy.toClassificationResult(
                        prediction = prediction,
                        threshold = classifierEngine.confidenceThreshold
                    )
                    when (outcome) {
                        is ClassificationResult.Failure -> publishIfLatest(requestId) {
                            InspectionUiState.Error(
                                statusMessage = "Gagal melakukan prediksi",
                                detailMessage = outcome.message
                            )
                        }
                        is ClassificationResult.Confident,
                        is ClassificationResult.Uncertain -> {
                            val reportText = TreatmentAdvisor.formatPredictionReport(prediction)
                            val historySaved = try {
                                historySaveBlock(prediction, readResult.value)
                                true
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                false
                            }
                            val statusMessage = when {
                                outcome is ClassificationResult.Uncertain && historySaved ->
                                    "Hasil belum cukup yakin — foto ulang disarankan"
                                outcome is ClassificationResult.Uncertain ->
                                    "Hasil belum cukup yakin dan riwayat gagal disimpan"
                                historySaved -> "Analisis berhasil diselesaikan"
                                else -> "Analisis berhasil, tetapi riwayat gagal disimpan"
                            }
                            publishIfLatest(requestId) {
                                InspectionUiState.Result(
                                    bitmap = readResult.value as? Bitmap,
                                    prediction = prediction,
                                    reportText = reportText,
                                    statusMessage = statusMessage,
                                    historySaved = historySaved,
                                    inputId = inputId
                                )
                            }
                        }
                    }
                }
            }
        } finally {
            activeInferences.decrementAndGet()
        }
    }

    private fun isLatestRequest(requestId: Long): Boolean =
        !cleared.get() && latestRequestId.get() == requestId

    private inline fun publishIfLatest(requestId: Long, stateProvider: () -> InspectionUiState) {
        if (isLatestRequest(requestId)) {
            _uiState.value = stateProvider()
        }
    }

    private fun updatePeak(target: AtomicInteger, candidate: Int) {
        while (true) {
            val prev = target.get()
            if (candidate <= prev) return
            if (target.compareAndSet(prev, candidate)) return
        }
    }

    internal fun <T> runClassificationPipeline(
        bitmapLoader: () -> T,
        classifyBlock: (T) -> PredictionResult,
        historySaveBlock: (PredictionResult, T) -> Any?
    ) {
        try {
            val loaded = bitmapLoader()
            val prediction = classifyBlock(loaded)
            val reportText = TreatmentAdvisor.formatPredictionReport(prediction)
            val historySaved = runCatching {
                historySaveBlock(prediction, loaded)
            }.isSuccess

            val statusMessage = if (historySaved) {
                "Analisis berhasil diselesaikan"
            } else {
                "Analisis berhasil, tetapi riwayat gagal disimpan"
            }

            _uiState.value = InspectionUiState.Result(
                bitmap = loaded as? Bitmap,
                prediction = prediction,
                reportText = reportText,
                statusMessage = statusMessage,
                historySaved = historySaved
            )
        } catch (e: Exception) {
            val redactedLog = DiagnosticRedactor.redact(
                "Classification pipeline error: ${e.javaClass.simpleName}: ${e.message.orEmpty()}"
            )
            appLogger.warn("InspectionViewModel", redactedLog)
            _uiState.value = InspectionUiState.Error(
                statusMessage = "Gagal melakukan prediksi",
                detailMessage = DiagnosticRedactor.sanitizeForUi(e)
            )
        }
    }

    fun onActionCancelled(message: String) {
        val current = _uiState.value
        if (current is InspectionUiState.Result) {
            _uiState.value = current.copy(statusMessage = message)
        } else {
            _uiState.value = InspectionUiState.Error(
                statusMessage = message,
                detailMessage = ""
            )
        }
    }

    fun onCameraLaunchError(statusMessage: String, detailMessage: String) {
        pendingCameraUri = null
        _uiState.value = InspectionUiState.Error(
            statusMessage = statusMessage,
            detailMessage = detailMessage
        )
    }

    internal fun injectedClassifierEngine(): LeafClassifierEngine = classifierEngine

    internal fun clearForTest() {
        onCleared()
    }

    override fun onCleared() {
        cleared.set(true)
        latestRequestId.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        super.onCleared()
    }
}
