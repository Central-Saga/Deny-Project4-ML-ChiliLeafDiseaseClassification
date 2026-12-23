package com.example.chilileafdisease.audit

import java.io.File

/**
 * Helper untuk menemukan root repositori (folder yang memuat `ml-contract/`)
 * dari working directory unit test Gradle (`android-app/app`).
 */
internal object AuditRepoFiles {
    val repoRoot: File by lazy {
        var current: File? = File("").absoluteFile
        while (current != null) {
            if (File(current, "ml-contract/model_manifest.json").isFile) {
                return@lazy current
            }
            current = current.parentFile
        }
        error("Root repositori dengan ml-contract/ tidak ditemukan.")
    }

    val appModuleDir: File
        get() = File(repoRoot, "android-app/app")

    fun repoFile(relative: String): File = File(repoRoot, relative)

    fun appFile(relative: String): File = File(appModuleDir, relative)
}
