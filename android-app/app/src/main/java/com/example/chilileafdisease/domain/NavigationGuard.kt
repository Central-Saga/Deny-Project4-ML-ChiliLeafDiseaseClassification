package com.example.chilileafdisease.domain

import java.util.Locale

/**
 * Pengendali percobaan ulang (retry) deterministik:
 * 1 aksi pengguna = 1 percobaan baru, berhenti otomatis saat mencapai [maxAttempts].
 */
class RetryController(
    val maxAttempts: Int = MAX_RETRY_ATTEMPTS
) {
    companion object {
        const val MAX_RETRY_ATTEMPTS: Int = 3
    }

    var attempts: Int = 0
        private set

    fun canRetry(): Boolean = attempts < maxAttempts

    fun <T> tryExecute(action: () -> T): Result<T> {
        if (!canRetry()) {
            return Result.failure(
                IllegalStateException("Batas percobaan ulang ($maxAttempts kali) telah tercapai.")
            )
        }
        attempts++
        return runCatching(action)
    }

    fun reset() {
        attempts = 0
    }
}

/**
 * Penjaga navigasi & deep-link agar argumen tidak valid ditolak aman
 * dan tombol Back selalu konsisten tanpa macet.
 */
object NavigationGuard {
    enum class Route {
        HOME,
        DETECT,
        HISTORY,
        GUIDE
    }

    private val ALLOWED_ROUTES = mapOf(
        "home" to Route.HOME,
        "detect" to Route.DETECT,
        "history" to Route.HISTORY,
        "guide" to Route.GUIDE
    )

    fun resolveDeepLink(rawUri: String?): Route? {
        if (rawUri.isNullOrBlank()) return null
        val trimmed = rawUri.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("chilileaf://")) return null
        if (trimmed.contains("..") || trimmed.contains("\\") || trimmed.contains("?")) return null
        val host = lower.removePrefix("chilileaf://").trimEnd('/')
        return ALLOWED_ROUTES[host]
    }

    class BackStackController(initial: Route = Route.HOME) {
        private val stack = ArrayDeque<Route>().apply { addLast(initial) }

        val current: Route
            get() = stack.last()

        val size: Int
            get() = stack.size

        fun navigateTo(route: Route) {
            if (stack.lastOrNull() != route) {
                stack.addLast(route)
            }
        }

        fun popBack(): Route {
            if (stack.size > 1) {
                stack.removeLast()
            }
            return stack.last()
        }
    }
}
