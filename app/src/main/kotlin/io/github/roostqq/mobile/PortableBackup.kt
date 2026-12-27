package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal data class LocalSnapshot(val config: Config, val book: Book, val plugins: PluginState, val link: SyncBook?) {
    override fun toString() = "LocalSnapshot(***)"
}

internal const val MAX_PORTABLE_FACTS = 2128

internal object PortableBackup {
    private val magic = "ROOST-ANDROID-1\n".toByteArray()
    private const val LIMIT = 8_000_000
    private fun key(pass: CharArray, salt: ByteArray): SecretKeySpec {
        require(pass.size in 10..128)
        val spec = PBEKeySpec(pass, salt, 600_000, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return try { SecretKeySpec(bytes, "AES") } finally { bytes.fill(0) }
        } finally { spec.clearPassword() }
    }
    fun read(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            require(n > 0 && out.size() + n <= LIMIT)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
    fun seal(data: JSONObject, pass: CharArray): ByteArray {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val plain = data.toString().toByteArray()
        try {
            require(plain.size + magic.size + 45 <= LIMIT)
            return magic + salt + CipherBox.seal(key(pass, salt), "portable-1", plain)
        } finally { plain.fill(0) }
    }
    fun open(data: ByteArray, pass: CharArray): JSONObject {
        require(data.size in (magic.size + 45)..LIMIT && data.copyOf(magic.size).contentEquals(magic))
        val offset = magic.size + 16
        val plain = CipherBox.open(key(pass, data.copyOfRange(magic.size, offset)), "portable-1",
            data.copyOfRange(offset, data.size))
        return try { JSONObject(plain.toString(Charsets.UTF_8)) } finally { plain.fill(0) }
    }

    // Use an allowlist. Neither the connection details nor the live outbox are portable.
    fun export(current: LocalSnapshot): JSONObject {
        val (config, book, plugins, link) = current
        val owner = fingerprint("bot", config.account.appId)
        require(book.account == owner && plugins.account == owner)
        if (link != null && !link.computer.matches(config)) throw Problem("请先切回配对时的人格，再备份。")
        val model = config.model
        val rules = config.rules
        val facts = link?.visibleFacts(forModel = true).orEmpty()
        if (facts.size > MAX_PORTABLE_FACTS) throw Problem("可见事实超过 $MAX_PORTABLE_FACTS 条，请整理记忆后再导出。")
        return JSONObject().put("version", 1).put("owner", owner).put("created", System.currentTimeMillis())
            .put("provider", model.provider.name).put("endpoint", fingerprint("endpoint", model.base))
            .put("id", model.id).put("prompt", model.prompt).put("fixed", model.fixed).put("persona", model.persona?.encode())
            .put("private", rules.privateChat).put("group", rules.groupAt).put("history", rules.history)
            .put("context", rules.context).put("limit", rules.perMinute)
            .put("plugins", plugins.copy(scores = emptyMap()).encode())
            .put("turns", JSONArray(book.turns.filter { it.stage != Stage.PENDING }.map { it.encode() }))
            .put("facts", JSONArray(facts.map { it.encode() }))
    }

    fun restore(o: JSONObject, current: LocalSnapshot): LocalSnapshot {
        require(o.getInt("version") == 1)
        val (config, book, plugins, link) = current
        val owner = fingerprint("bot", config.account.appId)
        if (o.getString("owner") != owner) throw Problem("备份属于另一个机器人，请先配置相同的 AppID。")
        require(book.account == owner && plugins.account == owner)
        val local = config.model
        if (o.getString("provider") != local.provider.name ||
            o.getString("endpoint") != fingerprint("endpoint", local.base))
            throw Problem("请先在本机配置与备份一致的模型供应商和接口地址。")
        val model = local.copy(id = o.getString("id"), prompt = o.getString("prompt"),
            fixed = o.getString("fixed"), persona = o.optJSONObject("persona")?.let(Persona::decode))
        val rules = Rules(o.getBoolean("private"), o.getBoolean("group"), o.getBoolean("history"),
            o.getBoolean("context"), o.getInt("limit"))
        val next = Config(config.account, model.clean(), rules)
        next.validate()
        if (!rules.history && (book.turns.isNotEmpty() || !link?.turns.isNullOrEmpty() ||
                plugins.scores.isNotEmpty() || plugins.bindings.isNotEmpty()))
            throw Problem("备份未开启历史记录，恢复会清空本机或同步会话、战绩和专属人设绑定。请先保存所需数据并手动清空会话。")
        val ext = PluginState.decode(o.getJSONObject("plugins")).copy(scores = plugins.scores)
        require(ext.account == owner && ext.bindings.keys.all(linkId::matches))
        require(Plugin.SCOPE !in ext.enabled || ext.bindings.isNotEmpty())
        require(Plugin.KNOWLEDGE !in ext.enabled || ext.notes.isNotBlank())
        val turns = o.getJSONArray("turns")
        require(turns.length() <= 120)
        val history = List(turns.length()) { Turn.read(turns.getJSONObject(it)).also { t ->
            require(linkId.matches(t.thread) && linkId.matches(t.key) && t.stage != Stage.PENDING &&
                t.at in 0..(System.currentTimeMillis() + 120000) && t.text.length <= 1800 && t.answer.length <= 20000 &&
                t.hint.length <= 2048 && t.contextKey.length <= 128 && (t.room.isEmpty() || linkId.matches(t.room)))
        } }
        val combined = (book.turns + history).distinctBy { it.key }.sortedByDescending { it.at }.take(120)
        val facts = o.getJSONArray("facts")
        require(facts.length() <= MAX_PORTABLE_FACTS)
        if (facts.length() > 0 && link == null) throw Problem("这份备份含联动记忆，请先配对电脑并选择备份时的人格。")
        if (link != null && !link.computer.matches(next)) throw Problem("备份人格与当前配对不一致，请先对齐人格。")
        val merged = link?.let {
            val existing = (it.facts + it.changes.map { row -> row.fact }).mapTo(mutableSetOf()) { row -> row.room to row.text }
            val localFacts = (it.restored + List(facts.length()) { index -> Fact.parse(facts.getJSONObject(index)) })
                .filter { row -> existing.add(row.room to row.text) }
            if (localFacts.size > MAX_PORTABLE_FACTS) throw Problem("合并后本机恢复的事实超过 $MAX_PORTABLE_FACTS 条，未写入。")
            it.copy(restored = localFacts)
        }
        return LocalSnapshot(next, book.copy(turns = if (rules.history) combined else emptyList()), ext, merged)
    }
}
