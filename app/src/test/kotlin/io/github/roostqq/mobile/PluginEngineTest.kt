package io.github.roostqq.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

internal fun bundledEngine() = PluginEngine { File("src/main/assets/plugins", it).readText() }

class PluginEngineTest {
    private val engine = bundledEngine()

    @Test fun originalCommandsHandleDataWithoutEvaluatingIt() {
        val payload = "你好 🌱\n\"; throw ERROR; // \u2028 \\ 世界"
        val packet = JSONObject().put("command", "echo").put("args", payload)
        assertEquals(payload, engine.run(Plugin.ECHO, packet).getString("answer"))
        packet.put("command", "roll").put("args", "12").put("user", "u")
        val result = engine.run(Plugin.DICE, packet)
        assertEquals(1, result.getJSONObject("score").getInt("rolls"))
        assertTrue(result.getString("answer").contains(" / 12"))
    }

    @Test fun inMemoryRpcUsesOnlyBundledTools() {
        fun run(name: String) = engine.run(Plugin.TOOLS, JSONObject().put("name", name)
            .put("arguments", JSONObject().put("text", "你好 🌱"))).getString("answer")
        assertEquals("回显：你好 🌱\n字数：4", run("echo"))
        assertThrows(Exception::class.java) { run("whoami") }
        assertThrows(Exception::class.java) { run("remember") }
    }

    @Test fun officialKeywordRankingAndMetadataFilter() {
        val data = JSONObject().put("notes", "# 营业时间\n早上九点到下午五点。\n\n# 地址\n一楼大厅北侧。\n> 来源：内部编号")
        assertEquals("【营业时间】\n早上九点到下午五点。",
            engine.run(Plugin.KNOWLEDGE, data.put("query", "营业时间是什么")).getString("answer"))
        assertFalse("内部编号" in engine.run(Plugin.KNOWLEDGE, data.put("query", "地址")).getString("answer"))
    }

    @Test fun scopedCardChecksTargetBeforeRendering() {
        val data = JSONObject().put("thread", "abc").put("card", JSONObject()
            .put("id", "one").put("label", "小栖").put("targets", "abc")
            .put("prompt", "{{char}}和{{user}}"))
        assertEquals("小栖和对方", engine.run(Plugin.SCOPE, data).getString("answer"))
        assertThrows(Exception::class.java) { engine.run(Plugin.SCOPE, data.put("thread", "wrong")) }
    }
}
