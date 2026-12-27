package io.github.roostqq.mobile

import android.view.View
import android.widget.LinearLayout
import java.util.Locale

internal class PluginEditor(val plugin: Plugin, val parentY: Int, var notes: String) {
    var input = plugin.example
    var output = ""
    var target: PluginTarget? = null
}

internal class PluginTarget(val thread: String, val scene: Scene) {
    val label = (if (scene == Scene.DIRECT) "私聊" else "群聊") + " · " + thread.take(5).uppercase(Locale.ROOT)
}

private val Plugin.icon: Int get() = when (this) {
    Plugin.DICE -> R.drawable.ic_dice
    Plugin.TOOLS -> R.drawable.ic_tools
    Plugin.KNOWLEDGE -> R.drawable.ic_notes
    Plugin.SCOPE -> R.drawable.ic_personas
    Plugin.ECHO -> R.drawable.ic_echo
}

private fun MainActivity.changePlugins(edit: PluginHost.() -> Unit, after: () -> Unit = {}) {
    val page = route.page
    app.editPlugins(edit) { result ->
        if (isDestroyed || isFinishing || route.page != page) return@editPlugins
        result.fold(onSuccess = { after() },
            onFailure = { toast(it.hint("插件设置未保存，请检查本机存储。")) })
        if (result.isFailure) draw(keep = true)
        else refreshContent?.invoke() ?: draw(keep = true)
    }
}

private fun MainActivity.setPlugin(plugin: Plugin, on: Boolean) {
    val data = app.plugins.state
    if (on && (plugin == Plugin.KNOWLEDGE && data.notes.isBlank() ||
            plugin == Plugin.SCOPE && data.bindings.isEmpty())) {
        if (route.page == Page.PLUGINS) openPlugin(plugin)
        else {
            draw(keep = true)
            toast(if (plugin == Plugin.KNOWLEDGE) "请先保存公开资料" else "请先绑定一个会话")
        }
        return
    }
    changePlugins({ enable(plugin, on) })
}

internal fun MainActivity.showPlugins(bar: LinearLayout) = with(ui) {
    val data = app.plugins.state
    if (app.plugins.unreadable) {
        body.notice("暂时读不到插件数据，插件已暂停。请解锁手机后重试。", 2)
        body.button("重新读取") {
            app.reloadPlugins { ok ->
                if (isVisible() && !ok) toast("仍无法读取插件数据，未修改原文件。")
            }
        }
        body.link("重置插件数据", color = danger) {
            ask("重置所有插件？", "将清空插件开关、战绩、知识库和专属人设绑定。", "重置") {
                changePlugins({ reset() })
            }
        }
        return@with
    }
    val count = (if (layout.stack) body else bar).chip(ctx.getString(R.string.plugin_count, data.enabled.size, Plugin.entries.size))
    val placeholder = if (layout.stack || layout.narrow || bigType) "名称或指令" else "名称、功能或指令，例如 /roll"
    body.field("搜索插件", placeholder, route.pluginQuery,
        top = if (layout.stack) 10 else 3, max = 80, search = true) {
        route.pluginQuery = it
        refreshContent?.invoke()
    }
    body.tabs(PluginCategory.entries.map { it.title }, route.pluginCategory.ordinal) {
        route.pluginCategory = PluginCategory.entries[it]
        refreshContent?.invoke()
    }
    val list = body.col()
    var lastData: PluginState? = null
    var lastBusy = false
    var lastConfig: Config? = null
    var lastCategory = route.pluginCategory
    var lastQuery = route.pluginQuery
    fun refresh() {
        if (app.plugins.unreadable) return draw(keep = true)
        val snapshot = app.plugins.state
        if (snapshot === lastData && lastBusy == app.busy && lastConfig === app.config &&
            lastCategory == route.pluginCategory && lastQuery == route.pluginQuery) return
        lastData = snapshot
        lastBusy = app.busy
        lastConfig = app.config
        lastCategory = route.pluginCategory
        lastQuery = route.pluginQuery
        count.text = ctx.getString(R.string.plugin_count, snapshot.enabled.size, Plugin.entries.size)
        list.removeAllViews()
        val matches = catalog(route.pluginCategory, route.pluginQuery)
        if (matches.isEmpty()) list.card(top = 12).option(R.drawable.ic_search,
            "没有匹配的插件", "试试其他关键词或切换分类。")
        showPluginCards(list, matches, snapshot)
    }
    refreshContent = ::refresh
    refresh()
    body.notice("私聊或在群里 @ 机器人发送 /help，查看已启用的指令。")
    body.label("来自 Roost 官方仓库 · 随应用更新", 12, dim, top = 15, center = true)
}

private fun MainActivity.showPluginCards(list: LinearLayout, matches: List<Plugin>, data: PluginState) = with(ui) {
    for (plugin in matches) {
        val on = plugin in data.enabled
        val item = list.card(if (compact) 9 else 12, if (layout.narrow) 12 else 14)
        val line = item.row()
        line.pic(plugin.icon, 40, if (on) onFill else accent, pad = 9).apply {
            background = rounded(if (on) fill else pale, 13)
        }
        val info = line.col(start = 11, weight = 1f, end = 6)
        info.label(plugin.title, 16, ink, true)
        val summary = when {
            plugin == Plugin.SCOPE && data.bindings.isNotEmpty() -> "已绑定 ${data.bindings.size} 个会话"
            plugin == Plugin.KNOWLEDGE && data.notes.isNotBlank() -> "已保存 ${data.notes.length} 字资料"
            else -> plugin.description
        }
        if (!layout.stack) info.label(summary, 13, sub, top = 4)
        line.toggle("启用" + plugin.title, on) { setPlugin(plugin, it) }.isEnabled = !app.busy
        if (layout.stack) item.label(summary, 13, sub, top = 6)
        val hint = plugin.setupHint(app.config, data)
        val status = hint ?: if (on) "已启用" else "未启用"
        val example = if (plugin.example.isBlank()) "示例  为一位群友指定人设" else "示例  " + plugin.example
        val footer = if (layout.stack) item.col(10) else item.row(10)
        footer.chip(status, if (hint != null) amber else if (on) accent else sub,
            if (hint != null) warm else if (on) pale else muted)
        if (layout.stack) footer.label(example, 13, sub, top = 6)
        else footer.label(example, 13, sub, start = 10, weight = 1f)
        item.contentDescription = plugin.title + "，" + status + "，" + summary.trimEnd('。') + "，" + example + "，查看详情"
        item.tap(18) { if (!app.busy) openPlugin(plugin) }
    }
}

internal fun MainActivity.showPlugin(editor: PluginEditor) = with(ui) {
    val plugin = editor.plugin
    val data = app.plugins.state
    val enabled = plugin in data.enabled
    val hero = body.card(3, 15, pale)
    val heading = hero.row()
    heading.pic(plugin.icon, 25)
    val hint = plugin.setupHint(app.config, data)
    heading.label(hint ?: if (enabled) "已启用" else "未启用", 17, if (hint == null) accent else amber, true, weight = 1f, start = 10)
    heading.toggle("启用" + plugin.title, enabled) { setPlugin(plugin, it) }.isEnabled = !app.busy
    hero.label(plugin.guide, 14, ink, top = 5)
    when (plugin) {
        Plugin.KNOWLEDGE -> notesEditor(editor)
        Plugin.SCOPE -> showBindings(editor)
        Plugin.DICE -> {
            if (app.config?.rules?.history == false) body.notice("已关闭保存会话，战绩不会累积。", 1)
            else body.label("按群或私聊分别排名，只显示匿名代号。最近 $MAX_SCORES 份战绩保存在本机。", 13, sub, top = 13)
        }
        else -> Unit
    }
    if (plugin != Plugin.SCOPE) showTrial(editor)
    if (plugin == Plugin.DICE && data.scores.isNotEmpty()) {
        body.link("清空全部战绩", top = 12, color = danger) {
            ask("清空全部战绩？", "将删除所有群和私聊的骰子记录。", "清空") {
                changePlugins({ clearScores() })
            }
        }
    }
    body.label("Roost 官方 · " + plugin.origin, 12, dim, top = 18)
}

private const val EXAMPLE_NOTES = "# 营业时间\n周一至周五 09:00 到 18:00，周末休息。"

private fun MainActivity.notesEditor(editor: PluginEditor) = with(ui) {
    body.notice("启用后，能给机器人发消息的人都可以查询原文。请只填写公开资料。", 1)
    val data = app.plugins.state
    val setup = Plugin.KNOWLEDGE !in data.enabled && data.notes.isEmpty()
    val form = body.card(12, 15)
    form.field("公开资料", EXAMPLE_NOTES, editor.notes, multi = true, top = 0, max = NOTES_LIMIT) {
        editor.notes = it
    }
    form.label("支持纯文本和 Markdown，最多 $NOTES_LIMIT 字。", 12, dim, top = 7)
    form.button(if (setup) "保存并启用" else "保存资料", top = 12) {
        val value = editor.notes.trim()
        if (value.isEmpty()) {
            toast("请输入公开资料，或使用清空按钮删除已保存的内容。")
            return@button
        }
        hideKeyboard()
        changePlugins({ saveNotes(value, activate = setup) }) {
            editor.notes = value
            toast(if (setup) "已保存并启用知识库" else "已保存公开资料")
        }
    }
    if (data.notes.isNotEmpty()) form.link("清空资料", color = danger) {
        ask("清空知识库？", "会删除保存的资料并关闭插件，已发送的消息不受影响。", "清空") {
            changePlugins({ saveNotes("") }) { editor.notes = ""; editor.output = "" }
        }
    }
}

private fun MainActivity.showTrial(editor: PluginEditor) = with(ui) {
    val knowledge = editor.plugin == Plugin.KNOWLEDGE
    body.section("本机试用")
    body.label(if (knowledge) "只在本机查草稿，留空时使用示例资料。"
        else "不发送给 QQ，不调用模型，也不计入战绩。", 13, sub, top = 5)
    val box = body.card(10, 15)
    box.field("模拟消息", editor.plugin.example, editor.input, top = 0, max = 4096) { editor.input = it }
    val response = box.col()
    fun display(text: String, error: Boolean = false) {
        response.removeAllViews()
        if (text.isEmpty()) return
        val result = response.card(13, 13, if (error) errorBg else pale, 14)
        result.label(if (error) "未执行" else "机器人回复", 12, if (error) danger else accent, true)
        result.label(text, 15, ink, top = 6).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
    }
    display(editor.output)
    val tryIt = box.button("试运行", 12, primary = false, icon = R.drawable.ic_send) {}
    tryIt.setOnClickListener {
        if (working() || app.busy) return@setOnClickListener
        val input = editor.input
        val notes = if (knowledge) editor.notes.ifBlank { EXAMPLE_NOTES } else ""
        val host = app.plugins
        hideKeyboard()
        tryIt.isEnabled = false
        async({ host.preview(editor.plugin, input, notes) }) { result ->
            tryIt.isEnabled = true
            editor.output = result.getOrNull().orEmpty()
            display(result.exceptionOrNull()?.hint("试用失败，请检查指令。") ?: editor.output, result.isFailure)
            ensureVisible(response)
        }
    }
}

private fun MainActivity.showBindings(editor: PluginEditor) = with(ui) {
    val config = app.config
    val data = app.plugins.state
    val current = data.bindings
    val recent = app.ledger.book.turns.distinctBy { it.thread }
    if (config == null || config.model.provider == Provider.FIXED)
        body.notice("专属人设仅在模型回复时生效。请先在设置中接入机器人并选择模型。", 1)
    if (config?.rules?.history == false) body.notice("请在回复规则中开启「保存本机会话」，再收到一条新消息。", 1)
    body.section("已绑定 ${current.size} / $MAX_BINDINGS")
    fun pick(target: PluginTarget) {
        editor.target = target
        openPersonas()
    }
    if (recent.isNotEmpty()) {
        body.button("选择会话", 10, icon = R.drawable.ic_chats) {
            val targets = recent.map { PluginTarget(it.thread, it.scene) }
            val options = recent.mapIndexed { index, turn ->
                targets[index].label + "  " + turn.text.replace('\n', ' ').limit(22)
            }
            select("选择私聊或群成员", options) { pick(targets[it]) }
        }
    } else if (config?.rules?.history != false) {
        body.label("收到私聊或群 @ 后，就可以在这里选择会话。", 14, sub, top = 9)
    }
    for ((thread, binding) in current) {
        val target = PluginTarget(thread, binding.scene)
        val card = body.card(11, 13)
        card.option(R.drawable.ic_personas, binding.persona.entry.label, target.label + "  ·  更换人设") { pick(target) }
        card.rule()
        card.link("解除绑定", color = danger) {
            ask("解除专属人设？", target.label + " 将恢复全局设定。", "解除") {
                changePlugins({ bind(thread, null) })
            }
        }
    }
    body.label("关闭插件会保留绑定。清空会话或关闭会话保存会一并删除绑定。", 13, sub, top = 14)
}
