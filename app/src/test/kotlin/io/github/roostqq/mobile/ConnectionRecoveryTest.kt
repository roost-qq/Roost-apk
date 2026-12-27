package io.github.roostqq.mobile

import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ConnectionRecoveryTest {
    @Test fun bootRequiresOptInAndAnExistingOnlineRecord() {
        val bot = "90000011"
        var disk: String? = null
        val recovery = ConnectionRecovery(null) { disk = it }
        fun restart(enabled: Boolean) = ConnectionRecovery(disk) {}.shouldResumeOnBoot(enabled)
        assertFalse(restart(true))
        recovery.request(bot)
        assertFalse(restart(true))
        recovery.confirmed(bot)
        assertFalse(restart(false))
        assertTrue(restart(true))
        assertFalse(ConnectionRecovery(disk) {}.canConnect("90000012"))
        recovery.stop(bot)
        assertFalse(restart(true))
        recovery.request(bot)
        recovery.confirmed(bot)
        recovery.stop()
        assertFalse(restart(true))
    }

    @Test fun onlyConfirmedLoginsSurviveProcessDeathAndPackageReplacement() {
        val bot = "90000011"
        var disk: String? = null
        fun restart() = ConnectionRecovery(disk) { disk = it }
        val first = restart()
        first.request(bot)
        assertTrue(first.requested)
        assertTrue(first.canConnect(bot))
        assertFalse(first.recoverable)
        assertFalse(restart().canConnect(bot))
        assertNull(disk)
        first.confirmed(bot)
        assertFalse(requireNotNull(disk).contains(bot))
        first.interrupted()
        assertTrue(restart().recoverable)
        assertTrue(restart().canRestore(bot))
        assertFalse(restart().canConnect("90000012"))
        assertFalse(ConnectionRecovery("running:" + fingerprint("bot", bot)) {}.recoverable)
        first.request("90000012")
        assertFalse(restart().canRestore(bot))
        assertFalse(restart().canRestore("90000012"))
    }

    @Test fun stoppedTakenOverAndClearedAccountsDoNotReconnect() {
        val bot = "90000011"
        var disk: String? = null
        fun restart() = ConnectionRecovery(disk) { disk = it }
        val first = restart()
        first.request(bot)
        first.confirmed(bot)
        first.stop(bot)
        assertTrue(restart().paused(bot))
        assertFalse(restart().requested)
        val retry = restart()
        retry.request(bot)
        assertTrue(retry.canConnect(bot))
        assertFalse(restart().canRestore(bot))
        retry.confirmed(bot)
        assertTrue(restart().canRestore(bot))
        retry.stop()
        retry.confirmed(bot)
        assertNull(disk)
        assertFalse(restart().requested)
        assertFalse(restart().paused(bot))
    }

    private fun direct(seq: Int, id: String, author: String = "sender") = JSONObject()
        .put("t", "C2C_MESSAGE_CREATE").put("s", seq)
        .put("d", JSONObject().put("id", id).put("content", "hello")
            .put("author", JSONObject().put("id", author).put("user_openid", author)))

    private fun ready(seq: Int) = JSONObject().put("t", "READY").put("s", seq)
        .put("d", JSONObject().put("session_id", "session").put("user", JSONObject().put("id", "bot")))

    @Test fun firstMessagesCrossReadyAndResumeOnlyOnce() {
        val received = mutableListOf<String>()
        val inbox = GatewayInbox(Rules()) { received.add(it.messageId) }
        val session = Session()
        inbox.message(session, direct(2, "early"))
        inbox.message(session, direct(3, "early"))
        inbox.message(session, direct(4, "self", "bot"))
        inbox.message(session, direct(5, "group").put("t", "GROUP_AT_MESSAGE_CREATE").apply {
            getJSONObject("d").put("group_openid", "group")
            getJSONObject("d").getJSONObject("author").put("member_openid", "sender")
        })
        assertTrue(received.isEmpty())
        assertTrue(session.accept(ready(1)))
        inbox.ready(session)
        assertEquals(listOf("early", "group"), received)
        assertEquals(5L, session.sequence)
        inbox.message(session, direct(6, "early"))
        inbox.disconnected()
        assertEquals(6, session.auth("fixture").getInt("op"))
        inbox.message(session, direct(7, "before-resumed"))
        assertTrue(session.accept(JSONObject().put("t", "RESUMED").put("s", 7)))
        inbox.ready(session)
        inbox.message(session, direct(8, "before-resumed"))
        assertEquals(listOf("early", "group", "before-resumed"), received)
    }

    @Test fun noDispatchLeaksOutOfAFailedHandshakeOrDisabledRule() {
        val received = mutableListOf<Incoming>()
        val inbox = GatewayInbox(Rules()) { received.add(it) }
        val session = Session()
        inbox.message(session, direct(1, "failed"))
        inbox.disconnected()
        assertTrue(session.accept(ready(1)))
        inbox.ready(session)
        val filtered = GatewayInbox(Rules(privateChat = false)) { received.add(it) }
        filtered.message(session, direct(2, "disabled"))
        assertTrue(received.isEmpty())
    }

    private class Socket(private val req: Request, val listener: WebSocketListener) : WebSocket {
        override fun request() = req
        override fun queueSize() = 0L
        override fun send(text: String) = true
        override fun send(bytes: ByteString) = true
        override fun cancel() {}
        override fun close(code: Int, reason: String?) = true
    }

    @Test fun delayedTakeoverCancelsPendingRetryAfterTransportError() {
        val sockets = LinkedBlockingQueue<Socket>()
        val states = LinkedBlockingQueue<Link>()
        val calls = AtomicInteger()
        val api = object : AccountApi {
            override fun ticket(resume: Boolean): Ticket {
                calls.incrementAndGet()
                return Ticket("wss://api.bot.qq.com/websocket", "fixture")
            }
            override fun send(message: Incoming, text: String) = error("No outbound requests")
        }
        val factory = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener) =
                Socket(request, listener).also { sockets.add(it) }
        }
        fun next() = requireNotNull(states.poll(3, TimeUnit.SECONDS))
        Gateway(api, factory, Rules(), { states.add(it) }, {}, backoff = { 60000L }).use { gateway ->
            gateway.start()
            assertEquals(Phase.STARTING, next().phase)
            val socket = requireNotNull(sockets.poll(3, TimeUnit.SECONDS))
            socket.listener.onFailure(socket, IOException(), null)
            assertEquals(Phase.RETRYING, next().phase)
            socket.listener.onClosing(socket, 4902, "")
            assertTrue(next().takenOver)
            gateway.retryNow()
            gateway.networkChanged(true, replaced = true)
            assertNull(states.poll(120, TimeUnit.MILLISECONDS))
            assertEquals(1, calls.get())
        }
    }
}
