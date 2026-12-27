package io.github.roostqq.mobile

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Numeric private IPv4 only. No DNS, proxies, web redirects or shared HTTP client headers. */
internal fun lanAddress(ip: String): Boolean {
    val numbers = ip.split('.').map {
        val part = it.toIntOrNull() ?: return false
        if (part !in 0..255 || it != part.toString()) return false
        part
    }
    return numbers.size == 4 && (numbers[0] == 10 || numbers[0] == 172 && numbers[1] in 16..31 ||
        numbers[0] == 192 && numbers[1] == 168)
}

internal data class Invitation(val ip: String, val port: Int, val pin: String, val code: String) {
    override fun toString() = "Invitation(***)"
    companion object {
        fun parse(value: String): Invitation {
            val text = value.trim().uppercase(java.util.Locale.ROOT).replace('：', ':')
                .replace(Regex("[\\s·-]"), "").removePrefix("ROOST1:")
            val parts = text.split(':')
            val port = parts.getOrNull(1)?.toIntOrNull()
            if (parts.size !in 3..4 || !lanAddress(parts[0]) || port == null || port !in 1025..65535 ||
                port.toString() != parts[1]) throw Problem("请核对电脑上显示的局域网地址和端口。")
            val full = parts.drop(2).joinToString("").replace('O', '0').replace('I', '1').replace('L', '1')
            if (!full.matches(Regex("[0-9A-HJKMNP-TV-Z]{20}[0-9]{6}"))) throw Problem("请核对电脑上的 5 组校验字符和末尾 6 位数字。")
            return Invitation(parts[0], port, full.take(20), full.takeLast(6))
        }
    }
}

private fun pinOf(bytes: ByteArray): String = buildString {
    for (bit in 0 until 100 step 5) {
        val offset = bit / 8
        val bits = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
        append("0123456789ABCDEFGHJKMNPQRSTVWXYZ"[(bits ushr (11 - bit % 8)) and 31])
    }
}

/** A desktop-specific TLS pin. Never install an accepted certificate into a shared/global trust store. */
private class LinkTrust(private val pin: String, private val pairing: Boolean) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificate not accepted")
    }
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.singleOrNull() ?: throw CertificateException("Expected a single device certificate")
        leaf.checkValidity()
        val hash = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
        val actual = if (pairing) pinOf(hash) else Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
        if (!MessageDigest.isEqual(pin.toByteArray(), actual.toByteArray())) throw CertificateException("Device mismatch")
    }
}

internal interface ComputerClient {
    fun pair(invitation: Invitation, config: Config): Computer
    fun send(computer: Computer, data: JSONObject): JSONObject
    fun cancel()
}

internal class LinkTransport(private val newSocket: () -> Socket = { Socket(Proxy.NO_PROXY) }) : ComputerClient {
    @Volatile private var current: Socket? = null
    override fun cancel() { runCatching { current?.close() } }

    override fun pair(invitation: Invitation, config: Config): Computer {
        val bot = fingerprint("bot", config.account.appId)
        val token = newLinkId()
        val data = JSONObject().put("v", 1).put("op", "pair").put("token", token).put("bot", bot)
            .put("code", invitation.code)
        val (_, certificate) = exchange(invitation.ip, invitation.port, invitation.pin, data, true)
        return Computer(invitation.ip, invitation.port, certificate, token, bot, config.model.contextKey)
    }

    override fun send(computer: Computer, data: JSONObject) =
        exchange(computer.ip, computer.port, computer.certificate, data, false).first

    private fun exchange(ip: String, port: Int, pin: String, data: JSONObject, pairing: Boolean): Pair<JSONObject, String> {
        require(lanAddress(ip) && port in 1025..65535)
        val address = InetAddress.getByAddress(ip.split('.').map { it.toInt().toByte() }.toByteArray())
        val tls = SSLContext.getInstance("TLSv1.3")
        tls.init(null, arrayOf(LinkTrust(pin, pairing)), null)
        val payload = data.toString().toByteArray(Charsets.UTF_8)
        require(payload.size in 2..LINK_LIMIT)
        val operation = data.getString("op")
        try {
            newSocket().use { raw ->
                current = raw
                raw.soTimeout = 8000
                raw.connect(InetSocketAddress(address, port), 4500)
                (tls.socketFactory.createSocket(raw, ip, port, true) as SSLSocket).use { socket ->
                    socket.enabledProtocols = arrayOf("TLSv1.3")
                    socket.soTimeout = 8000
                    socket.startHandshake()
                    val peer = socket.session.peerCertificates.single()
                    val fingerprint = Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256").digest(peer.encoded))
                    socket.soTimeout = if (operation == "wait") 35000 else 15000
                    DataOutputStream(socket.outputStream).apply { writeInt(payload.size); write(payload); flush() }
                    val input = DataInputStream(socket.inputStream)
                    val size = input.readInt()
                    require(size in 2..LINK_LIMIT)
                    val response = JSONObject(ByteArray(size).also { input.readFully(it) }.toString(Charsets.UTF_8))
                    if (!response.optBoolean("ok")) throw linkError(response.text("error"))
                    return response to fingerprint
                }
            }
        } catch (error: javax.net.ssl.SSLException) {
            if (generateSequence<Throwable>(error) { it.cause }.take(8).none { it is CertificateException }) throw error
            throw Problem("电脑证书不匹配或已失效。请核对两端时间和配对信息，必要时重新配对。", true)
        } finally {
            payload.fill(0)
            current = null
        }
    }

    private fun linkError(error: String): Problem = when (error) {
        "auth" -> Problem("配对已失效，请解除本机配对，再用电脑上的新二维码连接。", true)
        "account" -> Problem("机器人或人格不匹配。请核对两端的 AppID，并恢复配对时的人格与记忆开关。", true)
        "invalid" -> Problem("请先更新桌面版，或关闭人格同步继续同步记忆。", true)
        "persona" -> Problem("无法同步当前人格。请检查人设正文和长度，或换一份人设再试。", true)
        "profile" -> Problem("同步期间人格已改变，正在重新核对。")
        "handoff" -> Problem("切换未完成。请确认另一端已停止，再在首页重新连接。", true)
        "invite" -> Problem("配对信息有误或已过期，请在电脑上重新生成。")
        "clock" -> Problem("两端时间相差超过两分钟，请打开系统自动校时。")
        "limit" -> Problem("本次数据过多，请稍后重试。")
        else -> Problem("电脑暂时无法保存记忆，请检查电脑端存储和联动状态。")
    }

    private companion object { const val LINK_LIMIT = 2 * 1024 * 1024 }
}
