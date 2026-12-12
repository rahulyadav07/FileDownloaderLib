package com.rahul.downloaderlib

import java.io.Closeable
import java.io.InputStream

/** Strategy over the HTTP stack. Default: [com.rahul.downloaderlib.network.OkHttpTransport]. */
public interface HttpTransport {
    public suspend fun open(request: TransportRequest): TransportResponse
}

/** Library-owned request type, so the public API does not depend on OkHttp's major version. */
public class TransportRequest(
    public val url: String,
    public val headers: Map<String, String> = emptyMap(),
) {
    public fun withUrl(url: String): TransportRequest = TransportRequest(url, headers)
    public fun withHeader(name: String, value: String): TransportRequest = TransportRequest(url, headers + (name to value))
}

public interface TransportResponse : Closeable {
    public val code: Int
    /** -1 when unknown (chunked). */
    public val contentLength: Long
    public val body: InputStream
    public fun header(name: String): String?
    /** Aborts the call so that a blocked `body.read()` throws immediately. */
    public fun cancel()
}
