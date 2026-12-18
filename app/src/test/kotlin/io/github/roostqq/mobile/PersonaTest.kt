package io.github.roostqq.mobile

import mockwebserver3.MockResponse
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PersonaTest {
    @get:Rule val temp = TemporaryFolder()
    private val files = File("src/main/res/raw")
    private val sampleIndex by lazy { File(files, "persona_index.json").readText() }
    private val seeds by lazy { BundledPersonas(sampleIndex, File(files, "persona_seed.json").readText()) }
    private val library by lazy { PersonaLibrary(temp.root) { seeds } }
    private val markdown = "\uFEFF---\nlabel: 栖云\ntags: 旅行\ntools: []\n---\n先认真听对方说话。\n" +
        "## 开场白\n一起来散步吧。\n## 说话示例\n用户：晚上好\n你：晚安。\n" +
        "## 世界书\n- 集合，公园 | 下午三点见。\n猫,cat | 猫叫山竹。\n无效\n## 补充\n回答简短。\n"
    private fun entry(text: String = markdown, id: String = "cloud") =
        PersonaEntry(id, "栖云", listOf("旅行", "安静"), text.length, text.encodeUtf8().sha256().hex())
    private val persona get() = Persona.verify(entry(), markdown)
    private fun index(vararg rows: JSONObject) = JSONObject().put("schema", 3)
        .put("repo", PERSONA_REPO).put("branch", "main").put("personas", JSONArray(rows.toList()))
    private val config = Config(Account("1234567", "fake-only"), Model(key = "lab-key", prompt = "原设定"))

    @Test fun officialSnapshotAndAllIncludedCardsCanBeOpenedWithoutNetwork() {
        assertEquals(349, seeds.index.entries.size)
        assertEquals(9, seeds.cards.size)
        val shelf = library.local()
        assertEquals(9, shelf.index.search("", shelf.offline).size)
        assertEquals("teacher", shelf.index.search("科普 耐心").single().id)
        assertEquals("helper", shelf.index.search("HELPER").single().id)
        assertEquals("default", shelf.index.search("小栖").first().id)
        assertTrue(shelf.index.search("no-such-title-123").isEmpty())
        assertEquals(206, shelf.index.entries.count { it.chars > 3000 })
        Calls().use { calls ->
            calls.close()
            for (card in seeds.cards.values) {
                assertEquals(card, library.preview(calls, card.entry).persona)
                assertTrue(card.parts.body.isNotBlank())
                assertFalse(card.parts.prompt("你好").contains("label:"))
            }
        }
    }

    @Test fun fullCorpusWhenAvailableValidatesEveryOriginalFile() {
        // In an offline build the bundled inputs are sufficient. For a full run, supply the upstream checkout.
        val root = System.getenv("ROOST_PERSONA_CHECKOUT")?.let { File(it) }
        val targets = if (root == null) seeds.cards.values.map { it.entry } else seeds.index.entries
        for (meta in targets) {
            val text = if (root != null) File(root, meta.id + ".md").readText()
                else seeds.cards.getValue(meta.sha256).markdown
            val loaded = try { Persona.verify(meta, text) } catch (error: Exception) {
                throw AssertionError("Invalid upstream file " + meta.id, error)
            }
            assertTrue(meta.id, loaded.parts.body.isNotBlank())
            assertFalse(meta.id, loaded.parts.prompt("hello").trimStart().startsWith("label:"))
            val configWithCard = config.copy(model = config.model.copy(persona = loaded))
            assertEquals(configWithCard, Config.decode(JSONObject(configWithCard.encode().toString())))
        }
        println("Verified original persona files: " + targets.size)
    }

    @Test fun invalidNamesHashesMetadataAndIncompleteIndexesFailClosed() {
        val base = entry().encode()
        fun bad(key: String, value: Any) {
            val wrong = JSONObject(base.toString()).put(key, value)
            assertThrows(Exception::class.java) { PersonaIndex.decode(index(wrong).toString()) }
        }
        for (badId in listOf("../x", "x.md", "a/b", "a%2Fb", "..", "a?b", "a#b", "a b", "z".repeat(41))) {
            val obj = entry().encode().put("id", badId).put("file", "$badId.md")
            assertThrows(Exception::class.java) { PersonaIndex.decode(index(obj).toString()) }
        }
        bad("file", "../cloud.md")
        bad("file", "other.md")
        bad("file", "https://not-the-official-host.example/file.md")
        bad("sha256", "a".repeat(63))
        bad("sha256", "z".repeat(64))
        bad("label", "未经\u202E验证")
        bad("chars", 20_001)
        bad("tags", JSONArray().put("x".repeat(60)))
        for (invalid in listOf(index(base, base), index(), index(base).put("repo", "someone/else"),
            index(base).put("branch", "anything"), index(base).put("schema", 9))) {
            assertThrows(Exception::class.java) { PersonaIndex.decode(invalid.toString()) }
        }
    }

    @Test fun headerSectionsAndLoreAreParsedOnlyForTheRelevantTurn() {
        val p = Persona.verify(entry(), markdown.replace("\n", "\r\n"))
        assertEquals("一起来散步吧。", p.parts.opening)
        val response = p.parts.prompt("我们去公园集合")
        assertTrue(response.contains("认真听"))
        assertTrue(response.contains("回答简短"))
        assertTrue(response.contains("晚安"))
        assertTrue(response.contains("三点见"))
        for (s in listOf("tools:", "label:", "tags:", "世界书", "山竹", "散步", "无效"))
            assertFalse(s, response.contains(s))
        assertTrue(p.parts.prompt("CAT").contains("山竹"))
        assertFalse(p.parts.prompt("你好").contains("三点见"))
        val sections = PersonaParts.parse("正文\n一、回复示例（示范）\n示例内容\n第二部分 · 世界书\n云 | 是晴天\n二、原则\n其余文字")
        assertEquals("示例内容", sections.examples)
        assertFalse(sections.prompt("雨").contains("晴天"))
        assertTrue(sections.prompt("云").contains("晴天"))
        assertTrue(sections.body.contains("其余文字"))
        assertThrows(Problem::class.java) { Persona.verify(entry(), markdown.dropLast(1)) }
        assertThrows(Problem::class.java) { PersonaParts.parse("---\nlabel: nope") }
        assertThrows(Problem::class.java) { PersonaParts.parse("## 开场白\n只有这一句") }
    }

    @Test fun legacySettingsLongCardsAndCustomPromptStayIndependent() {
        val legacy = config.encode().apply { remove("persona") }
        assertEquals(config, Config.decode(legacy))
        val long = "真".repeat(19_998) + "句号"
        val role = Persona.verify(entry(long), long)
        val saved = config.copy(model = config.model.copy(persona = role))
        val restored = Config.decode(JSONObject(saved.encode().toString()))
        assertEquals(long, restored.model.systemPrompt("test"))
        assertEquals("原设定", restored.model.copy(persona = null).systemPrompt("test"))
        assertFalse(restored.toString().contains("真"))
        assertFalse(role.toString().contains("句号"))
        val draft = Draft(saved)
        draft.switchTo(Provider.COMPATIBLE)
        assertEquals(role, draft.model.persona)
        assertEquals("", draft.model.key)
        draft.switchTo(Provider.FIXED)
        assertEquals(DEFAULT_REPLY, draft.model.clean().fixed)
        assertEquals("", draft.model.clean().key)
        draft.switchTo(Provider.DEEPSEEK)
        assertEquals("lab-key", draft.model.key)
        assertEquals(role, draft.model.persona)
        assertThrows(IllegalArgumentException::class.java) { entry("x".repeat(20_001)) }
        assertThrows(Problem::class.java) { restored.model.copy(prompt = "x".repeat(3001)).validate() }
    }

    @Test fun refreshingAndDownloadingUseOnlyAnonymousGetAndVerifiedDiskData() {
        Loopback().use { test ->
            test.add(index(entry().encode()).toString())
            test.add(markdown)
            val shelf = library.refresh(test.calls)
            assertEquals("cloud", shelf.index.entries.single().id)
            val card = library.preview(test.calls, entry())
            assertEquals(persona, card.persona)
            assertTrue(card.availableOffline)
            assertEquals(listOf("https://raw.githubusercontent.com/roost-qq/dsh-roost-personas/main/index.json",
                "https://raw.githubusercontent.com/roost-qq/dsh-roost-personas/main/cloud.md"), test.urls)
            repeat(2) {
                val req = test.take()
                assertEquals("GET", req.method)
                for (key in listOf("Authorization", "X-Union-Appid", "Cookie")) assertNull(req.headers[key])
            }
            val reopened = PersonaLibrary(temp.root) { seeds }
            val offline = reopened.local()
            assertTrue(entry().sha256 in offline.offline)
            assertFalse(offline.needsRefresh)
            assertEquals(card.persona, reopened.preview(test.calls, entry()).persona)
            assertEquals(2, test.server.requestCount)
            reopened.clear()
            assertEquals(9, reopened.local().offline.size)
        }
    }

    @Test fun mirrorRecoversFromRedirectAndWrongDigestWithoutFollowingUntrustedUrls() {
        Loopback().use { test ->
            test.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://example.org/x").build())
            test.add(index(entry().encode()).toString())
            assertTrue(library.refresh(test.calls).source.contains("Gitee"))
            test.add(markdown.replace("回答", "响应"))
            test.add(markdown)
            assertEquals("Gitee", library.preview(test.calls, entry()).source)
            assertEquals("https://gitee.com/tdcq9594/dsh-roost-personas/raw/main/index.json", test.urls[1])
            assertEquals("https://gitee.com/tdcq9594/dsh-roost-personas/raw/main/cloud.md", test.urls[3])
            assertEquals(4, test.server.requestCount)
        }
    }

    @Test fun staleOrBrokenDiskCatalogFallsBackWithoutLosingTheSelectedPersona() {
        val file = File(temp.root, "index.json")
        file.writeText(index(entry().encode()).toString())
        val saved = config.copy(model = config.model.copy(persona = persona))
        val written = file.lastModified()
        var clock = written + 299_999L
        val shelf = PersonaLibrary(temp.root, { clock }) { seeds }
        assertFalse(shelf.local().needsRefresh)
        clock++
        assertTrue(shelf.local().needsRefresh)
        clock = written - 1
        assertTrue(shelf.local().needsRefresh)
        file.writeText("incomplete")
        assertEquals(349, shelf.local().index.entries.size)
        assertTrue(shelf.local().needsRefresh)
        shelf.clear()
        assertFalse(file.exists())
        assertEquals(9, shelf.local().offline.size)
        assertEquals(persona, Config.decode(saved.encode()).model.persona)
    }

    @Test fun corruptOrOversizeSavedVersionsAreNeverUsedAsPrompts() {
        val saved = config.copy(model = config.model.copy(persona = persona))
        for (invalid in listOf("不同的内容", markdown.dropLast(1), "a".repeat(PERSONA_CHARS + 1))) {
            val changed = saved.encode()
            changed.getJSONObject("persona").put("markdown", invalid)
            assertThrows(Problem::class.java) { Config.decode(changed) }
        }
        val wrong = markdown + "\u0000"
        assertThrows(Problem::class.java) { Persona.verify(entry(wrong), wrong) }
    }

    @Test fun badRefreshAndDamagedCacheCannotChangeTheSavedRevision() {
        Loopback().use { test ->
            test.add(index(entry().encode()).toString())
            library.refresh(test.calls)
            test.add(markdown)
            val saved = config.copy(model = config.model.copy(persona = library.preview(test.calls, entry()).persona))
            test.add("untrusted")
            test.add("{}", 502)
            assertThrows(Problem::class.java) { library.refresh(test.calls) }
            assertEquals(entry(), library.local().index.entries.single())
            val newBody = "完全不同的新版正文。"
            val newMeta = entry(newBody)
            test.add(index(newMeta.encode()).toString())
            assertEquals(newMeta, library.refresh(test.calls).index.entries.single())
            test.add(newBody)
            assertEquals(newBody, library.preview(test.calls, newMeta).persona.markdown)
            File(temp.root, entry().sha256 + ".md").writeText("disk corruption")
            test.add("wrong")
            test.add("a".repeat(PERSONA_BYTES + 1))
            val err = assertThrows(Problem::class.java) { library.preview(test.calls, entry()) }
            assertFalse(err.hint.contains("wrong"))
            assertFalse(entry().sha256 in library.local().offline)
            assertTrue(newMeta.sha256 in library.local().offline)
            assertEquals(markdown, Config.decode(saved.encode()).model.persona!!.markdown)
            assertTrue(saved.model.systemPrompt("公园").contains("三点见"))
            assertFalse(saved.model.systemPrompt("你好").contains(newBody))
        }
    }

    @Test fun closedSessionDoesNotStartDownloads() {
        Loopback().use { test ->
            test.calls.close()
            assertThrows(Problem::class.java) { library.preview(test.calls, entry()) }
            assertThrows(Problem::class.java) { library.refresh(test.calls) }
            assertEquals(0, test.server.requestCount)
        }
    }

    @Test fun selectedCardIsAppliedToBothModelProvidersButNeverConnectivityTestOrFixedReply() {
        Loopback().use { test ->
            val response = """{"choices":[{"message":{"content":"成功"}}]}"""
            val current = config.model.copy(persona = persona)
            for (model in listOf(current, current.copy(provider = Provider.COMPATIBLE, base = "https://example.org/v1"))) {
                test.add(response)
                val api = ModelApi(model, test.calls)
                api.generate("公园", listOf(Exchange("问题", "上次回答")))
                val messages = JSONObject(test.take().body!!.utf8()).getJSONArray("messages")
                assertEquals(4, messages.length())
                val first = messages.getJSONObject(0)
                assertEquals("system", first.getString("role"))
                assertEquals(persona.parts.prompt("公园"), first.getString("content"))
                assertFalse(first.getString("content").contains("原设定"))
                assertEquals("公园", messages.getJSONObject(3).getString("content"))
                test.add(response)
                api.generate("只回复 OK", emptyList(), true)
                val probe = JSONObject(test.take().body!!.utf8()).getJSONArray("messages")
                assertEquals(1, probe.length())
                assertEquals("user", probe.getJSONObject(0).getString("role"))
            }
            val fixed = current.copy(provider = Provider.FIXED, fixed = "固定")
            assertEquals("固定", ModelApi(fixed, test.calls).generate("公园", emptyList()))
            assertEquals(4, test.server.requestCount)
        }
    }

    @Test fun changingPersonasPreservesHistoryButIsolatesModelContextAndDedupe() {
        val mem = MemoryBook()
        val ledger = Ledger(mem)
        val direct = Incoming(Scene.DIRECT, "friend", "friend", "message1", "one", null)
        ledger.open(config)
        val first = ledger.claim(config, direct, false)!!
        ledger.complete(first, Stage.SENT, "old response")
        // Simulate opening a book from version 0.1.0-alpha.2.
        val earlier = JSONObject(mem.saved!!)
        earlier.getJSONArray("turns").getJSONObject(0).remove("contextKey")
        mem.saved = earlier.toString()
        ledger.open(config)
        assertEquals("old response", ledger.context(first).single().answer)
        val next = config.copy(model = config.model.copy(persona = persona))
        ledger.open(next)
        assertNull(ledger.claim(next, direct, false))
        val second = ledger.claim(next, direct.copy(messageId = "message2"), false)!!
        assertTrue(ledger.context(second).isEmpty())
        ledger.complete(second, Stage.SENT, "new response")
        assertEquals(2, ledger.book.turns.size)
        val third = ledger.claim(next, direct.copy(messageId = "message3"), false)!!
        assertEquals("new response", ledger.context(third).single().answer)
    }
}
