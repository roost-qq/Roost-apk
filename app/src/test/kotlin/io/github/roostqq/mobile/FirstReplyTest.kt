package io.github.roostqq.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class FirstReplyTest {
    private val config = Config(Account("9922233", "fixture"), Model(key = "local-only"))
    private val direct = Incoming(Scene.DIRECT, "friend", "friend", "one", "你好", null)
    private val group = Incoming(Scene.MENTION, "group", "member", "two", "在吗", null)
    private val sent = LinkedBlockingQueue<Pair<String, String>>()
    private val api = object : AccountApi {
        override fun ticket(resume: Boolean) = error("No login expected")
        override fun send(message: Incoming, text: String): Receipt {
            sent.add(message.messageId to text)
            return Receipt.SENT
        }
    }

    private fun await(count: Int, ledger: Ledger) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (System.nanoTime() < until) {
            val turns = ledger.book.turns
            if (turns.size == count && turns.none { it.stage == Stage.PENDING }) return
            Thread.sleep(10)
        }
        fail("Expected $count completed turns")
    }

    private fun Loopback.answer(text: String) {
        add("""{"choices":[{"finish_reason":"stop","message":{"content":${JSONObject.quote(text)}}}]}""")
    }

    private fun Loopback.system() =
        JSONObject(take().body!!.utf8()).getJSONArray("messages").getJSONObject(0).getString("content")

    @Test fun parsedMentionThroughModelAndQqHttpSendsOneReplyAndNeverPostsASkipOrRetriesAFilteredTurn() {
        val data = JSONObject("""{"id":"m1","group_openid":"room","author":{"member_openid":"member"},"content":"<@bot> 你好"}""")
        assertNull(Incoming.parse("GROUP_MESSAGE_CREATE", data, config.rules, "bot"))
        val mention = requireNotNull(Incoming.parse("GROUP_AT_MESSAGE_CREATE", data, config.rules, "bot"))
        val later = mention.copy(messageId = "m2", text = "第二条")
        val ledger = Ledger(MemoryBook()).apply { open(config) }
        Loopback().use { service ->
            service.answer("<<skip>>")
            service.add("""{"access_token":"local","expires_in":"7200"}""")
            service.add("""{"id":"reply-one"}""")
            service.answer(" << SKIP >> ")
            service.add("""{"choices":[{"finish_reason":"content_filter","message":{"content":"<<skip>>"}}]}""")
            val qq = QqApi(config.account, service.calls)
            ReplyPump(config, qq, ModelApi(config.model, service.calls), ledger, { fail("storage") }).use { pump ->
                repeat(3) { pump.receive(mention) }
                repeat(2) { pump.receive(later) }
                await(2, ledger)
                repeat(2) { pump.receive(direct) }
                await(3, ledger)
            }
            assertEquals(listOf(Stage.FAILED, Stage.SKIPPED, Stage.SENT), ledger.book.turns.map { it.stage })
            assertEquals(1, ledger.book.stats.sent)
            assertEquals(1, ledger.book.stats.issues)
            assertEquals(3, ledger.book.stats.incoming)
            assertEquals(3, service.urls.count { it.endsWith("/chat/completions") })
            assertEquals(listOf("https://api.bot.qq.com/v2/groups/room/messages"),
                service.urls.filter { it.endsWith("/messages") })
            assertEquals(5, service.server.requestCount)
            assertTrue(service.system().contains(FirstReply.HINT))
            service.take() // Disposable QQ token request
            val outbound = JSONObject(service.take().body!!.utf8())
            assertEquals("m1", outbound.getString("msg_id"))
            assertEquals(1, outbound.getInt("msg_seq"))
            assertEquals(FirstReply.ACK, outbound.getString("content"))
            assertFalse(service.system().contains(FirstReply.HINT))
            assertTrue(service.system().contains(FirstReply.HINT))
        }
    }

    @Test fun qqReviewOfTheFirstAcknowledgementNeverTriggersASecondSend() {
        val ledger = Ledger(MemoryBook()).apply { open(config) }
        Loopback().use { service ->
            service.answer("<<skip>>")
            service.add("""{"access_token":"local","expires_in":"7200"}""")
            service.add("""{"code":304023}""")
            service.answer("<<skip>>")
            ReplyPump(config, QqApi(config.account, service.calls), ModelApi(config.model, service.calls), ledger,
                { fail("storage") }).use { pump ->
                pump.receive(direct)
                await(1, ledger)
                pump.receive(direct)
                pump.receive(direct.copy(messageId = "after-review"))
                await(2, ledger)
            }
            assertEquals(listOf(Stage.SKIPPED, Stage.REVIEW), ledger.book.turns.map { it.stage })
            assertEquals(0, ledger.book.stats.sent)
            assertEquals(2, service.urls.count { it.endsWith("/chat/completions") })
            assertEquals(1, service.urls.count { it.endsWith("/messages") })
            assertEquals(4, service.server.requestCount)
        }
    }

    @Test fun directAndMentionEachGetOneChanceAndOneRequestEvenAcrossReplays() {
        val store = MemoryBook()
        val ledger = Ledger(store).apply { open(config) }
        Loopback().use { service ->
            val model = ModelApi(config.model, service.calls)
            service.answer("<think>reasoning</think> << SKIP >>")
            service.answer("<<skip>>")
            service.answer("<<skip>>")
            ReplyPump(config, api, model, ledger, { fail("storage") }).use { pump ->
                repeat(3) { pump.receive(direct) }
                pump.receive(direct.copy(messageId = "later"))
                await(2, ledger)
                assertEquals(Stage.SKIPPED, ledger.book.turns.first().stage)
                pump.receive(group)
                await(3, ledger)
            }
            assertTrue(service.system().contains(FirstReply.HINT))
            assertEquals(config.model.prompt, service.system())
            assertTrue(service.system().contains(FirstReply.HINT))
            assertEquals(listOf("one" to FirstReply.ACK, "two" to FirstReply.ACK), sent.toList())
            assertEquals(3, service.urls.size)
            assertEquals(0, ledger.book.stats.issues)
            assertFalse(store.saved!!.contains("<<skip>>"))
            assertFalse(store.saved!!.contains(FirstReply.HINT))

            val next = Ledger(store).apply { open(config) }
            service.answer("原样回复")
            ReplyPump(config, api, model, next, { fail("storage") }).use { pump ->
                pump.receive(direct)
                pump.receive(group)
                pump.receive(direct.copy(messageId = "new"))
                await(4, next)
            }
            assertTrue(service.system().contains(FirstReply.HINT))
            assertEquals(4, service.urls.size)
            assertEquals("new" to "原样回复", sent.last())
            assertEquals(3, next.book.stats.sent)
        }
    }

    @Test fun explicitSilenceIsNotForcedAndAnUnmatchedCommandDoesNotUseUpTheFirstModelTurn() {
        val ledger = Ledger(MemoryBook()).apply { open(config) }
        Loopback().use { service ->
            repeat(4) { service.answer("<<skip>>") }
            ReplyPump(config, api, ModelApi(config.model, service.calls), ledger, { fail("storage") }).use { pump ->
                pump.receive(direct.copy(text = "请不要在群里回复我"))
                pump.receive(direct.copy(text = "其他消息", messageId = "after-quiet"))
                await(2, ledger)
                pump.receive(group.copy(text = "/unmatched"))
                pump.receive(group.copy(messageId = "normal"))
                await(4, ledger)
            }
            assertEquals(listOf("normal" to FirstReply.ACK), sent.toList())
            repeat(3) { assertFalse(service.system().contains(FirstReply.HINT)) }
            assertTrue(service.system().contains(FirstReply.HINT))
            assertEquals(3, ledger.book.turns.count { it.stage == Stage.SKIPPED })
        }
    }

    @Test fun rulesAndFixedResponsesDoNotTriggerTheModelOrOverrideExplicitContent() {
        val fixed = config.copy(model = Model(Provider.FIXED, fixed = "固定回复"), rules = Rules(groupAt = false))
        val ledger = Ledger(MemoryBook()).apply { open(fixed) }
        val writer = object : Writer {
            override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?) =
                error("No paid request expected")
        }
        ReplyPump(fixed, api, writer, ledger, { fail("storage") }).use { pump ->
            pump.receive(group)
            pump.receive(direct)
            await(1, ledger)
        }
        assertEquals(listOf("one" to "固定回复"), sent.toList())
        assertEquals(1, ledger.book.stats.incoming)
    }

    @Test fun scopePromptsAreKeptAndMixedTextOrAbnormalModelResultsAreNeverReplaced() {
        Loopback().use { service ->
            val model = ModelApi(config.model, service.calls)
            val literal = "解释 <<skip>> 的含义"
            service.answer(literal)
            assertEquals(literal, model.reply("问候", emptyList(), "群内专用人设", true))
            assertEquals("群内专用人设\n\n" + FirstReply.HINT, service.system())
            for (reason in listOf("tool_calls", "length", "content_filter")) {
                service.add("""{"choices":[{"finish_reason":"$reason","message":{"content":"<<skip>>"}}]}""")
                assertThrows(Problem::class.java) { model.reply("问候", emptyList(), null, true) }
            }
            assertEquals(4, service.urls.size)
        }
    }

    @Test fun explicitQuietAndSkipPatternsMatchDesktop() {
        val turn = Turn("key", "thread", Scene.DIRECT, 1, "")
        for (text in listOf("无需回复", "请保持安静", "不要再回答", "Don't reply", "Do not respond", "No reply needed")) {
            assertFalse(text, FirstReply().begin(turn, text))
        }
        assertTrue(FirstReply.isSkip(" << SKIP >>\n"))
        for (text in listOf("", "你好", "<skip>", "前缀 <<skip>>", "<<skip>> <<skip>>")) {
            assertFalse(text, FirstReply.isSkip(text))
        }
    }
}
