package io.github.roostqq.mobile

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

internal class Loopback : AutoCloseable {
    val server = MockWebServer().apply { start() }
    val urls = Collections.synchronizedList(mutableListOf<String>())
    val transport = clientBuilder().addInterceptor { chain ->
        val req = chain.request()
        urls.add(req.url.toString())
        chain.proceed(req.newBuilder().url(server.url(req.url.encodedPath)).build())
    }.build()
    val calls = Calls(transport)
    fun add(body: String, status: Int = 200) {
        server.enqueue(MockResponse.Builder().code(status).body(body).build())
    }
    fun take() = requireNotNull(server.takeRequest(4, TimeUnit.SECONDS))
    override fun close() {
        calls.close()
        server.close()
        transport.dispatcher.executorService.shutdownNow()
        transport.connectionPool.evictAll()
    }
}

class ApiTest {
    private val account = Account("10000777", "qq-test-secret")
    private val model = Model(key = "model-test-key")
    private val incoming = Incoming(Scene.DIRECT, "person", "person", "source", "hi", null)

    @Test fun officialRequestsKeepCredentialsOnExpectedHosts() {
        Loopback().use { test ->
            test.add("""{"access_token":"T","expires_in":"7200"}""")
            test.add("""{"url":"wss://api.bot.qq.com/websocket"}""")
            test.add("""{"id":"direct-1"}""")
            test.add("""{"id":"group-1"}""")
            val api = QqApi(account, test.calls)
            val ticket = api.ticket(false)
            assertEquals("T", ticket.token)
            val tokenRequest = test.take()
            val body = JSONObject(tokenRequest.body!!.utf8())
            assertEquals(account.appId, body.getString("appId"))
            assertEquals(account.secret, body.getString("clientSecret"))
            assertNull(tokenRequest.headers["Authorization"])
            assertEquals("QQBot T", test.take().headers["Authorization"])
            assertEquals(Receipt.SENT, api.send(incoming, "私聊回复"))
            val direct = test.take()
            assertEquals(account.appId, direct.headers["X-Union-Appid"])
            val msg = JSONObject(direct.body!!.utf8())
            assertEquals("source", msg.getString("msg_id"))
            assertEquals(1, msg.getInt("msg_seq"))
            assertEquals("私聊回复", msg.getString("content"))
            assertEquals(Receipt.SENT, api.send(incoming.copy(scene = Scene.MENTION, peer = "room"), "群内回复"))
            assertEquals("QQBot T", test.take().headers["Authorization"])
            assertEquals(listOf("https://api.bot.qq.com/app/getAppAccessToken", "https://api.bot.qq.com/gateway/bot",
                "https://api.bot.qq.com/v2/users/person/messages", "https://api.bot.qq.com/v2/groups/room/messages"), test.urls)
        }
    }

    @Test fun readMayRefreshTokenButWritesAreNeverRetried() {
        Loopback().use { test ->
            test.add("""{"access_token":"old"}""")
            test.add("{}", 401)
            test.add("""{"access_token":"new"}""")
            test.add("""{"url":"wss://api.sgroup.qq.com/ws"}""")
            test.add("{}", 401)
            val api = QqApi(account, test.calls)
            assertEquals("new", api.ticket(false).token)
            assertThrows(Problem::class.java) { api.send(incoming, "one") }
            assertEquals(5, test.server.requestCount)
            assertEquals(1, test.urls.count { it.endsWith("/messages") })
        }
    }

    @Test fun tokenSingleFlightExpiryAndQuota() {
        Loopback().use { test ->
            var time = 0L
            test.add("""{"access_token":"one","expires_in":"120"}""")
            val response = """{"url":"wss://api.bot.qq.com","session_start_limit":{"remaining":0,"reset_after":8000}}"""
            repeat(4) { test.add(response) }
            val api = QqApi(account, test.calls) { time }
            val workers = Executors.newFixedThreadPool(4)
            try {
                val jobs = List(4) { workers.submit<Ticket> { api.ticket(false) } }
                jobs.forEach { assertEquals(8000L, it.get(5, TimeUnit.SECONDS).waitMillis) }
            } finally { workers.shutdownNow() }
            assertEquals(1, test.urls.count { it.endsWith("Token") })
            time = 70000L
            test.add("""{"access_token":"refreshed","expires_in":"120"}""")
            test.add(response)
            val updated = api.ticket(true)
            assertEquals("refreshed", updated.token)
            assertEquals(0L, updated.waitMillis)
        }
    }

    @Test fun explicitReviewRejectionAndNoConfirmationAreDistinct() {
        Loopback().use { test ->
            test.add("""{"access_token":"one"}""")
            test.add("""{"err_code":"304024"}""", 202)
            test.add("""{"code":304023}""")
            test.add("""{"err_code":40034006,"id":"fake","message":"private content"}""")
            test.add("{}")
            val api = QqApi(account, test.calls)
            assertEquals(Receipt.REVIEW, api.send(incoming, "one"))
            assertEquals(Receipt.REVIEW, api.send(incoming, "two"))
            val fail = assertThrows(Problem::class.java) { api.send(incoming, "three") }
            assertTrue(fail.hint.contains("40034006"))
            assertFalse(fail.hint.contains("private content"))
            assertTrue(assertThrows(Problem::class.java) { api.send(incoming, "four") }.hint.contains("状态不明"))
        }
    }

    @Test fun noOffHostWebsocketOrHttpRedirect() {
        listOf("ws://api.bot.qq.com/", "wss://qq.com.bad.invalid", "wss://notqq.com", "wss://user@api.bot.qq.com",
            "wss://api.bot.qq.com:8080/ws", "wss://127.0.0.1", "wss://api.bot.qq.com#bad").forEach {
            assertThrows(Problem::class.java) { validateGateway(it) }
        }
        Loopback().use { test ->
            test.server.enqueue(MockResponse.Builder().code(307).addHeader("Location", "https://other.test/").build())
            assertThrows(Problem::class.java) { ModelApi(model, test.calls).generate("input", emptyList()) }
            assertEquals(1, test.server.requestCount)
            assertEquals(listOf("https://api.deepseek.com/v1/chat/completions"), test.urls)
        }
    }

    @Test fun modelRequestFiltersHiddenReasoningAndHasBoundedContext() {
        Loopback().use { test ->
            test.add("""{"data":[{"id":"deepseek-v4-flash"},{"id":"test-2"},{"id":"test-2"},{"id":null}]}""")
            test.add("""{"choices":[{"message":{"reasoning_content":"hidden","content":"<think>do not send</think> 回复"}}]}""")
            val api = ModelApi(model, test.calls)
            assertEquals(listOf(FLASH, "test-2"), api.models())
            assertEquals("GET", test.take().method)
            assertEquals("回复", api.generate("当前问题", List(8) { Exchange("u$it", "a$it") }))
            assertEquals(listOf("$OFFICIAL/models", "$OFFICIAL/chat/completions"), test.urls)
            val req = test.take()
            assertEquals("Bearer model-test-key", req.headers["Authorization"])
            val post = JSONObject(req.body!!.utf8())
            val msgs = post.getJSONArray("messages")
            assertEquals(12, msgs.length())
            assertEquals("system", msgs.getJSONObject(0).getString("role"))
            assertEquals("u3", msgs.getJSONObject(1).getString("content"))
            assertEquals("当前问题", msgs.getJSONObject(11).getString("content"))
            assertEquals("disabled", post.getJSONObject("thinking").getString("type"))
            assertFalse(post.toString().contains("model-test-key"))
        }
    }

    @Test fun customApiNeverUsesDeepseekFeaturesOrPrivateConversationForManualTest() {
        Loopback().use { test ->
            test.add("""{"choices":[{"message":{"content":"OK"}}]}""")
            val api = ModelApi(model.copy(provider = Provider.COMPATIBLE, base = "https://bot.example/v1/", id = "own"), test.calls)
            assertEquals("OK", api.generate("测试", listOf(Exchange("private", "history")), true))
            val post = JSONObject(test.take().body!!.utf8())
            assertFalse(post.has("thinking"))
            assertEquals(1, post.getJSONArray("messages").length())
            assertEquals("https://bot.example/v1/chat/completions", test.urls.single())
        }
    }

    @Test fun failureHintsNeverEchoCredentialsOrServerContent() {
        Loopback().use { test ->
            val api = ModelApi(model, test.calls)
            for ((status, match) in listOf(401 to "API Key", 402 to "额度", 403 to "权限", 404 to "接口", 429 to "频繁", 503 to "暂时")) {
                test.add("""{"error":{"message":"key=model-test-key"}}""", status)
                val p = assertThrows(Problem::class.java) { api.generate("hi", emptyList()) }
                assertTrue(p.hint.contains(match))
                assertFalse(p.hint.contains("model-test-key"))
            }
            test.add("""{"choices":[{"message":{"content":"<think>internal"}}]}""")
            assertThrows(Problem::class.java) { api.generate("hi", emptyList()) }
            test.add("""{"code":11011,"msg":"qq-test-secret"}""")
            val err = assertThrows(Problem::class.java) { QqApi(account, test.calls).ticket(false) }
            assertTrue(err.permanent)
            assertFalse(err.hint.contains(account.secret))
        }
    }

    @Test fun encryptedQrExchangeNeverPutsTheKeyIntoLinks() {
        Loopback().use { test ->
            val api = BindApi(test.calls)
            test.add("""{"retcode":0,"data":{"task_id":"task&one"}}""")
            val task = api.create()
            val key = JSONObject(test.take().body!!.utf8()).getString("key")
            assertTrue(task.url.startsWith("https://q.qq.com/qqbot/openclaw/connect.html?task_id=task%26one"))
            assertFalse(task.url.contains(key))
            test.add("""{"data":{"status":1}}""")
            assertNull(api.poll(task))
            val poll = JSONObject(test.take().body!!.utf8())
            assertFalse(poll.has("key"))
            assertEquals(task.taskId, poll.getString("task_id"))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(task.key, "AES"))
            val payload = cipher.iv + cipher.doFinal(account.secret.toByteArray())
            val encrypted = Base64.getEncoder().encodeToString(payload)
            test.add("""{"data":{"status":2,"bot_appid":"10000777","bot_encrypt_secret":"$encrypted"}}""")
            assertEquals(account, api.poll(task))
            payload[13] = (payload[13].toInt() xor 1).toByte()
            assertThrows(Problem::class.java) { BindApi.decrypt(Base64.getEncoder().encodeToString(payload), task.key) }
            test.add("""{"data":{"status":3}}""")
            assertThrows(Problem::class.java) { api.poll(task) }
            task.destroy()
            assertTrue(task.key.all { it.toInt() == 0 })
        }
    }

    @Test fun authenticatedPersistenceRejectsWrongFileWrongKeyAndTampering() {
        val gen = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = gen.generateKey()
        val data = Config(account, model).encode().toString().toByteArray()
        val sealed = CipherBox.seal(key, "settings", data)
        assertFalse(sealed.contentEquals(CipherBox.seal(key, "settings", data)))
        assertArrayEquals(data, CipherBox.open(key, "settings", sealed))
        assertThrows(Exception::class.java) { CipherBox.open(key, "ledger", sealed) }
        assertThrows(Exception::class.java) { CipherBox.open(gen.generateKey(), "settings", sealed) }
        sealed[23] = (sealed[23].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { CipherBox.open(key, "settings", sealed) }
    }
}
