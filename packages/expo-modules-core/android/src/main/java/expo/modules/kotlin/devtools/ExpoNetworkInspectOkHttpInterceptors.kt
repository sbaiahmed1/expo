// Copyright 2015-present 650 Industries. All rights reserved.

package expo.modules.kotlin.devtools

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.GzipSource
import okio.Source
import okio.buffer
import java.io.IOException

private const val TAG = "ExpoNetworkInspector"

// Currently keeps the delegate fixed for ExpoRequestCdpInterceptor and be thread-safe
internal val delegate: ExpoNetworkInspectOkHttpInterceptorsDelegate = ExpoRequestCdpInterceptor

/**
 * The OkHttp network interceptor to log requests and the CDP events to the delegate
 */
@Suppress("unused")
class ExpoNetworkInspectOkHttpNetworkInterceptor : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    if (ExpoNetworkReporter.isReported(request)) {
      return chain.proceed(request)
    }
    val response = chain.proceed(request)
    try {
      val redirectResponse = request.tag(RedirectResponse::class.java)
      val requestId = redirectResponse?.requestId ?: request.hashCode().toString()
      delegate.willSendRequest(requestId, request, redirectResponse?.priorResponse)

      if (response.isRedirect) {
        response.request.tag(RedirectResponse::class.java)?.let {
          it.requestId = requestId
          it.priorResponse = response
        }
      } else {
        delegate.didReceiveResponse(requestId, request, response)

        val responseBody = response.body
        if (responseBody != null && responseBody.contentLength() < 0 && shouldParseBody(response)) {
          // The body can be a stream that stays open, so it can't be read before the app gets the response.
          return response.newBuilder()
            .body(InspectedResponseBody(responseBody, requestId, response))
            .build()
        }

        val body = if (shouldParseBody(response)) {
          peekResponseBody(response)
        } else {
          null
        }
        delegate.didFinishLoading(requestId, response, body)
        body?.close()
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to send network request CDP event", e)
    }
    return response
  }

  companion object {
    const val MAX_BODY_SIZE = 1048576L
  }
}

/**
 * The OkHttp app interceptor to add custom tag for [RedirectResponse]
 */
@Suppress("unused")
class ExpoNetworkInspectOkHttpAppInterceptor : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    return chain.proceed(
      chain.request().newBuilder()
        .tag(RedirectResponse::class.java, RedirectResponse())
        .build()
    )
  }
}

/**
 * The delegate to dispatch network request events
 */
internal interface ExpoNetworkInspectOkHttpInterceptorsDelegate {
  fun willSendRequest(
    requestId: String,
    request: Request,
    redirectResponse: Response?
  )

  fun didReceiveResponse(
    requestId: String,
    request: Request,
    response: Response
  )

  fun didFinishLoading(
    requestId: String,
    response: Response,
    body: ResponseBody?
  )
}

/**
 * Collects a response body of unknown length while the app reads it. Reports the body to the delegate
 * once it is exhausted or closed.
 */
private class InspectedResponseBody(
  private val delegateBody: ResponseBody,
  private val requestId: String,
  private val response: Response
) : ResponseBody() {
  private val source = InspectedSource(delegateBody.source()).buffer()

  override fun contentType() = delegateBody.contentType()

  override fun contentLength() = delegateBody.contentLength()

  override fun source() = source

  private inner class InspectedSource(source: Source) : ForwardingSource(source) {
    private var collected: Buffer? = Buffer()
    private var finished = false

    override fun read(sink: Buffer, byteCount: Long): Long {
      val read = super.read(sink, byteCount)
      if (read == -1L) {
        finish()
        return read
      }
      collected?.let {
        if (it.size + read <= ExpoNetworkInspectOkHttpNetworkInterceptor.MAX_BODY_SIZE) {
          sink.copyTo(it, sink.size - read, read)
        } else {
          collected = null
        }
      }
      return read
    }

    override fun close() {
      finish()
      super.close()
    }

    private fun finish() {
      if (finished) {
        return
      }
      finished = true
      reportBody(collected)
      collected = null
    }
  }

  private fun reportBody(collected: Buffer?) {
    val body = try {
      collected?.let { decodeBody(it, response) }
    } catch (_: IOException) {
      // The app closed a gzip stream before its end.
      null
    }
    try {
      delegate.didFinishLoading(requestId, response, body)
      body?.close()
    } catch (e: Exception) {
      Log.e(TAG, "Failed to send network request CDP event", e)
    }
  }
}

/**
 * Custom property for redirect requests
 */
internal class RedirectResponse {
  var requestId: String? = null
  var priorResponse: Response? = null
}

/**
 * Peek response body that could send to CDP delegate.
 * Also uncompress gzip payload if necessary since OkHttp [Interceptor] does not uncompress payload for you.
 * @return null if the response body exceeds [byteCount]
 */
internal fun peekResponseBody(
  response: Response,
  byteCount: Long = ExpoNetworkInspectOkHttpNetworkInterceptor.MAX_BODY_SIZE
): ResponseBody? {
  val body = response.body ?: return null
  val peeked = body.source().peek()
  try {
    if (peeked.request(byteCount + 1)) {
      // When the request() returns true,
      // it means the source has more available bytes than [byteCount].
      return null
    }
  } catch (_: IOException) {}

  return decodeBody(peeked, response, byteCount)
}

private fun decodeBody(
  encoded: BufferedSource,
  response: Response,
  byteCount: Long = ExpoNetworkInspectOkHttpNetworkInterceptor.MAX_BODY_SIZE
): ResponseBody {
  val encoding = response.header("Content-Encoding")
  val source = when {
    encoding.equals("gzip", ignoreCase = true) ->
      GzipSource(encoded).buffer().apply {
        request(byteCount)
      }
    else -> encoded
  }

  val buffer = Buffer()
  buffer.write(source, minOf(byteCount, source.buffer.size))
  return buffer.asResponseBody(response.body?.contentType(), buffer.size)
}

internal fun shouldParseBody(response: Response): Boolean {
  // Check for Content-Type
  val skipContentTypes = listOf(
    "text/event-stream", // Server Sent Events
    "text/x-component", // React Server Components
    "audio", // Media might be streaming and not inspectable in DevTools
    "video" // Media might be streaming and not inspectable in DevTools
  )
  val contentType = response.header("Content-Type") ?: ""
  if (skipContentTypes.any { contentType.startsWith(it) }) {
    return false
  }

  // Skip when request "Accept" header is explicitly skip types.
  // This is for test-suite testing from httpbin.
  val requestAccept = response.request.header("Accept") ?: ""
  if (skipContentTypes.any { requestAccept.startsWith(it) }) {
    return false
  }

  // HTTP 1.1 chunked encoding
  val transferEncoding = response.header("Transfer-Encoding")
  if ("chunked".equals(transferEncoding, ignoreCase = true)) {
    return false
  }

  // If Content-Length is known to exceed the limit
  val contentLength = response.header("Content-Length")?.toLong() ?: -1
  return contentLength < 1 || contentLength <= ExpoNetworkInspectOkHttpNetworkInterceptor.MAX_BODY_SIZE
}
