package com.rahul.downloaderlib.network

import com.rahul.downloaderlib.DownloadInterceptor
import com.rahul.downloaderlib.HttpTransport
import com.rahul.downloaderlib.TransportRequest
import com.rahul.downloaderlib.TransportResponse

/** Runs consumer interceptors (chain of responsibility) before the real transport. */
internal class InterceptingTransport(
    private val interceptors: List<DownloadInterceptor>,
    private val delegate: HttpTransport,
) : HttpTransport {

    override suspend fun open(request: TransportRequest): TransportResponse =
        RealChain(0, request).proceed(request)

    private inner class RealChain(
        private val index: Int,
        override val request: TransportRequest,
    ) : DownloadInterceptor.Chain {
        override suspend fun proceed(request: TransportRequest): TransportResponse =
            if (index >= interceptors.size) {
                delegate.open(request)
            } else {
                interceptors[index].intercept(RealChain(index + 1, request))
            }
    }
}
