package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

internal enum class Stage(val label: String) {
    PENDING("正在回复"), SENT("已回复"), REVIEW("平台审核中"), FAILED("未送达"),
    SKIPPED("已跳过"), UNCERTAIN("送达待确认")
}

internal data class Turn(
    val key: String, val thread: String, val scene: Scene, val at: Long,
    val text: String, val stage: Stage = Stage.PENDING, val answer: String = "", val hint: String = "",
    val contextKey: String = "",
    val room: String = "",
    val fromDesktop: Boolean = false,
) {
    override fun toString() = "Turn($scene, $stage)"
    fun encode(): JSONObject = JSONObject().put("key", key).put("thread", thread).put("scene", scene.name)
        .put("at", at).put("text", text).put("stage", stage.name).put("answer", answer).put("hint", hint)
        .put("contextKey", contextKey).put("room", room)

    companion object {
        fun read(o: JSONObject) = Turn(o.getString("key"), o.getString("thread"), Scene.valueOf(o.getString("scene")),
            o.getLong("at"), o.getString("text"), Stage.valueOf(o.getString("stage")), o.getString("answer"),
            o.getString("hint"), o.text("contextKey"), o.text("room"))
    }
}

internal fun dayOf(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

internal data class Stats(
    val day: Long = 0, val incoming: Int = 0, val sent: Int = 0, val issues: Int = 0,
    val lastReceived: Long = 0, val lastSent: Long = 0, val note: String = "", val lastEvent: Long = 0,
) {
    fun today(now: Long = System.currentTimeMillis()) = if (day == dayOf(now)) this
        else copy(day = dayOf(now), incoming = 0, sent = 0, issues = 0)
}

internal data class Book(
    val account: String = "",
    val stats: Stats = Stats(),
    val turns: List<Turn> = emptyList(),
    val seen: Map<String, Long> = emptyMap(),
    val admitted: List<Long> = emptyList(),
) {
    fun encode(): JSONObject = JSONObject().put("v", 1).put("account", account)
        .put("day", stats.day).put("incoming", stats.incoming).put("sent", stats.sent).put("issues", stats.issues)
        .put("lastReceived", stats.lastReceived).put("lastSent", stats.lastSent)
        .put("note", stats.note).put("lastEvent", stats.lastEvent)
        .put("turns", JSONArray().apply { turns.forEach { put(it.encode()) } })
        .put("seen", JSONArray().apply { seen.forEach { (key, at) -> put(JSONArray().put(key).put(at)) } })
        .put("admitted", JSONArray().apply { admitted.forEach { put(it) } })

    companion object {
        fun decode(o: JSONObject): Book {
            require(o.getInt("v") == 1)
            val turns = o.getJSONArray("turns")
            val seen = o.getJSONArray("seen")
            val admitted = o.getJSONArray("admitted")
            return Book(o.getString("account"),
                Stats(o.getLong("day"), o.getInt("incoming"), o.getInt("sent"), o.getInt("issues"),
                    o.getLong("lastReceived"), o.getLong("lastSent"), o.getString("note"), o.getLong("lastEvent")),
                List(turns.length()) { Turn.read(turns.getJSONObject(it)) },
                buildMap {
                    for (i in 0 until seen.length()) {
                        val entry = seen.getJSONArray(i)
                        put(entry.getString(0), entry.getLong(1))
                    }
                },
                List(admitted.length()) { admitted.getLong(it) },
            )
        }
    }
}

internal interface BookStorage {
    fun read(): Book?
    fun write(book: Book)
}

/**
 * A receipt is committed before the first paid or outbound operation. Retrying the same
 * gateway event after a restart must not trigger a second bill or send a second message.
 * Raw OpenIDs and QQ message ids never leave the in-memory event object.
 */
internal class Ledger(
    private val storage: BookStorage,
    private val changed: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Volatile var book = Book()
        private set

    @Synchronized
    fun open(config: Config) {
        val account = fingerprint("bot", config.account.appId)
        val saved = storage.read()
        val loaded = saved?.takeIf { it.account == account } ?: Book(account)
        // Attach the prior prompt to legacy turns once, before the first persona switch.
        val contextKey = config.model.contextKey
        val fixed = if (!config.rules.history) emptyList() else loaded.turns.map { previous ->
            val item = if (previous.contextKey.isEmpty()) previous.copy(contextKey = contextKey) else previous
            if (item.stage != Stage.PENDING) item else item.copy(stage = Stage.UNCERTAIN,
                hint = "上次运行在回复过程中结束。为防重复，未自动重发。")
        }
        val restored = loaded.copy(turns = fixed, stats = loaded.stats.today(now()))
        if (restored != saved) commit(restored) else book = restored
    }

    @Synchronized
    fun clearHistory() {
        // Keep only non-reversible dedupe keys and rate timestamps so a clear cannot cause a replay.
        commit(book.copy(turns = emptyList(), stats = Stats(dayOf(now()))))
    }

    @Synchronized
    fun forget() { book = Book(); changed() }

    @Synchronized
    fun claim(config: Config, msg: Incoming, busy: Boolean): Turn? {
        val time = now()
        val old = book
        if (old.account != fingerprint("bot", config.account.appId)) return null
        val key = msg.dedupeKey(config.account.appId)
        val seen = old.seen.filterValues { it >= time - 86400000L }
        if (key in seen) return null
        val recent = old.admitted.filter { it > time - 60000L && it <= time }
        val reason = when {
            msg.timestamp != null && msg.timestamp < time - REPLY_WINDOW -> "超过 QQ 被动回复时限，未调用模型。"
            busy -> "正在处理的消息太多，已跳过这条消息。"
            recent.size >= config.rules.perMinute -> "已达每分钟回复上限，未调用模型。"
            else -> ""
        }
        val accepted = reason.isEmpty()
        val item = Turn(key, msg.threadKey(config.account.appId), msg.scene, time,
            if (config.rules.history) msg.text.ifEmpty { "（未附文字）" }.limit(1800) else "",
            if (accepted) Stage.PENDING else Stage.SKIPPED, hint = reason, contextKey = config.model.contextKey,
            room = msg.roomKey(config.account.appId))
        val stats = old.stats.today(time)
        val nextStats = stats.copy(incoming = stats.incoming + 1, lastReceived = time, lastEvent = time,
            issues = stats.issues + (if (accepted) 0 else 1), note = reason)
        val keys = LinkedHashMap(seen)
        keys[key] = time
        while (keys.size > 1024) keys.remove(keys.keys.first())
        commit(Book(old.account, nextStats, if (config.rules.history) (listOf(item) + old.turns).take(120) else emptyList(),
            keys, if (accepted) recent + time else recent))
        return item.takeIf { accepted }
    }

    fun context(turn: Turn, extra: List<Turn> = emptyList()): List<Exchange> {
        val oldest = now() - 30L * 60 * 1000
        return (book.turns + extra).asSequence().filter {
            (!it.fromDesktop || it.key != turn.key) && it.thread == turn.thread && it.scene == turn.scene && it.contextKey == turn.contextKey &&
                (!it.fromDesktop || it.factRoom() == turn.factRoom()) &&
                it.stage == Stage.SENT && it.at >= oldest && it.at <= turn.at
        }.distinctBy { it.key }.sortedByDescending { it.at }
            .take(5).map { Exchange(it.text, it.answer) }.toList().reversed()
    }

    @Synchronized
    fun complete(turn: Turn, stage: Stage, reply: String = "", hint: String = "") {
        val time = now()
        val old = book
        if (old.seen[turn.key] != turn.at) return
        val stats = old.stats.today(time)
        val sent = stage == Stage.SENT
        val updated = stats.copy(sent = stats.sent + if (sent) 1 else 0,
            // Admission failures are counted by claim(). A deliberate model skip is not a send error.
            issues = stats.issues + if (stage == Stage.FAILED || stage == Stage.UNCERTAIN) 1 else 0,
            lastSent = if (sent) time else stats.lastSent, lastEvent = time, note = hint)
        val turns = old.turns.map {
            if (it.key != turn.key || it.stage != Stage.PENDING) it
            else it.copy(stage = stage, answer = reply, hint = hint, contextKey = turn.contextKey)
        }
        commit(old.copy(stats = updated, turns = turns))
    }

    @Synchronized
    fun interrupted() {
        val turns = book.turns.map {
            if (it.stage != Stage.PENDING) it else it.copy(stage = Stage.UNCERTAIN, hint = "已停止运行，请在 QQ 中确认是否送达。")
        }
        if (turns != book.turns) commit(book.copy(turns = turns))
    }

    private fun commit(next: Book) {
        storage.write(next)
        book = next
        changed()
    }

    companion object { const val REPLY_WINDOW = 265000L }
}
