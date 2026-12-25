package io.github.roostqq.mobile

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Compiled only into io.github.roostqq.mobile.lab, whose manifest removes INTERNET. */
class LabApp : RoostApp() {
    private val generation = AtomicInteger()
    private var qrKey: ByteArray? = null
    private var qrPolls = 0
    override fun newCalls(): Calls = Calls(clientBuilder().addInterceptor { chain ->
        val request = chain.request()
        val body = request.body?.let { b ->
            val out = Buffer()
            b.writeTo(out)
            JSONObject(out.readUtf8())
        }
        val path = request.url.encodedPath
        val data = JSONObject()
        var status = 200
        when (path) {
            "/lite/create_bind_task" -> {
                qrKey = Base64.getDecoder().decode(body!!.getString("key"))
                qrPolls = 0
                data.put("data", JSONObject().put("task_id", "RoostLocalQrTest"))
            }
            "/lite/poll_bind_result" -> {
                if (++qrPolls < 4) data.put("data", JSONObject().put("status", 1))
                else {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(qrKey!!, "AES"))
                    val encrypted = cipher.iv + cipher.doFinal("local-secret-only".toByteArray())
                    data.put("data", JSONObject().put("status", 2).put("bot_appid", "998877665")
                        .put("bot_encrypt_secret", Base64.getEncoder().encodeToString(encrypted)))
                }
            }
            "/app/getAppAccessToken" -> {
                if (body?.text("clientSecret") == "wrong") {
                    status = 401
                    data.put("message", "Never show this fake secret")
                } else data.put("access_token", "lab-only").put("expires_in", "7200")
            }
            "/gateway/bot" -> {
                check(request.header("Authorization") == "QQBot lab-only")
                data.put("url", "wss://lab.bot.qq.com/gateway")
            }
            "/v1/models" -> data.put("data", JSONArray().put(JSONObject().put("id", FLASH)).put(JSONObject().put("id", PRO)))
            "/v1/chat/completions" -> {
                if (request.header("Authorization") == "Bearer wrong") {
                    status = 401
                    data.put("error", JSONObject().put("message", "untrusted remote content"))
                } else {
                    val chat = body!!.getJSONArray("messages")
                    val last = chat.getJSONObject(chat.length() - 1).getString("content")
                    val first = chat.getJSONObject(0)
                    if (first.text("role") == "system" && first.text("content").startsWith("你是个靠谱的助手。")) {
                        Log.i(TAG, "verified helper prompt")
                    }
                    val text = when {
                        last.contains("OK") -> "OK"
                        request.header("Authorization") == "Bearer silent" -> "<<skip>>"
                        last.contains("公园") -> "可以去湖边的小径散步。出门前记得带上水和一件薄外套。"
                        last.contains("集合") -> "下午三点，我们在公园南门见。"
                        else -> "收到啦，今天也要记得休息。"
                    }
                    data.put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", text))))
                    Log.i(TAG, "model turns=" + chat.length())
                }
            }
            "/v2/groups/group_example/messages", "/v2/users/friend_example/messages" -> {
                val id = body!!.text("msg_id")
                val group = path.startsWith("/v2/groups")
                check(group == id.startsWith("g-"))
                check(body.getInt("msg_seq") == 1 && body.getInt("msg_type") == 0 && body.text("content").isNotBlank())
                check(request.header("Authorization") == "QQBot lab-only")
                val answer = body.getString("content")
                check(!FirstReply.isSkip(answer))
                if (answer == FirstReply.ACK) Log.i(TAG, "first acknowledgement")
                val feature = when {
                    id.startsWith("d-echo-") -> if (answer == "演练回声") "echo" else "failed"
                    id.startsWith("g-dice-") -> if (" / 6" in answer && "最高" in answer) "dice" else "failed"
                    id.startsWith("d-tools-") -> if (answer.endsWith("字数：3")) "tools" else "failed"
                    id.startsWith("g-notes-") -> if ("roost" in answer.lowercase()) "knowledge" else "failed"
                    else -> null
                }
                if (feature != null) Log.i(TAG, "plugin reply " + feature)
                Log.i(TAG, "receipt " + (if (group) "group " else "direct ") + id)
                data.put("id", "r-$id")
            }
            else -> status = 404
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("Local only")
            .body(data.toString().toResponseBody("application/json".toMediaType())).build()
    }.build())

    override fun sockets(calls: Calls): WebSocket.Factory = object : WebSocket.Factory {
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
            LocalSocket(request, listener, generation.incrementAndGet(), plugins.state.enabled)
    }

    private class LocalSocket(private val req: Request, private val listener: WebSocketListener,
                              private val seq: Int, private val enabled: Set<Plugin>) : WebSocket {
        private val queue = Handler(Looper.getMainLooper())
        private val id = SystemClock.elapsedRealtime().toString()
        @Volatile private var stopped = false
        init { deliver(JSONObject().put("op", 10).put("d", JSONObject().put("heartbeat_interval", 1400)), 150) }

        private fun deliver(obj: JSONObject, delay: Long) {
            queue.postDelayed({ if (!stopped) listener.onMessage(this, obj.toString()) }, delay)
        }

        private fun dispatch(type: String, sequence: Int, d: JSONObject, delay: Long) =
            deliver(JSONObject().put("op", 0).put("t", type).put("s", sequence).put("d", d), delay)

        // Lock-screen run. The fixture produces one event per two minutes and a replay of
        // the same message id. Ending the service cancels the timer and all later events.
        private fun longRun(sequence: Int, index: Int = 1) {
            if (index > 35 || stopped) return
            queue.postDelayed({
                if (!stopped) {
                    val group = index % 2 == 0
                    val scene = if (group) "GROUP_AT_MESSAGE_CREATE" else "C2C_MESSAGE_CREATE"
                    val data = message(group, "soak-$id-$index", "后台收发测试 $index")
                    dispatch(scene, sequence + 1, data, 0)
                    dispatch(scene, sequence + 2, data, 100)
                    longRun(sequence + 2, index + 1)
                }
            }, 120000L)
        }

        private fun message(group: Boolean, label: String, text: String) = JSONObject().put("id", (if (group) "g-" else "d-") + label)
            .put("content", text).put("group_openid", "group_example")
            .put("author", JSONObject().put("member_openid", "member_example").put("user_openid", "friend_example"))

        override fun request() = req
        override fun queueSize() = 0L
        override fun send(bytes: ByteString) = false
        override fun send(text: String): Boolean {
            if (stopped) return false
            val p = JSONObject(text)
            when (p.getInt("op")) {
                1 -> deliver(JSONObject().put("op", 11), 10)
                2 -> {
                    check(p.getJSONObject("d").getInt("intents") == 33554432)
                    Log.i(TAG, "identify " + seq)
                    dispatch("READY", 1, JSONObject().put("session_id", id).put("user", JSONObject().put("username", "小栖 · 本机演练")), 120)
                    val first = message(false, id, "今天天气不错，想去公园走走。")
                    // Deliberately race READY, then redeliver the same ID after it.
                    dispatch("C2C_MESSAGE_CREATE", 2, first, 50)
                    dispatch("C2C_MESSAGE_CREATE", 3, first, 1650)
                    dispatch("GROUP_MESSAGE_CREATE", 4, message(true, "ignored", "不应回复"), 1750)
                    dispatch("GROUP_AT_MESSAGE_CREATE", 5, message(true, id, "<@1234> 我们几点集合？"), 2100)
                    deliver(JSONObject().put("op", 7), 3700)
                }
                6 -> {
                    val meta = p.getJSONObject("d")
                    val previous = meta.getInt("seq")
                    val original = meta.getString("session_id")
                    Log.i(TAG, "resume from " + previous)
                    dispatch("C2C_MESSAGE_CREATE", previous, message(false, "replay", "旧消息"), 120)
                    dispatch("RESUMED", previous, JSONObject(), 150)
                    dispatch("C2C_MESSAGE_CREATE", previous + 1, message(false, "next-$original", "那我先出发啦。"), 900)
                    dispatch("GROUP_AT_MESSAGE_CREATE", previous + 2, message(true, "background-$original", "收到集合通知了。"), 16000)
                    var last = previous + 2
                    fun example(plugin: Plugin, group: Boolean, label: String, text: String) {
                        if (plugin !in enabled) return
                        val type = if (group) "GROUP_AT_MESSAGE_CREATE" else "C2C_MESSAGE_CREATE"
                        val data = message(group, "$label-$original", text)
                        dispatch(type, ++last, data, 16500L + (last - previous) * 380L)
                        dispatch(type, ++last, data, 16500L + (last - previous) * 380L)
                    }
                    example(Plugin.ECHO, false, "echo", "/echo 演练回声")
                    example(Plugin.DICE, true, "dice", "<@1234> /roll 6")
                    example(Plugin.TOOLS, false, "tools", "/字数 早上好")
                    example(Plugin.KNOWLEDGE, true, "notes", "<@1234> /查 roost")
                    longRun(last)
                }
            }
            return true
        }
        override fun close(code: Int, reason: String?): Boolean { cancel(); return true }
        override fun cancel() { stopped = true; queue.removeCallbacksAndMessages(null) }
    }

    companion object { private const val TAG = "RoostIsolatedLab" }
}
