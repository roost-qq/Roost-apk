package io.github.roostqq.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RestoreJournalTest {
    private val config = Config(Account("6000001", "bot-fixture"), Model(key = "model-fixture"))
    private val owner = fingerprint("bot", config.account.appId)
    private val before = LocalSnapshot(config, Book(owner), PluginState(owner, notes = "previous"), null)
    private val after = LocalSnapshot(config.copy(rules = Rules(perMinute = 9)),
        Book(owner, stats = Stats(incoming = 7, sent = 6)), PluginState(owner, notes = "updated"),
        SyncBook(Computer("192.168.42.10", 33001, fingerprint("cert"), fingerprint("token"), owner, config.model.contextKey)))

    // An abrupt interruption cannot be caught by the normal Exception rollback path.
    private class PowerLoss : Error()

    private class Files(initial: LocalSnapshot) {
        private val stored = mutableMapOf(
            "settings" to initial.config.encode().toString(),
            "ledger" to initial.book.encode().toString(),
            "plugins" to initial.plugins.encode().toString()
        ).apply { initial.link?.let { put("computer", it.encode().toString()) } }
        private var durable = stored.toMap()
        var barrier = 0
        var interruptAfterSync = 0
        var onWrite: (String, JSONObject?) -> Boolean = { _, _ -> true }

        fun read(name: String) = stored[name]?.let { JSONObject(it) }
        fun current() = LocalSnapshot(Config.decode(checkNotNull(read("settings"))),
            Book.decode(checkNotNull(read("ledger"))), PluginState.decode(checkNotNull(read("plugins"))),
            read("computer")?.let(SyncBook::read))

        fun journal() = RestoreJournal(::read, { name, data ->
            if (onWrite(name, data)) {
                if (data == null) stored.remove(name) else stored[name] = data.toString()
            }
        }) {
            durable = stored.toMap()
            if (++barrier == interruptAfterSync) throw PowerLoss()
        }

        fun restart() {
            stored.clear()
            stored.putAll(durable)
            interruptAfterSync = 0
            onWrite = { _, _ -> true }
            journal().recover()
        }
    }

    @Test fun verifiesEverySlotAndOnlyThenClearsTheRollbackMarker() {
        val files = Files(before)
        files.journal().restore(after)
        assertEquals(after, files.current())
        assertNull(files.read("restore"))
        files.restart()
        assertEquals(after, files.current())
        files.journal().restore(before)
        files.restart()
        assertEquals(before, files.current())
        assertNull(files.read("computer"))
    }

    @Test fun silentlyDroppedWritesCannotCommitAStaleOrPartialSnapshot() {
        for (missed in listOf("before-settings", "before-ledger", "before-plugins", "restore",
                "settings", "ledger", "plugins", "computer")) {
            val files = Files(before)
            var ignored = false
            files.onWrite = { name, data ->
                if (!ignored && name == missed && data != null) { ignored = true; false } else true
            }
            assertThrows(IllegalStateException::class.java) { files.journal().restore(after) }
            assertTrue(missed, ignored)
            files.restart()
            assertEquals(missed, before, files.current())
            assertNull(files.read("restore"))
        }
    }

    @Test fun aFailedDeleteDoesNotKeepAnObsoletePairingOnSuccessfulRestore() {
        val files = Files(after)
        files.onWrite = { name, data -> name != "computer" || data != null }
        assertThrows(IllegalStateException::class.java) { files.journal().restore(before) }
        files.restart()
        assertEquals(after, files.current())
    }

    @Test fun interruptionAtEveryDirectorySyncLeavesOnlyACompleteOldOrNewSnapshot() {
        // Phase 1 stages originals, 2 publishes the marker, 3 flushes new data.
        // Only phase 4, the durable removal of the marker, commits the new data.
        for (phase in 1..4) {
            val files = Files(before)
            files.interruptAfterSync = phase
            assertThrows(PowerLoss::class.java) { files.journal().restore(after) }
            files.restart()
            val expected = if (phase == 4) after else before
            assertEquals("phase $phase", expected, files.current())
            assertNull(files.read("restore"))
            files.restart()
            assertEquals(expected, files.current())
        }
    }

    @Test fun interruptedRollbackKeepsTheOriginalsAvailableForAnotherRecovery() {
        val files = Files(before)
        files.interruptAfterSync = 3
        assertThrows(PowerLoss::class.java) { files.journal().restore(after) }
        files.onWrite = { name, _ -> name != "ledger" }
        assertThrows(IllegalStateException::class.java) { files.journal().recover() }
        assertNotNull(files.read("restore"))
        assertNotNull(files.read("before-ledger"))
        files.restart()
        assertEquals(before, files.current())
        assertNull(files.read("restore"))
    }
}
