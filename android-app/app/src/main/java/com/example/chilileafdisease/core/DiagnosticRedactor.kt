package com.example.chilileafdisease.core

import java.util.Locale

/**
 * Sanitasi pesan error untuk UI dan redaksi sink diagnostik agar pengguna tidak pernah
 * melihat stack trace, path internal perangkat, atau penanda sensitif.
 */
object DiagnosticRedactor {
    private val UNIX_PATH_REGEX = Regex("""/(?:data|storage|sdcard|mnt|proc|etc|Users|home)/[^\s"'<>]+""")
    private val WINDOWS_PATH_REGEX = Regex("""[A-Za-z]:\\[^\s"'<>]+""")
    private val STACK_TRACE_REGEX = Regex("""(?m)^\s*at\s+[A-Za-z0-9_.$]+\([^\n]+\)$""")
    private val SENSITIVE_KV_REGEX = Regex("""(?i)(token|secret|password|apikey|api_key|bearer|sentinel|marker)\s*[:=]\s*[^\s,;]+""")

    fun redact(raw: String, additionalSensitiveMarkers: Collection<String> = emptyList()): String {
        var sanitized = raw
        for (marker in additionalSensitiveMarkers) {
            if (marker.isNotBlank()) {
                sanitized = sanitized.replace(marker, "[REDACTED]")
            }
        }
        sanitized = SENSITIVE_KV_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}=[REDACTED]"
        }
        sanitized = UNIX_PATH_REGEX.replace(sanitized, "[PATH_REDACTED]")
        sanitized = WINDOWS_PATH_REGEX.replace(sanitized, "[PATH_REDACTED]")
        sanitized = STACK_TRACE_REGEX.replace(sanitized, "")
        return sanitized.trim()
    }

    fun sanitizeForUi(throwable: Throwable?): String {
        val rawMessage = throwable?.message?.trim().orEmpty()
        if (rawMessage.isEmpty()) {
            return "Gambar tidak dapat diproses. Pastikan file gambar valid dan coba kembali."
        }
        val lower = rawMessage.lowercase(Locale.ROOT)
        val looksInternal =
            UNIX_PATH_REGEX.containsMatchIn(rawMessage) ||
                WINDOWS_PATH_REGEX.containsMatchIn(rawMessage) ||
                STACK_TRACE_REGEX.containsMatchIn(rawMessage) ||
                lower.contains("exception") ||
                lower.contains("java.lang.") ||
                lower.contains("android.") ||
                lower.contains("com.example.") ||
                lower.contains("stacktrace")

        if (looksInternal) {
            return "Gambar tidak dapat diproses. Pastikan file gambar valid dan coba kembali."
        }
        return "Gambar tidak dapat diproses: ${redact(rawMessage)}"
    }
}
