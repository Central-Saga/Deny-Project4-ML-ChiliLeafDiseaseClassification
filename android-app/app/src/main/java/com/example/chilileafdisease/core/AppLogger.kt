package com.example.chilileafdisease.core

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sink diagnostik terpusat yang selalu meredaksi pesan sebelum mencatat ke log sistem.
 */
fun interface AppLogger {
    fun warn(tag: String, message: String)
}

@Singleton
class AndroidAppLogger @Inject constructor() : AppLogger {
    override fun warn(tag: String, message: String) {
        val safe = DiagnosticRedactor.redact(message)
        runCatching { Log.w(tag, safe) }
    }
}
