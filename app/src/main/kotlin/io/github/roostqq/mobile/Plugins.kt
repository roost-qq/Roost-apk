package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject

/** One mobile catalog. The upstream package type never determines a separate user flow. */
internal enum class Plugin(
    val id: String, val title: String, val origin: String,
    val description: String, val example: String, val guide: String, val menu: String,
) {
    DICE("dice", "掷骰子", "dice 1.2.2",
        "掷骰子，和群友比点数。", "/roll 6",
        "发送 /roll 或「掷骰子」默认掷 100 面骰。可指定 2 到 100000 面。/rank 查看当前群或私聊的前五名。",
        "/roll 6 掷骰子  ·  /rank 排行榜"),
    TOOLS("demo-ext", "常用工具", "demo-ext 0.1.1",
        "查时间、统计字数、掷多枚骰。", "/字数 早上好",
        "用 /时间 查看机器人手机的时间。/字数 后加文字。/骰子 6 3 表示掷 3 枚六面骰，结果不计入排行榜。",
        "/时间  ·  /字数 文本  ·  /骰子 6 3"),
    KNOWLEDGE("knowledge", "本地知识库", "knowledge 0.1.0",
        "按关键词检索公开资料。", "/查 营业时间",
        "发送 /查 和关键词，最多回复三段原文。每段资料可用 # 标题 分隔，不调用模型。",
        "/查 关键词 检索本地资料"),
    SCOPE("persona-scope", "专属人设", "persona-scope 1.3.2  ·  persona-scope-ext 0.8.3",
        "为好友或群成员单独选人设。", "",
        "从近期会话选择对象，再从人设库选一张卡。只对这条私聊或这个群里的这位成员生效。其他人沿用全局设定。",
        ""),
    ECHO("echo", "回声", "echo 1.1.1",
        "原样回复，测试 QQ 收发。", "/echo 你好",
        "发送 /echo 和文字就会收到回声。群里 @ 机器人且内容含「你好」时，也会触发问候。",
        "/echo 内容 原样回复");

    fun matches(command: String, text: String, group: Boolean) = when (this) {
        DICE -> command in listOf("roll", "rank", "reset") || text == "掷骰子" || text == "roll"
        TOOLS -> command in listOf("时间", "字数", "骰子")
        KNOWLEDGE -> command == "查"
        SCOPE -> false
        ECHO -> command == "echo" || (group && !text.startsWith("/") && "你好" in text)
    }
}

internal enum class PluginCategory(val title: String) {
    ALL("全部"), TOOLS("工具"), SOCIAL("互动"), PERSONA("人设")
}

internal val Plugin.category get() = when (this) {
    Plugin.TOOLS, Plugin.KNOWLEDGE -> PluginCategory.TOOLS
    Plugin.DICE, Plugin.ECHO -> PluginCategory.SOCIAL
    Plugin.SCOPE -> PluginCategory.PERSONA
}

internal fun catalog(category: PluginCategory, query: String): List<Plugin> {
    val term = query.trim()
    return Plugin.entries.filter { plugin ->
        (category == PluginCategory.ALL || category == plugin.category) &&
            (term.isEmpty() || with(plugin) {
                listOf(title, origin, description, guide, example, menu).any { it.contains(term, ignoreCase = true) }
            })
    }
}

internal fun Plugin.setupHint(config: Config?, data: PluginState): String? = when {
    this == Plugin.KNOWLEDGE && data.notes.isBlank() -> "待添加资料"
    this == Plugin.SCOPE && (config == null || config.model.provider == Provider.FIXED) -> "需接入模型"
    this == Plugin.SCOPE && config?.rules?.history == false -> "需开启会话保存"
    this == Plugin.SCOPE && data.bindings.isEmpty() -> "待绑定会话"
    else -> null
}

internal const val NOTES_LIMIT = 12_000
internal const val MAX_BINDINGS = 20
internal const val MAX_SCORES = 512

internal data class Score(val board: String, val rolls: Int, val best: Int) {
    init { require(rolls > 0 && best in 1..100_000) }

    fun encode() = JSONObject().put("rolls", rolls).put("best", best)
}

internal data class Binding(val scene: Scene, val persona: Persona)

internal data class PluginState(
    val account: String = "",
    val enabled: Set<Plugin> = emptySet(),
    val notes: String = "",
    val scores: Map<String, Score> = emptyMap(),
    val bindings: Map<String, Binding> = emptyMap(),
) {
    override fun toString() = "PluginState(${enabled.size} enabled)"

    fun encode() = JSONObject().put("v", 1).put("account", account)
        .put("enabled", JSONArray(enabled.map { it.id })).put("notes", notes)
        .put("scores", JSONArray().also { list ->
            for ((user, value) in scores)
                list.put(value.encode().put("user", user).put("board", value.board))
        }).put("bindings", JSONArray().also { list ->
            for ((thread, binding) in bindings)
                list.put(JSONObject().put("thread", thread).put("scene", binding.scene.name)
                    .put("persona", binding.persona.encode()))
        })

    companion object {
        fun decode(data: JSONObject): PluginState {
            require(data.getInt("v") == 1)
            val enabled = data.getJSONArray("enabled")
            val scores = data.getJSONArray("scores")
            val bindings = data.getJSONArray("bindings")
            val notes = data.getString("notes")
            require(scores.length() <= MAX_SCORES && bindings.length() <= MAX_BINDINGS && notes.length <= NOTES_LIMIT)
            val ids = List(enabled.length()) { enabled.getString(it) }
            return PluginState(data.getString("account"), Plugin.entries.filter { it.id in ids }.toSet(),
                notes, buildMap {
                    for (i in 0 until scores.length()) {
                        val item = scores.getJSONObject(i)
                        put(item.getString("user"), Score(item.getString("board"), item.getInt("rolls"), item.getInt("best")))
                    }
                }, buildMap {
                    for (i in 0 until bindings.length()) {
                        val item = bindings.getJSONObject(i)
                        put(item.getString("thread"), Binding(Scene.valueOf(item.getString("scene")),
                            Persona.decode(item.getJSONObject("persona"))))
                    }
                })
        }
    }
}

internal interface PluginStorage {
    fun readPlugins(): PluginState?
    fun writePlugins(state: PluginState)
}

internal sealed interface PluginResult {
    class Reply(val answer: String, val source: Plugin? = null) : PluginResult
    class Scoped(val prompt: String, val contextKey: String) : PluginResult
}
