package io.github.roostqq.mobile

import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject

/** Only the active, global persona is portable. Rebuild metadata from an allowlist. */
internal class LinkedPersona private constructor(val label: String, val selfName: String, val text: String) {
    val hash = fingerprint("persona-v1", label, selfName, text)
    private val markdown = "---\nlabel: $label\nselfName: $selfName\ntools: []\n---\n$text"
    init {
        val unsafe = Regex("[\\p{Cc}\\u202a-\\u202e\\u2066-\\u2069]")
        require(label.isNotBlank() && listOf(label, selfName).all {
            it == it.trim() && it.length <= 64 && !unsafe.containsMatchIn(it)
        })
        require(text.isNotBlank() && text.none { it == '\u0000' || it == '\r' } &&
            markdown.length <= PERSONA_CHARS && markdown.toByteArray().size <= PERSONA_BYTES &&
            markdown.toByteArray().toString(Charsets.UTF_8) == markdown)
        PersonaParts.parse(markdown)
    }
    fun wire(): JSONObject = JSONObject().put("label", label).put("selfName", selfName).put("text", text)
    fun imported(): Persona {
        val digest = markdown.encodeUtf8().sha256().hex()
        return Persona.verify(PersonaEntry("link-" + digest.take(32), label, emptyList(), markdown.length, digest), markdown)
    }
    override fun toString() = "LinkedPersona(***)"

    companion object {
        fun local(model: Model): LinkedPersona {
            val card = model.persona
            if (card == null) return LinkedPersona(model.manualLabel, "",
                model.prompt.ifBlank { PROMPT }.replace("\r\n", "\n").replace('\r', '\n').trim())
            val lines = card.markdown.removePrefix("\uFEFF").trimStart().lines()
            val end = if (lines.first().trim() == "---")
                (1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: error("header")
                else -1
            val name = lines.take(end.coerceAtLeast(0)).lastOrNull {
                it.substringBefore(':').trim().equals("selfName", ignoreCase = true) && ':' in it
            }?.substringAfter(':')?.trim().orEmpty()
            return LinkedPersona(card.entry.label, name, lines.drop(end + 1).joinToString("\n").trim())
        }
        fun read(card: JSONObject): LinkedPersona = LinkedPersona(
            card.get("label") as String, card.get("selfName") as String, card.get("text") as String)
    }
}

internal data class PersonaResult(val next: Config, val head: String, val off: Boolean = false, val flush: Boolean = false)

/** A fresh authenticated offer is required before sending the phone's persona body. */
internal fun exchangePersona(client: ComputerClient, before: SyncBook, current: Config,
    valid: () -> Boolean): PersonaResult {
    val peer = before.computer
    val local = runCatching { LinkedPersona.local(current.model) }
        .getOrElse { throw Problem("手机人设内容不完整或过长，请换一份人设后重试。", true) }
    val request = peer.envelope("persona").put("at", System.currentTimeMillis())
        .put("local", local.hash).put("base", peer.personaBase).put("source", peer.personaMode)
        .put("pending", before.changes.isNotEmpty())
    check(valid())
    var response = client.send(peer, request)
    if (response.optString("status") == "upload") {
        val permit = response.getString("permit")
        val expected = response.getString("expected")
        require(linkId.matches(permit) && linkId.matches(expected) && response.getBoolean("ok"))
        check(valid())
        response = client.send(peer, request.put("permit", permit).put("expected", expected)
            .put("at", System.currentTimeMillis()).put("card", local.wire()))
    }
    require(response.getBoolean("ok"))
    return when (response.getString("status")) {
        "off" -> PersonaResult(current, "", off = true)
        "conflict" -> throw Problem("两端的人格都有更改，请选择以哪一端为准。", true)
        "pending" -> {
            if (response.optBoolean("flush") && peer.matches(current))
                PersonaResult(current, peer.personaBase, flush = true)
            else throw Problem("旧人格还有记忆未同步。请先关闭人格同步，切回原人格并同步记忆。", true)
        }
        "pull" -> {
            val incoming = runCatching { LinkedPersona.read(response.getJSONObject("card")) }.getOrElse {
                throw Problem("电脑人设内容不完整或过长，请在电脑检查后重试。", true)
            }
            require(incoming.hash == response.getString("hash") && peer.personaMode != "phone")
            require(peer.personaMode != "auto" || peer.personaBase == local.hash)
            PersonaResult(current.copy(model = current.model.copy(persona = incoming.imported())), incoming.hash)
        }
        "same", "saved" -> {
            require(response.getString("hash") == local.hash)
            PersonaResult(current, local.hash)
        }
        else -> throw Problem("请先更新电脑端，再开启人格同步。", true)
    }
}
