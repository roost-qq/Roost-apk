package io.github.roostqq.mobile

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout

internal fun MainActivity.showPersonaDetails(state: PersonaBrowser, preview: Preview, frame: LinearLayout, width: Int) = with(ui) {
    val model = currentModel(state)
    val target = if (state.from == Page.PLUGIN_DETAIL) route.editor?.target else null
    val card = preview.persona
    val entry = card.entry
    val selected = model?.persona?.entry
    val inWizard = state.from == Page.WIZARD
    val fixed = target == null && model?.provider == Provider.FIXED
    val current = !fixed && selected?.id == entry.id && selected.sha256 == entry.sha256
    val update = !fixed && !current && selected?.id == entry.id
    val heading = body.card(3, 17, pale)
    heading.label(entry.label, 22, ink, true)
    if (entry.tags.isNotEmpty()) heading.label(entry.tags.joinToString("   ·   "), 14, accent, true, top = 9)
    heading.label("${entry.chars} 字   ·   ${preview.source}   ·   已校验", 13, sub, top = 9)
    if (entry.summary.isNotBlank()) heading.label(entry.summary, 14, sub, top = 9)
    if (!preview.availableOffline) body.notice("本次未能缓存。选用后仍会随配置保存在本机。", 1)
    if (update) body.notice("仓库中有新版。选用后替换当前版本，原有自定义设定保留。")
    if (entry.chars > 3000) body.notice("这份人设较长。每次自动回复都会将人设发给模型，可能增加费用。", 1)
    if (fixed) body.notice("当前使用固定回复。选用后请配置模型，保存前仍按原规则回复。")
    if (target != null) body.notice("只对 " + target.label + " 生效。绑定后会启用专属人设，不会替换全局设定。")
    if (target == null && !current && model != null && model.prompt != PROMPT && model.prompt.isNotBlank())
        body.label("自定义设定会保留，可随时切回。", 13, sub, top = 12)
    fun part(title: String, content: String, note: String = "") {
        if (content.isBlank()) return
        body.section(title, 17)
        if (note.isNotEmpty()) body.label(note, 13, sub, top = 4)
        body.card(9, 15).label(content, 15, ink).apply {
            setLineSpacing(dp(4).toFloat(), 1.08f)
            setTextIsSelectable(true)
        }
    }
    part("角色设定", card.parts.body)
    part("说话示例", card.parts.examples)
    part("开场白", card.parts.opening, "仅供参考，机器人不会主动发送。")
    part("世界书", card.parts.world, "当前消息命中关键词时，才会带上对应的设定。")
    body.label("来自 Roost 官方人设库 · " + entry.id, 12, dim, top = 17)
    body.label("请核对内容。人设会发给所选模型，不会获取设备权限。", 12, dim, top = 6)

    val bottom = column()
    if (resources.configuration.screenHeightDp < 370) {
        body.put(bottom, top = 14)
    } else {
        bottom.setPadding(dp(pad), dp(7), dp(pad), dp(12))
        frame.addView(bottom, LinearLayout.LayoutParams(width, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }
    val action = when {
        current -> "已选用，返回"
        target != null -> "绑定到 " + target.label
        model == null -> "选用并配置机器人"
        fixed -> "选用并配置模型"
        update -> "使用新版人设"
        inWizard -> "选择此人设"
        else -> "使用此人设"
    }
    bottom.button(action, 0) {
        if (current) leavePersonas() else choosePersona(state, card)
    }
}

/** In the wizard a choice is only a draft. In Settings it is an explicit edit to the current config. */
internal fun MainActivity.choosePersona(state: PersonaBrowser, choice: Persona?) {
    if (app.busy || state.saving || route.library !== state) return
    if (state.from == Page.PLUGIN_DETAIL) {
        val target = route.editor?.target ?: return
        if (choice == null || app.config?.rules?.history != true) return
        state.saving = true
        app.editPlugins({ bind(target.thread, Binding(target.scene, choice)) }) { result ->
            state.saving = false
            if (isDestroyed || isFinishing || route.library !== state) return@editPlugins
            result.fold(onSuccess = {
                leavePersonas()
                toast("已为 " + target.label + " 绑定人设")
            }, onFailure = { toast(it.hint("绑定未保存，请检查本机存储。")) })
        }
        return
    }
    if (state.from == Page.WIZARD) {
        val draft = route.wizard ?: return
        draft.model = draft.model.copy(persona = choice)
        draft.promptOpen = choice == null && draft.model.prompt != PROMPT
        leavePersonas()
        return
    }
    val saved = app.config
    if (saved == null || saved.model.provider == Provider.FIXED) {
        val draft = Draft(saved, if (saved == null) 0 else 1)
        if (saved != null) draft.switchTo(Provider.DEEPSEEK)
        draft.model = draft.model.copy(persona = choice)
        route.wizard = draft
        go(Page.WIZARD)
        return
    }
    val next = saved.copy(model = saved.model.copy(persona = choice))
    fun applyChange() {
        if (app.busy || state.saving || app.config !== saved || route.library !== state) return
        val running = app.link.running
        state.saving = true
        app.save(next, resume = running) { ok ->
            state.saving = false
            if (isDestroyed || isFinishing) return@save
            if (!ok) { draw(); return@save }
            leavePersonas()
            toast("已切换至" + next.model.personaLabel)
        }
    }
    if (app.link.running) {
        ask("切换到「${next.model.personaLabel}」？",
            "切换会重新连接 QQ，正在处理的回复可能中断。原会话记录会保留。",
            "确认切换") { applyChange() }
    } else applyChange()
}
