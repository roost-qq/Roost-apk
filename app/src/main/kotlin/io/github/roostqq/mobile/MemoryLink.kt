package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

internal val linkId = Regex("[A-Za-z0-9_-]{43}")
private const val RECENT_MS = 30 * 60_000L
internal fun newLinkId(): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

internal data class Computer(
    val ip: String, val port: Int, val certificate: String, val token: String,
    val account: String, val profile: String, val automatic: Boolean = true,
    val personaMode: String = "off", val personaBase: String = "",
) {
    val syncPersona get() = personaMode != "off"
    init {
        require(personaMode in listOf("off", "pc", "phone", "auto"))
        require(personaBase.isEmpty() || linkId.matches(personaBase))
        require(personaMode != "auto" || personaBase.isNotEmpty())
    }
    override fun toString() = "Computer(***)"
    fun encode() = JSONObject().put("ip", ip).put("port", port).put("cert", certificate)
        .put("token", token).put("bot", account).put("profile", profile).put("auto", automatic)
        .put("personaMode", personaMode).put("personaBase", personaBase)
    fun matches(config: Config) = account == fingerprint("bot", config.account.appId) && profile == config.model.contextKey
    fun envelope(op: String) = JSONObject().put("v", 1).put("op", op).put("bot", account).put("token", token)

    companion object {
        fun read(o: JSONObject) = Computer(o.getString("ip"), o.getInt("port"), o.getString("cert"),
            o.getString("token"), o.getString("bot"), o.getString("profile"), o.getBoolean("auto"),
            o.optString("personaMode", "off"), o.optString("personaBase", "")).also {
            require(lanAddress(it.ip) && it.port in 1025..65535 && linkId.matches(it.token) &&
                linkId.matches(it.certificate) && linkId.matches(it.account))
        }
    }
}

internal data class Fact(val id: String, val room: String, val scene: String, val text: String, val at: Long) {
    override fun toString() = "Fact($scene)"
    fun encode() = JSONObject().put("id", id).put("room", room).put("scene", scene).put("text", text).put("at", at)
    fun title() = when (scene) {
        "ALL" -> "通用"
        "DIRECT" -> "私聊 · " + room.take(5).uppercase(java.util.Locale.ROOT)
        else -> "群共享 · " + room.take(5).uppercase(java.util.Locale.ROOT)
    }
    companion object {
        fun parse(o: JSONObject): Fact {
            val f = Fact(o.getString("id"), o.getString("room"), o.getString("scene"), o.getString("text"), o.getLong("at"))
            require(validRoom(f.scene, f.room) && f.text.isNotBlank() && f.text.length <= 200 && f.at >= 0 &&
                f.id == fingerprint("linked-fact", f.room, f.text, f.at.toString()))
            return f
        }
    }
}

private fun validRoom(scene: String, room: String): Boolean =
    if (scene == "ALL") room == "all" else scene in listOf("DIRECT", "MENTION") && linkId.matches(room)

internal data class FactChange(val key: String, val fact: Fact, val archive: Boolean) {
    override fun toString() = "FactChange(archive=$archive)"
    fun wire(): JSONObject = JSONObject().put("key", key).put("room", fact.room).put("scene", fact.scene)
        .put("action", if (archive) "archive" else "add").apply {
            if (archive) put("id", fact.id) else put("text", fact.text)
        }
    fun encode() = JSONObject().put("key", key).put("fact", fact.encode()).put("archive", archive)

    companion object {
        fun parse(o: JSONObject) = FactChange(o.getString("key"), Fact.parse(o.getJSONObject("fact")), o.getBoolean("archive"))
            .also { require(linkId.matches(it.key)) }
    }
}

private fun <T> JSONArray.rows(limit: Int, parse: (JSONObject) -> T): List<T> {
    require(length() <= limit)
    return List(length()) { parse(getJSONObject(it)) }
}

internal data class SyncBook(
    val computer: Computer,
    val facts: List<Fact> = emptyList(),
    val changes: List<FactChange> = emptyList(),
    val turns: List<Turn> = emptyList(),
    val last: Long = 0,
    val since: Long = 0,
    val clipped: Int = 0,
    val declined: Set<String> = emptySet(),
    // Restored facts are local to this pairing and persona. Never enqueue a new upload just from a restore.
    val restored: List<Fact> = emptyList(),
) {
    override fun toString() = "SyncBook(facts=" + facts.size + ", turns=" + turns.size + ")"
    fun visibleFacts(forModel: Boolean = false): List<Fact> {
        val staged = if (forModel) changes.filterNot { it.key in declined } else changes
        val archived = changes.filter { it.archive }.mapTo(mutableSetOf()) { it.fact.id }
        return (staged.filterNot { it.archive }.map { it.fact } + facts + restored).filterNot { it.id in archived }
            .distinctBy { it.room to it.text }
    }

    fun encode() = JSONObject().put("v", 1).put("computer", computer.encode()).put("last", last)
        .put("since", since).put("clipped", clipped).put("declined", JSONArray(declined.toList()))
        .put("facts", JSONArray(facts.map { it.encode() })).put("changes", JSONArray(changes.map { it.encode() }))
        .put("turns", JSONArray(turns.map { it.encode() }))
        .put("restored", JSONArray(restored.map { it.encode() }))

    companion object {
        fun read(o: JSONObject): SyncBook {
            require(o.getInt("v") == 1)
            val computer = Computer.read(o.getJSONObject("computer"))
            val refused = o.getJSONArray("declined")
            return SyncBook(computer, o.getJSONArray("facts").rows(1000, Fact::parse),
                o.getJSONArray("changes").rows(64, FactChange::parse),
                o.getJSONArray("turns").rows(60) { Turn.read(it).copy(fromDesktop = true) },
                o.getLong("last"), o.getLong("since"), o.getInt("clipped"),
                List(refused.length()) { refused.getString(it) }.toSet(),
                o.optJSONArray("restored")?.rows(MAX_PORTABLE_FACTS, Fact::parse).orEmpty())
        }
    }
}

internal interface SyncStorage {
    fun readLink(): SyncBook?
    fun writeLink(value: SyncBook?)
}

private fun parseRemote(o: JSONObject, profile: String, now: Long): Turn {
    val scene = Scene.valueOf(o.getString("scene"))
    val room = o.getString("room")
    val thread = o.getString("thread")
    val id = o.getString("id")
    val at = o.getLong("at")
    val text = o.getString("user")
    val answer = o.getString("answer")
    require(linkId.matches(id) && linkId.matches(room) && linkId.matches(thread) &&
        (scene == Scene.DIRECT) == (thread == room) && at in 1..now + 120_000 &&
        text.isNotBlank() && text.length <= 900 && answer.isNotBlank() && answer.length <= 900)
    return Turn(id, thread, scene, at, text, Stage.SENT, answer, contextKey = profile, room = room, fromDesktop = true)
}

internal fun Turn.factRoom() = if (scene == Scene.DIRECT) thread else room

// Match the peer's wire constraints. One non-text QQ message must not stall the entire outbox.
private fun String.portableText(): String? {
    val value = limit(900)
    if (value.isBlank() || value.any { it.code in 0..8 || it.code == 11 || it.code in 14..31 || it.code == 127 }) return null
    return value.takeIf { it.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == it }
}

/** Imported data remains outside the QQ receipt ledger. A sync cannot trigger a send or change today's counters. */
internal class LinkedMemory(private val storage: SyncStorage, private val now: () -> Long = System::currentTimeMillis) {
    @Volatile var state: SyncBook? = null
        private set

    private fun save(next: SyncBook?) {
        storage.writeLink(next)
        state = next
    }

    @Synchronized fun open(config: Config?) {
        state = null
        val stored = storage.readLink() ?: return
        if (config == null || stored.computer.account != fingerprint("bot", config.account.appId)) {
            save(null)
            return
        }
        state = stored
        val recent = if (config.rules.history) stored.turns.filter { it.at >= now() - RECENT_MS } else emptyList()
        if (stored.turns.size != recent.size) save(stored.copy(turns = recent,
            since = if (config.rules.history) stored.since else now()))
    }

    @Synchronized fun pair(peer: Computer) {
        require(state == null)
        save(SyncBook(peer))
    }
    @Synchronized fun unpair() = save(null)
    @Synchronized fun relocate(expected: Computer, ip: String, port: Int) {
        val old = state ?: error("unpaired")
        check(old.computer == expected && lanAddress(ip) && port in 1025..65535)
        save(old.copy(computer = expected.copy(ip = ip, port = port)))
    }
    @Synchronized fun forget() { state = null }
    @Synchronized fun automatic(enabled: Boolean) {
        val old = state ?: return
        save(old.copy(computer = old.computer.copy(automatic = enabled)))
    }
    @Synchronized fun persona(source: String) {
        val old = state ?: throw Problem("请先配对电脑。")
        require(source in listOf("pc", "phone", "off"))
        save(old.copy(computer = old.computer.copy(personaMode = source,
            personaBase = if (source == "off") "" else old.computer.personaBase)))
    }

    @Synchronized fun alignPersona(before: SyncBook, result: PersonaResult,
        apply: () -> Unit): SyncBook {
        require(!result.flush)
        val old = state ?: error("unpaired")
        check(old === before)
        val peer = old.computer
        require(peer.account == fingerprint("bot", result.next.account.appId))
        if (result.off) {
            persona("off")
            return state!!
        }
        val next = peer.copy(profile = result.next.model.contextKey, personaMode = "auto", personaBase = result.head)
        val switched = peer.profile != next.profile || (peer.personaBase.isNotEmpty() && peer.personaBase != result.head)
        if (switched && old.changes.isNotEmpty()) throw Problem("旧人设还有未同步的记忆，请先切回原人设。", true)
        if (peer == next) return old
        // A failed local write must never re-label old memories as belonging to the new persona.
        apply()
        val updated = if (switched) SyncBook(next, since = maxOf(old.since, now())) else old.copy(computer = next)
        save(updated)
        return updated
    }
    @Synchronized fun clearTurns() {
        val old = state ?: return
        save(old.copy(turns = emptyList(), since = now()))
    }
    @Synchronized fun add(room: String, scene: String, value: String) {
        val old = state ?: throw Problem("请先配对电脑。")
        val text = value.trim()
        if (!validRoom(scene, room) || text.isEmpty() || text.length > 200 || text.any { it.isISOControl() })
            throw Problem("请用一行文字记录事实，最多 200 字。")
        if (old.visibleFacts().any { it.room == room && it.text == text }) throw Problem("这条事实已经在记忆里。")
        if (old.changes.size >= 64) throw Problem("待同步的更改已满，请先同步。")
        val at = now()
        val fact = Fact(fingerprint("linked-fact", room, text, at.toString()), room, scene, text, at)
        save(old.copy(changes = listOf(FactChange(newLinkId(), fact, false)) + old.changes))
    }
    @Synchronized fun archive(fact: Fact) {
        val old = state ?: return
        if (old.changes.any { it.fact.id == fact.id }) throw Problem("请等此条同步完成。")
        if (fact in old.restored && old.facts.none { it.id == fact.id }) {
            save(old.copy(restored = old.restored - fact))
            return
        }
        if (old.changes.size >= 64) throw Problem("待同步的更改已满，请先同步。")
        if (old.facts.none { it.id == fact.id }) throw Problem("记忆已变化，请刷新后重试。")
        save(old.copy(changes = old.changes + FactChange(newLinkId(), fact, true)))
    }
    @Synchronized fun discardDeclined() {
        val old = state ?: return
        save(old.copy(changes = old.changes.filterNot { it.key in old.declined }, declined = emptySet()))
    }

    fun remote(config: Config): List<Turn> {
        val current = state ?: return emptyList()
        if (!config.rules.history || !current.computer.matches(config)) return emptyList()
        return current.turns.filter { it.at > current.since && it.at >= now() - RECENT_MS }
    }

    fun factsFor(config: Config, turn: Turn): List<String> {
        val old = state ?: return emptyList()
        if (!old.computer.matches(config) || turn.contextKey != config.model.contextKey ||
            !config.rules.context || !config.rules.history) return emptyList()
        val facts = old.visibleFacts(forModel = true)
        val local = facts.filter { it.room == turn.factRoom() && it.scene == turn.scene.name }
        val common = facts.filter { it.room == "all" }
        return (local.take(5) + common.take(4)).map { it.text }
    }

    fun request(before: SyncBook, config: Config, book: Book): JSONObject {
        val at = now()
        require(before.computer.matches(config) && before.computer.account == book.account)
        val counts = mutableMapOf<String, Int>()
        val turns = JSONArray()
        if (config.rules.history) for (turn in book.turns) {
            if (turn.fromDesktop || turn.stage != Stage.SENT || turn.contextKey != config.model.contextKey ||
                turn.at < at - RECENT_MS || turn.at > at + 120000 || turn.at <= before.since || turn.text.isBlank() || turn.answer.isBlank() ||
                !linkId.matches(turn.key) || !linkId.matches(turn.thread) || !linkId.matches(turn.factRoom())) continue
            val user = turn.text.portableText() ?: continue
            val answer = turn.answer.portableText() ?: continue
            val count = counts[turn.thread] ?: 0
            if (count >= 5) continue
            counts[turn.thread] = count + 1
            turns.put(JSONObject().put("scene", turn.scene.name).put("room", turn.factRoom()).put("thread", turn.thread)
                .put("id", turn.key).put("at", turn.at).put("user", user).put("answer", answer))
            if (turns.length() == 60) break
        }
        return before.computer.envelope("sync").put("at", at).put("since", before.since)
            .apply {
                if (before.computer.syncPersona) put("personaHead", before.computer.personaBase)
                else put("personaOff", true)
            }
            .put("history", config.rules.history).put("turns", turns)
            .put("changes", JSONArray(before.changes.map { it.wire() }))
    }

    /** Merge acknowledgements into the current outbox, including edits made while this request was in flight. */
    @Synchronized fun accept(before: SyncBook, config: Config, reply: JSONObject): Boolean {
        val old = state ?: return false
        if (old.computer != before.computer || old.since != before.since || !old.computer.matches(config)) return false
        require(reply.getBoolean("ok"))
        fun keys(name: String): Set<String> {
            val items = reply.getJSONArray(name)
            require(items.length() <= 64)
            return List(items.length()) { items.getString(it) }.toSet()
        }
        val ack = keys("ack")
        val declined = keys("declined")
        require(ack.intersect(declined).isEmpty() && ack + declined == before.changes.map { it.key }.toSet())
        val at = now()
        val facts = reply.getJSONArray("facts").rows(1000, Fact::parse)
        val rows = reply.getJSONArray("turns").rows(60) { parseRemote(it, config.model.contextKey, at) }
        require(facts.distinctBy { it.id }.size == facts.size && rows.distinctBy { it.key }.size == rows.size)
        val turns = if (config.rules.history) rows.filter { it.at > old.since && it.at >= at - RECENT_MS } else emptyList()
        val pending = old.changes.filterNot { it.key in ack }
        val live = facts.mapTo(hashSetOf()) { it.room to it.text }
        save(old.copy(facts = facts, restored = old.restored.filterNot { it.room to it.text in live },
            turns = turns, last = at, changes = pending, clipped = reply.getInt("clipped"),
            declined = declined.intersect(pending.map { it.key }.toSet())))
        return true
    }
}
