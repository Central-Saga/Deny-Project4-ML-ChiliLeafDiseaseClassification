package com.example.chilileafdisease.core

import android.util.Log
import com.example.chilileafdisease.BuildConfig
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sink diagnostik terpusat yang selalu meredaksi pesan sebelum mencatat ke log sistem
 * dan otomatis mati pada build release (`BuildConfig.DEBUG == false`).
 */
fun interface AppLogger {
    fun warn(tag: String, message: String)

    fun d(tag: String, message: String) = warn(tag, message)

    fun i(tag: String, message: String) = warn(tag, message)

    fun e(tag: String, message: String, throwable: Throwable? = null) = warn(tag, message)
}

@Singleton
class AndroidAppLogger private constructor(
    private val isDebugEnabled: () -> Boolean
) : AppLogger {

    @Inject
    constructor() : this({ BuildConfig.DEBUG })

    companion object {
        internal fun createForTest(isDebugEnabled: Boolean): AndroidAppLogger =
            AndroidAppLogger { isDebugEnabled }
    }

    override fun d(tag: String, message: String) {
        if (!isDebugEnabled()) return
        val safe = DiagnosticRedactor.redact(message)
        runCatching { Log.d(tag, safe) }
    }

    override fun i(tag: String, message: String) {
        if (!isDebugEnabled()) return
        val safe = DiagnosticRedactor.redact(message)
        runCatching { Log.i(tag, safe) }
    }

    override fun warn(tag: String, message: String) {
        if (!isDebugEnabled()) return
        val safe = DiagnosticRedactor.redact(message)
        runCatching { Log.w(tag, safe) }
    }

    override fun e(tag: String, message: String, throwable: Throwable?) {
        if (!isDebugEnabled()) return
        val typeSuffix = throwable?.javaClass?.simpleName?.let { " ($it)" }.orEmpty()
        val safe = DiagnosticRedactor.redact(message) + typeSuffix
        runCatching { Log.e(tag, safe) }
    }
}
