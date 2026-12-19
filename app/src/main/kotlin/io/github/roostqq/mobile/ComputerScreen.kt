package io.github.roostqq.mobile

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager

internal const val REQUEST_LINK = 105
internal const val REQUEST_SCAN = 106
internal enum class LinkAction { SCAN, PAIR, SYNC }

/** Kept in the current activity only. Never saved in a Bundle or put in the app's preferences. */
internal class PairingDraft {
    var manual = false
    var address = ""
    var secret = ""
    var submitted = false
    var intent: LinkAction? = null
    var invitation: Invitation? = null
}

private fun MainActivity.allowLink(action: LinkAction) {
    if (app.busy || app.coordinator.syncing) return
    route.pairing.intent = action
    val permissions = buildList {
        if (Build.VERSION.SDK_INT >= 37 && !app.lanPermission()) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        if (action == LinkAction.SCAN && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            add(Manifest.permission.CAMERA)
    }
    if (permissions.isEmpty()) continueLink()
    else requestPermissions(permissions.toTypedArray(), REQUEST_LINK)
}

@Suppress("DEPRECATION")
internal fun MainActivity.continueLink() {
    val draft = route.pairing
    val action = draft.intent
    draft.intent = null
    if (route.page != Page.COMPUTER || app.busy) return
    when (action) {
        LinkAction.SCAN -> {
            try { startActivityForResult(Intent(this, LinkScannerActivity::class.java), REQUEST_SCAN) }
            catch (_: Exception) { toast("相机暂时无法打开，请用手动配对。") }
        }
        LinkAction.PAIR -> draft.invitation?.let {
            draft.invitation = null
            draft.submitted = true
            hideKeyboard()
            app.coordinator.pair(it)
        }
        LinkAction.SYNC -> app.coordinator.manual()
        null -> Unit
    }
}

internal fun MainActivity.connectComputer(text: String) {
    val invitation = try { Invitation.parse(text) }
    catch (e: Problem) { toast(e.hint); return }
    if (app.linked.state != null || route.page != Page.COMPUTER) return
    ask("与 " + invitation.ip + " 配对？",
        "请确认二维码或配对信息来自自己的电脑。配对后自动双向同步长期事实" +
            (if (app.config?.rules?.history == true) "和最近 30 分钟的文字问答" else "") +
            "。使用模型回复时，相关记忆可作为上下文发送给已配置的模型。", "配对并同步") {
        route.pairing.invitation = invitation
        allowLink(LinkAction.PAIR)
    }
}

private fun MainActivity.changeLink(note: String = "", sync: Boolean = false, edit: LinkedMemory.() -> Unit) {
    app.editLink(edit) { result ->
        if (!isVisible()) return@editLink
        val problem = result.exceptionOrNull()
        if (problem != null) toast((problem as? Problem)?.hint ?: "本机保存失败，请检查存储空间。")
        else if (note.isNotEmpty()) toast(note)
        draw(keep = true)
        if (problem == null && sync && app.linked.state?.computer?.automatic == false) allowLink(LinkAction.SYNC)
    }
}

private fun MainActivity.choosePersonaSource() {
    AlertDialog.Builder(this)
        .setTitle("以哪一端的人格为准？")
        .setMessage("选中的默认人格会应用到另一端。以后任一端修改都会同步，两端都改过时会再询问。专属人设、工具权限和密钥不会同步。")
        .setPositiveButton("使用电脑人格") { _, _ -> changeLink(sync = true) { persona("pc") } }
        .setNegativeButton("使用手机人格") { _, _ -> changeLink(sync = true) { persona("phone") } }
        .setNeutralButton("取消", null).show()
}

internal fun MainActivity.showComputer() = with(ui) {
    val config = app.config
    val state = app.linked.state
    val coordinator = app.coordinator
    if (app.linkReadError) {
        body.notice("暂时无法读取联动数据。重新解锁手机后再试，其他本机功能不受影响。", 2)
        body.button("重新读取") { app.load(); draw() }
        body.link("清除本机联动数据", color = danger) {
            ask("清除联动数据？", "本机的配对信息、未同步更改和电脑记忆副本将被清除。请在电脑上也解除配对。", "清除") {
                changeLink { unpair() }
            }
        }
        return@with
    }
    if (config == null) {
        body.hero("先连接机器人", "在手机和电脑上配置同一个 QQ 机器人，再配对两台设备。", true)
        body.button("打开配置向导") { configure() }
        return@with
    }
    val busy = coordinator.syncing || app.busy
    if (state == null) {
        val draft = route.pairing
        if (!busy) draft.submitted = false
        body.hero("和电脑共享记忆", "两台设备连上同一局域网，就能接着上次的话题聊。", true)
        val card = body.card()
        card.label("在电脑上打开配对码", 16, ink, true)
        card.label("打开桌面版「设置 → 手机联动」，点「配对手机」。两端须使用同一机器人的 AppID。", 14, sub, top = 7)
        if (coordinator.message.isNotEmpty()) card.notice(coordinator.message, if (busy) 0 else 1)
        if (!busy) {
            card.button("扫码配对", icon = R.drawable.ic_computer) { allowLink(LinkAction.SCAN) }
            if (!draft.manual) card.link("手动输入配对信息") { draft.manual = true; draw(keep = true) }
            else {
                card.rule(top = 15)
                val address = card.field("电脑地址或完整配对信息", "例如 192.168.1.8:51608", draft.address, max = 150) {
                    draft.address = it
                }
                val code = card.field("校验字符和 6 位数字", "粘贴完整配对信息时可留空", draft.secret,
                    secret = true, max = 64) { draft.secret = it }
                address.nextFocusForwardId = code.id
                card.button("手动配对", primary = false) {
                    val value = draft.address.trim()
                    connectComputer(if (value.startsWith("ROOST1", true)) value else value + ":" + draft.secret)
                }
            }
        }
        body.notice("只扫描自己电脑显示的二维码。相机仅用于本机识别，不会保存或上传画面。", icon = R.drawable.ic_lock)
    } else {
        route.pairing = PairingDraft()
        val peer = state.computer
        val matches = peer.matches(config)
        val card = body.card(4)
        val heading = card.row()
        heading.pic(R.drawable.ic_computer, 26)
        heading.label(peer.ip, 17, ink, true, weight = 1f, start = 10)
        heading.chip(if (!matches && !peer.syncPersona) "已暂停" else if (peer.automatic) "自动同步" else "手动同步")
        card.label("上次成功同步 · " + moment(state.last, "等待首次同步"), 13, sub, top = 11)
        card.label("长期事实 " + state.visibleFacts().size + " 条  ·  电脑问答 " + app.linked.remote(config).size + " 轮", 14, ink, top = 7)
        if (state.changes.isNotEmpty()) card.label("本机有 " + state.changes.size + " 项更改待同步", 13, amber, top = 6)
        if (coordinator.message.isNotEmpty()) card.notice(coordinator.message, if (busy) 0 else 1)
        else if (!matches && !peer.syncPersona) card.notice("人设已切换。请开启人格同步，或切回配对时的人设。", 1)
        if ((matches || peer.syncPersona) && !busy) card.button("立即同步", icon = R.drawable.ic_refresh) { allowLink(LinkAction.SYNC) }
        card.switchRow("自动同步", "打开 Roost 或运行机器人时自动同步。关闭后，可在手机上手动同步。", peer.automatic) {
            changeLink { automatic(it) }
        }.isEnabled = !busy && (matches || peer.syncPersona)
        card.rule(top = 12)
        card.label("同步人格", 16, ink, true, top = 12)
        card.label(if (peer.syncPersona) "手机当前人格 · " + config.model.personaLabel +
            if (config.model.provider == Provider.FIXED) "。固定回复不受影响。" else ""
            else "默认关闭。请先在电脑「设置 → 手机联动」允许同步人格。", 14, sub, top = 6)
        if (!busy) {
            if (peer.syncPersona) {
                card.link("选择以哪端为准") { choosePersonaSource() }
                card.link("关闭人格同步") { changeLink("已保留当前人格。", sync = true) { persona("off") } }
            } else card.button("开启人格同步", primary = false) { choosePersonaSource() }
        }
        if (!app.lanPermission()) card.link("打开系统应用权限") { systemSettings() }
        if (matches) {
            val data = body.card(12, 14)
            data.option(R.drawable.ic_notes, "长期记忆", "查看、添加或归档两端的事实") { openFacts() }
            if (config.rules.history) {
                data.rule(50)
                data.option(R.drawable.ic_chats, "近期对话", "查看标有「来自电脑」的问答") { go(Page.CHATS) }
            }
            if (state.clipped > 0) body.notice("仅同步最近的 1,000 条事实，另有 " + state.clipped + " 条保留在电脑。", 1)
            if (state.declined.isNotEmpty()) {
                body.notice("电脑未接受 " + state.declined.size + " 项更改。请检查会话是否已在电脑出现、记忆容量和屏蔽规则，然后点「立即同步」重试。", 1)
                body.link("放弃未接受的更改", color = danger) {
                    ask("放弃这些更改？", "仅丢弃上次被电脑拒绝的更改，恢复为电脑上的记录。", "放弃") {
                        changeLink { discardDeclined() }
                    }
                }
            }
        }
        if (!busy) body.link("解除配对", top = 12, color = danger) {
            ask("解除与电脑的配对？",
                "将清除手机上的联动副本和 " + state.changes.size + " 项待同步更改。本机会话和电脑记忆库中的事实会保留。", "解除配对") {
                coordinator.unpair()
            }
        }
    }
    body.section("同步范围")
    body.label("长期事实按通用、私聊和群共享分开保存。人格同步仅限默认人设。日记、关系图、账号密钥和插件设置留在原设备。", 14, sub, top = 7)
    body.label(if (config.rules.history) "只同步最近 30 分钟内、已送达的普通文字问答。同一群的不同成员分开，每人最多 5 轮，合计最多 60 轮。"
        else "已关闭本机会话保存，仅同步长期事实。", 14, sub, top = 8)
    if (!config.rules.context) body.label("本机未启用模型上下文，联动记忆暂不用于模型回复。", 13, sub, top = 7)
    body.notice("同一机器人请只在一端开启自动回复，以免重复回复。同步不需要启动手机机器人。", 1)
}

internal fun MainActivity.openFacts(room: String = "all", scene: String = "ALL") {
    route.factsFrom = if (route.page == Page.THREAD) Page.THREAD else Page.COMPUTER
    route.factRoom = room
    route.factScene = scene
    route.factLimit = 24
    go(Page.FACTS)
}

private fun MainActivity.addFact(scope: String) = with(ui) {
    val room = route.factRoom
    val scene = route.factScene
    val content = column().apply { pad(21, 6) }
    val value = content.field("记忆内容", "用一句话记录，最多 200 字", "", max = 200) {}
    content.label(when (scene) {
        "ALL" -> "通用事实会用于所有私聊和群聊。个人信息请从对应会话添加。"
        "MENTION" -> "同一群内的其他成员也可能在回复中看到这条事实。"
        else -> "这条事实只用于此私聊。"
    }, 13, if (scene == "DIRECT") sub else amber, top = 10)
    dialog?.dismiss()
    val prompt = AlertDialog.Builder(this@addFact, if (dark) android.R.style.Theme_Material_Dialog_Alert
        else android.R.style.Theme_Material_Light_Dialog_Alert)
        .setTitle("添加" + scope + "事实").setView(content)
        .setPositiveButton("添加", null).setNegativeButton("取消", null).create()
    dialog = prompt
    prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    prompt.show()
    prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val text = value.text.toString().trim()
        if (text.isBlank() || text.any { it.isISOControl() }) value.error = "请输入一行文字。"
        else if (app.busy || app.coordinator.syncing) toast("正在同步，请稍后再试。")
        else {
            prompt.dismiss()
            changeLink("已保存在手机") { add(room, scene, text) }
        }
    }
    value.requestFocus()
}

internal fun MainActivity.showFacts() = with(ui) {
    val state = app.linked.state
    if (state == null || app.config?.let(state.computer::matches) != true) {
        body.notice("当前配对不可用，请先检查电脑联动。", 1)
        return@with
    }
    val scope = when (route.factScene) { "ALL" -> "通用"; "DIRECT" -> "私聊"; else -> "本群共享" }
    val rows = state.visibleFacts().filter { route.factScene == "ALL" || it.room == route.factRoom }
    body.label(if (route.factScene == "ALL") "共 " + rows.size + " 条事实。进入具体会话，可为一段私聊或一个群单独添加记忆。"
        else "仅显示" + scope + "事实，通用事实可在「电脑联动」中管理。", 14, sub, top = 6)
    body.button("添加" + scope + "事实", icon = R.drawable.ic_notes) { addFact(scope) }
    if (state.changes.isNotEmpty()) body.notice("待同步 " + state.changes.size + " 项" +
        if (state.computer.automatic) "，电脑在线时会自动尝试。" else "，请返回电脑联动页点「立即同步」。")
    if (rows.isEmpty()) body.label("暂时没有" + (if (route.factScene == "ALL") "" else scope) + "事实", 15, dim, top = 28, center = true)
    for (fact in rows.take(route.factLimit)) {
        val card = body.card(11, 15)
        val change = state.changes.firstOrNull { it.fact.id == fact.id }
        val row = card.row()
        row.chip(fact.title())
        row.push()
        if (change == null) row.link("归档", 0, sub) {
            ask("在两端归档这条事实？", "同步后这条" + fact.title() + "事实将从手机移除，并在电脑记忆库中归档。", "归档") {
                changeLink { archive(fact) }
            }
        }
        else row.label(if (change.key in state.declined) "电脑未接受" else "待同步", 13, amber)
        card.label(fact.text, 15, ink, top = 7)
        card.label(moment(fact.at), 12, dim, top = 7)
    }
    if (rows.size > route.factLimit) body.link("查看更多事实") { route.factLimit += 24; draw(keep = true) }
}
