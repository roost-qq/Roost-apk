package io.github.roostqq.mobile

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class MemoryBook : BookStorage {
    @Volatile var saved: String? = null
    @Volatile var broken = false
    override fun read() = saved?.let { Book.decode(JSONObject(it)) }
    override fun write(book: Book) {
        if (broken) throw IOException("unwritable")
        saved = book.encode().toString()
    }
}

private fun eventually(timeout: Long = 5000, success: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout)
    while (System.nanoTime() < deadline) {
        if (success()) return
        Thread.sleep(15)
    }
    assertTrue("Condition failed after $timeout ms", success())
}

private val sampleConfig = Config(Account("9000001", "dummy"), Model(key = "sample-key"))
private val sampleDirect = Incoming(Scene.DIRECT, "privateUser", "privateUser", "source-A", "private text", null)
private val sampleGroup = Incoming(Scene.MENTION, "groupName", "memberName", "source-G", "group text", null)

private class LocalWriter : Writer {
    val count = AtomicInteger()
    val contexts = LinkedBlockingQueue<List<Exchange>>()
    override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?): String {
        count.incrementAndGet()
        contexts.add(context)
        return "answer-$message"
    }
}

private open class LocalApi : AccountApi {
    val delivered = LinkedBlockingQueue<String>()
    override fun ticket(resume: Boolean) = Ticket("wss://api.bot.qq.com/websocket", "access")
    override fun send(message: Incoming, text: String): Receipt {
        delivered.add(message.messageId)
        return Receipt.SENT
    }
}

class RuntimeTest {
    @Test fun durableDedupeAndThreadIsolationSurviveRelaunch() {
        val storage = MemoryBook()
        var time = 1800000000000L
        val book = Ledger(storage, now = { time })
        book.open(sampleConfig)
        val first = book.claim(sampleConfig, sampleDirect, false)!!
        book.complete(first, Stage.SENT, "first answer")
        val direct = book.claim(sampleConfig, sampleDirect.copy(messageId = "next"), false)!!
        assertEquals("first answer", book.context(direct).single().answer)
        val group = book.claim(sampleConfig, sampleGroup, false)!!
        assertTrue(book.context(group).isEmpty())
        book.complete(group, Stage.SENT, "group answer")
        val other = book.claim(sampleConfig, sampleGroup.copy(sender = "another", messageId = "other"), false)!!
        assertTrue(book.context(other).isEmpty())
        val duplicate = Ledger(storage, now = { time })
        duplicate.open(sampleConfig)
        assertNull(duplicate.claim(sampleConfig, sampleDirect, false))
        assertEquals(2, duplicate.book.turns.count { it.stage == Stage.UNCERTAIN })
        assertFalse(storage.saved!!.contains("privateUser"))
        assertFalse(storage.saved!!.contains("memberName"))
        assertFalse(storage.saved!!.contains("source-A"))
        time += 1_800_001L
        assertTrue(duplicate.context(direct).isEmpty())
        duplicate.clearHistory()
        assertTrue(duplicate.book.turns.isEmpty())
        assertNull(duplicate.claim(sampleConfig, sampleGroup, false))
        duplicate.open(sampleConfig.copy(account = Account("9111112", "new")))
        assertTrue(duplicate.book.seen.isEmpty())
    }

    @Test fun noHistoryLeavesNoMessageContentAndCapsCostAcrossRestarts() {
        val config = sampleConfig.copy(rules = Rules(history = false, perMinute = 1))
        val store = MemoryBook()
        var time = 1800000000000L
        val book = Ledger(store, now = { time })
        book.open(config)
        val turn = book.claim(config, sampleDirect, false)!!
        book.complete(turn, Stage.SENT, "not stored")
        val next = Ledger(store, now = { time })
        next.open(config)
        assertNull(next.claim(config, sampleGroup, false))
        assertEquals(2, next.book.stats.incoming)
        assertEquals(1, next.book.stats.sent)
        assertEquals(1, next.book.stats.issues)
        assertFalse(store.saved!!.contains("private text"))
        assertFalse(store.saved!!.contains("group text"))
        assertFalse(store.saved!!.contains("not stored"))
        assertTrue(next.book.turns.isEmpty())
        time += 60001
        assertNotNull(next.claim(config, sampleGroup.copy(messageId = "after"), false))
    }

    @Test fun recordIsBoundedAndExpiredOrBusyEventsDoNotGoToModels() {
        val memory = MemoryBook()
        var now = 1800000000000L
        val ledger = Ledger(memory, now = { now })
        ledger.open(sampleConfig)
        repeat(123) {
            now += 61000
            val current = ledger.claim(sampleConfig, sampleDirect.copy(messageId = "item-$it"), false)!!
            ledger.complete(current, Stage.SENT, "ok")
        }
        assertEquals(120, ledger.book.turns.size)
        assertNull(ledger.claim(sampleConfig, sampleGroup.copy(timestamp = now - 400000), false))
        assertNull(ledger.claim(sampleConfig, sampleDirect.copy(messageId = "full"), true))
        assertEquals(2, ledger.book.stats.issues)
        assertEquals(Stage.SKIPPED, ledger.book.turns.first().stage)
        ledger.open(sampleConfig.copy(rules = Rules(history = false)))
        assertTrue(ledger.book.turns.isEmpty())
    }

    @Test fun sameConversationSerializesBurstsAndDropsDuplicateBeforeBilling() {
        val ledger = Ledger(MemoryBook()).also { it.open(sampleConfig) }
        val api = LocalApi()
        val model = LocalWriter()
        val locks = AtomicInteger()
        val failed = AtomicBoolean()
        ReplyPump(sampleConfig, api, model, ledger, { failed.set(true) }, {
            locks.incrementAndGet()
            Closeable { locks.decrementAndGet() }
        }).use { pump ->
            repeat(9) { index ->
                repeat(2) { pump.receive(sampleDirect.copy(messageId = "id$index", text = "message$index")) }
            }
            eventually { ledger.book.stats.sent == 9 }
            assertEquals(9, model.count.get())
            assertEquals(9, ledger.book.stats.incoming)
            assertEquals(List(9) { "id$it" }, api.delivered.toList())
            assertEquals(List(9) { it.coerceAtMost(5) }, model.contexts.map { it.size })
            assertEquals(0, locks.get())
            assertFalse(failed.get())
        }
    }

    @Test fun cancelledAndUnconfirmedWritesAreNotReplayed() {
        val ledger = Ledger(MemoryBook()).also { it.open(sampleConfig) }
        val count = AtomicInteger()
        val api = object : LocalApi() {
            override fun send(message: Incoming, text: String): Receipt {
                count.incrementAndGet()
                throw IOException("disconnect after POST")
            }
        }
        val writer = LocalWriter()
        ReplyPump(sampleConfig, api, writer, ledger, {}).use {
            it.receive(sampleDirect)
            eventually { ledger.book.stats.issues == 1 }
            it.receive(sampleDirect)
            it.receive(sampleDirect.copy(messageId = "late", timestamp = 1))
            eventually { ledger.book.stats.issues == 2 }
            assertEquals(1, count.get())
            assertEquals(1, writer.count.get())
            assertEquals(Stage.UNCERTAIN, ledger.book.turns.last().stage)
        }
    }

    @Test fun fixedModeBypassesModelAndStopWhileGeneratingBlocksSend() {
        val config = sampleConfig.copy(model = Model(provider = Provider.FIXED))
        val ledger = Ledger(MemoryBook()).also { it.open(config) }
        val api = LocalApi()
        val model = LocalWriter()
        ReplyPump(config, api, model, ledger, {}).use {
            it.receive(sampleDirect)
            eventually { ledger.book.stats.sent == 1 }
            assertEquals(0, model.count.get())
        }
        val awaiting = CountDownLatch(1)
        val done = CountDownLatch(1)
        val blocked = object : Writer {
            override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?): String {
                awaiting.countDown()
                try { Thread.sleep(60000) } catch (_: InterruptedException) { /* expected */ }
                done.countDown()
                return "stale reply"
            }
        }
        val pump = ReplyPump(sampleConfig, api, blocked, ledger, {})
        pump.receive(sampleGroup)
        assertTrue(awaiting.await(3, TimeUnit.SECONDS))
        pump.close()
        assertTrue(done.await(3, TimeUnit.SECONDS))
        ledger.interrupted()
        assertEquals(1, api.delivered.size)
        assertEquals(Stage.UNCERTAIN, ledger.book.turns.first().stage)
    }

    @Test fun storageFailureDoesNotLeakOrDeliver() {
        val store = MemoryBook()
        val ledger = Ledger(store).also { it.open(sampleConfig) }
        val api = LocalApi()
        val writer = LocalWriter()
        val failure = CountDownLatch(1)
        store.broken = true
        ReplyPump(sampleConfig, api, writer, ledger, { failure.countDown() }).use {
            it.receive(sampleDirect)
            assertTrue(failure.await(3, TimeUnit.SECONDS))
            assertEquals(0, writer.count.get())
            assertEquals(0, api.delivered.size)
            assertEquals(0, ledger.book.stats.incoming)
        }
    }
}

/** A real WebSocket upgrade and loopback HTTP, with separate protocol peers, no external account. */
class SocketTest {
    private class Peer : WebSocketListener() {
        private val packets = LinkedBlockingQueue<JSONObject>()
        private lateinit var connection: WebSocket
        override fun onOpen(webSocket: WebSocket, response: Response) {
            connection = webSocket
            send("""{"op":10,"d":{"heartbeat_interval":10000}}""")
        }
        override fun onMessage(webSocket: WebSocket, text: String) { packets.add(JSONObject(text)) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        fun send(json: String) = check(connection.send(json))
        fun receive(): JSONObject = requireNotNull(packets.poll(6L, TimeUnit.SECONDS))
        fun close(code: Int) = check(connection.close(code, "fixture"))
    }

    @Test fun realWebsocketIdentifyHeartbeatResumeInvalidSessionAndReply() {
        val service = MockWebServer()
        service.start()
        val peers = List(3) { Peer().also { service.enqueue(MockResponse.Builder().webSocketUpgrade(it).build()) } }
        val sockets = clientBuilder().build()
        val factory = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                check(request.url.host == "api.bot.qq.com")
                return sockets.newWebSocket(request.newBuilder().url(service.url("/gateway")).build(), listener)
            }
        }
        try {
            Loopback().use { rest ->
                val token = """{"access_token":"sample","expires_in":7200}"""
                val url = """{"url":"wss://api.bot.qq.com/websocket"}"""
                val answer = """{"choices":[{"message":{"content":"Hello!"}}]}"""
                rest.add(token)
                rest.add(url)
                rest.add(answer)
                rest.add("""{"id":"out1"}""")
                rest.add(url)
                rest.add(answer)
                rest.add("""{"id":"out2"}""")
                rest.add(url)
                rest.add(answer)
                rest.add("""{"id":"out3"}""")
                val state = LinkedBlockingQueue<Link>()
                val now = java.util.concurrent.atomic.AtomicLong(120000L)
                val pulses = AtomicInteger()
                val api = QqApi(sampleConfig.account, rest.calls)
                val ledger = Ledger(MemoryBook()).also { it.open(sampleConfig) }
                val direct = """{"op":0,"s":2,"t":"C2C_MESSAGE_CREATE","d":{"id":"mid","author":{"user_openid":"p"},"content":"第一条"}}"""
                ReplyPump(sampleConfig, api, ModelApi(sampleConfig.model, rest.calls), ledger, {}).use { pump ->
                    Gateway(api, factory, Rules(), { state.add(it) }, pump::receive,
                        backoff = { if (state.count { it.phase == Phase.ONLINE } == 1) 60000 else 40 },
                        clock = { now.get() }, pulse = { pulses.incrementAndGet() }).use { gateway ->
                        gateway.start()
                        val first = peers.first()
                        assertEquals(2, first.receive().getInt("op"))
                        first.send("""{"op":0,"s":1,"t":"READY","d":{"session_id":"first","user":{"id":"bot"}}}""")
                        first.send(direct)
                        first.send(direct.replace("\"s\":2","\"s\":3"))
                        first.send("""{"op":0,"s":4,"t":"GROUP_MESSAGE_CREATE","d":{"id":"ignored","author":{"id":"abc"},"group_openid":"g","content":"ordinary"}}""")
                        first.send("""{"op":1}""")
                        val pulse = first.receive()
                        assertEquals(1, pulse.getInt("op"))
                        assertEquals(4, pulse.getInt("d"))
                        first.send("""{"op":11}""")
                        eventually { pulses.get() == 1 }
                        now.addAndGet(11000)
                        gateway.probeAfterWake()
                        val probe = first.receive()
                        assertEquals(1, probe.getInt("op"))
                        assertEquals(4, probe.getInt("d"))
                        first.send("""{"op":11}""")
                        eventually { pulses.get() == 2 }
                        eventually { ledger.book.stats.sent == 1 }
                        first.send("""{"op":7}""")
                        eventually { state.any { it.phase == Phase.RETRYING && it.canRetryNow } }
                        val backoff = state.last { it.canRetryNow }
                        assertEquals(60000L, backoff.retryRemaining(now.get()))
                        assertTrue(backoff.detail.isNotBlank())
                        gateway.retryNow()
                        gateway.retryNow()
                        val second = peers[1]
                        val resume = second.receive()
                        assertEquals(6, resume.getInt("op"))
                        assertEquals("first", resume.getJSONObject("d").getString("session_id"))
                        assertEquals(4, resume.getJSONObject("d").getInt("seq"))
                        second.send(direct)
                        second.send("""{"op":0,"s":5,"t":"GROUP_AT_MESSAGE_CREATE","d":{"id":"group-mid","group_openid":"g","author":{"member_openid":"member"},"content":"<@bot> Hi"}}""")
                        second.send("""{"op":0,"s":5,"t":"RESUMED","d":{}}""")
                        eventually { ledger.book.stats.sent == 2 }
                        second.send("""{"op":9,"d":false}""")
                        val third = peers.last()
                        assertEquals(2, third.receive().getInt("op"))
                        third.send("""{"op":0,"s":1,"t":"READY","d":{"session_id":"fresh","user":{"id":"bot"}}}""")
                        third.send(direct.replace("\"mid\"", "\"mid-2\""))
                        eventually { ledger.book.stats.sent == 3 }
                        assertEquals(3, ledger.book.stats.incoming)
                        assertEquals(3, rest.urls.count { it.endsWith("chat/completions") })
                        assertEquals(2, rest.urls.count { it.endsWith("users/p/messages") })
                        assertEquals(1, rest.urls.count { it.endsWith("groups/g/messages") })
                        assertEquals(3, state.count { it.phase == Phase.ONLINE })
                        third.close(4902)
                        eventually { state.any { it.phase == Phase.ERROR && it.detail.contains("4902") } }
                        assertTrue(state.last().takenOver)
                        gateway.retryNow()
                        gateway.networkChanged(true, replaced = true)
                        Thread.sleep(120)
                        assertEquals(3, service.requestCount)
                    }
                }
            }
        } finally {
            sockets.dispatcher.executorService.shutdownNow()
            sockets.connectionPool.evictAll()
            service.close()
        }
    }

    @Test fun stopCancelsLateAuthenticationBeforeItCanOpenASocket() {
        val started = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val sockets = AtomicInteger()
        val listener = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                sockets.incrementAndGet()
                throw IOException("not expected")
            }
        }
        val api = object : LocalApi() {
            override fun ticket(resume: Boolean): Ticket {
                started.countDown()
                try { Thread.sleep(30000) } catch (_: InterruptedException) { /* a stale HTTP completion */ }
                returned.countDown()
                return super.ticket(resume)
            }
        }
        val gateway = Gateway(api, listener, Rules(), {}, {})
        gateway.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        gateway.close()
        assertTrue(returned.await(2, TimeUnit.SECONDS))
        assertEquals(0, sockets.get())
    }
}
