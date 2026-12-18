package io.github.roostqq.mobile

import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MobileRegressionTest {
    private val config = Config(Account("1234567", "fixture"), Model(key = "model-fixture"))
    private val direct = Incoming(Scene.DIRECT, "contact", "contact", "message1", "one", null)

    @Test fun midnightResetsCountersButNotRateLimitOrDedupe() {
        val midnight = LocalDate.of(2026, 12, 19).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var clock = midnight - 1500
        val storage = MemoryBook()
        val restricted = config.copy(rules = Rules(perMinute = 1))
        val before = Ledger(storage, now = { clock }).also { it.open(restricted) }
        before.complete(before.claim(restricted, direct, false)!!, Stage.SENT, "answer")
        clock = midnight + 1500
        val after = Ledger(storage, now = { clock }).also { it.open(restricted) }
        assertEquals(0, after.book.stats.incoming)
        assertEquals(0, after.book.stats.sent)
        assertEquals(1, after.book.turns.size)
        assertNull(after.claim(restricted, direct, false))
        assertNull(after.claim(restricted, direct.copy(messageId = "new1"), false))
        assertEquals(1, after.book.stats.incoming)
        assertEquals(1, after.book.stats.issues)
        clock += 60000
        val next = after.claim(restricted, direct.copy(messageId = "new2"), false)!!
        assertEquals("answer", after.context(next).single().answer)
    }

    @Test fun providerChangesIsolateKeysAndRemovingModelErasesSecretsFromSettings() {
        val draft = Draft(config)
        draft.switchTo(Provider.COMPATIBLE)
        assertEquals("", draft.model.key)
        assertEquals("", draft.model.base)
        draft.model = draft.model.copy(id = "example", key = "compatible-fixture", base = "https://model.example")
        draft.switchTo(Provider.DEEPSEEK)
        assertEquals("model-fixture", draft.model.key)
        draft.switchTo(Provider.COMPATIBLE)
        assertEquals("compatible-fixture", draft.model.key)
        draft.switchTo(Provider.FIXED)
        val fixed = config.copy(model = draft.model.clean())
        val text = fixed.encode().toString()
        assertFalse(text.contains("model-fixture"))
        assertFalse(text.contains("compatible-fixture"))
        assertFalse(text.contains("model.example"))
        draft.destroy()
        assertTrue(draft.account.secret.isEmpty())
        assertTrue(draft.models.isEmpty())
        assertTrue(draft.model.key.isEmpty())
    }

    @Test fun timestampsFromOfficialEventsAndOversizedTextAreHandledLocally() {
        val packet = JSONObject().put("author", JSONObject().put("id", "user"))
            .put("id", "mid").put("content", "x".repeat(4400))
        for (value in listOf("2026-12-19T00:00:00+08:00", "2026-12-18T16:00:00Z",
                "1797609600", 1797609600000L)) {
            val message = Incoming.parse("C2C_MESSAGE_CREATE", packet.put("timestamp", value), Rules())!!
            assertEquals(1797609600000L, message.timestamp)
            assertEquals(4097, message.text.length)
        }
    }

    @Test fun invalidModelOrRulesFailBeforeAnyNetworkRequest() {
        Loopback().use { test ->
            val provider = config.model
            for (model in listOf(provider.copy(key = ""), provider.copy(id = "bad id"),
                    provider.copy(provider = Provider.COMPATIBLE, base = "http://insecure.example"),
                    provider.copy(provider = Provider.COMPATIBLE, base = "https://model.example/v1/v1/messages"))) {
                assertThrows(Problem::class.java) { ModelApi(model, test.calls).generate("hi", emptyList()) }
            }
            assertThrows(Problem::class.java) { Rules(privateChat = false, groupAt = false).validate() }
            assertThrows(Problem::class.java) { Rules(perMinute = 0).validate() }
            assertEquals(0, test.server.requestCount)
        }
    }

    @Test fun quotasSurviveALostNetworkAndNoSecondIdentifyIsSent() {
        val events = LinkedBlockingQueue<Link>()
        val calls = AtomicInteger()
        val attempts = AtomicInteger()
        val api = object : AccountApi {
            override fun ticket(resume: Boolean): Ticket {
                calls.incrementAndGet()
                return Ticket("wss://api.bot.qq.com/websocket", "fixture", 60000L)
            }
            override fun send(message: Incoming, text: String): Receipt = error("unexpected send")
        }
        val sockets = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                attempts.incrementAndGet()
                error("unexpected identify")
            }
        }
        fun take() = requireNotNull(events.poll(3, TimeUnit.SECONDS))
        Gateway(api, sockets, Rules(), { events.add(it) }, {}, clock = { 1000L }).use {
            it.start(connected = false)
            assertTrue(take().detail.contains("网络不可用"))
            assertEquals(0, calls.get())
            it.networkChanged(true)
            assertEquals(Phase.STARTING, take().phase)
            assertTrue(take().detail.contains("额度"))
            it.networkChanged(false)
            assertTrue(take().detail.contains("网络不可用"))
            it.networkChanged(true)
            assertTrue(take().detail.contains("额度"))
            assertEquals(1, calls.get())
            assertEquals(0, attempts.get())
        }
    }

    @Test fun invalidQrAndOversizedModelResponsesDoNotExposeRemoteText() {
        Loopback().use { test ->
            test.add("""{"data":{"status":3}}""")
            val task = BindTask("test", ByteArray(32))
            val expired = assertThrows(Problem::class.java) { BindApi(test.calls).poll(task) }
            assertTrue(expired.hint.contains("过期"))
            test.add("untrusted-body".repeat(82000))
            val tooBig = assertThrows(Problem::class.java) { ModelApi(config.model, test.calls).generate("hi", emptyList()) }
            assertTrue(tooBig.hint.contains("过大"))
            assertFalse(tooBig.hint.contains("untrusted"))
        }
    }
}
