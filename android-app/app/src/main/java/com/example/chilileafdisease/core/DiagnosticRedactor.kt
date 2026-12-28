package com.example.chilileafdisease.core

import java.util.Locale

/**
 * Sanitasi pesan error untuk UI dan redaksi sink diagnostik agar pengguna maupun Logcat
 * tidak pernah menerima stack trace, URI/path foto, nama berkas gambar, atau penanda sensitif.
 */
object DiagnosticRedactor {
    private val CONTENT_OR_FILE_URI_REGEX = Regex("""(?:content|file)://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val UNIX_PATH_REGEX = Regex("""/(?:data|storage|sdcard|mnt|proc|etc|Users|home)/[^\s"'<>]+""")
    private val WINDOWS_PATH_REGEX = Regex("""[A-Za-z]:\\[^\s"'<>]+""")
    private val IMAGE_FILENAME_REGEX = Regex("""\b[^\s/\\"'<>]+\.(?:jpe?g|png|webp|heic)\b""", RegexOption.IGNORE_CASE)
    private val STACK_TRACE_REGEX = Regex("""(?m)^\s*at\s+[A-Za-z0-9_.$]+\([^\n]+\)$""")
    private val SENSITIVE_KV_REGEX = Regex(
        """(?i)(token|secret|password|apikey|api_key|bearer|sentinel|marker|uri|path|file|input)\s*[:=]\s*[^\s,;]+"""
    )
    private val SENTINEL_TOKEN_REGEX = Regex("""\b[A-Z0-9_]*SENTINEL[A-Z0-9_]*\b""")

    fun redact(raw: String, additionalSensitiveMarkers: Collection<String> = emptyList()): String {
        var sanitized = raw
        for (marker in additionalSensitiveMarkers) {
            if (marker.isNotBlank()) {
                sanitized = sanitized.replace(marker, "[REDACTED]")
            }
        }
        sanitized = CONTENT_OR_FILE_URI_REGEX.replace(sanitized, "[URI_REDACTED]")
        sanitized = SENSITIVE_KV_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}=[REDACTED]"
        }
        sanitized = SENTINEL_TOKEN_REGEX.replace(sanitized, "[REDACTED]")
        sanitized = UNIX_PATH_REGEX.replace(sanitized, "[PATH_REDACTED]")
        sanitized = WINDOWS_PATH_REGEX.replace(sanitized, "[PATH_REDACTED]")
        sanitized = IMAGE_FILENAME_REGEX.replace(sanitized, "[IMAGE_REDACTED]")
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
            CONTENT_OR_FILE_URI_REGEX.containsMatchIn(rawMessage) ||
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
