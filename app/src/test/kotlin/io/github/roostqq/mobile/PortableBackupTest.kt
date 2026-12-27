package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.GeneralSecurityException

class PortableBackupTest {
    private val account = Account("777888999", "fixture-bot-secret")
    private val owner = fingerprint("bot", account.appId)
    private val thread = fingerprint("test-thread")
    private val now = System.currentTimeMillis() - 20_000
    private val model = Model(Provider.COMPATIBLE, "fixture-model-key", "https://fixture-endpoint.invalid/v1",
        "fixture-model", prompt = "每次只说一句话。", persona = localCard("你是{{char}}，喜欢下棋。"))
    private val config = Config(account, model, Rules(groupAt = false, perMinute = 13))
    private val peer = Computer("192.168.10.42", 43123, fingerprint("test-cert"), fingerprint("test-token"),
        owner, model.contextKey)
    private val plugins = PluginState(owner, setOf(Plugin.KNOWLEDGE, Plugin.SCOPE), "周末不营业",
        scores = mapOf("source-user" to Score("source-board", 2, 9)),
        bindings = mapOf(thread to Binding(Scene.DIRECT, localCard("你是{{char}}，喜欢跑步。"))))
    private fun turn(i: Int) = Turn(fingerprint("turn", i.toString()), thread, Scene.DIRECT, now + i,
        "问题 $i", Stage.SENT, "答复 $i", contextKey = model.contextKey)
    private fun fact(text: String, at: Long = now, room: String = "all"): Fact =
        Fact(fingerprint("linked-fact", room, text, at.toString()), room,
            if (room == "all") "ALL" else "DIRECT", text, at)
    private val source = LocalSnapshot(config, Book(owner, turns = listOf(turn(1))), plugins, null)
    private val target = LocalSnapshot(
        Config(account.copy(secret = "local-bot-secret"), model.copy(key = "local-model-key",
            id = "local-id", prompt = "旧设定", persona = null)),
        Book(owner, Stats(incoming = 9, sent = 6), seen = mapOf("keep-local" to now), admitted = listOf(now)),
        PluginState(owner, scores = mapOf("local-user" to Score("local-board", 5, 20))), null)

    @Test fun passwordProtectedFileRoundTripsAndRejectsDamagedOrUnauthenticatedData() {
        val data = PortableBackup.export(source)
        val password = "仅限测试的备份口令 123".toCharArray()
        val file = PortableBackup.seal(data, password)
        assertFalse(file.contentEquals(PortableBackup.seal(data, password)))
        assertFalse(file.toString(Charsets.UTF_8).contains(plugins.notes))
        val read = PortableBackup.read(file.inputStream())
        assertArrayEquals(file, read)
        val reopened = PortableBackup.open(read, password)
        assertEquals(PortableBackup.restore(data, target), PortableBackup.restore(reopened, target))
        assertThrows(GeneralSecurityException::class.java) {
            PortableBackup.open(file, "different-fixture-pass".toCharArray())
        }
        val altered = file.copyOf()
        altered[altered.lastIndex] = (altered.last().toInt() xor 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { PortableBackup.open(altered, password) }
        val invalidHeader = file.copyOf().apply { this[0] = 0 }
        assertThrows(IllegalArgumentException::class.java) { PortableBackup.open(invalidHeader, password) }
        assertThrows(IllegalArgumentException::class.java) { PortableBackup.open(file.copyOf(20), password) }
    }

    @Test fun rejectsOutOfBoundsPasswordsAndOversizedInput() {
        for (size in listOf(0, 9, 129)) {
            assertThrows(IllegalArgumentException::class.java) {
                PortableBackup.seal(JSONObject(), CharArray(size) { 'x' })
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackup.read(ByteArray(8_000_001).inputStream())
        }
    }

    @Test fun decryptedPayloadOmitsCredentialsRuntimeMetadataAndPendingOrDeclinedContent() {
        val pending = turn(2).copy(stage = Stage.PENDING, text = "unfinished-question")
        val archived = fact("archived-fact")
        val skipped = FactChange(fingerprint("skip"), fact("declined-fact"), false)
        val queued = FactChange(fingerprint("queued"), fact("queued-fact"), false)
        val link = SyncBook(peer, facts = listOf(archived, fact("published-fact")),
            changes = listOf(FactChange(fingerprint("archive"), archived, true), skipped, queued),
            turns = listOf(turn(3).copy(text = "desktop-only-text", fromDesktop = true)),
            declined = setOf(skipped.key), restored = listOf(fact("restored-fact")))
        val checked = config.copy(checks = WizardChecks(CheckReceipt(account.checkTarget, CheckState.PASSED)))
        val snapshot = source.copy(config = checked, book = source.book.copy(
            turns = listOf(pending, turn(1)), stats = Stats(note = "live-status"),
            seen = mapOf("private-ledger-id" to now), admitted = listOf(now)), link = link)
        val data = PortableBackup.export(snapshot)
        assertEquals(owner, data.getString("owner"))
        assertEquals(1, data.getJSONArray("turns").length())
        assertEquals(0, data.getJSONObject("plugins").getJSONArray("scores").length())
        assertEquals(plugins.notes, data.getJSONObject("plugins").getString("notes"))
        val rows = data.getJSONArray("facts")
        assertEquals(setOf("queued-fact", "published-fact", "restored-fact"),
            List(rows.length()) { rows.getJSONObject(it).getString("text") }.toSet())
        val raw = data.toString()
        for (privateValue in listOf(account.appId, account.secret, account.checkTarget, model.key,
                "fixture-endpoint.invalid", peer.ip, peer.token, peer.certificate, pending.text, pending.key,
                "live-status", "source-user", "source-board", "private-ledger-id", "desktop-only-text",
                "archived-fact", "declined-fact", skipped.key, queued.key)) {
            assertFalse("Unexpected private fixture in cleartext payload", raw.contains(privateValue))
        }
        for (field in listOf("checks", "appId", "secret", "key", "base", "computer", "changes", "admitted", "seen"))
            assertFalse(field, data.has(field))
    }

    @Test fun sameAccountUsesLocalCredentialsScoresAndCountersWithImportedModelAndPlugins() {
        val data = PortableBackup.export(source)
            .put("secret", "ignored").put("key", "ignored").put("base", "ignored")
        val restored = PortableBackup.restore(data, target)
        assertEquals(target.config.account, restored.config.account)
        assertEquals(target.config.model.key, restored.config.model.key)
        assertEquals(target.config.model.base, restored.config.model.base)
        assertEquals(model.id, restored.config.model.id)
        assertEquals(model.prompt, restored.config.model.prompt)
        assertEquals(model.persona, restored.config.model.persona)
        assertEquals(config.rules, restored.config.rules)
        assertEquals(plugins.copy(scores = target.plugins.scores), restored.plugins)
        assertEquals(target.book.copy(turns = source.book.turns), restored.book)
        assertNull(restored.link)
        assertEquals(restored, PortableBackup.restore(data, restored))
    }

    @Test fun refusesWrongOwnerProviderEndpointAndMismatchedPluginAccount() {
        val data = PortableBackup.export(source)
        val other = target.copy(config = target.config.copy(account = account.copy(appId = "666555444")))
        val provider = target.copy(config = target.config.copy(model = Model(key = "fixture-other")))
        val endpoint = target.copy(config = target.config.copy(model = model.copy(base = "https://other.invalid/v1")))
        for (invalid in listOf(other, provider, endpoint)) {
            assertThrows(Problem::class.java) { PortableBackup.restore(data, invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackup.export(source.copy(book = source.book.copy(account = fingerprint("other"))))
        }
        data.getJSONObject("plugins").put("account", fingerprint("other"))
        assertThrows(IllegalArgumentException::class.java) { PortableBackup.restore(data, target) }
    }

    @Test fun mergeKeepsLocalCopyOfDuplicatesSortsNewestFirstAndCapsTheResult() {
        val imported = (0 until 120).map(::turn)
        val data = PortableBackup.export(source.copy(book = source.book.copy(turns = imported)))
        val local = listOf(turn(121), turn(88).copy(answer = "本机较新的答复"), turn(120))
        val before = target.copy(book = target.book.copy(turns = local))
        val restored = PortableBackup.restore(data, before)
        assertEquals(120, restored.book.turns.size)
        assertEquals((121 downTo 2).map { turn(it).key }, restored.book.turns.map { it.key })
        assertEquals(local[1], restored.book.turns.single { it.key == turn(88).key })
        assertEquals(local, before.book.turns)
    }

    @Test fun factsRequireMatchingPairingMergeByRoomAndNeverCreateNewUploads() {
        val common = fact("喜欢滑雪")
        val direct = fact("喜欢滑雪", room = thread)
        val staged = fact("正在排队")
        val extra = fact("仅从备份恢复")
        val sourceLink = SyncBook(peer, facts = listOf(common, direct, staged, extra))
        val data = PortableBackup.export(source.copy(link = sourceLink))
        assertThrows(Problem::class.java) { PortableBackup.restore(data, target) }
        val mismatch = SyncBook(peer.copy(profile = fingerprint("another-profile")))
        assertThrows(Problem::class.java) { PortableBackup.restore(data, target.copy(link = mismatch)) }
        assertThrows(Problem::class.java) { PortableBackup.export(source.copy(link = mismatch)) }
        val localFact = fact(common.text, now + 7)
        val pending = FactChange(fingerprint("local-change"), staged, false)
        val old = fact("本机原有记录")
        val localPeer = peer.copy(token = fingerprint("local-token"), ip = "192.168.10.88", automatic = false)
        val before = SyncBook(localPeer, facts = listOf(localFact), changes = listOf(pending), restored = listOf(old))
        val result = PortableBackup.restore(data, target.copy(config = target.config.copy(
            model = model.copy(key = "local-model-key")), link = before))
        val merged = requireNotNull(result.link)
        assertEquals(before.copy(restored = listOf(old, direct, extra)), merged)
        assertEquals(merged, SyncBook.read(merged.encode()))
        assertEquals(result, PortableBackup.restore(data, result))
        assertEquals(listOf(pending), merged.changes)
        assertEquals(localPeer, merged.computer)
    }

    @Test fun disabledHistoryRefusesToEraseEachKindOfExistingData() {
        val empty = source.copy(plugins = PluginState(owner), book = Book(owner))
        val data = PortableBackup.export(empty.copy(config = config.copy(rules = Rules(history = false, context = false))))
        val remote = SyncBook(peer, turns = listOf(turn(2).copy(fromDesktop = true)))
        val variants = listOf(
            empty.copy(book = source.book),
            empty.copy(link = remote),
            empty.copy(plugins = PluginState(owner, scores = plugins.scores)),
            empty.copy(plugins = PluginState(owner, bindings = plugins.bindings)))
        for (current in variants) {
            assertThrows(Problem::class.java) { PortableBackup.restore(data, current) }
        }
        assertFalse(PortableBackup.restore(data, empty).config.rules.history)
    }

    @Test fun aFullExportCanBeRestoredOntoAFreshPairingAndReadAfterRestart() {
        val all = List(2128) { fact("记录 $it") }
        val original = SyncBook(peer, facts = all.take(1000),
            changes = all.subList(1000, 1064).map { FactChange(fingerprint(it.id), it, false) },
            restored = all.drop(1064))
        val data = PortableBackup.export(source.copy(link = original))
        assertEquals(2128, data.getJSONArray("facts").length())
        val fresh = source.copy(link = SyncBook(peer.copy(token = fingerprint("different-peer"))))
        val result = requireNotNull(PortableBackup.restore(data, fresh).link)
        assertTrue(result.changes.isEmpty())
        assertEquals(all.toSet(), SyncBook.read(result.encode()).restored.toSet())
        val overLimit = result.copy(facts = listOf(fact("额外记录")))
        assertThrows(Problem::class.java) { PortableBackup.export(fresh.copy(link = overLimit)) }
        assertThrows(Problem::class.java) {
            PortableBackup.restore(data, fresh.copy(link = result.copy(restored = listOf(fact("额外记录")))))
        }
    }

    @Test fun backgroundBackupDeliversOnceToTheNextVisibleReceiverAfterRedraw() {
        val tasks = mutableListOf<Runnable>()
        val events = mutableListOf<Runnable>()
        val received = mutableListOf<BackupResult>()
        val task = BackupTask({ tasks.add(it) }, { events.add(it) })
        val pass = "test-only-fixture".toCharArray()
        task.attach { fail("Old receiver must not be notified") }
        assertTrue(task.start(target, false, pass) { source })
        val duplicate = "duplicate-fixture".toCharArray()
        assertFalse(task.start(target, false, duplicate) { error("Cannot run twice") })
        assertTrue(duplicate.all { it == '\u0000' })
        task.detach()
        tasks.single().run()
        assertTrue(pass.all { it == '\u0000' })
        events.single().run()
        assertTrue(task.busy)
        task.attach { received.add(it) }
        task.attach { received.add(it) }
        assertFalse(task.busy)
        assertEquals(source, received.single().next)
        assertEquals(target, received.single().before)
        assertNull(received.single().error)
    }

    @Test fun taskFailureWipesPasswordsAndDoesNotForwardExceptionDetails() {
        val task = BackupTask({ it.run() }, { it.run() })
        val results = mutableListOf<BackupResult>()
        task.attach { results.add(it) }
        val pass = "test-only-fixture".toCharArray()
        assertTrue(task.start(target, false, pass) { error("private-storage-info") })
        assertTrue(pass.all { it == '\u0000' })
        assertFalse(requireNotNull(results.single().error).contains("private-storage-info"))
        assertFalse(task.busy)
        val rejected = BackupTask({ throw java.util.concurrent.RejectedExecutionException() }, { it.run() })
        val second = "another-fixture".toCharArray()
        assertFalse(rejected.start(target, true, second) { null })
        assertTrue(second.all { it == '\u0000' })
        assertFalse(rejected.busy)
    }

    @Test fun refusesInvalidRecordsBeforeReplacingCurrentState() {
        val saved = target.copy(book = target.book.copy(turns = listOf(turn(75))))
        val historyOff = source.copy(config = config.copy(rules = Rules(history = false, context = false)),
            plugins = PluginState(owner), book = Book(owner))
        assertThrows(Problem::class.java) { PortableBackup.restore(PortableBackup.export(historyOff), saved) }
        fun invalid(change: (JSONObject) -> Unit) {
            val input = PortableBackup.export(source)
            change(input)
            assertThrows(IllegalArgumentException::class.java) { PortableBackup.restore(input, target) }
        }
        invalid { it.put("version", 42) }
        invalid { it.getJSONArray("turns").getJSONObject(0).put("stage", Stage.PENDING.name) }
        invalid { it.getJSONArray("turns").getJSONObject(0).put("thread", "not-a-thread") }
        invalid { it.getJSONArray("turns").getJSONObject(0).put("text", "x".repeat(1801)) }
        invalid { it.getJSONArray("turns").getJSONObject(0).put("at", Long.MAX_VALUE) }
        invalid { it.put("turns", JSONArray(List(121) { i -> turn(i).encode() })) }
        invalid { it.getJSONObject("plugins").put("bindings", JSONArray()) }
        invalid { it.getJSONObject("plugins").put("notes", "") }
        assertEquals(listOf(turn(75)), saved.book.turns)
    }
}
