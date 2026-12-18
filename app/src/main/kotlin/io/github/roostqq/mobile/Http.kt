package io.github.roostqq.mobile

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.Closeable
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

internal const val QQ_API = "https://api.bot.qq.com"
internal const val Q_BIND = "https://q.qq.com"
internal const val MAX_BODY = 1024 * 1024

internal fun clientBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(65, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)

internal class ResponseJson(val http: Int, val json: JSONObject, val valid: Boolean) {
    val ok get() = http in 200..299
    val code get() = listOf("err_code", "code", "ret", "retcode")
        .firstNotNullOfOrNull { key -> json.identifier(key).toIntOrNull()?.takeIf { it != 0 } } ?: 0
}

/** One-shot prevents automatic replay of a QQ reply or a billable model request. */
private class JsonBody(value: JSONObject) : RequestBody() {
    private val content = value.toString().toByteArray()
    override fun contentType() = "application/json; charset=utf-8".toMediaType()
    override fun contentLength() = content.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { sink.write(content) }
}

internal class Calls(val client: OkHttpClient = clientBuilder().build()) : Closeable {
    private val pending = mutableSetOf<Call>()
    private var closed = false

    fun json(
        url: HttpUrl,
        body: JSONObject? = null,
        auth: String? = null,
        appId: String? = null,
        seconds: Long = 15,
    ): ResponseJson {
        require(url.isHttps)
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("User-Agent", "Roost-Android/0.1")
        if (body != null) request.post(JsonBody(body))
        if (auth != null) request.header("Authorization", auth)
        if (appId != null) request.header("X-Union-Appid", appId)
        val (code, text) = read(request.build(), seconds, MAX_BODY)
        val value = runCatching { JSONObject(text) }.getOrNull()
        return ResponseJson(code, value ?: JSONObject(), value != null)
    }

    /** Use a new anonymous request. No model or QQ headers are shared with the catalog. */
    fun publicText(url: HttpUrl, maxBytes: Int): String {
        require(url.isHttps && maxBytes in 1..INDEX_BYTES)
        val request = Request.Builder().url(url).header("User-Agent", "Roost-Android/0.1").build()
        val (code, text) = read(request, 8, maxBytes)
        if (code != 200) throw Problem("人设仓库暂时不可用，请稍后重试。")
        return text
    }

    private fun read(request: Request, seconds: Long, maxBytes: Int): Pair<Int, String> {
        val call = client.newCall(request)
        call.timeout().timeout(seconds, TimeUnit.SECONDS)
        synchronized(pending) {
            if (closed) throw InterruptedIOException("closed")
            pending.add(call)
        }
        try {
            call.execute().use { reply ->
                val source = reply.body.source()
                if (reply.body.contentLength() > maxBytes || source.request(maxBytes + 1L)) {
                    throw Problem("服务返回的数据过大，已取消本次请求。")
                }
                return reply.code to source.readUtf8()
            }
        } finally {
            synchronized(pending) { pending.remove(call) }
        }
    }

    override fun close() {
        val calls = synchronized(pending) {
            closed = true
            pending.toList()
        }
        calls.forEach { it.cancel() }
    }
}
