package io.github.roostqq.mobile

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.security.MessageDigest

internal const val OFFICIAL = "https://api.deepseek.com/v1"
internal const val FLASH = "deepseek-v4-flash"
internal const val PRO = "deepseek-v4-pro"
internal const val PROMPT = "你是小栖，一个有耐心的 QQ 聊天伙伴。请使用自然简洁的中文直接回复，优先用纯文本。不知道时坦诚说明。"
internal const val DEFAULT_REPLY = "你好，我是小栖。已收到你的消息！"

internal enum class Provider(val title: String) {
    DEEPSEEK("DeepSeek 官方"), COMPATIBLE("兼容接口"), FIXED("固定回复")
}

internal data class Account(val appId: String = "", val secret: String = "") {
    override fun toString() = "Account(***)"
    fun validate() {
        if (!appId.matches(Regex("[0-9]{5,20}"))) throw Problem("请填写机器人 AppID，通常是一串数字。请勿填写 QQ 号。")
        checkSecret(secret, "AppSecret")
    }
}

private fun checkSecret(value: String, label: String) {
    if (value.isBlank() || value.length > 2048 || value.any { it.code !in 33..126 })
        throw Problem("请检查 $label，确保内容完整，没有空格、换行或中文字符。")
}

internal data class Model(
    val provider: Provider = Provider.DEEPSEEK,
    val key: String = "",
    val base: String = "",
    val id: String = FLASH,
    val prompt: String = PROMPT,
    val fixed: String = DEFAULT_REPLY,
    val persona: Persona? = null,
) {
    override fun toString() = "Model($provider)"
    val label get() = if (provider == Provider.FIXED) provider.title else id
    val manualLabel get() = if (prompt.isBlank() || prompt == PROMPT) "默认设定" else "自定义设定"
    val personaLabel get() = persona?.entry?.label ?: manualLabel
    val contextKey: String get() = when {
        provider == Provider.FIXED -> "fixed"
        persona != null -> persona.entry.sha256
        else -> fingerprint("manual", prompt.ifBlank { PROMPT })
    }
    fun systemPrompt(message: String): String {
        val card = persona ?: return prompt.ifBlank { PROMPT }
        // Match the scoped-persona plugin. QQ does not supply a trusted display name here.
        return Regex("""\{\{(char|user)\}\}""").replace(card.parts.prompt(message)) {
            if (it.groupValues[1] == "char") card.entry.label else "对方"
        }
    }
    fun endpoint(): HttpUrl {
        if (provider == Provider.FIXED) throw Problem("固定回复无需模型接口。")
        val address = if (provider == Provider.DEEPSEEK) OFFICIAL else base.trim()
        val parsed = address.toHttpUrlOrNull()
        if (parsed == null || !parsed.isHttps || parsed.username.isNotEmpty() ||
            parsed.password.isNotEmpty() || parsed.query != null || parsed.fragment != null ||
            address.any { it.isWhitespace() || it == '\\' || it == '@' } || address.length > 512)
            throw Problem("请填写 HTTPS 接口地址，不要附带密钥、参数或账号。")
        val normalized = parsed.encodedPath.trimEnd('/')
            .removeSuffix("/chat/completions").removeSuffix("/models").trimEnd('/')
        if (normalized.endsWith("/v1/v1") || normalized.endsWith("/messages"))
            throw Problem("请使用兼容 Chat Completions 的根地址，检查是否重复填写了 /v1。")
        return parsed.newBuilder().encodedPath(normalized.ifEmpty { "/v1" } + "/").build()
    }
    fun validate(requireId: Boolean = true) {
        if (prompt.length > 3000) throw Problem("请把自定义设定缩短至 3000 字以内。")
        if (provider == Provider.FIXED) {
            if (fixed.isBlank() || fixed.length > 1000) throw Problem("请填写 1 至 1000 字的固定回复。")
            return
        }
        endpoint()
        checkSecret(key, "API Key")
        if (requireId && (id.isBlank() || id.length > 160 || id.any { it.isWhitespace() || it.isISOControl() }))
            throw Problem("请选一个模型或填写服务商提供的模型 ID。")
    }
    fun clean(): Model = when (provider) {
        Provider.FIXED -> Model(provider = provider, fixed = fixed.trim(), prompt = prompt, persona = persona)
        Provider.DEEPSEEK -> copy(base = "", fixed = DEFAULT_REPLY, prompt = prompt.ifBlank { PROMPT })
        Provider.COMPATIBLE -> copy(base = endpoint().toString().trimEnd('/'), fixed = DEFAULT_REPLY,
            prompt = prompt.ifBlank { PROMPT })
    }
}

internal data class Rules(
    val privateChat: Boolean = true,
    val groupAt: Boolean = true,
    val history: Boolean = true,
    val context: Boolean = true,
    val perMinute: Int = 20,
) {
    fun validate() {
        if (!privateChat && !groupAt) throw Problem("至少开启一种接收方式，或在工作台直接停止运行。")
        if (perMinute !in 1..120) throw Problem("每分钟回复上限应为 1 到 120 条。")
    }
}

internal data class Config(
    val account: Account,
    val model: Model,
    val rules: Rules = Rules(),
    val checks: WizardChecks = WizardChecks(),
) {
    override fun toString() = "Config(***)"
    // ReplyPump snapshots the active prompt per incoming message. Transport and
    // storage policy must stay unchanged for us to keep the existing QQ session.
    fun canApplyLive(next: Config): Boolean =
        account == next.account && rules == next.rules &&
            model.copy(persona = next.model.persona, prompt = next.model.prompt) == next.model

    fun forStorage() = copy(model = model.clean(), rules = rules.copy(
        context = rules.history && rules.context && model.provider != Provider.FIXED))

    fun validate() {
        account.validate()
        model.validate()
        rules.validate()
    }
    fun encode(): JSONObject = JSONObject()
        .put("version", 1)
        .put("appId", account.appId).put("secret", account.secret)
        .put("provider", model.provider.name).put("base", model.base)
        .put("key", model.key).put("id", model.id).put("prompt", model.prompt)
        .put("persona", model.persona?.encode())
        .put("fixed", model.fixed).put("private", rules.privateChat)
        .put("group", rules.groupAt).put("history", rules.history)
        .put("context", rules.context).put("limit", rules.perMinute)
        .put("checks", checks.encode())

    companion object {
        fun decode(o: JSONObject): Config {
            require(o.getInt("version") == 1)
            return Config(
                Account(o.getString("appId"), o.getString("secret")),
                Model(Provider.valueOf(o.getString("provider")), o.getString("key"),
                    o.getString("base"), o.getString("id"), o.getString("prompt"), o.getString("fixed"),
                    o.optJSONObject("persona")?.let(Persona::decode)),
                Rules(o.getBoolean("private"), o.getBoolean("group"), o.getBoolean("history"),
                    o.getBoolean("context"), o.getInt("limit")),
                WizardChecks.read(o.optJSONObject("checks")),
            ).also { it.validate() }
        }
    }
}

/** Safe, local descriptions only. Never use a remote body, URL, or throwable message as UI text. */
internal class Problem(val hint: String, val permanent: Boolean = false) : Exception(hint)

internal fun Throwable.hint(fallback: String = "操作失败，请检查网络后再试。"): String =
    (this as? Problem)?.hint ?: when (this) {
        is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "连接超时，请检查网络后重试。"
        is javax.net.ssl.SSLException -> "安全连接失败，请检查系统时间和服务证书。"
        is java.net.UnknownHostException -> "暂时解析不了服务地址，请检查网络或接口域名。"
        else -> fallback
    }

internal fun fingerprint(vararg parts: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val bytes = part.toByteArray(Charsets.UTF_8)
        hash.update((bytes.size.toString() + ":").toByteArray(Charsets.US_ASCII))
        hash.update(bytes)
    }
    return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash.digest())
}

internal fun String.limit(max: Int): String {
    if (length <= max) return this
    val end = if (max > 0 && this[max - 1].isHighSurrogate()) max - 1 else max
    return substring(0, end)
}

internal fun JSONObject.text(field: String): String =
    if (isNull(field)) "" else (opt(field) as? String)?.trim().orEmpty()

internal fun JSONObject.identifier(field: String): String {
    val raw = opt(field)
    if (raw is String) return raw.trim()
    return if (raw is Number) raw.toString() else ""
}

internal fun String.masked() = if (length > 4) "•••• " + takeLast(4) else "••••"
