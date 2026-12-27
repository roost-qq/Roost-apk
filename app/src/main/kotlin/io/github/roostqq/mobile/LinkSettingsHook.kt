package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject

private val labels = mapOf("rules" to "回复规则", "bindings" to "私聊专属人设", "dice" to "掷骰子开关", "echo" to "回声开关")
private fun plugin(kind: String) = when (kind) {
    "dice" -> Plugin.DICE
    "echo" -> Plugin.ECHO
    else -> error("Unknown plugin")
}

internal object SettingsPayload {
    fun export(kind: String, rules: Rules, plugins: PluginState): JSONObject = when (kind) {
        "rules" -> JSONObject().put("direct", rules.privateChat).put("group", rules.groupAt)
        "bindings" -> {
            val rows = JSONArray()
            for ((thread, binding) in plugins.bindings) {
                if (binding.scene != Scene.DIRECT || !linkId.matches(thread)) continue
                val card = LinkedPersona.local(Model(persona = binding.persona))
                rows.put(JSONObject().put("thread", thread).put("card", card.wire()))
            }
            if (rows.length() == 0) throw Problem("请先在插件中为私聊设置专属人设。")
            JSONObject().put("rows", rows)
        }
        else -> JSONObject().put("enabled", plugin(kind) in plugins.enabled)
    }
    fun rules(current: Rules, data: JSONObject): Rules =
        current.copy(privateChat = data.get("direct") as Boolean, groupAt = data.get("group") as Boolean)
            .also { it.validate() }

    fun merge(kind: String, data: JSONObject, local: PluginState, direct: Set<String>): PluginState {
        if (kind != "bindings") {
            val selected = plugin(kind)
            val enabled = data.get("enabled") as Boolean
            return local.copy(enabled = if (enabled) local.enabled + selected else local.enabled - selected)
        }
        val rows = data.getJSONArray("rows")
        require(rows.length() in 1..MAX_BINDINGS)
        val incoming = mutableMapOf<String, Binding>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val thread = row.getString("thread")
            require(linkId.matches(thread) && thread !in incoming)
            if (thread !in direct && local.bindings[thread]?.scene != Scene.DIRECT)
                throw Problem("有私聊尚未在手机出现。请先收一条该好友的私聊，再重新发起。")
            val card = LinkedPersona.read(row.getJSONObject("card"))
            incoming[thread] = Binding(Scene.DIRECT, card.imported())
        }
        val merged = local.bindings + incoming
        if (merged.size > MAX_BINDINGS) throw Problem("合并后将超过 20 个专属绑定，未更改。")
        return local.copy(bindings = merged, enabled = local.enabled + Plugin.SCOPE)
    }
}

internal data class SettingsOffer(val id: String, val kind: String, val receive: Boolean, val note: String,
    val peerId: String, val at: Long) {
    val label get() = labels.getValue(kind)
    fun matches(peer: Computer) = peerId == fingerprint(peer.account, peer.token, peer.profile) &&
        System.currentTimeMillis() - at in 0..300000L
}

internal class LinkSettingsHook(private val app: RoostApp) {
    @Volatile var offer: SettingsOffer? = null
        private set
    @Volatile private var approved: SettingsOffer? = null
    @Volatile var note = ""
        private set

    fun accept(item: SettingsOffer) {
        if (app.coordinator.syncing || app.busy) throw Problem("正在同步，请稍后确认。")
        val peer = app.linked.state?.computer ?: throw Problem("请先配对。")
        if (item != offer || !item.matches(peer)) throw Problem("请求已变化，请重新同步。")
        if (item.receive && item.kind == "rules" && app.link.running) throw Problem("请先停止手机回复，再更改接收方式。")
        approved = item
        note = "正在核对设置…"
        app.coordinator.manual()
    }

    // The coordinator sends a fresh, authenticated memory exchange before every explicit transfer.
    fun exchange(client: ComputerClient, peer: Computer, response: JSONObject) {
        val requested = approved
        approved = null
        val meta = response.optJSONObject("settings")
        val next = meta?.takeIf {
            it.optInt("v") == 1 && !it.optBoolean("ready") && it.text("kind") in labels &&
                it.text("direction") in listOf("pc", "phone") && it.text("id").matches(Regex("[A-Za-z0-9_-]{32}"))
        }?.let {
            SettingsOffer(it.text("id"), it.text("kind"), it.text("direction") == "pc",
                it.text("summary").limit(90), fingerprint(peer.account, peer.token, peer.profile), System.currentTimeMillis())
        }
        if (offer?.id != next?.id || offer?.peerId != next?.peerId) {
            offer = next
            note = ""
        }
        if (requested == null) return
        if (next == null || requested.copy(at = next.at) != next || !requested.matches(peer)) {
            note = "原请求已失效，请在电脑重新发起。"
            return
        }
        try {
            val cfg = checkNotNull(app.config)
            check(!app.busy && peer.matches(cfg) && app.linked.state?.computer == peer)
            val kind = next.kind
            if (kind != "rules" && app.plugins.unreadable) throw Problem("请先恢复插件数据。")
            val envelope = peer.envelope("settings").put("kind", kind).put("id", next.id)
            if (!next.receive) {
                val data = SettingsPayload.export(kind, cfg.rules, app.plugins.state)
                check(client.send(peer, envelope.put("action", "send").put("data", data)).getBoolean("ok"))
                offer = null
                note = "已发送，请在电脑确认应用。"
                return
            }
            val data = client.send(peer, envelope.put("action", "get")).getJSONObject("data")
            offer = null
            app.main.post {
                fun finish(ok: Boolean, hint: String? = null) {
                    note = if (ok) "已应用电脑设置。" else hint ?: "未应用，请在电脑重新发起。"
                    android.widget.Toast.makeText(app, note, android.widget.Toast.LENGTH_SHORT).show()
                }
                if (app.busy || app.config != cfg || app.linked.state?.computer != peer) return@post finish(false)
                runCatching {
                    if (kind == "rules") {
                        check(!app.link.running && app.service == null)
                        app.save(cfg.copy(rules = SettingsPayload.rules(cfg.rules, data))) { finish(it) }
                    } else {
                        check(kind != "bindings" || cfg.rules.history)
                        val direct = app.ledger.book.turns.filter { it.scene == Scene.DIRECT }.mapTo(hashSetOf()) { it.thread }
                        app.editPlugins({ applyLinkedSettings(kind, data, direct) }) { result ->
                            finish(result.isSuccess, (result.exceptionOrNull() as? Problem)?.hint)
                        }
                    }
                }.onFailure { finish(false, (it as? Problem)?.hint) }
            }
        } catch (e: Exception) {
            note = (e as? Problem)?.hint ?: "未完成设置传输，请重新发起。"
        }
    }
}

internal fun MainActivity.showSettingsTransfer() = with(ui) {
    val peer = app.linked.state?.computer ?: return@with
    val hook = app.settingsLink
    val offer = hook.offer?.takeIf { it.matches(peer) }
    val card = body.card(top = 10, padding = 16)
    card.label("按需同步设置", 15, bold = true)
    card.label(hook.note.ifEmpty { "从电脑「设置 → 手机联动」发起。每次只同步一项，密钥不传输。" }, 13, sub, top = 4)
    if (offer == null) {
        card.link("检查电脑请求") {
            if (app.coordinator.syncing) toast("正在同步…") else app.coordinator.manual()
        }
    } else {
        val direction = if (offer.receive) "从电脑接收" else "发到电脑"
        val detail = when (offer.kind) {
            "bindings" -> "只合并双方都已有的私聊。会替换同一好友的人设，并启用对应绑定。"
            "rules" -> "仅覆盖私聊和默认群回复开关，保留限速和历史设置。"
            else -> "仅同步该插件的开关。"
        }
        card.button(direction + " · " + offer.label) {
            ask(direction + offer.label + "？", listOf(offer.note, detail).filter { it.isNotBlank() }.joinToString("\n"),
                "确认") { runCatching { hook.accept(offer) }.onFailure { toast(it.hint()) } }
        }
    }
}
