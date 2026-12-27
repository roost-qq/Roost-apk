package io.github.roostqq.mobile

import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.random.Random

internal enum class Phase { STOPPED, STARTING, ONLINE, RETRYING, ERROR }

internal data class Link(
    val phase: Phase = Phase.STOPPED,
    val detail: String = "",
    val botName: String = "",
    val since: Long = System.currentTimeMillis(),
    val takenOver: Boolean = false,
    val canRetryNow: Boolean = false,
    val retryAtElapsed: Long? = null,
) {
    fun retryRemaining(elapsed: Long) = retryAtElapsed?.let { (it - elapsed).coerceAtLeast(0L) }
    val running get() = phase == Phase.STARTING || phase == Phase.RETRYING || phase == Phase.ONLINE
    val title get() = when (phase) {
        Phase.STOPPED -> "已停止"
        Phase.STARTING -> "正在连接"
        Phase.ONLINE -> "在线"
        Phase.RETRYING -> "等待重连"
        Phase.ERROR -> if (takenOver) "其他设备已接管" else "连接中断"
    }
}

/**
 * One serial owner for socket, session, deadlines and retries. HTTP and reply generation never
 * run on the heartbeat thread. Every callback, including a late ticket, belongs to one epoch.
 */
internal class Gateway(
    private val api: AccountApi,
    private val sockets: WebSocket.Factory,
    rules: Rules,
    private val state: (Link) -> Unit,
    inbound: (Incoming) -> Unit,
    private val eventLoop: ScheduledThreadPoolExecutor = ScheduledThreadPoolExecutor(1) { Thread(it, "roost-gateway") },
    private val http: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "roost-auth") },
    private val backoff: (Int) -> Long = { n ->
        val max = min(60000L, 1500L shl min(n, 6))
        Random.nextLong(max / 2, max + 1L)
    },
    private val clock: () -> Long = { NANOSECONDS.toMillis(System.nanoTime()) },
    private val pulse: () -> Unit = {},
) : Closeable {
    private val stopped = AtomicBoolean(false)
    private val session = Session()
    private val inbox = GatewayInbox(rules, inbound)
    private var socket: WebSocket? = null
    private var epoch = 0L
    private var lastSocketEpoch = -1L
    private var started = false
    private var online = false
    private var network = true
    private var failed = false
    private var ticket: Ticket? = null
    private var attempts = 0
    private var retry: ScheduledFuture<*>? = null
    private var deadline: ScheduledFuture<*>? = null
    private var heartbeat: ScheduledFuture<*>? = null
    private var lastAck = 0L
    private var probeDeadline: ScheduledFuture<*>? = null
    private var heartbeatInterval = 45000L
    private var quotaUntil = 0L

    init { eventLoop.removeOnCancelPolicy = true }

    fun start(connected: Boolean = true) = post {
        if (started) return@post
        started = true
        network = connected
        connect()
    }

    /** Skip only a normal backoff. A second tap cannot start another handshake. */
    fun retryNow() = post {
        if (failed || !started || !network || online || (!session.resumable && quotaUntil > clock())) return@post
        if (retry?.cancel(false) != true) return@post
        retry = null
        connect()
    }

    /** Android may suspend timers while idle. Verify the existing channel without creating a second one. */
    fun probeAfterWake() = post {
        if (!online || !network || probeDeadline != null || clock() - lastAck < heartbeatInterval) return@post
        val generation = epoch
        write(session.heartbeat())
        if (generation != epoch) return@post
        probeDeadline = eventLoop.schedule({
            if (generation == epoch && !stopped.get()) reconnect("恢复运行后未收到 QQ 心跳确认。")
        }, 8500L, MILLISECONDS)
    }

    fun networkChanged(connected: Boolean, replaced: Boolean = false) = post {
        if (connected == network && !replaced) return@post
        network = connected
        if (!started || failed) return@post
        disconnect()
        if (network) connect() else offline()
    }

    private fun post(work: () -> Unit) {
        if (stopped.get()) return
        try {
            eventLoop.execute {
                if (!stopped.get() && !failed) {
                    try {
                        work()
                    } catch (_: Exception) {
                        reconnect("QQ 网关响应异常。")
                    }
                }
            }
        } catch (_: RejectedExecutionException) { /* service is stopping */ }
    }

    private fun offline() {
        state(Link(Phase.RETRYING, "网络不可用，联网后会自动重连。"))
    }

    private fun connect() {
        if (stopped.get() || failed || !started) return
        if (!network) return offline()
        val wait = quotaUntil - clock()
        if (!session.resumable && wait > 0L) return waitForQuota(wait)
        val generation = ++epoch
        val resume = session.resumable
        state(Link(Phase.STARTING, if (resume) "正在恢复 QQ 会话…" else "正在连接 QQ 官方网关…"))
        http.execute {
            val result = runCatching { api.ticket(resume) }
            post {
                if (generation != epoch) return@post
                val error = result.exceptionOrNull()
                if (error != null) {
                    if (error is Problem && error.permanent) fatal(error.hint)
                    else reconnect(error.hint("暂时连不上 QQ。"))
                    return@post
                }
                val issued = result.getOrThrow()
                if (issued.waitMillis > 0L) {
                    quotaUntil = clock() + issued.waitMillis
                    waitForQuota(issued.waitMillis)
                    return@post
                }
                ticket = issued
                val request = Request.Builder().url(validateGateway(issued.url)).build()
                socket = sockets.newWebSocket(request, listener(generation))
                lastSocketEpoch = generation
                deadline = eventLoop.schedule({
                    if (generation == epoch && !online) reconnect("QQ 网关握手超时。")
                }, 25L, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }

    private fun listener(generation: Long) = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) = post {
            if (generation != epoch || webSocket !== socket) return@post
            if (text.length > MAX_BODY) return@post
            val packet = runCatching { JSONObject(text) }.getOrNull() ?: return@post
            when (packet.optInt("op", -1)) {
                10 -> {
                    if (heartbeat != null) return@post
                    val interval = packet.optJSONObject("d")?.optLong("heartbeat_interval", 45000L)
                        ?.coerceIn(1000L, 120000L) ?: 45000L
                    heartbeatInterval = interval
                    lastAck = clock()
                    heartbeat = eventLoop.scheduleWithFixedDelay({
                        if (generation != epoch || stopped.get()) return@scheduleWithFixedDelay
                        if (clock() - lastAck > interval * 5 / 2) reconnect("QQ 心跳超时。")
                        else write(session.heartbeat())
                    }, interval, interval, MILLISECONDS)
                    val token = ticket?.token ?: return@post
                    ticket = null
                    write(session.auth(token))
                }
                1 -> write(session.heartbeat())
                11 -> {
                    lastAck = clock()
                    probeDeadline?.cancel(false)
                    probeDeadline = null
                    if (online) pulse()
                }
                7 -> reconnect("QQ 请求重新连接。")
                9 -> {
                    session.invalidate()
                    // Re-read gateway limits before ever sending a fresh Identify.
                    reconnect("QQ 会话已过期。")
                }
                0 -> {
                    if (heartbeat == null) return@post
                    val type = packet.text("t")
                    if (type == "READY" || type == "RESUMED") {
                        if (!session.accept(packet)) return@post
                        online = true
                        deadline?.cancel(false)
                        attempts = 0
                        inbox.ready(session)
                        state(Link(Phase.ONLINE,
                            if (type == "RESUMED") "会话已恢复，正在接收消息。" else "已连接 QQ，正在接收消息。",
                            session.botName))
                    } else {
                        inbox.message(session, packet)
                    }
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size <= MAX_BODY) onMessage(webSocket, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            closed(webSocket, code)
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = closed(webSocket, code)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = post {
            if (generation != epoch || webSocket !== socket) return@post
            if (response?.code == 403) fatal("QQ 拒绝了网关连接，请检查开放平台的授权和 IP 白名单。")
            else reconnect(t.hint("QQ 连接已断开。"))
        }

        private fun closed(webSocket: WebSocket, code: Int) = post {
            // Some transports report a network failure before the server's
            // close frame. Stop the pending retry, but never terminate a newer socket.
            if (code == 4902 && generation == lastSocketEpoch) {
                fatal(requireNotNull(session.closeReason(code)).hint, takenOver = true)
                return@post
            }
            if (generation != epoch || webSocket !== socket) return@post
            val problem = session.closeReason(code)
            if (problem == null) reconnect("QQ 连接已断开（$code）。") else fatal(problem.hint)
        }
    }

    private fun write(packet: JSONObject) {
        if (!stopped.get() && socket?.send(packet.toString()) != true) reconnect("暂时无法向 QQ 发送心跳或验证信息。")
    }

    private fun waitForQuota(delay: Long) {
        disconnect()
        if (stopped.get()) return
        state(Link(Phase.RETRYING, "QQ 建连额度已用完，额度恢复后自动重连。", retryAtElapsed = quotaUntil))
        retry = eventLoop.schedule({ connect() }, delay, MILLISECONDS)
    }

    private fun fatal(reason: String, takenOver: Boolean = false) {
        if (stopped.get()) return
        failed = true
        disconnect()
        state(Link(Phase.ERROR, reason, takenOver = takenOver))
    }

    private fun reconnect(reason: String) {
        if (failed || stopped.get()) return
        disconnect()
        if (!network) return offline()
        val delay = backoff(attempts++)
        state(Link(Phase.RETRYING, reason, canRetryNow = true, retryAtElapsed = clock() + delay))
        retry = eventLoop.schedule({ connect() }, delay, MILLISECONDS)
    }

    private fun disconnect() {
        ++epoch
        inbox.disconnected()
        online = false
        retry?.cancel(false)
        retry = null
        deadline?.cancel(false)
        heartbeat?.cancel(false)
        probeDeadline?.cancel(false)
        probeDeadline = null
        heartbeat = null
        ticket = null
        val old = socket
        socket = null
        old?.cancel()
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        http.shutdownNow()
        eventLoop.execute {
            disconnect()
            session.invalidate()
            eventLoop.shutdown()
        }
    }
}
