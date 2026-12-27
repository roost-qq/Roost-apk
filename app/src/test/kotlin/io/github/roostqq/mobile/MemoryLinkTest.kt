package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private class LinkStore : SyncStorage {
    var content: String? = null
    var fail = false
    override fun readLink() = content?.let { SyncBook.read(JSONObject(it)) }
    override fun writeLink(value: SyncBook?) {
        if (fail) throw IOException("simulated")
        content = value?.encode()?.toString()
    }
}

class MemoryLinkTest {
    private val config = Config(Account("123456789", "test-appsecret"), Model(key = "test-model-key"))
    private val peer = Computer("192.168.0.4", 19005, newLinkId(), newLinkId(),
        fingerprint("bot", config.account.appId), config.model.contextKey)
    private val store = LinkStore()
    private var at = System.currentTimeMillis()
    private val memory = LinkedMemory(store) { at }.apply { pair(peer) }
    private val message = Incoming(Scene.DIRECT, "open_a", "open_a", "mobile-id", "手机上的上一句", null)
    private val group = message.copy(scene = Scene.MENTION, peer = "room_a", messageId = "g-1")
    private val book = Book(peer.account)
    private fun turn(msg: Incoming = message, time: Long = at - 1) = Turn(msg.dedupeKey(config.account.appId),
        msg.threadKey(config.account.appId), msg.scene, time, msg.text, Stage.SENT, "手机上的回复",
        contextKey = config.model.contextKey, room = msg.roomKey(config.account.appId))
    private fun fact(text: String, scope: Turn? = null) = Fact(fingerprint("linked-fact", scope?.room ?: "all",
        text, at.toString()), scope?.room ?: "all", scope?.scene?.name ?: "ALL", text, at)
    private fun response(facts: List<Fact> = emptyList(), turns: List<Turn> = emptyList(),
                         ack: List<String> = emptyList(), declined: List<String> = emptyList()): JSONObject =
        JSONObject().put("ok", true).put("facts", JSONArray(facts.map { it.encode() }))
            .put("turns", JSONArray(turns.map {
                it.encode().put("id", it.key).put("user", it.text)
            })).put("ack", JSONArray(ack)).put("declined", JSONArray(declined)).put("clipped", 0)
    private fun waitUntil(check: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!check() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue("timed out", check())
    }

    @Test fun identifiersAreCompatibleWithTheDesktop() {
        assertEquals("cDdUtvflmaxYF2uqJUaSYt3yYQBfS0G4QL69kONr3V0", peer.account)
        assertEquals("GSFbS2fCf5YUQOhFzW3KtGhRou14-2hYlxebVk3wurs", fingerprint("linked-fact", "all", "早上喝茶 🍵", "1700000000000"))
        assertEquals("kYgRxQykPvsjKdubSw4_9Njk6Q18M7nL2unh1QHc80g", turn().thread)
        assertEquals("DN9pkwjTqFUSP2e3_3DT854nxI8Eo2-T6vvBcUgy2vc", turn(group).room)
        assertEquals("fo6PklTqlFWQ62QyPpqb4MTI2hB8h8B6tEClFG2oX-E", turn(group).thread)
        assertEquals(turn().thread, turn().room)
        assertNotEquals(turn(group).thread, turn(group.copy(sender = "other")).thread)
    }

    @Test fun invitationAcceptsQrOrPrintedGroupsAndRejectsOtherNetworks() {
        val key = "1234 5678 9ABC DEFG HJKM · 000123"
        val qr = Invitation.parse("ROOST1:192.168.0.4:19005:123456789ABCDEFGHJKM:000123")
        assertEquals(qr, Invitation.parse("192.168.0.4：19005：" + key.lowercase()))
        assertFalse(qr.toString().contains(qr.code))
        for (ip in listOf("10.0.2.2","172.16.0.1","172.31.255.1","192.168.1.1")) assertTrue(lanAddress(ip))
        for (ip in listOf("localhost", "127.0.0.1","172.15.0.1","172.32.0.1","::1","10.0.0.01",
            "172.23.0.256","10.0.0.1.example", "https://192.168.1.1", "0.0.0.0", "8.8.8.8", "224.2.2.1")) {
            assertFalse(lanAddress(ip))
            assertThrows(Problem::class.java) { Invitation.parse("$ip:4000:$key") }
        }
        for (port in listOf("0", "80", "443", "1024", "65536", "a", "002000"))
            assertThrows(Problem::class.java) { Invitation.parse("10.0.2.2:$port:$key") }
        assertThrows(Problem::class.java) { Invitation.parse("10.0.2.2:9000:123456") }
        assertThrows(IllegalArgumentException::class.java) {
            LinkTransport { error("must reject before connecting") }.pair(qr.copy(ip = "8.8.8.8"), config)
        }
    }

    @Test fun onlyMatchingDeliveredTextLeavesThePhone() {
        val local = turn()
        val rows = listOf(local, turn(group), turn(group).copy(room = ""),
            turn(time = at - 1_800_001), local.copy(contextKey = "plugin:echo"), local.copy(contextKey = "scoped"),
            local.copy(fromDesktop = true), local.copy(answer = ""), local.copy(at = at + 180000),
            local.copy(text = "a\u0000b"), local.copy(answer = "a\uD800")) +
            Stage.entries.filterNot { it == Stage.SENT }.map { local.copy(stage = it) }
        val payload = memory.request(memory.state!!, config, book.copy(turns = rows))
        val json = payload.toString()
        assertEquals(2, payload.getJSONArray("turns").length())
        for (raw in listOf("open_a", "mobile-id", "room_a", "test-appsecret", "test-model-key", config.account.appId,
            "plugin:echo", "scoped", config.model.prompt, "contextKey", "stats", "hint")) assertFalse(json.contains(raw))
        assertFalse(peer.toString().contains(peer.token))
        val bare = config.copy(rules = Rules(history = false))
        assertEquals(0, memory.request(memory.state!!, bare, book.copy(turns = rows)).getJSONArray("turns").length())
        val many = (0..14).map { turn(message.copy(messageId = "q$it")) }
        assertEquals(5, memory.request(memory.state!!, config, book.copy(turns = many)).getJSONArray("turns").length())
        assertThrows(IllegalArgumentException::class.java) { memory.request(memory.state!!, config, book.copy(account = "other")) }
    }

    @Test fun acknowledgementsSurviveRetriesAndConcurrentEditsAndArchiveUsesExactId() {
        memory.add("all", "ALL", "记忆一")
        val pending = memory.state!!
        val first = pending.changes.single()
        memory.add("all", "ALL", "记忆二")
        assertTrue(memory.accept(pending, config, response(listOf(first.fact), ack = listOf(first.key))))
        assertEquals(listOf("记忆二", "记忆一"), memory.state!!.visibleFacts().map { it.text })
        val second = memory.state!!.changes.single()
        assertEquals(second, store.readLink()!!.changes.single())
        assertEquals(first.fact, store.readLink()!!.facts.single())
        memory.archive(first.fact)
        val remove = memory.state!!.changes.last()
        assertEquals(first.fact.id, remove.wire().getString("id"))
        assertFalse(remove.wire().has("text"))
        assertEquals(listOf(second.fact), memory.state!!.visibleFacts())
        assertThrows(IllegalArgumentException::class.java) {
            memory.accept(memory.state!!, config, response(ack = listOf("unrelated")))
        }
        assertEquals(2, memory.state!!.changes.size)
        memory.accept(memory.state!!, config, response(ack = listOf(remove.key), declined = listOf(second.key)))
        assertTrue(memory.factsFor(config, turn()).isEmpty())
        assertEquals(setOf(second.key), memory.state!!.declined)
        memory.discardDeclined()
        assertTrue(memory.state!!.visibleFacts().isEmpty())
        assertTrue(memory.state!!.changes.isEmpty())
    }

    @Test fun diskOrProtocolErrorsDoNotReplaceTheLastGoodCopy() {
        val old = memory.state!!
        val value = fact("新事实")
        store.fail = true
        assertThrows(IOException::class.java) { memory.accept(old, config, response(listOf(value))) }
        assertSame(old, memory.state)
        store.fail = false
        val broken = listOf(response(listOf(value.copy(text = "被修改"))),
            response(listOf(value, value)), response(turns = listOf(turn().copy(room = newLinkId()))),
            response(turns = listOf(turn(), turn())), response(turns = listOf(turn(time = at + 160000))))
        for (record in broken) {
            assertTrue(runCatching { memory.accept(old, config, record) }.isFailure)
            assertSame(old, memory.state)
        }
        assertThrows(Problem::class.java) { memory.add("all", "ALL", "两行\n文字") }
        assertThrows(Problem::class.java) { memory.add("bad", "DIRECT", "跨会话") }
    }

    @Test fun onlyMatchingChatAndProfileUseMemoryAndClearIsABarrier() {
        val direct = turn()
        val one = turn(group)
        val another = turn(group.copy(sender = "other", messageId = "g-2"))
        val facts = listOf(fact("通用"), fact("本群", one), fact("私聊", direct))
        val remote = listOf(direct, one)
        memory.accept(memory.state!!, config, response(facts, remote))
        assertEquals(listOf("私聊", "通用"), memory.factsFor(config, direct))
        assertEquals(listOf("本群", "通用"), memory.factsFor(config, another))
        assertTrue(memory.factsFor(config, direct.copy(contextKey = "other-profile")).isEmpty())
        assertTrue(memory.factsFor(config.copy(rules = Rules(context = false)), direct).isEmpty())
        assertTrue(memory.remote(config.copy(model = config.model.copy(prompt = "another"))).isEmpty())
        val ledger = Ledger(MemoryBook(), now = { at }).apply { open(config) }
        val copy = LinkedMemory(store) { at }.apply { open(config) }
        assertEquals(2, copy.remote(config).size)
        assertTrue(copy.remote(config).all { it.fromDesktop })
        assertTrue(ledger.context(direct, copy.remote(config)).isEmpty())
        assertTrue(ledger.context(another, copy.remote(config)).isEmpty())
        assertTrue(ledger.context(one.copy(key = newLinkId(), room = newLinkId()), copy.remote(config)).isEmpty())
        assertEquals(1, ledger.context(one.copy(key = newLinkId()), copy.remote(config)).size)
        assertTrue(ledger.book.turns.isEmpty() && ledger.book.seen.isEmpty())
        assertEquals(0, ledger.book.stats.incoming)
        val pending = memory.state!!
        memory.clearTurns()
        assertFalse(memory.accept(pending, config, response(facts, remote)))
        memory.accept(memory.state!!, config, response(facts, remote))
        assertTrue(memory.remote(config).isEmpty())
        assertEquals(3, memory.state!!.facts.size)
        memory.open(config.copy(account = Account("123450", "other")))
        assertNull(memory.state)
        assertNull(store.readLink())
    }

    @Test fun contextExpiresAndDisabledHistoryDoesNotReimportOldTurns() {
        val desktop = turn()
        memory.accept(memory.state!!, config, response(turns = listOf(desktop)))
        at += 1_800_001
        assertTrue(memory.remote(config).isEmpty())
        memory.open(config)
        assertTrue(store.readLink()!!.turns.isEmpty())
        memory.accept(memory.state!!, config, response(turns = listOf(turn())))
        memory.open(config.copy(rules = Rules(history = false)))
        assertTrue(memory.state!!.turns.isEmpty())
        assertEquals(at, memory.state!!.since)
    }

    @Test fun importedHistoryReachesAnActualReplyWithoutTriggeringAReplayOrWritingThePromptIntoHistory() {
        val ledger = Ledger(MemoryBook(), now = { at }).apply { open(config) }
        val desktop = turn(message.copy(messageId = "desktop", text = "电脑问句")).copy(answer = "电脑答句")
        memory.accept(memory.state!!, config, response(listOf(fact("通用"), fact("群秘密", turn(group)),
            fact("私聊事实", desktop)), listOf(desktop)))
        val sent = LinkedBlockingQueue<String>()
        val questions = LinkedBlockingQueue<String>()
        val histories = LinkedBlockingQueue<List<Exchange>>()
        val systems = LinkedBlockingQueue<String>()
        val api = object : AccountApi {
            override fun ticket(resume: Boolean) = error("no login")
            override fun send(message: Incoming, text: String): Receipt { sent.add(text); return Receipt.SENT }
        }
        val writer = object : Writer {
            override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?): String {
                questions.add(message)
                histories.add(context)
                systems.add(system ?: "")
                return "测试回复"
            }
        }
        ReplyPump(config, api, writer, ledger, { fail("storage") }, now = { at }, linked = memory).use {
            assertTrue(sent.isEmpty())
            it.receive(message)
            it.receive(message)
            waitUntil { ledger.book.turns.singleOrNull()?.stage == Stage.SENT }
        }
        assertEquals(listOf("测试回复"), sent.toList())
        assertEquals(listOf(Exchange("电脑问句", "电脑答句")), histories.single())
        assertEquals(config.model.prompt, systems.single())
        assertTrue("私聊事实" in questions.single() && "通用" in questions.single() && "群秘密" !in questions.single())
        assertTrue(questions.single().endsWith(message.text))
        assertEquals(message.text, ledger.book.turns.single().text)
        assertEquals(1, ledger.book.stats.incoming)
    }

    @Test fun activeRepliesFollowAutoSyncedPersonaWithoutReconnectingOrLeakingOldContext() {
        val active = AtomicReference(config)
        val linked = LinkedPersona.local(config.model.copy(prompt = "以星河的身份回答。"))
        val ledger = Ledger(MemoryBook(), now = { at }).apply { open(config) }
        val old = ledger.claim(config, message, false)!!
        ledger.complete(old, Stage.SENT, "旧人格的回复")
        val prompts = LinkedBlockingQueue<String>()
        val histories = LinkedBlockingQueue<List<Exchange>>()
        val sent = LinkedBlockingQueue<String>()
        val api = object : AccountApi {
            override fun ticket(resume: Boolean) = error("a personality switch must not log in")
            override fun send(message: Incoming, text: String): Receipt { sent.add(text); return Receipt.SENT }
        }
        val writer = object : Writer {
            override fun generate(message: String, context: List<Exchange>, testing: Boolean, system: String?): String {
                prompts.add(system.orEmpty())
                histories.add(context)
                return "新回复"
            }
        }
        val synced = LinkedBlockingQueue<JSONObject>()
        val unblock = CountDownLatch(1)
        val client = object : ComputerClient {
            override fun pair(invitation: Invitation, config: Config) = error("already paired")
            override fun send(computer: Computer, data: JSONObject): JSONObject = when (data.getString("op")) {
                "persona" -> JSONObject().put("ok", true).put("status", "pull")
                    .put("card", linked.wire()).put("hash", linked.hash)
                "sync" -> { synced.add(data); response() }
                "wait" -> {
                    unblock.await(5, TimeUnit.SECONDS)
                    JSONObject().put("ok", true).put("refresh", false)
                }
                else -> error("unexpected operation")
            }
            override fun cancel() { if (synced.isNotEmpty()) unblock.countDown() }
        }
        memory.persona("pc")
        ReplyPump(config, api, writer, ledger, { fail("storage") }, now = { at }, linked = memory,
            currentConfig = active::get).use { pump ->
            LinkCoordinator(memory, { ledger.book }, { true }, {}, client,
                applyPersona = { previous, next -> check(active.compareAndSet(previous, next)) }).use { worker ->
                worker.configure(config, true)
                waitUntil { synced.isNotEmpty() && memory.state?.last == at }
                assertEquals(linked.hash, synced.first().getString("personaHead"))
                assertEquals(0, synced.first().getJSONArray("turns").length())
                assertEquals(config.account, active.get().account)
                assertEquals(config.model.key, active.get().model.key)
                assertEquals("auto", store.readLink()!!.computer.personaMode)
                pump.receive(message.copy(messageId = "after-sync", text = "你好"))
                waitUntil { sent.isNotEmpty() }
                assertTrue(prompts.single().contains("以星河的身份回答"))
                assertTrue(histories.single().isEmpty())
                assertEquals(listOf("新回复"), sent.toList())
            }
        }
    }

    private fun linkedClient(sendFrame: (Computer, JSONObject) -> JSONObject) = object : ComputerClient {
        override fun pair(invitation: Invitation, config: Config) = error("must retain existing pairing")
        override fun send(computer: Computer, data: JSONObject) = sendFrame(computer, data)
        override fun cancel() = Unit
    }

    private fun desktop(state: String) = JSONObject().put("state", state).put("v", 1).put("supported", true)

    @Test fun manualPresenceAndAddressCheckNeverSendMemoriesOrDiscardEdits() {
        memory.automatic(false)
        memory.add("all", "ALL", "待提交")
        val original = memory.state!!
        val calls = LinkedBlockingQueue<JSONObject>()
        val client = linkedClient { candidate, request ->
            check(candidate.token == peer.token && candidate.certificate == peer.certificate)
            calls.add(request)
            if (candidate.port == 19101) throw IOException("not this computer")
            JSONObject().put("ok", true).put("desktop", desktop("online"))
        }
        val service = LinkHandoff({ "offline" }) { _, _, _ -> error("must not start QQ") }
        LinkCoordinator(memory, { book }, { true }, {}, client, handoff = service).use { worker ->
            worker.configure(config, true)
            waitUntil { worker.desktop?.state == "online" }
            worker.relocate("192.168.1.1", 19101)
            waitUntil { !worker.syncing }
            assertEquals(original, memory.state)
            worker.relocate("10.0.0.2", 19102)
            waitUntil { !worker.syncing }
            assertEquals(original.copy(computer = original.computer.copy(ip = "10.0.0.2", port = 19102)), store.readLink())
            assertEquals(3, calls.size)
            for (request in calls) {
                assertEquals("presence", request.getString("op"))
                assertFalse(request.getJSONObject("mobile").getBoolean("automatic"))
                assertFalse(request.has("changes") || request.has("turns") || request.has("card"))
            }
        }
    }

    @Test fun mobileStartRequiresMatchingStopReceiptAndExplicitRequest() {
        memory.automatic(false)
        val calls = LinkedBlockingQueue<String>()
        val nonce = newLinkId()
        var confirm = false
        val client = linkedClient { _, data ->
            val op = data.getString("op")
            calls.add(op)
            when (op) {
                "sync" -> response().put("desktop", desktop("online").put("target", "phone").put("nonce", nonce))
                "handoff" -> JSONObject().put("ok", true).put("target", "phone").put("nonce", nonce)
                    .put("stopped", confirm).put("desktop", desktop("offline"))
                else -> error("unexpected operation")
            }
        }
        val service = LinkHandoff({ "offline" }) { starting, expected, valid ->
            check(valid() && expected == config && starting)
            calls.add("start")
            true
        }
        LinkCoordinator(memory, { book }, { true }, {}, client, handoff = service).use { worker ->
            worker.configure(config, false)
            worker.manual()
            waitUntil { !worker.syncing }
            assertEquals(listOf("sync"), calls.toList())
            worker.takeOver()
            waitUntil { !worker.syncing }
            assertTrue(worker.transferMessage.isNotEmpty())
            assertEquals(listOf("sync", "sync", "handoff"), calls.toList())
            confirm = true
            worker.takeOver()
            waitUntil { !worker.syncing }
            assertEquals(listOf("sync", "sync", "handoff", "sync", "handoff", "start"), calls.toList())
            assertEquals("", worker.transferMessage)
        }
    }

    @Test fun desktopCanOnlyTakeOverAfterPhoneActuallyStops() {
        val calls = LinkedBlockingQueue<String>()
        val nonce = newLinkId()
        var online = true
        val client = linkedClient { _, data ->
            val op = data.getString("op")
            calls.add(op)
            when (op) {
                "sync" -> response().put("desktop", desktop("offline").put("target", "desktop").put("nonce", nonce))
                "handoff" -> {
                    check(!online && data.getJSONObject("mobile").getString("state") == "offline")
                    JSONObject().put("ok", true).put("target", "desktop").put("nonce", nonce)
                        .put("stopped", true).put("desktop", desktop("online"))
                }
                else -> error("unexpected operation")
            }
        }
        val service = LinkHandoff({ if (online) "online" else "offline" }) { starting, expected, valid ->
            check(valid() && expected == config && !starting)
            calls.add("stop")
            online = false
            true
        }
        LinkCoordinator(memory, { book }, { true }, {}, client, handoff = service).use { worker ->
            worker.configure(config, false)
            worker.manual()
            waitUntil { !worker.syncing }
            assertEquals(listOf("sync", "stop", "handoff"), calls.toList())
            assertEquals("online", worker.desktop?.state)
        }
    }

    @Test fun pendingPersonaFlushesOnlyTheOldProfileAndRetriesOnce() {
        memory.automatic(false)
        memory.add("all", "ALL", "旧人格的记忆")
        val change = memory.state!!.changes.single()
        memory.persona("pc")
        val card = LinkedPersona.local(config.model.copy(prompt = "换一个角色"))
        val calls = LinkedBlockingQueue<String>()
        val client = linkedClient { _, request ->
            when (request.getString("op")) {
                "persona" -> if (request.getBoolean("pending")) {
                    calls.add("pending")
                    JSONObject().put("ok", true).put("status", "pending").put("flush", true)
                } else {
                    calls.add("pull")
                    JSONObject().put("ok", true).put("status", "pull").put("hash", card.hash).put("card", card.wire())
                }
                "sync" -> if (request.optBoolean("flush")) {
                    check(request.getString("personaHead").isEmpty())
                    check(request.getJSONArray("changes").getJSONObject(0).getString("key") == change.key)
                    calls.add("flush")
                    response(listOf(change.fact), ack = listOf(change.key)).put("waiting", 0)
                } else {
                    check(request.getString("personaHead") == card.hash && request.getJSONArray("changes").length() == 0)
                    calls.add("sync")
                    response()
                }
                else -> error("unexpected operation")
            }
        }
        LinkCoordinator(memory, { book }, { true }, {}, client, applyPersona = { _, _ -> calls.add("apply") }).use { worker ->
            worker.configure(config, false)
            worker.manual()
            waitUntil { !worker.syncing }
            assertEquals(listOf("pending", "flush", "pull", "apply", "sync"), calls.toList())
            assertTrue(memory.state!!.visibleFacts().isEmpty())
        }
    }

    @Test fun autoRunsOnlyWhileActiveAndManualWorksWithAutomaticOff() {
        val syncs = AtomicInteger()
        val waits = AtomicInteger()
        var gate = CountDownLatch(1)
        val client = object : ComputerClient {
            override fun pair(invitation: Invitation, config: Config) = peer
            override fun send(computer: Computer, data: JSONObject): JSONObject {
                when (data.getString("op")) {
                    "wait" -> {
                        waits.incrementAndGet()
                        gate.await(4, TimeUnit.SECONDS)
                        return JSONObject().put("ok", true).put("refresh", true)
                    }
                    "unlink" -> return JSONObject().put("ok", true)
                }
                syncs.incrementAndGet()
                return response()
            }
            override fun cancel() { gate.countDown(); gate = CountDownLatch(1) }
        }
        LinkCoordinator(memory, { book }, { true }, {}, client).use { worker ->
            worker.configure(config, false)
            assertEquals(0, syncs.get())
            worker.active(true)
            waitUntil { waits.get() == 1 }
            gate.countDown()
            waitUntil { syncs.get() >= 2 }
            worker.active(false)
            memory.automatic(false)
            worker.configure(config, true)
            val count = syncs.get()
            worker.localChange()
            assertEquals(count, syncs.get())
            worker.manual()
            waitUntil { syncs.get() == count + 1 && !worker.syncing }
            worker.unpair()
            waitUntil { memory.state == null }
        }
    }

    @Test fun staleNetworkReplyIsIgnoredAfterAConfigurationSwitchAndDeniedPermissionOpensNoSockets() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        var permitted = false
        val client = object : ComputerClient {
            override fun pair(invitation: Invitation, config: Config) = error("not expected")
            override fun send(computer: Computer, data: JSONObject): JSONObject {
                started.countDown()
                release.await(3, TimeUnit.SECONDS)
                done.countDown()
                return response(listOf(fact("迟到的旧数据")))
            }
            override fun cancel() = Unit
        }
        LinkCoordinator(memory, { book }, { permitted }, {}, client).use { worker ->
            worker.configure(config, true)
            worker.manual()
            assertTrue("本地网络" in worker.message)
            assertEquals(1L, started.count)
            permitted = true
            worker.manual()
            assertTrue(started.await(3, TimeUnit.SECONDS))
            worker.configure(null, false)
            memory.unpair()
            release.countDown()
            assertTrue(done.await(3, TimeUnit.SECONDS))
        }
        assertNull(store.content)
    }

    /** Optional real TLS interop. Only a test socket redirects the private emulator address to loopback. */
    @Test fun actualDesktopAndAndroidExchangePinnedTlsFramesInBothDirections() {
        val fixture = System.getenv("ROOST_LINK_TEST_PEER")
        val node = System.getenv("ROOST_LINK_TEST_NODE")
        assumeTrue("Provide Node 24 and the desktop fixture to run interop", !fixture.isNullOrBlank() && !node.isNullOrBlank())
        require(File(fixture!!).isFile && File(node!!).isFile)
        val pc = ProcessBuilder(node, fixture, "--memory-link-stdio").redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val input = pc.inputStream.bufferedReader()
            val output = pc.outputStream.bufferedWriter()
            fun command(action: String): JSONObject {
                output.write(action + "\n")
                output.flush()
                return JSONObject(input.readLine())
            }
            val invite = Invitation.parse(input.readLine())
            val client = LinkTransport {
                object : Socket(Proxy.NO_PROXY) {
                    override fun connect(endpoint: SocketAddress, timeout: Int) {
                        check(endpoint is InetSocketAddress && endpoint.address.hostAddress == "10.0.2.2")
                        super.connect(InetSocketAddress("127.0.0.1", endpoint.port), timeout)
                    }
                }
            }
            val badPin = invite.copy(pin = if (invite.pin.startsWith("0")) "1" + invite.pin.drop(1) else "0" + invite.pin.drop(1))
            assertTrue(runCatching { client.pair(badPin, config) }.isFailure)
            assertFalse(command("status").getBoolean("paired"))
            assertThrows(Problem::class.java) { client.pair(invite, config.copy(account = Account("9999999", "wrong"))) }
            val connected = client.pair(invite, config)
            assertTrue(command("desktop").getBoolean("paired"))
            assertThrows(Problem::class.java) {
                client.send(connected.copy(token = newLinkId()), connected.envelope("sync").put("token", newLinkId()))
            }
            val mobile = LinkedMemory(LinkStore()).apply { pair(connected) }
            mobile.add("all", "ALL", "手机新增事实")
            val local = book.copy(turns = listOf(turn()))
            fun sync(): JSONObject {
                val pre = mobile.state!!
                val reply = client.send(connected, mobile.request(pre, config, local))
                assertTrue(mobile.accept(pre, config, reply))
                return reply
            }
            sync()
            assertTrue(mobile.state!!.changes.isEmpty())
            assertEquals(4, mobile.state!!.facts.size)
            assertEquals("电脑上的回复", mobile.remote(config).single().answer)
            assertEquals(setOf("手机新增事实", "桌面通用事实 🍵", "桌面私聊事实"), mobile.factsFor(config, turn()).toSet())
            assertTrue(command("status").getBoolean("hasPhoneTurn"))
            assertFalse(sync().has("settings"))
            command("send-rules")
            val outbound = sync().getJSONObject("settings")
            assertFalse(outbound.has("privateEnabled"))
            assertEquals("pc", outbound.getString("direction"))
            val receive = connected.envelope("settings").put("kind", "rules").put("action", "get")
                .put("id", outbound.getString("id"))
            val rules = SettingsPayload.rules(config.rules, client.send(connected, receive).getJSONObject("data"))
            assertTrue(rules.privateChat)
            assertFalse(rules.groupAt)
            assertThrows(Problem::class.java) { client.send(connected, receive) }
            command("receive-rules")
            val inbound = sync().getJSONObject("settings")
            val send = connected.envelope("settings").put("kind", "rules").put("action", "send")
                .put("id", inbound.getString("id")).put("data",
                    SettingsPayload.export("rules", Rules(privateChat = false), PluginState()))
            assertTrue(client.send(connected, send).getBoolean("ok"))
            assertTrue(command("status").getBoolean("privateEnabled"))
            assertFalse(command("apply-rules").getBoolean("privateEnabled"))
            assertEquals("chat", command("status").getString("groupDefault"))
            assertFalse(sync().has("settings"))
            val revision = sync().getString("revision")
            command("edit")
            assertTrue(client.send(connected, connected.envelope("wait").put("revision", revision)).getBoolean("refresh"))
            sync()
            assertTrue(mobile.state!!.facts.any { it.text == "电脑新增事实" })
            mobile.archive(mobile.state!!.facts.single { it.text == "手机新增事实" })
            sync()
            assertEquals("手机新增事实", command("status").getJSONArray("archived").getString(0))
            assertFalse(mobile.state!!.facts.any { it.text == "手机新增事实" })
            command("clear")
            sync()
            assertTrue(mobile.remote(config).isEmpty())
            assertFalse(command("status").getBoolean("hasPhoneTurn"))
            // The old memory-only flow above must work with the permission off.
            assertFalse(command("status").getBoolean("active"))
            assertFalse(mobile.state!!.computer.syncPersona)
            mobile.persona("phone")
            assertTrue(exchangePersona(client, mobile.state!!, config) { true }.off)
            assertTrue(command("persona-on").getString("persona").contains("桌面设定"))
            mobile.persona("pc")
            var actual = config
            fun align() {
                val before = mobile.state!!
                val result = exchangePersona(client, before, actual) { true }
                mobile.alignPersona(before, result) { actual = result.next }
            }
            align()
            assertEquals("测试小茶", actual.model.personaLabel)
            assertTrue(actual.model.systemPrompt("你好").contains("桌面设定 🍵"))
            assertTrue(actual.model.systemPrompt("你好").contains("今天喝茶吗"))
            assertFalse(actual.model.persona!!.markdown.contains("admin"))
            assertEquals(config.account, actual.account)
            assertEquals(config.model.key, actual.model.key)
            assertTrue(mobile.state!!.turns.isEmpty())
            assertTrue(mobile.state!!.facts.isEmpty())
            val paired = mobile.state!!.computer
            assertTrue(paired.matches(actual))
            assertEquals(paired, Computer.read(paired.encode()))
            assertEquals("auto", paired.personaMode)
            align()
            val live = mobile.state!!
            assertTrue(mobile.accept(live, actual, client.send(paired, mobile.request(live, actual, local))))
            assertTrue(command("status").getBoolean("active"))
            actual = actual.copy(model = actual.model.copy(persona = null, prompt = "从手机切换，保持简短。"))
            align()
            assertEquals("从手机切换，保持简短。", command("status").getString("persona"))
            assertEquals(0, command("status").getJSONArray("tools").length())
            command("persona-edit")
            actual = actual.copy(model = actual.model.copy(prompt = "离线修改"))
            assertThrows(Problem::class.java) { align() }
            assertTrue(command("status").getBoolean("conflict"))
            assertEquals("电脑第二份设定", command("status").getString("persona"))
            mobile.persona("pc")
            align()
            assertTrue(actual.model.systemPrompt("hi").contains("电脑第二份设定"))
            assertFalse(command("status").getBoolean("conflict"))
            command("persona-off")
            align()
            assertFalse(mobile.state!!.computer.syncPersona)
            assertTrue(actual.model.systemPrompt("hi").contains("电脑第二份设定"))
            assertTrue(client.send(connected, connected.envelope("unlink")).getBoolean("ok"))
            assertFalse(command("status").getBoolean("paired"))
        } finally {
            pc.outputStream.close()
            if (!pc.waitFor(3, TimeUnit.SECONDS)) pc.destroyForcibly()
        }
    }
}
