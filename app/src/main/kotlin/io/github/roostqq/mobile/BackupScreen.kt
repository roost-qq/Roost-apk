package io.github.roostqq.mobile

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.ScrollView

private const val EXPORT_DATA = 714
private const val IMPORT_DATA = 715

internal class BackupResult(val before: LocalSnapshot, val next: LocalSnapshot?, val error: String?)

// Kept only in the in-memory route. A redraw cannot cancel a document operation,
// and a stopped Activity is detached until the next visible instance can receive it.
internal class BackupTask(
    private val submit: (Runnable) -> Unit = { Thread(it, "roost-backup").start() },
    private val post: (Runnable) -> Unit = { Handler(Looper.getMainLooper()).post(it) },
) {
    private var receiver: ((BackupResult) -> Unit)? = null
    private var pending: BackupResult? = null
    var busy = false
        private set

    fun attach(done: (BackupResult) -> Unit) {
        receiver = done
        deliver()
    }

    fun detach() { receiver = null }

    private fun deliver() {
        val done = receiver ?: return
        val result = pending ?: return
        pending = null
        busy = false
        done(result)
    }

    fun start(before: LocalSnapshot, save: Boolean, password: CharArray,
              work: (CharArray) -> LocalSnapshot?): Boolean {
        if (busy) {
            password.fill('\u0000')
            return false
        }
        busy = true
        try {
            submit(Runnable {
                val result = try {
                    BackupResult(before, work(password), null)
                } catch (e: Exception) {
                    BackupResult(before, null, (e as? Problem)?.hint ?: if (save) "未能写入备份，请检查文件和存储空间。"
                        else "未能验证备份，请检查文件和口令。本机数据未更改。")
                } finally { password.fill('\u0000') }
                post(Runnable { pending = result; deliver() })
            })
        } catch (_: Exception) {
            password.fill('\u0000')
            busy = false
            return false
        }
        return true
    }
}

@Suppress("DEPRECATION")
internal fun MainActivity.chooseBackup() {
    if (route.backup.busy) { toast("上一次备份操作还在处理中。"); return }
    runCatching { app.snapshot() }.onFailure { toast(it.hint()); return }
    select("本机加密备份", listOf("导出备份文件", "从文件恢复")) { index ->
        val save = index == 0
        val request = Intent(if (save) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(if (save) "application/octet-stream" else "*/*")
        if (save) request.putExtra(Intent.EXTRA_TITLE, "Roost-" + System.currentTimeMillis() + ".roostbackup")
        runCatching { startActivityForResult(request, if (save) EXPORT_DATA else IMPORT_DATA) }
            .onFailure { toast("未找到系统文件选择器。") }
    }
}

internal fun MainActivity.handleBackupFile(code: Int, uri: Uri?): Boolean {
    if (code != EXPORT_DATA && code != IMPORT_DATA) return false
    if (uri == null || uri.scheme != "content") { toast("未选择有效文件。"); return true }
    val save = code == EXPORT_DATA
    val fields = ui.column()
    val password = with(ui) {
        fields.pad(20, 8)
        fields.label(if (save) "含近期会话和人设。请妥善保管文件和口令，忘记口令无法恢复。"
            else "请使用原口令。验证通过后可预览并确认，当前密钥和设备配对会保留。")
        fields.field("备份口令", "10 至 128 个字符", "", secret = true, max = 128) {}
    }
    val confirm = if (save) with(ui) { fields.field("确认口令", "再次输入", "", secret = true, max = 128) {} } else null
    dialog?.dismiss()
    val popup = AlertDialog.Builder(this).setTitle(if (save) "加密导出" else "验证备份")
        .setView(ScrollView(this).apply { addView(fields) }).setPositiveButton("继续", null)
        .setNegativeButton("取消", null).create()
    dialog = popup
    popup.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    popup.setOnDismissListener { password.text.clear(); confirm?.text?.clear() }
    popup.show()
    popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        if (password.length() < 10 || password.text.isBlank()) { toast("请填写至少 10 个字符的口令。"); return@setOnClickListener }
        if (confirm != null && !android.text.TextUtils.equals(confirm.text, password.text)) {
            toast("两次输入的口令不一致。"); return@setOnClickListener
        }
        val before = runCatching { app.snapshot() }.getOrElse { toast(it.hint()); return@setOnClickListener }
        val pass = CharArray(password.length()) { index -> password.text[index] }
        popup.dismiss()
        val resolver = applicationContext.contentResolver
        val started = route.backup.start(before, save, pass) { secret ->
            if (save) {
                val bytes = PortableBackup.seal(PortableBackup.export(before), secret)
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                null
            } else {
                val bytes = checkNotNull(resolver.openInputStream(uri)).use(PortableBackup::read)
                PortableBackup.restore(PortableBackup.open(bytes, secret), before)
            }
        }
        toast(if (!started) "暂时无法开始，请稍后重试。" else if (save) "正在加密备份…" else "正在核对备份…")
    }
    return true
}

internal fun MainActivity.showBackupResult(result: BackupResult) {
    result.error?.let { toast(it); return }
    val next = result.next
    if (next == null) { toast("已加密导出，未包含账号密钥和配对凭据。"); return }
    val history = if (next.config.rules.history) "开启会话保存" else "关闭会话保存"
    ask("确认恢复到当前机器人？",
        "将$history，替换回复规则、模型选项与人设、插件设置及 " + next.plugins.bindings.size +
            " 条专属绑定。合并后保留最近 " + next.book.turns.size + " 条本机会话记录、" +
            (next.link?.visibleFacts()?.size ?: 0) + " 条事实。新增事实只保留在本机。不会发送 QQ 消息。",
        "确认恢复") {
        app.restoreData(result.before, next) { ok ->
            if (!isDestroyed) {
                toast(if (ok) "已恢复。请核对配置后启动机器人。" else "未能完成恢复，请检查本机数据和同步状态。")
                if (ok) go(Page.OPTIONS)
            }
        }
    }
}
