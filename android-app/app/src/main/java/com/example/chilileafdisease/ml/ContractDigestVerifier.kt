package com.example.chilileafdisease.ml

import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Utilitas verifikasi integritas kontrak model (SHA-256) untuk audit perangkat.
 */
object ContractDigestVerifier {
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { b ->
            String.format(Locale.US, "%02x", b)
        }
    }
}
