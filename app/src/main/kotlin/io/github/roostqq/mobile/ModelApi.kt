package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject

internal data class Exchange(val user: String, val answer: String) {
    override fun toString() = "Exchange(***)"
}

internal interface Writer {
    fun generate(message: String, context: List<Exchange>, testing: Boolean = false, system: String? = null): String
    fun reply(message: String, context: List<Exchange>, system: String?, first: Boolean): String =
        generate(message, context, system = system)
}

internal class ModelApi(private val options: Model, private val calls: Calls) : Writer {
    override fun reply(message: String, context: List<Exchange>, system: String?, first: Boolean): String {
        val prompt = if (first) (system ?: options.systemPrompt(message)) + "\n\n" + FirstReply.HINT else system
        return generate(message, context, system = prompt)
    }

    fun models(): List<String> {
        options.validate(requireId = false)
        val url = options.endpoint().newBuilder().addPathSegment("models").build()
        val response = calls.json(url, auth = "Bearer " + options.key)
        checkResponse(response)
        val entries = response.json.optJSONArray("data") ?: throw Problem("服务未提供模型列表，可手动填写模型 ID。")
        return (0 until minOf(entries.length(), 2000))
            .mapNotNull { entries.optJSONObject(it)?.text("id") }
            .filter { it.length in 1..160 && it.none { c -> c.isWhitespace() || c.isISOControl() } }
            .distinct().take(300)
            .ifEmpty { throw Problem("没有可选模型，请手动填写模型 ID。") }
    }

    override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?): String {
        options.validate()
        if (options.provider == Provider.FIXED) return options.fixed.trim()
        val endpoint = options.endpoint().newBuilder().addPathSegments("chat/completions").build()
        val messages = JSONArray()
        fun entry(role: String, value: String) {
            messages.put(JSONObject().put("role", role).put("content", value))
        }
        if (!testing) {
            entry("system", system ?: options.systemPrompt(message.limit(4096)))
            for (turn in context.takeLast(5)) {
                entry("user", turn.user.limit(900))
                entry("assistant", turn.answer.limit(900))
            }
        }
        entry("user", message.limit(4096))
        val post = JSONObject().put("model", options.id).put("messages", messages)
            .put("stream", false).put("max_tokens", if (testing) 64 else 900)
        if (options.provider == Provider.DEEPSEEK && options.id.startsWith("deepseek-v4")) {
            post.put("thinking", JSONObject().put("type", "disabled"))
        }
        val result = calls.json(endpoint, post, "Bearer " + options.key, seconds = 75)
        checkResponse(result)
        val choice = result.json.optJSONArray("choices")?.optJSONObject(0)
        val response = choice?.optJSONObject("message")
        val text = response?.text("content").orEmpty()
        val visible = text.substringAfterLast("</think>").substringBefore("<think>").trim()
        if (!testing && FirstReply.isSkip(visible) &&
            (choice?.text("finish_reason").orEmpty() !in listOf("", "stop") ||
                (response?.optJSONArray("tool_calls")?.length() ?: 0) > 0 ||
                response?.optJSONObject("function_call") != null || !response?.text("refusal").isNullOrBlank())) {
            throw Problem("模型未正常完成文本回复，已停止发送。")
        }
        if (visible.isBlank()) {
            throw Problem(if (choice?.text("finish_reason") == "length")
                "生成长度已用完。请选用非推理模型或缩短问题。" else "模型没有返回可发送的文本，请核对模型 ID 和接口格式。")
        }
        return if (visible.length > 1600) visible.limit(1599) + "…" else visible
    }

    private fun checkResponse(result: ResponseJson) {
        if (result.ok && result.json.isNull("error") && result.valid) return
        val error = result.json.optJSONObject("error")
        val type = error?.identifier("code").orEmpty().lowercase()
        val hint = when {
            result.http == 401 || type in setOf("invalid_api_key", "invalid_authentication", "authentication_error") ->
                "API Key 无效。请核对服务商和完整密钥，不能使用登录密码或账号令牌。"
            result.http == 402 || type == "insufficient_quota" -> "余额或额度不足，请核对模型账户。"
            result.http == 403 -> "当前密钥没有访问权限，请检查服务商或模型授权。"
            result.http == 404 -> "找不到接口或模型，请检查模型 ID 和根地址。"
            result.http == 429 -> "模型请求过于频繁，请降低回复频率。"
            result.http in 300..399 -> "服务返回跳转，为避免密钥泄露，未跟随跳转。"
            result.http in listOf(400, 422) -> "模型不接受这组参数，请核对模型 ID 和 Chat Completions 兼容性。"
            result.http >= 500 -> "模型服务暂时不可用，请稍后重试。"
            else -> "请检查兼容接口是否返回有效 JSON。"
        }
        throw Problem("模型请求失败（HTTP " + result.http + "）。" + hint)
    }
}
