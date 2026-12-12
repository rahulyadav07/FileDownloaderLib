package com.rahul.downloaderlib.core

import com.rahul.downloaderlib.DownloadError
import org.junit.Assert.assertEquals
import org.junit.Test

class ErrorCodesTest {

    @Test fun `round trips every error`() {
        val errors = listOf(
            DownloadError.Network, DownloadError.Http(503), DownloadError.NotFound(410), DownloadError.Unauthorized,
            DownloadError.Corrupt, DownloadError.InsufficientStorage, DownloadError.Security, DownloadError.Unknown("x"),
        )
        for (error in errors) {
            val decoded = ErrorCodes.decode(ErrorCodes.code(error), ErrorCodes.http(error), ErrorCodes.message(error))
            assertEquals(error.toString(), decoded.toString())
        }
    }
}
