package com.rahul.downloader.feature.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsReducerTest {

    private val reduce = DownloadsReducer::reduce

    @Test fun `url change clears input error`() {
        val s = reduce(DownloadsState(inputError = "bad"), DownloadsResult.UrlChanged("https://x"))
        assertEquals("https://x", s.urlInput)
        assertNull(s.inputError)
    }

    @Test fun `enqueue success resets form and stops spinner`() {
        val start = DownloadsState(urlInput = "https://a/b.zip", fileNameInput = "b.zip", wifiOnly = true)
        val enqueuing = reduce(start, DownloadsResult.EnqueueStarted)
        assertTrue(enqueuing.isEnqueuing)
        assertFalse(enqueuing.canSubmit)

        val done = reduce(enqueuing, DownloadsResult.EnqueueSucceeded)
        assertFalse(done.isEnqueuing)
        assertEquals("", done.urlInput)
        assertEquals("", done.fileNameInput)
        assertTrue("Wi-Fi preference is kept", done.wifiOnly)
    }

    @Test fun `enqueue failure keeps input and shows error`() {
        val s = reduce(
            DownloadsState(urlInput = "https://a/b", isEnqueuing = true),
            DownloadsResult.EnqueueFailed("boom"),
        )
        assertEquals("https://a/b", s.urlInput)
        assertEquals("boom", s.inputError)
        assertFalse(s.isEnqueuing)
    }

    @Test fun `items loaded ends loading`() {
        val s = reduce(DownloadsState(), DownloadsResult.ItemsLoaded(emptyList()))
        assertFalse(s.isLoading)
        assertTrue(s.isEmpty)
    }
}
