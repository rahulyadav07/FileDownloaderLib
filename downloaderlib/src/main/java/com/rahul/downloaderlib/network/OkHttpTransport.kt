package com.rahul.downloaderlib.network

import com.rahul.downloaderlib.HttpTransport
import com.rahul.downloaderlib.TransportRequest
import com.rahul.downloaderlib.TransportResponse
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Default transport. Derived from the host's client with newBuilder(), so it shares the
 * connection pool, dispatcher and TLS config, but with no HTTP cache (it would store a second
 * copy of a multi-GB file) and no call timeout (it covers the whole body).
 */
public class OkHttpTransport(baseClient: OkHttpClient = OkHttpClient()) : HttpTransport {

    private val client: OkHttpClient = baseClient.newBuilder()
        .cache(null)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    override suspend fun open(request: TransportRequest): TransportResponse {
        val okRequest = Request.Builder().url(request.url).get().apply {
            request.headers.forEach { (name, value) -> header(name, value) }
        }.build()
        val call = client.newCall(okRequest)

        return suspendCancellableCoroutine { cont ->
            // Bridges coroutine cancellation to the socket: a blocked connect/read throws at once.
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val wrapped = OkHttpResponse(call, response)
                    cont.resume(wrapped) { wrapped.close() }
                }
            })
        }
    }

    private class OkHttpResponse(private val call: Call, private val response: Response) : TransportResponse {
        override val code: Int get() = response.code
        override val contentLength: Long get() = response.body?.contentLength() ?: -1L
        override val body: InputStream by lazy {
            response.body?.byteStream() ?: ByteArrayInputStream(ByteArray(0))
        }

        override fun header(name: String): String? = response.header(name)
        override fun cancel() = call.cancel()
        override fun close() = response.close()
    }
}
