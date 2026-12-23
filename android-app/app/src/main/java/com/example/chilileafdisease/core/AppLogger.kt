package com.example.chilileafdisease.core

import android.util.Log

/**
 * Sink diagnostik terpusat yang selalu meredaksi pesan sebelum mencatat ke log sistem.
 */
fun interface AppLogger {
    fun warn(tag: String, message: String)
}

class AndroidAppLogger : AppLogger {
    override fun warn(tag: String, message: String) {
        val safe = DiagnosticRedactor.redact(message)
        runCatching { Log.w(tag, safe) }
    }
}
