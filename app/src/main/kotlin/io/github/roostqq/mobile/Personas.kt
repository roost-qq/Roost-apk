package io.github.roostqq.mobile

import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject

internal const val PERSONA_REPO = "roost-qq/dsh-roost-personas"
internal const val PERSONA_CHARS = 20_000
internal const val PERSONA_BYTES = 64 * 1024
internal const val INDEX_BYTES = 2 * 1024 * 1024

private val personaId = Regex("[A-Za-z0-9_-]{1,40}")
private val personaHash = Regex("[0-9a-f]{64}")
private val unsafeText = Regex("[\\p{Cc}\\u202a-\\u202e\\u2066-\\u2069]")

private fun cleanLabel(s: String, max: Int): String = s.trim().also {
    require(it.length in 1..max && !unsafeText.containsMatchIn(it))
}

internal data class PersonaEntry(
    val id: String,
    val label: String,
    val tags: List<String>,
    val chars: Int,
    val sha256: String,
    val summary: String = "",
) {
    init {
        require(personaId.matches(id) && personaHash.matches(sha256))
        require(chars in 1..PERSONA_CHARS && label == cleanLabel(label, 64))
        require(tags.size <= 12 && tags.all { it == cleanLabel(it, 24) })
        if (summary.isNotEmpty()) require(summary == cleanLabel(summary, 160))
    }
    private val keywords = (listOf(label, id, summary) + tags).joinToString(" ").lowercase()
    fun matches(words: List<String>) = words.all { it in keywords }

    fun encode(): JSONObject = JSONObject().put("id", id).put("file", "$id.md")
        .put("label", label).put("tags", JSONArray(tags)).put("summary", summary)
        .put("chars", chars).put("sha256", sha256)

    companion object {
        fun read(obj: JSONObject): PersonaEntry {
            val id = obj.getString("id")
            require(obj.getString("file") == "$id.md")
            val names = obj.optJSONArray("tags") ?: JSONArray()
            require(names.length() <= 12)
            return PersonaEntry(id, obj.text("label").ifEmpty { obj.text("name") },
                List(names.length()) { cleanLabel(names.get(it) as String, 24) },
                obj.getInt("chars"), obj.getString("sha256").lowercase(), obj.text("summary"))
        }
    }
}

internal class PersonaIndex private constructor(val entries: List<PersonaEntry>) {
    val byId = entries.associateBy { it.id }

    fun search(query: String, available: Set<String>? = null): List<PersonaEntry> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return entries.filter { (available == null || it.sha256 in available) && it.matches(words) }
            .sortedBy { if (words.size == 1 && it.label.lowercase() == words[0]) 0 else 1 }
    }

    companion object {
        fun decode(text: String): PersonaIndex {
            require(text.length <= INDEX_BYTES)
            val data = JSONObject(text.removePrefix("\uFEFF"))
            require(data.getInt("schema") == 3 && data.getString("repo") == PERSONA_REPO &&
                data.getString("branch") == "main")
            val list = data.getJSONArray("personas")
            require(list.length() in 1..2500)
            val entries = List(list.length()) { PersonaEntry.read(list.getJSONObject(it)) }
            require(entries.distinctBy { it.id.lowercase() }.size == entries.size)
            // Keep Roost's short, named presets together before the imported cards.
            return PersonaIndex(entries.sortedBy { if (it.id.startsWith("persona-")) 1 else 0 })
        }
    }
}

/** The approved revision lives in encrypted settings, independent of catalog refreshes and cache eviction. */
@ConsistentCopyVisibility
internal data class Persona private constructor(val entry: PersonaEntry, val markdown: String) {
    val parts: PersonaParts = PersonaParts.parse(markdown)
    override fun toString() = "Persona(" + entry.id + ")"
    fun encode(): JSONObject = entry.encode().put("markdown", markdown)

    companion object {
        fun decode(data: JSONObject) = verify(PersonaEntry.read(data), data.getString("markdown"))

        fun verify(entry: PersonaEntry, text: String): Persona {
            // The upstream build script hashes UTF-8 with CRLF normalized to LF, including the final newline.
            val normalized = text.replace("\r\n", "\n")
            val bytes = normalized.encodeUtf8()
            if (bytes.size > PERSONA_BYTES || normalized.length != entry.chars ||
                '\u0000' in normalized || bytes.sha256().hex() != entry.sha256) {
                throw Problem("人设内容与目录不一致，已停止加载。请刷新人设库后重试。")
            }
            return Persona(entry, normalized)
        }
    }
}

internal class PersonaParts private constructor(
    val body: String,
    val opening: String,
    val examples: String,
    val world: String,
) {
    private class Detail(val words: List<String>, val text: String)
    private val details = world.lineSequence().mapNotNull { line ->
        val split = line.indexOf('|')
        if (split <= 0) return@mapNotNull null
        val words = line.take(split).trim().trimStart('-', '*', '·').split(',', '，')
            .map { it.trim() }.filter { it.isNotEmpty() }
        val note = line.substring(split + 1).trim()
        if (words.isEmpty() || note.isEmpty()) null else Detail(words, note)
    }.toList()

    // The phone only handles passive replies. Openings and front matter never become messages.
    fun prompt(message: String): String = buildString {
        append(body)
        if (examples.isNotBlank()) {
            append("\n\n## 说话示例\n")
            append(examples)
        }
        val relevant = details.filter { item -> item.words.any { message.contains(it, ignoreCase = true) } }
        if (relevant.isNotEmpty()) {
            append("\n\n## 相关设定\n")
            append(relevant.joinToString("\n") { it.text })
        }
    }

    companion object {
        private val heading = Regex("""^(?:#{1,3}\s*|[一二三四五六七八九十]{1,3}、\s*|第[一二三四五六七八九十]{1,3}部分\s*[·・:：\-—]\s*)(.+)$""")
        private val section = Regex("""^(开场白|说话示例|回复示例|世界书)(?:\s*[（(].*?[）)])?$""")
        fun parse(raw: String): PersonaParts {
            val lines = raw.removePrefix("\uFEFF").trimStart().lines()
            var first = 0
            if (lines.firstOrNull()?.trim() == "---") {
                val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
                    ?: throw Problem("人设文件的说明部分不完整，请刷新目录后重试。")
                first = end + 1
            }
            val body = StringBuilder()
            val opening = StringBuilder()
            val examples = StringBuilder()
            val world = StringBuilder()
            var target = body
            for (i in first until lines.size) {
                val line = lines[i]
                val title = heading.matchEntire(line.trim())?.groupValues?.get(1)
                if (title != null) {
                    target = when (section.matchEntire(title)?.groupValues?.get(1)) {
                        "开场白" -> opening
                        "说话示例", "回复示例" -> examples
                        "世界书" -> world
                        else -> body
                    }
                    if (target !== body) continue
                }
                target.appendLine(line)
            }
            if (body.isBlank()) throw Problem("这份人设缺少正文，请选择其他人设。")
            return PersonaParts(body.toString().trim(), opening.toString().trim(),
                examples.toString().trim(), world.toString().trim())
        }
    }
}
