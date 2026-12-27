package io.github.roostqq.mobile

import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class PluginPipelineTest {
    private val config = Config(Account("9922233", "test-only"), Model(key = "mock-only"))
    private val message = Incoming(Scene.DIRECT, "friend", "friend", "1", "/echo hello", null)
    private val host = PluginHost(PluginMemory(), bundledEngine()).apply { open(config) }
    private val ledger = Ledger(MemoryBook()).apply { open(config) }
    private val delivered = LinkedBlockingQueue<String>()
    private val prompts = LinkedBlockingQueue<String>()
    private val contexts = LinkedBlockingQueue<List<Exchange>>()
    private val writer = object : Writer {
        override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?): String {
            prompts.add(system ?: "global")
            contexts.add(context)
            return "model-$message"
        }
    }
    private val api = object : AccountApi {
        override fun ticket(resume: Boolean) = error("No network")
        override fun send(message: Incoming, text: String): Receipt {
            delivered.add(text)
            return Receipt.SENT
        }
    }

    private fun pump(cfg: Config = config, plugins: PluginHost = host) =
        ReplyPump(cfg, api, writer, ledger, storageFailure = { fail("ledger write") }, plugins = plugins)

    private fun await(count: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val turns = ledger.book.turns
            if (turns.size == count && turns.none { it.stage == Stage.PENDING }) return
            Thread.sleep(10)
        }
        fail("Did not settle after $count messages")
    }

    @Test fun reloadingOptionalStoresKeepsInFlightRepliesPendingUntilDelivery() {
        val storage = PluginMemory().apply { saved = "invalid-json" }
        val plugins = PluginHost(storage, bundledEngine()).apply { open(config) }
        assertTrue(plugins.unreadable)
        var unreadable = true
        val link = LinkedMemory(object : SyncStorage {
            override fun readLink(): SyncBook? { check(!unreadable); return null }
            override fun writeLink(value: SyncBook?) = error("No writes expected")
        })
        assertThrows(IllegalStateException::class.java) { link.open(config) }
        val writing = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val slow = object : Writer {
            override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?): String {
                writing.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                return "done"
            }
        }
        ReplyPump(config, api, slow, ledger, { fail("ledger write") }, plugins = plugins, linked = link).use { queue ->
            queue.receive(message.copy(text = "question"))
            try {
                assertTrue(writing.await(4, TimeUnit.SECONDS))
                storage.saved = null
                plugins.open(config)
                unreadable = false
                link.open(config)
                assertFalse(plugins.unreadable)
                assertEquals(Stage.PENDING, ledger.book.turns.single().stage)
            } finally { resume.countDown() }
            await(1)
            assertEquals(Stage.SENT, ledger.book.turns.single().stage)
            assertEquals(listOf("done"), delivered.toList())
        }
    }

    @Test fun personaSwitchKeepsAnAlreadyReceivedMessageOnItsOriginalPrompt() {
        var active = config
        ReplyPump(config, api, writer, ledger, { fail("ledger write") }, plugins = host,
            currentConfig = { active }).use { queue ->
            queue.receive(message.copy(text = "first"))
            active = config.copy(model = config.model.copy(persona = localCard("你是{{char}}。")))
            queue.receive(message.copy(messageId = "2", text = "second"))
            await(2)
            assertEquals(listOf("global", "你是小栖。"), prompts.toList())
            assertTrue(contexts.all { it.isEmpty() })
            assertEquals(listOf("model-first", "model-second"), delivered.toList())
            assertTrue(ledger.book.turns.all { it.stage == Stage.SENT })
        }
    }

    @Test fun commandsAreDedupedBeforeExecutionAndExcludedFromModelHistory() {
        host.enable(Plugin.ECHO, true)
        pump().use { queue ->
            queue.receive(message)
            queue.receive(message)
            queue.receive(message.copy(messageId = "2", text = "question"))
            await(2)
            assertEquals(listOf("hello", "model-question"), delivered.toList())
            assertEquals("plugin:echo", ledger.book.turns.last().contextKey)
            assertTrue(contexts.single().isEmpty())
            assertEquals(1, prompts.size)
            host.enable(Plugin.ECHO, false)
            queue.receive(message.copy(messageId = "3"))
            await(3)
            assertEquals("model-/echo hello", delivered.last())
            assertEquals(listOf(Exchange("question", "model-question")), contexts.last())
        }
    }

    @Test fun fixedReplyIsPreservedForUnmatchedTextAndRateLimitAppliesToCommands() {
        val cfg = config.copy(model = Model(Provider.FIXED, fixed = "fixed"),
            rules = Rules(groupAt = false, perMinute = 2))
        host.enable(Plugin.DICE, true)
        pump(cfg).use { queue ->
            queue.receive(message.copy(scene = Scene.MENTION, text = "/roll"))
            queue.receive(message.copy(text = "普通对话"))
            queue.receive(message.copy(messageId = "2", text = "/roll"))
            queue.receive(message.copy(messageId = "2", text = "/roll"))
            queue.receive(message.copy(messageId = "3", text = "/roll"))
            await(3)
        }
        assertEquals(2, delivered.size)
        assertEquals("fixed", delivered.first())
        assertTrue("已掷 1 次" in delivered.last())
        assertEquals(Stage.SKIPPED, ledger.book.turns.first().stage)
        assertEquals(1, host.state.scores.values.single().rolls)
        assertTrue(prompts.isEmpty())
    }

    @Test fun aBrokenPluginNeverFallsBackToAPaidCallOrLeaksAnException() {
        val failed = PluginHost(PluginMemory(), PluginEngine { error("internal path or secret") })
        failed.open(config)
        failed.enable(Plugin.ECHO, true)
        pump(plugins = failed).use {
            it.receive(message)
            await(1)
        }
        assertTrue(delivered.isEmpty() && prompts.isEmpty())
        val turn = ledger.book.turns.single()
        assertEquals(Stage.FAILED, turn.stage)
        assertTrue("插件" in turn.hint && "secret" !in turn.hint)
    }

    @Test fun bindingAndUnbindingDoNotMixGlobalAndScopedContext() {
        val thread = message.threadKey(config.account.appId)
        pump().use { queue ->
            queue.receive(message.copy(text = "first"))
            await(1)
            host.bind(thread, Binding(Scene.DIRECT, localCard("你是{{char}}。")))
            queue.receive(message.copy(messageId = "2", text = "second"))
            await(2)
            queue.receive(message.copy(messageId = "3", text = "third"))
            await(3)
            host.bind(thread, null)
            queue.receive(message.copy(messageId = "4", text = "fourth"))
            await(4)
        }
        assertEquals(listOf("global", "你是小栖。", "你是小栖。", "global"), prompts.toList())
        assertEquals(listOf(emptyList(), emptyList(), listOf(Exchange("second", "model-second")),
            listOf(Exchange("first", "model-first"))), contexts.toList())
    }

    @Test fun manifestMatchesEveryBundledFileAndUpstreamWhenAvailable() {
        val base = File("src/main/assets/plugins")
        val upstream = System.getenv("ROOST_PLUGIN_CHECKOUT")?.let { File(it, "plugins") }
        val expected = File("../scripts/plugins.sha256").readLines().associate { line ->
            line.substringAfter("  ") to line.substringBefore("  ").lowercase()
        }
        assertEquals(16, expected.size)
        assertEquals(expected.keys, base.walkTopDown().filter { it.isFile }.map { it.relativeTo(base).invariantSeparatorsPath }.toSet())
        var checked = 0
        for ((name, sha) in expected) {
            val bytes = File(base, name).readBytes()
            assertEquals(name, sha, bytes.toByteString().sha256().hex())
            if (name.startsWith("official/") && upstream != null) {
                assertArrayEquals(name, File(upstream, name.removePrefix("official/")).readBytes(), bytes)
                checked++
            }
        }
        if (upstream != null) assertEquals(11, checked)
        println("Verified upstream plugin source files: $checked")
    }
}
