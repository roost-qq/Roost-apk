package io.github.roostqq.mobile

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal class Ticket(val url: String, val token: String, val waitMillis: Long = 0L)
internal enum class Receipt { SENT, REVIEW }

internal interface AccountApi {
    fun ticket(resume: Boolean): Ticket
    fun send(message: Incoming, text: String): Receipt
}

internal fun validateGateway(raw: String): String {
    if (!raw.startsWith("wss://") || raw.any { it.isWhitespace() || it == '\\' || it == '@' })
        throw Problem("QQ 没有返回有效的安全网关，请检查网络和机器人设置。")
    val parsed = ("https://" + raw.removePrefix("wss://")).toHttpUrlOrNull()
    if (parsed == null || !parsed.host.endsWith(".qq.com") || parsed.port != 443 ||
        parsed.fragment != null || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
        throw Problem("QQ 网关地址异常，已停止连接。", true)
    }
    return raw
}

internal class QqApi(
    private val account: Account,
    private val calls: Calls,
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
) : AccountApi {
    private var access = ""
    private var refreshAt = 0L

    @Synchronized
    private fun token(): String {
        if (access.isNotEmpty() && now() < refreshAt) return access
        account.validate()
        val result = calls.json("$QQ_API/app/getAppAccessToken".toHttpUrl(),
            JSONObject().put("appId", account.appId).put("clientSecret", account.secret))
        val value = result.json.text("access_token")
        if (!result.ok || value.isEmpty() || result.code != 0 || value.any { it.code !in 33..126 }) {
            throw qqFailure(result, "获取 QQ 凭据", credentials = true)
        }
        val ttl = result.json.optLong("expires_in", 7200).coerceIn(1, 86400)
        refreshAt = now() + (ttl - minOf(ttl / 2, 60L)) * 1000
        access = value
        return access
    }

    @Synchronized
    private fun invalidate(stale: String) {
        if (access == stale) {
            access = ""
            refreshAt = 0
        }
    }

    override fun ticket(resume: Boolean): Ticket {
        repeat(2) { attempt ->
            val current = token()
            val response = calls.json("$QQ_API/gateway/bot".toHttpUrl(),
                auth = "QQBot $current", appId = account.appId)
            if (response.http == 401 && attempt == 0) {
                invalidate(current)
                return@repeat
            }
            if (!response.ok || response.code != 0) throw qqFailure(response, "获取 QQ 网关")
            val url = validateGateway(response.json.text("url"))
            val limit = response.json.optJSONObject("session_start_limit")
            val wait = if (!resume && limit != null && limit.optLong("remaining", 1L) <= 0L) {
                (limit.optLong("reset_after", 30000L).takeIf { it > 0L } ?: 30000L)
                    .coerceIn(1000L, 86_400_000L)
            } else 0L
            return Ticket(url, current, wait)
        }
        throw Problem("无法验证 QQ 凭据。请重新接入机器人。", true)
    }

    override fun send(message: Incoming, text: String): Receipt {
        val kind = if (message.scene == Scene.DIRECT) "users" else "groups"
        val endpoint = "$QQ_API/v2/$kind".toHttpUrl().newBuilder()
            .addPathSegment(message.peer).addPathSegment("messages").build()
        val key = token()
        val result = calls.json(endpoint, message.replyBody(text), "QQBot $key", account.appId)
        if (result.http == 401) invalidate(key)
        if (result.code == 304023 || result.code == 304024) return Receipt.REVIEW
        if (!result.ok || result.code != 0) throw qqFailure(result, "QQ 发送")
        if (result.json.identifier("id").isBlank()) throw Problem("QQ 未返回消息 ID，送达状态不明。为防重复，未自动重发。")
        return Receipt.SENT
    }

    private fun qqFailure(response: ResponseJson, action: String, credentials: Boolean = false): Problem {
        val status = response.http
        val code = response.code
        val hint = when {
            status == 429 -> "请求过于频繁，请稍后再试。"
            status >= 500 -> "平台暂时不可用，请稍后再试。"
            status in 300..399 -> "平台返回了跳转，为保护凭据已停止。"
            code == 40054004 -> "请确认对方已添加机器人为好友。"
            code == 40034006 -> "消息内容未通过平台检查。"
            credentials && response.valid -> "请核对 AppID、AppSecret 和开放平台的 IP 白名单。"
            status == 401 -> "授权已失效，请检查机器人凭据。"
            status == 403 -> "请检查机器人能力、测试成员和开放平台的 IP 白名单。"
            !response.valid -> "平台响应异常，请检查网络。"
            else -> "请在 QQ 开放平台检查账号状态和消息权限。"
        }
        val cause = if (code != 0) "QQ $code" else "HTTP $status"
        return Problem("$action 失败（$cause）。$hint", status in listOf(401, 403) ||
            (credentials && response.valid && status < 500 && status != 429 && status !in 300..399))
    }
}
