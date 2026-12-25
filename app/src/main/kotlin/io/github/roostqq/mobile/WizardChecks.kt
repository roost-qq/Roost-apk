package io.github.roostqq.mobile

import org.json.JSONObject

internal enum class CheckState { UNTESTED, CHANGED, FAILED, PASSED, LOCAL }

/** Stored inside the encrypted settings. No extra copy of a credential or server response. */
internal data class CheckReceipt(val target: String, val state: CheckState) {
    override fun toString() = "CheckReceipt($state)"
    fun encode(): JSONObject = JSONObject().put("target", target).put("state", state.name)

    companion object {
        fun read(value: JSONObject?): CheckReceipt? {
            if (value == null) return null
            val target = value.text("target")
            if (!target.matches(Regex("[A-Za-z0-9_-]{43}"))) return null
            val state = CheckState.entries.firstOrNull { it != CheckState.LOCAL && it.name == value.text("state") } ?: return null
            return CheckReceipt(target, state)
        }
    }
}

internal val Account.checkTarget get() = fingerprint("qq", appId, secret)
internal val Model.checkTarget: String get() = when (provider) {
    Provider.FIXED -> fingerprint("fixed", fixed.trim())
    else -> fingerprint(provider.name, runCatching { endpoint().toString() }.getOrDefault(base), id, key)
}
internal fun Rules.checkTarget(model: Model) = fingerprint("rules", privateChat.toString(), groupAt.toString(),
    history.toString(), (history && context && model.provider != Provider.FIXED).toString(), perMinute.toString())

internal fun CheckReceipt?.stateFor(target: String): CheckState = when {
    this == null -> CheckState.UNTESTED
    this.target != target -> CheckState.CHANGED
    else -> state
}

internal data class WizardChecks(
    @Volatile var account: CheckReceipt? = null,
    @Volatile var model: CheckReceipt? = null,
    val rules: String = "",
) {
    fun encode(): JSONObject = JSONObject().put("account", account?.encode())
        .put("model", model?.encode()).put("rules", rules)

    companion object {
        fun read(value: JSONObject?) = WizardChecks(
            CheckReceipt.read(value?.optJSONObject("account")),
            CheckReceipt.read(value?.optJSONObject("model")),
            value?.text("rules").orEmpty().takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) }.orEmpty(),
        )
    }
}

internal val Config.accountState get() = checks.account.stateFor(account.checkTarget)
internal val Config.modelState get() = if (model.provider == Provider.FIXED) CheckState.LOCAL
    else checks.model.stateFor(model.checkTarget)

/** A test of an unsaved draft must not invalidate a working bot or its model. */
internal fun Config.recordCheck(qq: Boolean, result: CheckReceipt): Boolean {
    if (result.state != CheckState.PASSED && result.state != CheckState.FAILED) return false
    if (qq) {
        if (account.checkTarget != result.target) return false
        checks.account = result
    } else {
        if (model.provider == Provider.FIXED || model.checkTarget != result.target) return false
        checks.model = result
    }
    return true
}

internal data class SetupReminder(val step: Int, val title: String, val message: String)

/** Local projections only. An older version did not persist test outcomes. */
internal fun Config.setupReminders(): List<SetupReminder> = buildList {
    when (accountState) {
        CheckState.CHANGED -> add(SetupReminder(0, "检查 QQ 机器人", "机器人或凭据已更改，请重新验证。"))
        CheckState.FAILED -> add(SetupReminder(0, "检查 QQ 机器人", "上次授权验证失败，请检查凭据和网络。"))
        else -> Unit
    }
    when (modelState) {
        CheckState.CHANGED -> add(SetupReminder(1, "检查回复方式", "模型、接口或密钥已更改，请确认连接。"))
        CheckState.FAILED -> add(SetupReminder(1, "检查回复方式", "上次连接失败，请检查模型和 API Key。"))
        else -> Unit
    }
    if (checks.rules.isNotEmpty() && checks.rules != rules.checkTarget(model)) {
        add(SetupReminder(2, "检查回复规则", "接收范围、上下文或回复上限已更改。"))
    }
}
