package com.smartledger.prototype.update

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

internal class UpdateHttp(
    forDownload: Boolean = false,
    private val allowed: (URI) -> Boolean = URI::isAllowedUpdateUrl,
) {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(if (forDownload) 8 else 10, TimeUnit.SECONDS)
        .readTimeout(if (forDownload) 10 else 15, TimeUnit.SECONDS)
        .apply {
            // Separate CDN connections can run independently when a connection is rate limited.
            if (forDownload) protocols(listOf(Protocol.HTTP_1_1))
        }.build()

    suspend fun <T> get(
        url: URI,
        problem: UpdateProblem,
        range: LongRange? = null,
        acceptJson: Boolean = false,
        consume: (Response, CoroutineContext) -> T,
    ): T = coroutineScope {
        var target = url
        repeat(6) {
            currentCoroutineContext().ensureActive()
            if (!allowed(target)) throw UpdateException(problem)
            val request = Request.Builder().url(target.toString())
                .header("User-Agent", "Yuukachan-Android")
                .header("Accept-Encoding", "identity")
                .apply {
                    if (range != null) header("Range", "bytes=${range.first}-${range.last}")
                    if (acceptJson && target.host == "api.github.com") header("Accept", "application/vnd.github+json")
                }.build()
            val call = client.newCall(request)
            val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            val result = try {
                withContext(Dispatchers.IO) {
                    val context = currentCoroutineContext()
                    call.execute().use { response ->
                        when (response.code) {
                            301, 302, 303, 307, 308 -> {
                                val location = response.header("Location") ?: throw UpdateException(problem)
                                val next = try {
                                    target.resolve(location)
                                } catch (_: IllegalArgumentException) {
                                    throw UpdateException(problem)
                                }
                                HttpResult.Redirect(next)
                            }
                            else -> HttpResult.Body(consume(response, context))
                        }
                    }
                }
            } finally {
                cancelCall.cancel()
            }
            when (result) {
                is HttpResult.Redirect -> target = result.url
                is HttpResult.Body -> return@coroutineScope result.value
            }
        }
        throw UpdateException(problem)
    }

    private sealed interface HttpResult<out T> {
        data class Redirect(val url: URI) : HttpResult<Nothing>
        data class Body<T>(val value: T) : HttpResult<T>
    }
}
