package com.rahul.downloaderlib

/** Chain of responsibility around the transport: add headers, rewrite hosts, inject faults in tests. */
public interface DownloadInterceptor {
    public suspend fun intercept(chain: Chain): TransportResponse

    public interface Chain {
        public val request: TransportRequest
        public suspend fun proceed(request: TransportRequest): TransportResponse
    }
}
