package io.github.roostqq.mobile

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal class PluginCommand(val text: String, val group: Boolean) {
    private val head = text.takeWhile { !it.isWhitespace() }
    val command = if (head.startsWith("/")) head.drop(1).lowercase() else ""
    val args = if (command.isNotEmpty()) text.drop(head.length).trim() else ""
    fun matches(plugin: Plugin) = plugin.matches(command, text, group)
}

internal class PluginCommands(private val engine: PluginEngine) {
    fun reply(
        plugin: Plugin, input: PluginCommand, notes: String, user: String = "preview",
        board: String = "preview", scores: Map<String, Score> = emptyMap(), updated: (Score) -> Unit = {},
    ): String {
        val args = input.args
        val packet = when (plugin) {
            Plugin.DICE, Plugin.ECHO -> {
                if (input.command == "roll" && args.isNotEmpty() && args.toIntOrNull() !in 2..100_000)
                    return "请指定 2 到 100000 之间的整数，例如 /roll 6。"
                val rows = JSONObject()
                if (plugin == Plugin.DICE) for ((key, score) in scores) {
                    if (score.board == board && (input.command == "rank" || key == user))
                        rows.put("user:$key", score.encode())
                }
                JSONObject().put("text", input.text).put("command", input.command).put("args", args)
                    .put("mentioned", input.group).put("user", user).put("scores", rows)
            }
            Plugin.TOOLS -> {
                val params = JSONObject()
                val name = when (input.command) {
                    "时间" -> {
                        params.put("format", "iso")
                        "now"
                    }
                    "字数" -> {
                        if (args.isEmpty() || args.length > 900) return "请在 /字数 后输入 1 到 900 字的内容。"
                        params.put("text", args)
                        "echo"
                    }
                    "骰子" -> {
                        val values = args.split(Regex("\\s+")).filter { it.isNotEmpty() }
                        val sides = (values.getOrNull(0) ?: "6").toIntOrNull()
                        val count = (values.getOrNull(1) ?: "1").toIntOrNull()
                        if (values.size > 2 || sides !in 2..1000 || count !in 1..10)
                            return "用法 /骰子 6 3，面数 2 到 1000，个数 1 到 10。"
                        params.put("sides", sides).put("count", count)
                        "dice"
                    }
                    else -> error("No tool")
                }
                JSONObject().put("name", name).put("arguments", params)
            }
            Plugin.KNOWLEDGE -> {
                if (args.isEmpty() || args.length > 120) return "请在 /查 后输入 1 到 120 字的关键词。"
                if (notes.isBlank()) return "本地知识库还没有资料。"
                JSONObject().put("notes", notes).put("query", args)
            }
            Plugin.SCOPE -> error("No command")
        }
        val result = engine.run(plugin, packet)
        val answer = result.getString("answer").also { require(it.isNotBlank()) }
        if (input.command == "时间") {
            val time = Instant.parse(answer).atZone(ZoneId.systemDefault())
            return time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss (XXX)"))
        }
        result.optJSONObject("score")?.let {
            check(plugin == Plugin.DICE)
            updated(Score(board, it.getInt("rolls"), it.getInt("best")))
        }
        return if (answer.length <= 1600) answer else answer.limit(1599) + "…"
    }

    fun scoped(binding: Binding, thread: String, message: String): PluginResult.Scoped {
        val persona = binding.persona
        val card = JSONObject().put("id", persona.entry.id).put("label", persona.entry.label)
            .put("targets", thread).put("prompt", persona.parts.prompt(message))
        val result = engine.run(Plugin.SCOPE, JSONObject().put("card", card).put("thread", thread))
        val prompt = result.getString("answer")
        require(prompt.isNotBlank() && prompt.length <= PERSONA_CHARS * 2)
        return PluginResult.Scoped(prompt, "scope:" + persona.entry.sha256)
    }
}
