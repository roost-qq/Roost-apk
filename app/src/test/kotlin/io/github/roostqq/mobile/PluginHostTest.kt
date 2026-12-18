package io.github.roostqq.mobile

import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class PluginMemory : PluginStorage {
    var saved: String? = null
    var failure = false
    override fun readPlugins() = saved?.let { PluginState.decode(JSONObject(it)) }
    override fun writePlugins(state: PluginState) {
        check(!failure)
        saved = state.encode().toString()
    }
}

internal fun localCard(text: String): Persona {
    val entry = PersonaEntry("fixture", "小栖", emptyList(), text.length, text.encodeUtf8().sha256().hex())
    return Persona.verify(entry, text)
}

class PluginHostTest {
    private val memory = PluginMemory()
    private val config = Config(Account("9999901", "only-synthetic"), Model(key = "fake"))
    private val host = PluginHost(memory, bundledEngine()).apply { open(config) }
    private val direct = Incoming(Scene.DIRECT, "peer-test", "peer-test", "msg", "", null)
    private val group = Incoming(Scene.MENTION, "group-test", "member-1", "msg", "", null)

    private fun answer(text: String, message: Incoming = direct, target: PluginHost = host, cfg: Config = config) =
        (target.dispatch(cfg, message.copy(text = text), message.threadKey(cfg.account.appId)) as? PluginResult.Reply)?.answer

    @Test fun setupBeforeFirstAccountPersistsButDoesNotFollowAnAccountChange() {
        val first = PluginHost(memory, bundledEngine()).apply { open(null) }
        assertTrue(first.state.enabled.isEmpty())
        first.enable(Plugin.ECHO, true)
        first.saveNotes("公开资料", activate = true)
        first.open(config)
        assertEquals("早安", answer("/echo 早安", target = first))
        host.open(config)
        assertEquals(first.state, host.state)
        assertEquals("公开资料", answer("/查 资料"))
        val other = config.copy(account = Account("9999902", "fake"))
        assertNull(answer("/echo 你好", cfg = other))
        host.open(other)
        assertTrue(host.state.enabled.isEmpty())
        assertTrue(host.state.notes.isBlank())
        host.open(config)
        assertTrue(host.state.enabled.isEmpty())
        assertFalse(memory.saved!!.contains("公开资料"))
    }

    @Test fun onlyEnabledCommandsAndMentionGreetingsTakeOver() {
        assertNull(answer("/help"))
        assertNull(answer("/roll"))
        host.enable(Plugin.ECHO, true)
        assertNull(answer("你好"))
        assertTrue("你好呀" in answer("你好", group)!!)
        assertNull(answer("/other 你好", group))
        assertNull(answer("/echoXYZ 呀"))
        assertNull(answer("/echo " + "x".repeat(4096)))
        assertEquals("Hello   🎵", answer("/ECHO Hello   🎵"))
        assertEquals(1600, answer("/echo " + "中".repeat(1800))!!.length)
        assertTrue("/echo" in answer("/help")!! && "/roll" !in answer("/help")!!)
        host.enable(Plugin.ECHO, false)
        assertNull(answer("/echo 再见"))
    }

    @Test fun diceBoardsAreLocalAndCannotBeClearedRemotely() {
        host.enable(Plugin.DICE, true)
        assertTrue("已掷 1 次" in answer("掷骰子", group)!!)
        assertTrue("已掷 2 次" in answer("roll", group)!!)
        assertTrue("已掷 1 次" in answer("/roll 6", group.copy(sender = "member-2"))!!)
        assertTrue("管理员" in answer("/reset", group)!!)
        assertTrue("还没有人" in answer("/rank", group.copy(peer = "next"))!!)
        assertTrue("还没有人" in answer("/rank")!!)
        assertTrue("整数" in answer("/roll 2.8", group)!!)
        val restored = PluginHost(memory, bundledEngine()).apply { open(config) }
        val rank = answer("/rank", group, restored)!!
        assertEquals(3, rank.lines().size)
        assertTrue("2 次" in rank && "1 次" in rank)
        assertFalse("member-" in rank || "group-test" in rank)
        assertFalse(memory.saved!!.contains("member-") || memory.saved!!.contains("group-test"))
        restored.clearScores()
        assertTrue(restored.state.scores.isEmpty())
    }

    @Test fun concurrentRollsDoNotLoseScores() {
        host.enable(Plugin.DICE, true)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = List(32) { i ->
                pool.submit<String?> { answer("/roll 20", group.copy(sender = "user-" + i % 4)) }
            }
            for (task in tasks) assertTrue(" / 20" in task.get(8, TimeUnit.SECONDS)!!)
        } finally { pool.shutdownNow() }
        assertEquals(listOf(8, 8, 8, 8), host.state.scores.values.map { it.rolls })
    }

    @Test fun previewDoesNotUseOrChangeRealScoresOrSendAnyMessage() {
        host.enable(Plugin.DICE, true)
        answer("/roll 20")
        val before = memory.saved
        assertTrue("还没有人" in host.preview(Plugin.DICE, "/rank"))
        assertTrue("已掷 1 次" in host.preview(Plugin.DICE, "/roll"))
        assertEquals("图文🌱", host.preview(Plugin.ECHO, "/echo 图文🌱"))
        assertThrows(Problem::class.java) { host.preview(Plugin.DICE, "/echo 错误指令") }
        assertEquals(before, memory.saved)
    }

    @Test fun toolsValidateRangesAndUseDeviceTime() {
        host.enable(Plugin.TOOLS, true)
        val now = answer("/时间")!!
        assertTrue(Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d \(.+\)""").matches(now))
        assertTrue(answer("/骰子 20 5")!!.startsWith("5d20"))
        assertTrue("用法" in answer("/骰子 1001 10")!!)
        assertTrue("用法" in answer("/骰子 2 11")!!)
        assertTrue("字数：3" in answer("/字数 a栖🌱")!!)
        assertTrue("900" in answer("/字数 " + "x".repeat(901))!!)
        assertNull(answer("/remember 请保存"))
        assertNull(answer("/whoami"))
        assertTrue(host.state.scores.isEmpty())
    }

    @Test fun knowledgeHandlesEmptyPublicDraftAndBoundedDocuments() {
        assertThrows(Problem::class.java) { host.enable(Plugin.KNOWLEDGE, true) }
        assertThrows(Problem::class.java) { host.saveNotes("大".repeat(NOTES_LIMIT + 1)) }
        val notes = "# 服务时间\n仅周末下午开放。\n# 地址\n西街 120 号。\n" +
            "冷门内容".repeat(2900)
        host.saveNotes(notes)
        assertNull(answer("/查 服务时间"))
        host.enable(Plugin.KNOWLEDGE, true)
        assertTrue("周末下午" in answer("/查 服务时间是什么")!!)
        assertTrue("没有找到" in answer("/查 油价")!!)
        assertTrue("120 字" in answer("/查 " + "长".repeat(121))!!)
        assertTrue("没有找到" in answer("/查 constructor")!!)
        host.saveNotes("")
        assertNull(answer("/查 地址"))
        assertFalse(Plugin.KNOWLEDGE in host.state.enabled)
    }

    @Test fun privateBindingsAndHistoryDoNotLeakOrSurviveErasure() {
        val key = group.threadKey(config.account.appId)
        val card = localCard("你是{{char}}，说话简洁。\n## 世界书\n蓝天 | 晴空万里。")
        host.bind(key, Binding(group.scene, card))
        host.open(config)
        val message = group.copy(text = "蓝天")
        val result = host.dispatch(config, message, key) as PluginResult.Scoped
        assertTrue("小栖" in result.prompt && "晴空万里" in result.prompt)
        assertNull(host.dispatch(config, message, group.copy(sender = "other").threadKey(config.account.appId)))
        assertNull(host.dispatch(config.copy(model = Model(Provider.FIXED)), message, key))
        host.enable(Plugin.SCOPE, false)
        assertNull(host.dispatch(config, message, key))
        host.enable(Plugin.SCOPE, true)
        host.saveNotes("公开材料")
        host.enable(Plugin.DICE, true)
        answer("/roll", group)
        host.clearHistory()
        host.open(config)
        assertTrue(host.state.bindings.isEmpty() && host.state.scores.isEmpty())
        assertEquals("公开材料", host.state.notes)
        assertFalse(Plugin.SCOPE in host.state.enabled)
        host.bind(key, Binding(group.scene, card))
        host.open(config.copy(rules = Rules(history = false)))
        assertTrue(host.state.bindings.isEmpty())
        answer("/roll", group, cfg = config.copy(rules = Rules(history = false)))
        assertTrue(host.state.scores.isEmpty())
    }

    @Test fun corruptedOrUnwritableOptionalStorageFailsClosed() {
        host.enable(Plugin.TOOLS, true)
        memory.failure = true
        assertThrows(IllegalStateException::class.java) { host.enable(Plugin.TOOLS, false) }
        assertTrue(Plugin.TOOLS in host.state.enabled)
        memory.saved = "damaged"
        host.open(config)
        assertTrue(host.unreadable)
        assertTrue(host.state.enabled.isEmpty())
        memory.failure = false
        host.reset()
        assertFalse(host.unreadable)
        assertEquals(host.state, memory.readPlugins())
    }
}
