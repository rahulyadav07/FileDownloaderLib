package com.rahul.downloaderlib.io

import com.rahul.downloaderlib.Checksum
import java.io.File
import java.security.MessageDigest

/** The "never report a corrupt file as complete" guarantee: size, then checksum, before publish. */
internal class IntegrityVerifier {

    sealed interface Result {
        data object Ok : Result
        data class SizeMismatch(val expected: Long, val actual: Long) : Result
        data class ChecksumMismatch(val expected: String, val actual: String) : Result
    }

    fun verify(file: File, expectedSize: Long?, checksumAlgo: String?, checksumValue: String?): Result {
        val actualSize = file.length()
        if (expectedSize != null && expectedSize >= 0 && actualSize != expectedSize) {
            return Result.SizeMismatch(expectedSize, actualSize)
        }
        if (checksumAlgo != null && checksumValue != null) {
            val algorithm = Checksum.Algorithm.entries.firstOrNull { it.name == checksumAlgo } ?: return Result.Ok
            val actual = hash(file, algorithm.jcaName)
            if (!actual.equals(checksumValue.trim(), ignoreCase = true)) {
                return Result.ChecksumMismatch(checksumValue, actual)
            }
        }
        return Result.Ok
    }

    private fun hash(file: File, jcaName: String): String {
        val digest = MessageDigest.getInstance(jcaName)
        file.inputStream().buffered(BUFFER).use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
