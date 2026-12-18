package io.github.roostqq.mobile

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class BundledPersonas(indexText: String, seedText: String) {
    val index = PersonaIndex.decode(indexText)
    val cards: Map<String, Persona>
    init {
        val seed = JSONObject(seedText)
        require(seed.text("repository") == PERSONA_REPO)
        val content = seed.getJSONObject("cards")
        cards = content.keys().asSequence().map { id ->
            Persona.verify(index.byId.getValue(id), content.getString(id))
        }.associateBy { it.entry.sha256 }
    }
}

internal data class PersonaShelf(
    val index: PersonaIndex,
    val offline: Set<String>,
    val source: String,
    val needsRefresh: Boolean,
)

internal class Preview(val persona: Persona, val source: String, val availableOffline: Boolean = true)

/** Only public index and card text are cached here. The active persona is part of the encrypted config. */
internal class PersonaLibrary(
    private val root: File,
    private val now: () -> Long = System::currentTimeMillis,
    bundled: () -> BundledPersonas,
) {
    private val builtins by lazy(bundled)
    private val catalog = File(root, "index.json")
    private val servers = listOf(
        "GitHub" to "https://raw.githubusercontent.com/$PERSONA_REPO/main/",
        "Gitee" to "https://gitee.com/tdcq9594/dsh-roost-personas/raw/main/",
    )
    private val cacheName = Regex("[0-9a-f]{64}\\.md")
    private fun cachedCards() = root.listFiles()?.filter { cacheName.matches(it.name) }.orEmpty()
    private fun available() = builtins.cards.keys + cachedCards().map { it.nameWithoutExtension }

    @Synchronized
    fun local(): PersonaShelf {
        val cached = read(catalog, INDEX_BYTES)?.let { runCatching { PersonaIndex.decode(it) }.getOrNull() }
        val fresh = cached != null && now() - catalog.lastModified() in 0L until 300_000L
        return PersonaShelf(cached ?: builtins.index, available(), if (cached == null) "内置目录" else "本机目录", !fresh)
    }

    fun refresh(calls: Calls): PersonaShelf = fetch(calls, "index.json", INDEX_BYTES) { source, raw ->
        val index = PersonaIndex.decode(raw)
        synchronized(this) {
            val saved = write(catalog, raw)
            PersonaShelf(index, available(), if (saved) "$source 已同步" else "已更新 · 未缓存", false)
        }
    }

    fun preview(calls: Calls, entry: PersonaEntry): Preview {
        builtins.cards[entry.sha256]?.let {
            return Preview(Persona.verify(entry, it.markdown), "内置")
        }
        // Neither the index nor the card can supply a URL or a local path.
        val file = File(root, entry.sha256 + ".md")
        synchronized(this) {
            if (file.exists()) {
                val cached = read(file, PERSONA_BYTES)?.let { runCatching { Persona.verify(entry, it) }.getOrNull() }
                if (cached != null) return Preview(cached, "本机缓存")
                // A damaged or truncated file should not reappear in the offline filter.
                file.delete()
            }
        }
        return fetch(calls, entry.id + ".md", PERSONA_BYTES) { source, raw ->
            val card = Persona.verify(entry, raw)
            val stored = synchronized(this) {
                val ok = write(file, card.markdown)
                if (ok) runCatching { prune(file) }
                ok
            }
            Preview(card, source, stored)
        }
    }

    private fun <T> fetch(calls: Calls, name: String, max: Int, parse: (String, String) -> T): T {
        var invalid: Problem? = null
        for ((source, base) in servers) {
            val url = base.toHttpUrl().newBuilder().addPathSegment(name).build()
            val text = try { calls.publicText(url, max) } catch (_: Exception) { continue }
            try {
                return parse(source, text)
            } catch (e: Problem) {
                invalid = e
            } catch (_: Exception) {
                invalid = Problem("人设库返回的内容无法识别，已保留本机版本。")
            }
        }
        throw invalid ?: Problem("暂时连不上 Roost 人设库，请检查网络或选择离线可用的人设。")
    }

    private fun read(file: File, limit: Int): String? = runCatching {
        if (file.length() in 1L..limit.toLong()) file.readText() else null
    }.getOrNull()

    private fun write(file: File, value: String): Boolean = runCatching {
        if (!root.isDirectory && !root.mkdirs()) return false
        val temp = File.createTempFile("roost-", ".tmp", root)
        try {
            temp.writeText(value)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            true
        } finally {
            temp.delete()
        }
    }.getOrDefault(false)

    private fun prune(keep: File) {
        val cards = cachedCards()
        var bytes = cards.sumOf { it.length() }
        if (bytes <= 8L * 1024 * 1024) return
        for (file in cards.sortedBy { it.lastModified() }) {
            if (file == keep) continue
            val size = file.length()
            if (file.delete()) bytes -= size
            if (bytes <= 8L * 1024 * 1024) break
        }
    }

    @Synchronized
    fun clear() {
        val files = cachedCards() + catalog
        for (file in files) if (file.exists() && !file.delete()) throw Problem("无法清理人设缓存，请稍后重试。")
    }
}
