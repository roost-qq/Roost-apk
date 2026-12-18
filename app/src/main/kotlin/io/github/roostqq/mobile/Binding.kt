package io.github.roostqq.mobile

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The task key never goes into the QR, saved state, links, or logs. */
internal class BindTask(val taskId: String, val key: ByteArray) {
    val url = "$Q_BIND/qqbot/openclaw/connect.html".toHttpUrl().newBuilder()
        .addQueryParameter("task_id", taskId).addQueryParameter("_wv", "2").build().toString()
    fun destroy() = key.fill(0)
}

internal class BindApi(private val calls: Calls) {
    private fun post(path: String, request: JSONObject): JSONObject {
        val result = calls.json("$Q_BIND/lite/$path".toHttpUrl(), request, seconds = 12)
        val data = result.json.optJSONObject("data")
        if (!result.ok || result.code != 0 || data == null)
            throw Problem("QQ 授权暂时不可用，可重新生成二维码或改用手动填写。")
        return data
    }

    fun create(): BindTask {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val result = post("create_bind_task", JSONObject().put("key", Base64.getEncoder().encodeToString(key)))
        val task = result.identifier("task_id")
        if (task.isBlank() || task.length > 512) throw Problem("QQ 未返回授权任务，请重试。")
        return BindTask(task, key)
    }

    fun poll(task: BindTask): Account? {
        val data = post("poll_bind_result", JSONObject().put("task_id", task.taskId))
        return when (data.optInt("status")) {
            0, 1 -> null
            2 -> {
                val secret = decrypt(data.text("bot_encrypt_secret"), task.key)
                Account(data.identifier("bot_appid"), secret).also { it.validate() }
            }
            3 -> throw Problem("二维码已过期，请重新生成。")
            else -> throw Problem("授权未完成，请重新生成二维码或改用手动填写。")
        }
    }

    companion object {
        fun decrypt(payload: String, key: ByteArray): String {
            try {
                val bytes = Base64.getDecoder().decode(payload)
                require(bytes.size in 29..4096 && key.size == 32)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, 0, 12))
                return cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8).trim()
            } catch (_: Exception) {
                throw Problem("QQ 授权校验未通过，请重新生成二维码。")
            }
        }
    }
}
