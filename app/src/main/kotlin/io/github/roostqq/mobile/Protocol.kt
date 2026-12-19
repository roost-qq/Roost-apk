package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime

internal enum class Scene(val title: String) { DIRECT("私聊"), MENTION("群 @") }

internal data class Incoming(
    val scene: Scene,
    val peer: String,
    val sender: String,
    val messageId: String,
    val text: String,
    val timestamp: Long?,
) {
    override fun toString() = "Incoming($scene)"
    fun dedupeKey(appId: String) = fingerprint("message", appId, scene.name, peer, messageId)
    // Keep two people in the same group from receiving each other's personal history.
    fun threadKey(appId: String) = fingerprint("thread", appId, scene.name, peer, sender)
    // Group facts are explicitly shared with the group. Conversations still use the member-specific key.
    fun roomKey(appId: String) = if (scene == Scene.DIRECT) threadKey(appId)
        else fingerprint("thread", appId, scene.name, peer, "")

    fun replyBody(answer: String): JSONObject {
        require(answer.isNotBlank())
        return JSONObject().put("msg_type", 0).put("content", answer)
            .put("msg_id", messageId).put("msg_seq", 1)
    }

    companion object {
        private val openId = Regex("[A-Za-z0-9_-]{1,160}")
        private val selfMention = Regex("^\\s*<@!?[A-Za-z0-9_-]{1,160}>\\s*")

        fun parse(type: String, data: JSONObject, rules: Rules, botId: String = ""): Incoming? {
            val scene = when {
                type == "C2C_MESSAGE_CREATE" && rules.privateChat -> Scene.DIRECT
                type == "GROUP_AT_MESSAGE_CREATE" && rules.groupAt -> Scene.MENTION
                else -> return null
            }
            val author = data.optJSONObject("author") ?: return null
            if (author.optBoolean("bot") || (botId.isNotBlank() && author.identifier("id") == botId)) return null
            val sender = author.identifier(if (scene == Scene.DIRECT) "user_openid" else "member_openid")
                .ifBlank { author.identifier("id") }
                .ifBlank { author.identifier("user_openid") }
            val peer = if (scene == Scene.DIRECT) sender else data.identifier("group_openid")
            val id = data.identifier("id")
            if (!sender.matches(openId) || !peer.matches(openId) || id.isEmpty() ||
                id.length > 512 || id.any { it.isISOControl() }) return null
            val raw = data.text("content")
            val message = (if (scene == Scene.MENTION) raw.replaceFirst(selfMention, "") else raw)
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim()
            val time = data.identifier("timestamp")
            val date = time.toLongOrNull()?.let { if (it in 1..9999999999L) it * 1000 else it }
                ?: runCatching { OffsetDateTime.parse(time).toInstant().toEpochMilli() }.getOrNull()
            return Incoming(scene, peer, sender, id, message.limit(4097), date)
        }
    }
}

/** All calls run on the gateway's single event loop. A new READY is a new sequence space. */
internal class Session {
    var sessionId = ""
        private set
    var sequence: Long? = null
        private set
    var botId = ""
        private set
    var botName = ""
        private set
    val resumable get() = sessionId.isNotBlank() && sequence != null
    fun invalidate() {
        sessionId = ""
        sequence = null
        botId = ""
        botName = ""
    }

    fun accept(event: JSONObject): Boolean {
        val type = event.text("t")
        val seq = (event.opt("s") as? Number)?.toLong()
        if (type == "READY") {
            val data = event.optJSONObject("d") ?: return false
            if (data.text("session_id").isBlank()) return false
            sessionId = data.text("session_id")
            sequence = seq
            botId = data.optJSONObject("user")?.identifier("id").orEmpty()
            botName = data.optJSONObject("user")?.text("username").orEmpty()
                .filterNot { it.isISOControl() }.limit(32)
            return true
        }
        if (type == "RESUMED") {
            if (!resumable) return false
            if (seq != null && seq > (sequence ?: -1)) sequence = seq
            return true
        }
        if (sessionId.isEmpty()) return false
        if (seq != null) {
            if (seq <= (sequence ?: -1)) return false
            sequence = seq
        }
        return true
    }

    fun auth(access: String): JSONObject {
        val data = JSONObject().put("token", "QQBot $access")
        if (resumable) return envelope(6, data.put("session_id", sessionId).put("seq", sequence))
        invalidate()
        data.put("intents", 1 shl 25).put("shard", JSONArray().put(0).put(1))
            .put("properties", JSONObject().put("$" + "os", "android")
                .put("$" + "browser", "roost").put("$" + "device", "roost-android"))
        return envelope(2, data)
    }

    fun heartbeat(): JSONObject = envelope(1, sequence ?: JSONObject.NULL)

    private fun envelope(op: Int, data: Any) = JSONObject().put("op", op).put("d", data)

    fun closeReason(code: Int): Problem? {
        if (code == 4006 || code == 4007 || code == 4902) invalidate()
        val detail = when (code) {
            4004 -> "QQ 鉴权失败，请检查 AppID 和 AppSecret。"
            4010, 4012, 4013 -> "QQ 网关地址或事件订阅参数被拒绝，请检查平台设置。"
            4011, 4014 -> "请在 QQ 开放平台确认机器人已上线，并开通私聊和群聊消息权限。"
            4902 -> "机器人已在其他设备登录。点“重新连接”可在本机接收消息，另一台设备会下线。"
            4914, 4915 -> "机器人已被平台停用，请查看 QQ 开放平台的账号状态。"
            else -> return null
        }
        return Problem("$detail ($code)", true)
    }
}
