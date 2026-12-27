package io.github.roostqq.mobile

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

internal class Draft(config: Config?, var step: Int = 0) {
    val editing = config != null
    var account = config?.account ?: Account()
    var model = config?.model ?: Model()
    var rules = config?.rules ?: Rules()
    private val saved = config?.checks?.copy() ?: WizardChecks()
    private val originalAccount = saved.account ?: config?.let { CheckReceipt(it.account.checkTarget, CheckState.UNTESTED) }
    private val originalModel = saved.model ?: config?.let { CheckReceipt(it.model.checkTarget, CheckState.UNTESTED) }
    private val initialRules = config?.let { it.rules.checkTarget(it.model) }
    private val tests = mutableMapOf<String, CheckReceipt>()
    private fun state(target: String, previous: CheckReceipt?) = tests[target]?.state ?: previous.stateFor(target)
    val accountState get() = state(account.checkTarget, originalAccount)
    val verified get() = account.takeIf { accountState == CheckState.PASSED }
    val modelState get() = if (model.provider == Provider.FIXED) CheckState.LOCAL else state(model.checkTarget, originalModel)
    fun tested(qq: Boolean, passed: Boolean): CheckReceipt {
        val target = if (qq) account.checkTarget else model.checkTarget
        val result = CheckReceipt(target, if (passed) CheckState.PASSED else CheckState.FAILED)
        tests[target] = result
        return result
    }

    fun toConfig(): Config {
        val checks = saved.copy(
            account = if (!editing || step == 0) CheckReceipt(account.checkTarget, accountState) else saved.account,
            model = when {
                editing && step != 1 -> saved.model
                model.provider == Provider.FIXED -> null
                else -> CheckReceipt(model.checkTarget, modelState)
            },
            rules = if (!editing || step == 2 || (step == 1 && saved.rules == initialRules))
                rules.checkTarget(model) else saved.rules,
        )
        return Config(account, model, rules, checks)
    }
    var useQr = false
    var bind: BindTask? = null
    var expires = 0L
    var qrError = ""
    var qrMisses = 0
    val models = mutableMapOf<Provider, Model>()
    var promptOpen = config != null && config.model.prompt != PROMPT

    fun switchTo(provider: Provider) {
        models[model.provider] = model
        val previous = model
        model = (models[provider] ?: Model(provider = provider,
            id = if (provider == Provider.DEEPSEEK) FLASH else ""))
            .copy(prompt = previous.prompt, persona = previous.persona)
    }
    fun forgetBinding() { bind?.destroy(); bind = null; expires = 0L; qrMisses = 0 }
    fun destroy() { forgetBinding(); models.clear(); tests.clear(); account = Account(); model = Model() }
}

private fun MainActivity.recordTest(d: Draft, qq: Boolean, passed: Boolean) {
    app.recordTest(qq, d.tested(qq, passed)) {
        if (isVisible()) toast("未能保存测试结果，请检查本机存储。")
    }
}

internal fun MainActivity.showSetupReminders(config: Config) = with(ui) {
    val pending = config.setupReminders()
    if (pending.isNotEmpty()) {
        val box = body.optionCard(top = 12)
        pending.forEachIndexed { index, row ->
            if (index > 0) box.rule(52)
            box.option(R.drawable.ic_alert, row.title, row.message) { configure(row.step) }
        }
    }
}

internal fun MainActivity.showWizard(d: Draft) = with(ui) {
    if (!d.editing) {
        val steps = body.row(1).apply { gravity = Gravity.TOP }
        listOf("QQ 机器人", "回复方式", "后台运行").forEachIndexed { index, name ->
            val part = steps.col(weight = 1f, start = if (index == 0) 0 else 7)
            val on = index <= d.step
            val current = index == d.step
            part.minimumHeight = dp(44)
            part.put(View(ctx).apply { background = rounded(if (on) accent else outline, 4) }, height = 4)
            val prefix = if (index < d.step) "✓" else (index + 1).toString()
            part.label(prefix + (if (layout.stack) "\n" else "  ") + name, 12,
                if (on) accent else dim, current, 7, center = layout.stack)
            part.isSelected = current
            part.contentDescription = "第 ${index + 1} 步，$name" + if (current) "，当前步骤" else ""
            if (index < d.step) part.tap(9) {
                if (!app.busy) {
                    hideKeyboard()
                    d.step = index
                    draw()
                }
            }
        }
        body.gap(if (compact) 3 else 8)
    }
    when (d.step) {
        0 -> accountForm(d)
        1 -> modelForm(d)
        else -> rulesForm(d)
    }
}

private fun MainActivity.accountForm(d: Draft) = with(ui) {
    val narrow = layout.narrow || bigType
    body.hero(if (narrow) "接入 QQ" else "接入 QQ 机器人",
        if (narrow) "手机独立收发" else "关掉电脑，也能收发消息", compact = true)
    body.tabs(listOf("手动填写", "扫码授权"), if (d.useQr) 1 else 0, if (compact) 10 else 16) { choice ->
        hideKeyboard()
        d.useQr = choice == 1
        d.qrError = ""
        if (!d.useQr) d.forgetBinding()
        draw(keep = true)
    }
    val form = body.card(top = if (compact) 9 else 12, padding = if (compact) 13 else 17)
    if (d.useQr) {
        showBinding(d, form)
    } else {
        fun help() {
            ask("获取机器人凭据",
                "在 QQ 开放平台进入你的机器人，打开「开发管理 → 开发设置」，查看 AppID 和 AppSecret。\n\nAppID 不是个人 QQ 号。请勿把密钥发给他人。没有机器人时，可切换至扫码授权。",
                "打开开放平台") { openPage(Intent(Intent.ACTION_VIEW, Uri.parse("https://q.qq.com/"))) }
        }
        val status = body.col()
        val actions = body.col()
        var next: TextView? = null
        val normal = if (d.editing) "验证并保存" else "验证并继续"
        fun showResult() {
            status.removeAllViews()
            if (d.editing && d.account.appId.isNotBlank() && d.account.appId != app.config?.account?.appId) {
                status.notice("你正在更换机器人。保存后会清空本机会话、插件数据和电脑配对，需手动启动新机器人。", 1)
            }
            when (d.accountState) {
                CheckState.PASSED -> status.notice("这组凭据已通过 QQ 授权验证。", icon = R.drawable.ic_done)
                CheckState.FAILED -> status.notice("上次验证失败，请检查凭据和网络后重试。", 2)
                CheckState.CHANGED -> status.notice("机器人或凭据已更改，请重新验证。", 1)
                else -> if (d.editing) status.label("当前凭据暂无验证记录。", 13, dim, top = 8)
            }
        }
        fun edited() {
            if (working()) cancelOperation()
            next?.isEnabled = true
            next?.text = normal
            showResult()
        }
        val appId = form.field("AppID", "开放平台中的数字 ID", d.account.appId, numeric = true, top = 0, max = 20, help = ::help) {
            d.account = d.account.copy(appId = it.trim())
            edited()
        }
        val secret = form.field("AppSecret", "粘贴机器人密钥", d.account.secret, secret = true) {
            d.account = d.account.copy(secret = it.trim())
            edited()
        }
        appId.nextFocusForwardId = secret.id
        val bottom = form.row(if (compact) 9 else 12)
        bottom.pic(R.drawable.ic_lock, 16, dim)
        bottom.label("凭据仅在本机加密保存。", 13, dim, start = 6, weight = 1f)
        fun advance() {
            if (d.editing) storeDraft(d, false)
            else { d.step = 1; draw() }
        }
        next = dock.button(normal, 0) {
            if (working() || app.busy) return@button
            hideKeyboard()
            status.removeAllViews()
            try { d.account.validate() } catch (p: Problem) {
                ensureVisible(status.notice(p.hint, 2))
                return@button
            }
            if (d.verified == d.account && !d.editing) { advance(); return@button }
            val current = d.account
            next?.setText(R.string.verifying)
            next?.isEnabled = false
            async({ QqApi(current, it).ticket(false) }) { result ->
                next?.text = normal
                next?.isEnabled = true
                if (current != d.account) return@async
                recordTest(d, qq = true, passed = result.isSuccess)
                result.fold(onSuccess = {
                    advance()
                }, onFailure = { failure ->
                    ensureVisible(status.notice(failure.hint("暂时无法连接 QQ 官方网关，请检查网络和凭据。"), 2))
                    if ((failure as? Problem)?.permanent != true && !d.editing) {
                        status.link("网络不便，先填写下一步") { d.step = 1; draw() }
                    }
                })
            }
        }
        showResult()
        if (!compact) actions.label("验证只检查授权，不会让其他设备上的机器人下线。", 12, dim, top = 12, center = true)
    }
}

private fun MainActivity.showBinding(d: Draft, form: LinearLayout) = with(ui) {
    form.label("用 QQ 授权接入", 17, ink, true)
    val bind = d.bind
    if (bind == null) {
        form.label("在本机打开 QQ 官方授权页，或用另一台设备的 QQ 扫码。确认后会自动读入机器人凭据。", 14, sub, top = 8)
        form.label("请核对授权页上的账号和机器人。平台可能为你创建新机器人。", 13, dim, top = 9)
        if (d.qrError.isNotEmpty()) form.notice(d.qrError, 1)
        lateinit var create: TextView
        create = form.button("生成授权二维码") {
            if (working()) return@button
            create.setText(R.string.authorizing)
            create.isEnabled = false
            d.qrError = ""
            async({ BindApi(it).create() }) { result ->
                result.fold(onSuccess = { task ->
                    d.forgetBinding()
                    d.bind = task
                    d.expires = SystemClock.elapsedRealtime() + 180000L
                }, onFailure = { d.qrError = it.hint("暂时无法创建 QQ 授权任务。") })
                draw(keep = true)
            }
        }
    } else {
        form.label("请用手机 QQ 扫码，或在这台手机打开官方授权页。确认后返回 Roost。", 14, sub, top = 8)
        val image = form.put(ImageView(ctx).apply {
            setBackgroundColor(Color.WHITE)
            contentDescription = "QQ 机器人授权二维码"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(qrCode(bind.url))
        }, 188, 188, top = 12)
        (image.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        form.label("等待 QQ 确认，授权后将自动继续", 13, accent, top = 9, center = true)
        form.button("在本机打开授权页") {
            val action = Intent(Intent.ACTION_VIEW, Uri.parse(bind.url))
            try { startActivity(Intent(action).setPackage("com.tencent.mobileqq")) }
            catch (_: Exception) { openPage(action) }
        }
        form.link("更换二维码") { d.forgetBinding(); d.qrError = ""; draw(keep = true) }
        resumeBinding()
    }
}

internal fun MainActivity.resumeBinding() {
    val d = route.wizard ?: return
    val bind = d.bind ?: return
    if (!isVisible() || working() || bindingTimer != null || !d.useQr || d.step != 0) return
    val runnable = Runnable {
        bindingTimer = null
        if (!isVisible() || d.bind !== bind || route.wizard !== d) return@Runnable
        fun expired(reason: String) {
            d.qrError = reason
            d.forgetBinding()
            draw(keep = true)
        }
        if (SystemClock.elapsedRealtime() >= d.expires) {
            expired("授权已超时，请重新生成二维码。")
            return@Runnable
        }
        async({ BindApi(it).poll(bind) }) { result ->
            result.fold(onSuccess = { account ->
                d.qrMisses = 0
                if (account == null) resumeBinding()
                else {
                    d.account = account
                    recordTest(d, qq = true, passed = true)
                    d.useQr = false
                    d.forgetBinding()
                    if (!d.editing) d.step = 1
                    draw()
                    toast(if (d.editing) "授权成功，请确认并保存。" else "QQ 授权成功")
                }
            }, onFailure = { e ->
                if (e !is Problem && ++d.qrMisses < 3) resumeBinding()
                else expired(e.hint("QQ 授权中断，请检查网络。"))
            })
        }
    }
    bindingTimer = runnable
    app.main.postDelayed(runnable, 2000L)
}

private fun qrCode(url: String): Bitmap {
    val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 512, 512,
        mapOf(EncodeHintType.MARGIN to 4))
    val pixels = IntArray(matrix.width * matrix.height) { i ->
        if (matrix[i % matrix.width, i / matrix.width]) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}

private fun MainActivity.modelForm(d: Draft) = with(ui) {
    body.label("选择回复方式", 23, ink, true, top = 2)
    body.label("用模型对话，也可先用固定回复验证 QQ 收发。", 14, sub, top = 7)
    val provider = d.model.provider
    body.tabs(listOf("DeepSeek", "兼容接口", "固定回复"), provider.ordinal, 13) { selection ->
        hideKeyboard()
        d.switchTo(Provider.entries[selection])
        draw()
    }
    val form = body.card(top = 12)
    val status = body.col()
    val actions = body.col()
    val operational = mutableListOf<TextView>()
    lateinit var next: TextView
    fun unlock() {
        operational.forEach { it.isEnabled = true; it.alpha = 1f }
        if (d.modelState == CheckState.FAILED) {
            next.isEnabled = false
            next.alpha = .55f
        }
    }
    fun clearResult() {
        if (working()) cancelOperation()
        unlock()
        status.removeAllViews()
        when (d.modelState) {
            CheckState.PASSED -> status.notice("当前配置上次连接测试通过。", icon = R.drawable.ic_done)
            CheckState.FAILED -> status.notice("上次测试失败。请检查配置并重新测试，或更换回复方式。", 2)
            CheckState.CHANGED -> status.notice("模型、接口或密钥已更改，建议重新测试。", 1)
            CheckState.UNTESTED -> status.label("连接待测试，可先保存。", 13, dim, top = 8, center = true)
            CheckState.LOCAL -> Unit
        }
    }
    fun invalid(requireId: Boolean = true): Boolean {
        status.removeAllViews()
        return try { d.model.validate(requireId); false }
        catch (e: Problem) { ensureVisible(status.notice(e.hint, 2)); true }
    }
    fun underway(message: String) {
        operational.forEach { it.isEnabled = false; it.alpha = .55f }
        status.removeAllViews()
        ensureVisible(status.notice(message))
    }
    if (provider == Provider.FIXED) {
        form.label("无需 API Key", 17, ink, true)
        form.label("每条符合条件的消息都回复同一段文字，不会发给模型服务商。", 14, sub, top = 8)
        form.field("回复内容", "写一条简短的回复", d.model.fixed, multi = true, max = 1000) {
            d.model = d.model.copy(fixed = it); clearResult()
        }
    } else {
        val deep = provider == Provider.DEEPSEEK
        form.label(if (deep) "DeepSeek 官方 API" else "OpenAI 兼容接口", 17, ink, true)
        form.label(if (deep) "填写开放平台的 API Key。登录密码和网页令牌不可用。"
            else "使用你信任的 HTTPS 服务，支持 Chat Completions。", 13, sub, top = 7)
        var secretField: EditText? = null
        if (!deep) {
            form.field("接口根地址", "https://服务商域名/v1", d.model.base, max = 512) {
                val next = it.trim()
                if (d.model.base != next && d.model.key.isNotEmpty()) secretField?.setText("")
                d.model = d.model.copy(base = next)
                clearResult()
            }
        }
        secretField = form.field("API Key", "粘贴模型密钥", d.model.key, secret = true) {
            d.model = d.model.copy(key = it.trim())
            clearResult()
        }
        val id = form.field("模型 ID", "填写或从列表选择", d.model.id, max = 160) {
            d.model = d.model.copy(id = it.trim())
            clearResult()
        }
        fun picker(options: List<String>) {
            select("选择模型", options) { index ->
                id.setText(options[index])
                id.setSelection(id.length())
            }
        }
        val links = if (layout.stack || bigType) form.col(2) else form.row(1)
        if (deep) {
            operational.add(links.link("常用模型", 0) { picker(listOf(FLASH, PRO)) })
            if (!layout.stack && !bigType) links.push()
        }
        operational.add(links.link("读取模型列表", 0) {
            hideKeyboard()
            if (invalid(false)) return@link
            val model = d.model
            underway("正在获取模型 ID…")
            async({ ModelApi(model, it).models() }) { result ->
                result.fold(onSuccess = {
                    clearResult()
                    picker(it)
                }, onFailure = { e ->
                    unlock()
                    status.removeAllViews()
                    ensureVisible(status.notice(e.hint("暂时读不到模型列表，可手动填写模型 ID。"), 1))
                })
            }
        })
        form.rule()
        form.option(R.drawable.ic_personas, "人设库", "当前 · " + d.model.personaLabel) { openPersonas() }
        if (d.model.persona != null) {
            form.link("切回" + d.model.manualLabel, 0) {
                d.model = d.model.copy(persona = null)
                d.promptOpen = d.model.prompt != PROMPT
                draw(keep = true)
            }
        } else if (!d.promptOpen) {
            form.link("编辑角色设定", 0) { d.promptOpen = true; draw(keep = true) }
        } else {
            form.field("角色设定", "告诉模型如何扮演你的机器人", d.model.prompt, multi = true, top = 6, max = 3000) {
                d.model = d.model.copy(prompt = it)
            }
        }
    }
    val split = provider != Provider.FIXED && !layout.stack && !bigType && !layout.narrow
    val buttons = if (split) dock.row() else null
    val testAction = buttons?.col(weight = 1f) ?: actions
    val nextAction = buttons?.col(weight = 1f, start = 10) ?: dock
    next = nextAction.button(if (d.editing) "保存回复方式" else "下一步", 0) {
        if (working() || app.busy || d.modelState == CheckState.FAILED) return@button
        hideKeyboard()
        status.removeAllViews()
        if (invalid()) return@button
        if (d.editing) storeDraft(d, false) else { d.step = 2; draw() }
    }
    operational.add(next)
    if (provider != Provider.FIXED) {
        operational.add(testAction.button("测试模型连接", if (split) 0 else 10, primary = false) {
            hideKeyboard()
            if (invalid()) return@button
            val model = d.model
            underway("正在向模型发送一条简短测试…")
            async({ ModelApi(model, it).generate("请只回复 OK", emptyList(), true) }) { result ->
                if (model.checkTarget != d.model.checkTarget) return@async
                recordTest(d, qq = false, passed = result.isSuccess)
                unlock()
                status.removeAllViews()
                result.fold(onSuccess = {
                    ensureVisible(status.notice("模型已返回文本，可以继续。", icon = R.drawable.ic_done))
                }, onFailure = { e ->
                    ensureVisible(status.notice(e.hint("连接失败，请确认服务商和网络。") + " 请重新测试，或更换回复方式。", 2))
                })
            }
        })
        actions.label("测试会使用少量额度。自动回复时会把文字发给所选服务商，并按其标准计费。", 12, dim, top = 9, center = true)
        clearResult()
    }
}

private fun MainActivity.rulesForm(d: Draft) = with(ui) {
    body.label(if (d.editing) "回复规则" else "准备后台运行", 23, ink, true, top = 2)
    body.label("QQ " + d.account.appId.masked() + "  ·  " + d.model.label, 14, sub, top = 7)
    if (d.model.provider != Provider.FIXED && d.model.persona != null) {
        body.label("人设 · " + d.model.personaLabel, 14, accent, true, top = 6)
    }
    if (!d.editing) {
        if (d.accountState != CheckState.PASSED) body.notice("QQ 凭据尚未通过验证，启动时将再次尝试连接。", 1)
        if (d.modelState !in listOf(CheckState.PASSED, CheckState.LOCAL))
            body.notice("模型连接未验证。可以返回测试，或稍后在设置中测试。", 1)
    }
    val form = body.card(padding = 16)
    form.label("接收范围", 16, accent, true)
    form.switchRow("私聊", "好友发消息时自动回复", d.rules.privateChat) { d.rules = d.rules.copy(privateChat = it) }
    form.rule()
    form.switchRow("群聊 @", "只回复明确 @ 机器人的消息", d.rules.groupAt) { d.rules = d.rules.copy(groupAt = it) }
    form.rule()
    val contextArea = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    form.switchRow("保存本机会话", "加密保留最近 120 次收发，关闭后清空", d.rules.history) {
        d.rules = d.rules.copy(history = it, context = it && d.rules.context)
        contextArea.visibility = if (it && d.model.provider != Provider.FIXED) View.VISIBLE else View.GONE
        if (!it) contextArea.findViewWithTag<android.widget.Switch>("context")?.isChecked = false
    }
    if (d.model.provider != Provider.FIXED) {
        form.put(contextArea)
        contextArea.rule()
        contextArea.switchRow("关联上下文", "附带同一会话近 30 分钟内最多 5 轮对话。配对电脑后也会使用相关事实。", d.rules.context) {
            d.rules = d.rules.copy(context = it)
        }.tag = "context"
        contextArea.visibility = if (d.rules.history) View.VISIBLE else View.GONE
    }
    form.rule()
    val limits = listOf(5, 10, 20, 30, 60, 120)
    form.option(R.drawable.ic_clock, "每分钟最多回复 " + d.rules.perMinute + " 条", "所有会话合计，超过后跳过新消息") {
        select("每分钟回复上限", limits.map { "$it 条" }) {
            d.rules = d.rules.copy(perMinute = limits[it])
            draw(keep = true)
        }
    }
    if (!d.editing) body.notice("启动后，请允许运行通知。你可以在通知中随时停止自动回复。", icon = R.drawable.ic_bell)
    val warning = body.col()
    fun finish(start: Boolean) {
        if (app.busy) return
        warning.removeAllViews()
        try { d.rules.validate() }
        catch (p: Problem) { ensureVisible(warning.notice(p.hint, 2)); return }
        storeDraft(d, start)
    }
    if (!d.editing) {
        val note = if (d.model.provider == Provider.FIXED) "请先停止电脑上的同一机器人。固定回复不调用模型。"
            else "请先停止电脑上的同一机器人。消息将发往模型服务商，可能产生费用。"
        dock.label(note, 12, sub, center = true)
    }
    if (!d.editing && !layout.narrow && !bigType) {
        val row = dock.row(8)
        row.col(weight = 1f).link("先保存，稍后启动", top = 0) { finish(false) }
        row.col(weight = 1f, start = 8).button("开启自动回复", 0) { finish(true) }
    } else {
        dock.button(if (d.editing) "保存回复规则" else "开启自动回复", if (d.editing) 0 else 8) { finish(!d.editing) }
        if (!d.editing) dock.link("先保存，稍后启动") { finish(false) }
    }
}

private fun MainActivity.storeDraft(d: Draft, start: Boolean) {
    val updated = d.toConfig()
    try { updated.validate() } catch (p: Problem) { toast(p.hint); return }
    val previous = app.config
    if (d.editing && previous == updated) {
        go(Page.OPTIONS)
        toast("已保存")
        return
    }
    val running = app.link.running
    val changedBot = previous != null && previous.account.appId != d.account.appId
    val reconnect = running && !changedBot && previous?.canApplyLive(updated.forStorage()) != true
    val dataRemoved = changedBot || (previous?.rules?.history == true && !d.rules.history &&
        (app.displayedTurns().isNotEmpty() || app.plugins.state.bindings.isNotEmpty() || app.plugins.state.scores.isNotEmpty()))
    fun commit() {
        if (app.busy) return
        app.save(updated, resume = running) { ok ->
            if (isDestroyed) return@save
            if (!ok) { toast("配置未保存，请检查本机存储。"); draw(); return@save }
            go(if (d.editing && !changedBot) Page.OPTIONS else Page.HOME)
            if (start && !running && !changedBot) launchBot()
            if (d.editing) toast(when {
                changedBot -> "已更换机器人。请点「启动自动回复」连接新账号。"
                reconnect && app.link.running -> "配置已保存，正在重新连接。"
                else -> "已保存"
            })
        }
    }
    if (dataRemoved || reconnect) {
        val message = listOfNotNull(
            if (changedBot) "AppID 将从 ${previous.account.appId.masked()} 改为 ${updated.account.appId.masked()}。本机会话、知识库、战绩和专属人设绑定将被清空，插件将重置。"
            else if (dataRemoved) "关闭本机会话会清空之前的会话、上下文、战绩和专属人设绑定。" else null,
            if (changedBot && app.linked.state != null) "本机还将清除电脑配对和待同步更改。请在原电脑上解除配对。" else null,
            if (changedBot) "保存后会停止旧机器人并关闭开机恢复。请在工作台手动启动新机器人。"
            else if (reconnect) "保存后会重新连接 QQ，正在处理的回复可能中断。" else null,
        ).joinToString("\n")
        ask(if (changedBot) "更换 QQ 机器人？" else "保存这些修改？", message,
            if (changedBot) "确认更换" else "确认保存") { commit() }
    } else commit()
}
