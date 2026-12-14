package asia.iceleo.study.data

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.buffer
import okio.sink

private const val CONNECT_TIMEOUT_MS = 12_000
private const val IO_TIMEOUT_MS = 16_000
private val jsonType = "application/json; charset=utf-8".toMediaType()

private val client by lazy {
    OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(IO_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(IO_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
}

private class SingleUseBody(
    private val bytes: ByteArray,
    private val onSent: () -> Unit,
) : RequestBody() {
    override fun isOneShot() = true
    override fun contentType() = jsonType
    override fun contentLength() = bytes.size.toLong()

    override fun writeTo(sink: BufferedSink) {
        sink.write(bytes)
        sink.flush()
        onSent()
    }
}

internal class StudyTransport(
    private val apiBase: String,
    private val openConnection: ((URL) -> HttpURLConnection)?,
) {
    suspend fun execute(
        path: String,
        method: String,
        token: String?,
        bytes: ByteArray?,
        onSent: () -> Unit,
        decode: (Int, InputStream?) -> Any,
    ): Any {
        val body = if (method == "GET") null else SingleUseBody(bytes ?: ByteArray(0), onSent)
        val request = Request.Builder()
            .url(apiBase + path)
            .method(method, body)
            .header("Accept", "application/json")
            .apply {
                if (token != null) {
                    if (token.any { it !in '!'..'~' }) throw StudyApiException(ApiProblem.REJECTED)
                    header("Authorization", "Bearer $token")
                }
            }
            .build()
        if (openConnection != null) {
            return openConnection(request.url.toUrl()).exchange(request, decode)
        }
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use { decode(it.code, it.body?.byteStream()) }
                    })
                }
            })
        }
    }

    private fun HttpURLConnection.exchange(request: Request, decode: (Int, InputStream?) -> Any): Any {
        try {
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = IO_TIMEOUT_MS
            requestMethod = request.method
            request.headers.forEach { (key, value) -> setRequestProperty(key, value) }
            request.body?.let { body ->
                setRequestProperty("Content-Type", body.contentType().toString())
                doOutput = true
                setFixedLengthStreamingMode(body.contentLength().toInt())
                outputStream.sink().buffer().use(body::writeTo)
            }
            val status = responseCode
            return (if (status in 200..299) inputStream else errorStream).use { decode(status, it) }
        } finally {
            disconnect()
        }
    }
}
