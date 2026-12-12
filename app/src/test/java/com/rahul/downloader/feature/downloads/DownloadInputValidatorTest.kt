package com.rahul.downloader.feature.downloads

import com.rahul.downloader.feature.downloads.DownloadInputValidator.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadInputValidatorTest {

    @Test fun `rejects non http urls`() {
        assertTrue(DownloadInputValidator.validate("ftp://host/file", "") is Result.Invalid)
        assertTrue(DownloadInputValidator.validate("not a url", "") is Result.Invalid)
    }

    @Test fun `derives file name from url path`() {
        val r = DownloadInputValidator.validate(" https://cdn.example.com/v/lecture-42.mp4?sig=abc ", "")
        assertEquals(Result.Valid("https://cdn.example.com/v/lecture-42.mp4?sig=abc", "lecture-42.mp4"), r)
    }

    @Test fun `sanitizes user file name against path traversal`() {
        val r = DownloadInputValidator.validate("https://h/x", "../../etc/passwd") as Result.Valid
        assertTrue(!r.fileName.contains("/"))
        assertTrue(!r.fileName.startsWith("."))
    }
}
