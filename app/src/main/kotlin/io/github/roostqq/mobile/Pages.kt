package io.github.roostqq.mobile

import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun moment(at: Long, none: String = "暂无记录"): String {
    if (at <= 0L) return none
    val format = if (dayOf(at) == dayOf(System.currentTimeMillis())) "HH:mm:ss" else "MM-dd HH:mm"
    return SimpleDateFormat(format, Locale.CHINA).format(Date(at))
}
private fun Turn.name(): String = (if (scene == Scene.DIRECT) "私聊" else "群聊") + " · " + thread.take(5).uppercase(Locale.ROOT)
private fun Turn.preview(): String = text.replace('\n', ' ').limit(100)

private fun MainActivity.showRetryCountdown(link: Link) = with(ui) {
    if (link.retryAtElapsed == null) return@with
    val counter = body.label("", 14, sub, top = 8, center = true)
    fun tick() {
        if (!isVisible() || !counter.isAttachedToWindow || !counter.isShown || app.link != link) return
        val remaining = link.retryRemaining(SystemClock.elapsedRealtime()) ?: return
        val seconds = (remaining + 999) / 1000
        counter.text = when {
            seconds >= 60 -> "${seconds / 60} 分 ${seconds % 60} 秒后自动重连"
            seconds > 0 -> "$seconds 秒后自动重连"
            else -> "即将重连…"
        }
        if (seconds > 0) counter.postDelayed({ tick() }, minOf(remaining, 1000L))
    }
    counter.post { tick() }
}

internal fun MainActivity.home() = with(ui) {
    val config = app.config
    val link = app.link
    val book = app.ledger.book
    val stats = book.stats.today()
    if (config == null) {
        body.hero("欢迎使用", "在手机上运行你的\nQQ 机器人")
        body.button("连接 QQ 机器人", icon = R.drawable.ic_bot) { configure() }
        body.section("开始前准备")
        val intro = body.optionCard()
        intro.option(R.drawable.ic_bot, "QQ 官方机器人", "用 QQ 授权，或填写已有的 AppID 和 AppSecret。")
        intro.rule(52)
        intro.option(R.drawable.ic_spark, "选择回复方式", "用模型对话，也可以先用固定文案测试，无需 API Key。")
        intro.rule(52)
        intro.option(R.drawable.ic_bell, "用手机保持在线", "启动后允许后台运行。电脑上的同一机器人请先停止。") { go(Page.BACKGROUND) }
        return@with
    }
    val online = link.phase == Phase.ONLINE
    val mainTitle = when (link.phase) {
        Phase.ONLINE -> "机器人在线"
        Phase.STARTING -> "正在连接"
        Phase.RETRYING -> "正在重连"
        Phase.ERROR -> link.title
        Phase.STOPPED -> "已准备好"
    }
    val caption = when (link.phase) {
        Phase.ONLINE -> (link.botName.ifBlank { "QQ 机器人" }).limit(16) + "\n正在接收" + when {
            !config.rules.groupAt -> "私聊"
            !config.rules.privateChat -> "群 @"
            else -> "私聊与群 @"
        }
        Phase.STARTING -> "正在验证凭据并订阅消息。"
        Phase.RETRYING -> "暂时无法接收新消息。"
        Phase.ERROR -> if (link.takenOver) "已暂停自动重连，避免反复掉线。" else "自动回复已暂停。"
        Phase.STOPPED -> "自动回复已停止\n启动后可接收新消息。"
    }
    val stateColor = when (link.phase) {
        Phase.ONLINE -> accent
        Phase.STARTING, Phase.RETRYING -> amber
        Phase.ERROR -> if (link.takenOver) amber else danger
        Phase.STOPPED -> dim
    }
    body.hero(mainTitle, caption, account = "QQ  " + config.account.appId.masked(), dot = stateColor)
    if (link.phase == Phase.ERROR || link.phase == Phase.RETRYING) body.notice(
        if (link.takenOver) "点“重新连接”即可在手机上接收消息，其他设备会下线。" else link.detail,
        if (link.phase == Phase.ERROR && !link.takenOver) 2 else 1)
    showRetryCountdown(link)
    if (link.running) {
        if (link.canRetryNow) {
            body.button("立即重连", 12, icon = R.drawable.ic_refresh) { app.service?.retryNow() }
            body.link("停止自动回复", 2, sub) { app.stop() }
        } else body.button("停止自动回复", 12, primary = false, icon = R.drawable.ic_power) { app.stop() }
    } else {
        val retry = link.phase == Phase.ERROR
        body.button(if (retry) "重新连接" else "启动自动回复", 12,
            icon = if (retry) R.drawable.ic_refresh else R.drawable.ic_power) { launchBot() }
    }
    showSetupReminders(config)
    showLinkOverview()
    showReleaseNotice()
    if (link.running && !notificationsOn()) {
        val notice = body.card(top = 12, padding = 12, color = warm, radius = 16)
        notice.label("通知已关闭，后台运行时不易看到状态。", 13, amber)
        notice.link("打开通知设置", color = amber) { openNotificationSettings() }
    }

    val counters = body.card(16)
    val title = counters.row()
    title.label("今日收发", 16, ink, true, weight = 1f)
    val status = "最近收信 " + moment(stats.lastReceived, "暂无")
    if (bigType || layout.narrow) counters.label(status, 12, sub, top = 5) else title.label(status, 12, sub)
    val values = if (layout.counterRows) counters.col(8) else counters.row(14)
    listOf("收到消息" to stats.incoming, "确认回复" to stats.sent, "异常与跳过" to stats.issues).forEachIndexed { i, pair ->
        val color = if (i == 2 && pair.second > 0) amber else ink
        if (layout.counterRows) {
            val row = values.row(4)
            row.label(pair.first, 14, sub, weight = 1f)
            row.label(pair.second.toString(), 17, color, true)
        } else {
            if (i != 0) values.put(View(ctx).apply { setBackgroundColor(edge) }, 1, 34)
            val cell = values.col(weight = 1f)
            cell.label(pair.second.toString(), 24, color, true, center = true)
            cell.label(pair.first, 12, sub, top = 4, center = true)
        }
    }
    if (stats.note.isNotBlank()) counters.notice(stats.note, 1)
    counters.rule(top = 15)
    counters.option(R.drawable.ic_spark, config.model.label,
        "每分钟最多回复 " + config.rules.perMinute + " 条" +
            if (config.model.provider != Provider.FIXED && config.model.persona != null)
                "\n人设 · " + config.model.personaLabel else "") { configure(1) }
    counters.setPadding(counters.paddingLeft, counters.paddingTop, counters.paddingRight, dp(2))

    body.section("最近会话", end = "查看全部") { go(Page.CHATS) }
    val recent = body.optionCard(1)
    val turns = app.displayedTurns().distinctBy { it.thread }.take(3)
    if (!config.rules.history) {
        recent.option(R.drawable.ic_lock, "本机会话已关闭", "仍然统计收发数量，不保留文字。") { configure(2) }
    } else if (turns.isEmpty()) {
        recent.option(R.drawable.ic_chats, "还没有收到消息", if (online) "用另一账号发一条新私聊，或在测试群里 @ 机器人。" else "启动后，收到的消息会显示在这里。")
    } else threadRows(recent, turns)
    body.link("收不到消息？查看连接诊断", top = 9) { go(Page.DIAGNOSTICS) }
}

private fun MainActivity.threadRows(parent: LinearLayout, list: List<Turn>) = with(ui) {
    list.forEachIndexed { index, turn ->
        if (index > 0) parent.rule(51)
        val row = parent.row().apply { pad(1, 13) }
        row.pic(if (turn.scene == Scene.DIRECT) R.drawable.ic_user else R.drawable.ic_group, 41, accent, pad = 10).apply {
            background = rounded(pale, 14)
        }
        val details = row.col(weight = 1f, start = 12)
        val head = details.row()
        head.label(turn.name(), 15, ink, true, weight = 1f, lines = 1)
        if (bigType) details.label(moment(turn.at), 12, dim, top = 4) else head.label(moment(turn.at), 12, dim)
        details.label(turn.preview(), 14, sub, top = 5, lines = 2)
        details.label(if (turn.fromDesktop) "来自电脑" else turn.stage.label, 12, if (turn.stage == Stage.SENT) accent else amber, top = 5)
        row.tap {
            route.thread = turn.thread
            go(Page.THREAD)
        }
    }
}

private data class TurnRow(val turn: Turn, val separator: Boolean)

// Rows are scoped to a single page. A completed reply replaces just its pending
// row. Neither selecting text nor an unrelated heartbeat recreates the list.
private fun MainActivity.patchTurns(parent: LinearLayout, turns: List<Turn>, separators: Boolean = false,
                                    render: (LinearLayout, Turn) -> Unit) = with(ui) {
    val old = (0 until parent.childCount).associate { index ->
        val row = requireNotNull(parent.getChildAt(index))
        (row.tag as TurnRow) to row
    }
    val keys = turns.mapIndexed { i, turn -> TurnRow(turn, separators && i > 0) }
    val keep = keys.toSet()
    for ((key, row) in old) if (key !in keep) parent.removeView(row)
    keys.forEachIndexed { index, key ->
        val row = old[key] ?: column().apply {
            tag = key
            if (key.separator) rule(51)
            render(this, key.turn)
        }
        if (parent.getChildAt(index) !== row) {
            if (row.parent === parent) parent.removeView(row)
            parent.addView(row, index)
        }
    }
}

internal fun visibleChats(turns: List<Turn>, filter: Int): List<Turn> = turns.filter {
    filter == 0 || filter == 1 && it.scene == Scene.DIRECT || filter == 2 && it.scene == Scene.MENTION
}.distinctBy { it.thread }

internal fun MainActivity.chats(clear: View) = with(ui) {
    val saved = app.config
    clear.visibility = View.GONE
    if (saved == null || !saved.rules.history) {
        body.hero(if (saved == null) "尚未接入" else "会话未保存",
            if (saved == null) "连接 QQ 后，在这里查看收发记录。" else "可在回复规则里开启本机会话。", true)
        body.button(if (saved == null) "开始配置" else "打开回复规则") { configure(if (saved == null) 0 else 2) }
        return@with
    }
    body.tabs(listOf("全部", "私聊", "群 @"), route.filter, 2) { route.filter = it; refreshContent?.invoke() }
    val empty = body.col()
    empty.hero("暂无会话", "来一条私聊或群 @ 后，就能看到收发结果。", top = 15)
    empty.label("只显示机器人接收的消息，不读取个人 QQ 聊天记录。", 13, dim, top = 14, center = true)
    empty.link("查看连接诊断") { go(Page.DIAGNOSTICS) }
    val note = body.label("以本机代号区分会话。群内不同成员分开显示。", 13, dim, top = 15)
    val list = body.card(12, 14)
    list.setPadding(dp(14), dp(3), dp(14), dp(3))
    var previous: List<Turn>? = null
    fun refresh() {
        val all = app.displayedTurns()
        clear.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        val items = visibleChats(all, route.filter)
        if (previous == items) return
        previous = items
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        note.visibility = list.visibility
        patchTurns(list, items, separators = true) { row, turn -> threadRows(row, listOf(turn)) }
    }
    refreshContent = ::refresh
    refresh()
}

internal fun MainActivity.thread() = with(ui) {
    val header = body.col()
    val rows = body.col()
    var previous: List<Turn>? = null
    var paired = false
    fun refresh() {
        val turns = app.displayedTurns().filter { it.thread == route.thread }.reversed()
        val linked = app.linked.state != null
        if (previous == turns && paired == linked) return
        val initial = previous == null
        previous = turns
        paired = linked
        fun render() {
            header.removeAllViews()
            val last = turns.lastOrNull()
            if (last == null) header.label("这段会话已清理。", 15, sub, top = 20, center = true)
            else {
                header.label(last.name(), 14, sub, true, 5, center = true)
                if (linked && last.factRoom().isNotEmpty()) {
                    header.link(if (last.scene == Scene.DIRECT) "管理这段私聊的记忆" else "管理本群共享记忆") {
                        openFacts(last.factRoom(), last.scene.name)
                    }
                }
            }
            patchTurns(rows, turns) { row, turn -> renderTurn(row, turn) }
        }
        if (initial) render() else updateThreadRows(rows, ::render)
    }
    refreshContent = ::refresh
    refresh()
}

private fun MainActivity.renderTurn(row: LinearLayout, turn: Turn): Unit = with(ui) {
    row.label(moment(turn.at), 12, dim, top = 19, center = true)
    val inbound = row.row(9)
    val received = inbound.col(end = 42).apply { background = rounded(paper, 16, edge); pad(14, 12) }
    received.label(turn.text, 15, ink).setTextIsSelectable(true)
    if (turn.answer.isNotBlank()) {
        val sent = row.row(9).col(start = 42).apply { background = rounded(pale, 16); pad(14, 12) }
        sent.label(turn.answer, 15, ink).setTextIsSelectable(true)
    }
    val statusRow = row.row(6)
    statusRow.gravity = Gravity.END
    val via = when {
        turn.contextKey.startsWith("scope:") -> Plugin.SCOPE.title
        turn.contextKey == "plugin:help" -> "插件指令"
        turn.contextKey.startsWith("plugin:") ->
            Plugin.entries.find { it.id == turn.contextKey.substringAfter(':') }?.title
        else -> null
    }
    if (via != null) statusRow.label("$via  ·  ", 12, sub)
    statusRow.label(if (turn.fromDesktop) "来自电脑" else turn.stage.label, 12, if (turn.stage == Stage.SENT) accent else amber)
    if (turn.hint.isNotEmpty()) row.notice(turn.hint, 1, 5)
}

internal fun MainActivity.options() = with(ui) {
    val config = app.config
    if (config == null) {
        body.hero("配置机器人", "几步即可开始接收 QQ 消息。", true)
        body.button("开始配置", icon = R.drawable.ic_bot) { configure() }
        body.optionCard(14).option(R.drawable.ic_personas, "人设库", "先选人设，再配置机器人和模型") { openPersonas() }
    } else {
        body.section("机器人与回复", top = 4)
        val bot = body.optionCard()
        bot.option(R.drawable.ic_bot, "QQ 机器人", "AppID " + config.account.appId.masked() + "   ·   " + app.link.title) { configure() }
        bot.rule(52)
        val testState = when (config.modelState) {
            CheckState.LOCAL -> ""
            CheckState.UNTESTED -> "  ·  待测试"
            CheckState.CHANGED -> "  ·  配置已更改"
            CheckState.FAILED -> "  ·  测试失败"
            CheckState.PASSED -> "  ·  上次测试通过"
        }
        bot.option(R.drawable.ic_spark, "回复方式", config.model.label + testState) { configure(1) }
        bot.rule(52)
        bot.option(R.drawable.ic_personas, "人设库", if (config.model.provider == Provider.FIXED)
            "固定回复未启用人设" else "当前 · " + config.model.personaLabel) { openPersonas() }
        bot.rule(52)
        val scene = listOfNotNull("私聊".takeIf { config.rules.privateChat }, "群 @".takeIf { config.rules.groupAt }).joinToString("、")
        bot.option(R.drawable.ic_chats, "回复规则", scene + "  ·  每分钟 " + config.rules.perMinute + " 条") { configure(2) }
    }
    body.section("运行与数据")
    val prefs = body.optionCard()
    prefs.option(R.drawable.ic_computer, "电脑联动", app.linked.state?.let {
        if (config == null || !it.computer.matches(config)) "联动已暂停 · 请检查配对时的人设"
        else if (it.changes.isNotEmpty()) "有 " + it.changes.size + " 项更改待同步"
        else if (!it.computer.automatic) "手动同步  ·  " + moment(it.last, "等待首次同步")
        else "自动同步  ·  " + moment(it.last, "等待首次同步")
    } ?: "配对 Roost Desktop，同步长期记忆和近期对话") { go(Page.COMPUTER) }
    prefs.rule(52)
    val boot = if (app.restoreOnBoot) "开机恢复已开启" else "开机恢复已关闭"
    prefs.option(R.drawable.ic_battery, "后台运行", boot + if (notificationsOn()) "  ·  通知已开启" else "  ·  通知已关闭") { go(Page.BACKGROUND) }
    prefs.rule(52)
    prefs.option(R.drawable.ic_refresh, "连接诊断", "检查连接、收信和发送结果") { go(Page.DIAGNOSTICS) }
    prefs.rule(52)
    prefs.option(R.drawable.ic_shield, "数据与隐私", "本机存储、清空会话与重置") { go(Page.PRIVACY) }
    showReleaseAndBackup()
    body.label("Android " + Build.VERSION.RELEASE + "  ·  文字消息版", 12, dim, top = 16, center = true)
}

internal fun MainActivity.diagnostics() = with(ui) {
    val config = app.config
    val link = app.link
    val stats = app.ledger.book.stats.today()
    val status = body.card(4)
    status.option(R.drawable.ic_bot, "QQ 网关 · " + link.title,
        link.detail.ifEmpty { if (config == null) "还没有配置机器人。" else "在工作台启动后才会订阅消息。" })
    if (link.phase == Phase.ONLINE) {
        status.rule(52)
        status.option(R.drawable.ic_clock, "本次连通时间  " + moment(link.since),
            "最近心跳确认  " + moment(app.lastPulse, "正在等待首次心跳"))
    }
    status.rule(52)
    status.option(R.drawable.ic_inbox, "最近收信", moment(stats.lastReceived))
    status.rule(52)
    status.option(R.drawable.ic_send, "最近一次已确认的回复", moment(stats.lastSent))
    if (stats.note.isNotBlank()) status.notice(stats.note, 1)
    showRetryCountdown(link)
    if (config != null && !app.readError) {
        if (link.canRetryNow) body.button("立即重连", 13) { app.service?.retryNow() }
        else if (!link.running) body.button("重新连接", 13) { launchBot() }
    }
    body.section("按现象排查")
    val guide = body.card(10)
    guide.label("无法上线", 16, ink, true)
    guide.label("检查 AppID 与 AppSecret，确认网络正常。若平台设置了 IP 白名单，切换到手机流量可能改变出口地址。", 14, sub, top = 6)
    guide.label("在线但没有收到消息", 16, ink, true, top = 16)
    guide.label("先停止电脑上的同一机器人，确认开放平台已开通群聊和私聊事件。沙箱机器人还要添加测试成员和群。再用非机器人账号发一条新文字，群里必须 @ 机器人。", 14, sub, top = 6)
    guide.label("有收信但没有回复", 16, ink, true, top = 16)
    guide.label("检查会话中的状态、回复上限和模型额度。可切换为固定回复，单独验证 QQ 通路。遇到「送达待确认」请先在 QQ 里核实。", 14, sub, top = 6)
    if (config != null) body.button("查看回复方式") { configure(1) }
    body.link("返回工作台") { go(Page.HOME) }
}

internal fun MainActivity.openNotificationSettings() = openPage(
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
)

internal fun MainActivity.backgroundHelp() = with(ui) {
    val power = getSystemService(PowerManager::class.java)
    body.hero("保持在线", "在工作台启动，切到其他应用后继续接收消息。", true)
    val settings = body.optionCard(top = 15)
    settings.switchRow("开机恢复在线", "重启并解锁手机后，尝试恢复上次在线的机器人。手动停止或被电脑接管后不会恢复。", app.restoreOnBoot) {
        app.restoreOnBoot = it
    }
    settings.rule()
    settings.option(R.drawable.ic_bell, "运行通知", if (notificationsOn()) "已开启，可在通知里重连或停止回复" else "未开启，可能看不到通知") { openNotificationSettings() }
    settings.rule(52)
    val battery = if (power.isIgnoringBatteryOptimizations(packageName)) "系统已允许不受限运行" else "可在应用耗电管理中允许后台运行"
    settings.option(R.drawable.ic_battery, "电池与后台权限", battery) { systemSettings() }
    settings.rule(52)
    settings.option(R.drawable.ic_power, "系统省电模式", if (power.isPowerSaveMode) "已开启，可能延迟消息" else "未开启") {
        openPage(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
    }
    body.section("锁屏后掉线？")
    val help = body.card(top = 10)
    help.label("1   允许通知", 15, ink, true)
    help.label("在系统设置里允许 Roost 发送通知，检查状态栏是否有运行通知。", 14, sub, top = 5)
    help.label("2   允许后台活动", 15, ink, true, top = 14)
    help.label("在应用耗电管理中选择「不限制」。部分机型还需允许后台联网、自启动，或在最近任务中锁定应用。持续运行会增加耗电。", 14, sub, top = 5)
    help.label("3   发一条新消息", 15, ink, true, top = 14)
    help.label("锁屏后请测试账号私聊机器人，若无回复，回到连接诊断查看收信时间。系统深度休眠或强制停止仍可能断开网络。", 14, sub, top = 5)
    body.notice("更新或重新打开应用时，仍会尝试恢复上次在线的机器人。若系统拦截了开机启动，请手动打开应用。", 0)
}

internal fun MainActivity.privacy() = with(ui) {
    val policy = body.card(4)
    policy.option(R.drawable.ic_lock, "本机加密", "使用 Android 系统密钥库加密凭据和会话，不参加系统云备份。卸载将移除这些数据。")
    policy.rule(52)
    policy.option(R.drawable.ic_send, "消息去向", "凭据分别交给 QQ 官方和你选择的模型服务。模型模式会发送文字、角色设定和已启用的上下文。固定回复不调用模型。")
    policy.rule(52)
    policy.option(R.drawable.ic_personas, "Roost 人设库", "打开人设库时从 GitHub 或 Gitee 同步目录，按需读取人设。搜索仅在本机进行。已选人设加密保存，浏览缓存不含账号或聊天内容。")
    policy.rule(52)
    policy.option(R.drawable.ic_plugins, "手机插件", "仅运行随安装包提供的代码。插件开关、知识库、战绩和绑定加密保存在本机。开启知识库后，机器人收到查询时会把匹配的原文回复给对方。")
    policy.rule(52)
    policy.option(R.drawable.ic_clock, "保留范围", "可保存最近 120 次收发。为防重发，还会保留有限的不可逆消息摘要、时间与统计。不会读取手机 QQ 的其他聊天。")
    policy.rule(52)
    policy.option(R.drawable.ic_computer, "电脑联动", "配对后加密同步长期事实和最近 30 分钟的文字问答。可选同步默认人格。模型会收到当前人格和启用的记忆。解绑清除联动副本，保留已应用的人格和电脑原有记忆。")
    val actions = body.card()
    actions.option(R.drawable.ic_personas, "清除人设缓存", "保留已选人设和自定义设定，其他已下载的人设需要重新联网获取") {
        if (working() || app.busy) return@option
        val library = app.personas
        async({ library.clear() }) { result ->
            toast(result.exceptionOrNull()?.hint("清理未完成，请稍后重试。") ?: "已清除缓存，当前人设不变")
        }
    }
    if (app.config != null) {
        actions.rule(52)
        actions.option(R.drawable.ic_trash, "清空会话与统计", "保留机器人配置和防重复记录", dangerAction = true) { confirmErase(false) }
        actions.rule(52)
        actions.option(R.drawable.ic_refresh, "重置本机数据", "停止自动回复并移除全部本机资料", dangerAction = true) { confirmErase(true) }
    }
}
