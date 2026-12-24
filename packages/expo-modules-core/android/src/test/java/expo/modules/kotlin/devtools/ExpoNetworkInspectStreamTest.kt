// Copyright 2015-present 650 Industries. All rights reserved.

package expo.modules.kotlin.devtools

import com.google.common.truth.Truth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class ExpoNetworkInspectStreamTest {
  private val devTools = MockCdpInterceptorDelegate()
  private val client = OkHttpClient.Builder()
    .addInterceptor(ExpoNetworkInspectOkHttpAppInterceptor())
    .addNetworkInterceptor(ExpoNetworkInspectOkHttpNetworkInterceptor())
    .readTimeout(5, TimeUnit.SECONDS)
    .build()
  private val server = ServerSocket(0)
  private val endOfStream = CountDownLatch(1)

  init {
    ExpoRequestCdpInterceptor.coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    ExpoRequestCdpInterceptor.setDelegate(devTools)
  }

  @After
  fun tearDown() {
    endOfStream.countDown()
    server.close()
  }

  @Test
  fun `returns a response before its stream ends`() {
    get("Content-Type: application/x-ndjson", "first\n".toByteArray(), "second\n".toByteArray()).use { response ->
      val source = response.body!!.source()

      Truth.assertThat(source.readUtf8Line()).isEqualTo("first")
      Truth.assertThat(methods()).containsExactly(
        "Network.requestWillBeSent",
        "Network.requestWillBeSentExtraInfo",
        "Network.responseReceived"
      ).inOrder()

      endOfStream.countDown()
      Truth.assertThat(source.readUtf8()).isEqualTo("second\n")
    }

    Truth.assertThat(methods().drop(3)).containsExactly(
      "Expo(Network.receivedResponseBody)",
      "Network.loadingFinished"
    ).inOrder()
    val body = params("Expo(Network.receivedResponseBody)")
    Truth.assertThat(body.getString("requestId")).isEqualTo(params("Network.requestWillBeSent").getString("requestId"))
    Truth.assertThat(String(java.util.Base64.getDecoder().decode(body.getString("body")))).isEqualTo("first\nsecond\n")
  }

  @Test
  fun `reports the decoded body of a gzip stream`() {
    val gzip = Buffer().also { buffer ->
      GzipSink(buffer).buffer().use { it.writeUtf8("{\"ok\":true}") }
    }.readByteArray()
    endOfStream.countDown()

    get("Content-Type: application/json\r\nContent-Encoding: gzip", gzip).use { response ->
      Truth.assertThat(response.body!!.string()).isEqualTo("{\"ok\":true}")
    }

    Truth.assertThat(params("Expo(Network.receivedResponseBody)").getString("body")).isEqualTo("{\"ok\":true}")
  }

  @Test
  fun `does not report a stream that is larger than the limit`() {
    val large = ByteArray((ExpoNetworkInspectOkHttpNetworkInterceptor.MAX_BODY_SIZE + 1).toInt()) { 'a'.code.toByte() }
    endOfStream.countDown()

    get("Content-Type: text/plain", large).use { response ->
      Truth.assertThat(response.body!!.bytes()).isEqualTo(large)
    }

    Truth.assertThat(methods()).doesNotContain("Expo(Network.receivedResponseBody)")
    Truth.assertThat(methods().last()).isEqualTo("Network.loadingFinished")
  }

  @Test
  fun `reports a stream once when the app closes it early`() {
    get("Content-Type: text/plain", "first\n".toByteArray(), "second\n".toByteArray()).use { response ->
      Truth.assertThat(response.body!!.source().readUtf8Line()).isEqualTo("first")
    }

    Truth.assertThat(methods().count { it == "Network.loadingFinished" }).isEqualTo(1)
    Truth.assertThat(params("Expo(Network.receivedResponseBody)").getString("body")).isEqualTo("first\n")
  }

  @Test
  fun `finishes a gzip stream that the app closes early`() {
    val gzip = Buffer().also { buffer ->
      GzipSink(buffer).buffer().use { it.writeUtf8("{\"ok\":true}") }
    }.readByteArray()

    get("Content-Type: application/json\r\nContent-Encoding: gzip", gzip.copyOf(12), gzip.copyOfRange(12, gzip.size)).close()

    Truth.assertThat(methods()).doesNotContain("Expo(Network.receivedResponseBody)")
    Truth.assertThat(methods().last()).isEqualTo("Network.loadingFinished")
  }

  /**
   * Sends [first] right away and [second] once [endOfStream] opens. Only the end of the connection ends
   * the body, which has no `Content-Length` and no chunked encoding.
   */
  private fun get(headers: String, first: ByteArray, second: ByteArray = ByteArray(0)): Response {
    thread(isDaemon = true) {
      server.accept().use { socket ->
        val request = socket.getInputStream().bufferedReader()
        while (!request.readLine().isNullOrEmpty()) {
          // Skip the request headers.
        }
        val output = socket.getOutputStream()
        output.write("HTTP/1.1 200 OK\r\n$headers\r\nConnection: close\r\n\r\n".toByteArray())
        output.write(first)
        output.flush()
        endOfStream.await()
        runCatching { output.write(second) }
      }
    }
    return client.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()).execute()
  }

  private fun methods() = devTools.events.map { JSONObject(it).getString("method") }

  private fun params(method: String): JSONObject =
    devTools.events.map(::JSONObject).first { it.getString("method") == method }.getJSONObject("params")
}
