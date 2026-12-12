package com.rahul.downloaderlib.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HttpHeadersTest {

    @Test fun `parses content range`() {
        val v = "bytes 104857600-734003199/734003200"
        assertEquals(104_857_600L, HttpHeaders.contentRangeStart(v))
        assertEquals(734_003_200L, HttpHeaders.contentRangeTotal(v))
        assertNull(HttpHeaders.contentRangeTotal("bytes 0-99/*"))
        assertNull(HttpHeaders.contentRangeStart(null))
    }

    @Test fun `weak etags are never used for If-Range`() {
        assertEquals("\"a1b2c3\"", HttpHeaders.strongEtag("\"a1b2c3\""))
        assertNull(HttpHeaders.strongEtag("W/\"a1b2c3\""))
    }

    @Test fun `retry-after seconds`() {
        assertEquals(120_000L, HttpHeaders.retryAfterMs("120"))
        assertNull(HttpHeaders.retryAfterMs("Wed, 21 Oct 2026 07:28:00 GMT"))
    }
}
