package io.github.roostqq.mobile

import android.content.Context
import android.content.Intent
import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val RELEASES = "https://github.com/roost-qq/Roost-apk/releases"
private const val FEED = "https://api.github.com/repos/roost-qq/Roost-apk/releases?per_page=30"

internal object PhoneReleases {
    private val pattern = Regex("""v?(\d{1,6})\.(\d{1,6})\.(\d{1,6})(?:-(alpha|beta|rc)\.(\d{1,6}))?""")
    private fun parts(tag: String): List<Int>? {
        val p = pattern.matchEntire(tag)?.groupValues ?: return null
        return listOf(p[1].toInt(), p[2].toInt(), p[3].toInt(),
            listOf("alpha", "beta", "rc", "").indexOf(p[4]), p[5].toIntOrNull() ?: 0)
    }
    fun ahead(tag: String, local: String): Boolean {
        val a = parts(tag) ?: return false
        val b = parts(local) ?: return false
        return a.indices.firstOrNull { a[it] != b[it] }?.let { a[it] > b[it] } ?: false
    }
    fun newest(list: JSONArray): String {
        var newest = ""
        for (i in 0 until list.length()) {
            val release = list.getJSONObject(i)
            val tag = release.text("tag_name")
            if (release.opt("draft") != false || parts(tag) == null) continue
            val assets = release.optJSONArray("assets") ?: continue
            val file = "roost-android-" + tag.removePrefix("v") + "-universal.apk"
            if ((0 until assets.length()).none { j ->
                    val a = assets.getJSONObject(j)
                    a.text("name") == file && a.text("state") == "uploaded"
                }) continue
            if (newest.isEmpty() || ahead(tag, newest)) newest = tag
        }
        return newest.also { require(it.isNotEmpty()) }
    }

    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(9, TimeUnit.SECONDS).build()
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean()
    fun check(context: Context, manual: Boolean, complete: () -> Unit) {
        if (BuildConfig.DEBUG) return
        val prefs = context.getSharedPreferences("release-check", Context.MODE_PRIVATE)
        val elapsed = System.currentTimeMillis() - prefs.getLong("checked", 0)
        val ttl = if (prefs.getBoolean("failed", false)) 3600000L else 86400000L
        if (!manual && (!prefs.getBoolean("auto", true) || elapsed in 0 until ttl)) return
        if (!running.compareAndSet(false, true)) return
        worker.execute {
            try {
                val result = runCatching {
                    val request = Request.Builder().url(FEED).header("User-Agent", "Roost-Android").build()
                    http.newCall(request).execute().use { response ->
                        check(response.isSuccessful)
                        val source = response.body.source()
                        require(!source.request(3_000_001))
                        newest(JSONArray(source.readUtf8()))
                    }
                }
                val edit = prefs.edit().putLong("checked", System.currentTimeMillis())
                    .putBoolean("failed", result.isFailure)
                result.getOrNull()?.let { edit.putString("tag", it) }
                edit.apply()
            } finally {
                running.set(false)
                complete()
            }
        }
    }
}

private val MainActivity.releasePrefs get() = getSharedPreferences("release-check", Context.MODE_PRIVATE)
private fun MainActivity.newTag(): String? = releasePrefs.getString("tag", null)?.takeIf {
    !releasePrefs.getBoolean("failed", false) && PhoneReleases.ahead(it, BuildConfig.VERSION_NAME)
}
private fun MainActivity.openReleases() {
    val suffix = newTag()?.let { "/tag/$it" }.orEmpty()
    openPage(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES + suffix)))
}
internal fun MainActivity.checkVersion(manual: Boolean = false) {
    if (manual) toast("正在检查完整安装包…")
    PhoneReleases.check(app, manual) {
        runOnUiThread {
            if (isVisible() && route.page in listOf(Page.HOME, Page.OPTIONS)) draw(keep = true)
        }
    }
}
internal fun MainActivity.showReleaseNotice() = with(ui) {
    if (!releasePrefs.getBoolean("auto", true)) return@with
    val tag = newTag() ?: return@with
    body.notice("有新版本 $tag，点此查看更新说明和安装包。").tap { openReleases() }
}

internal fun MainActivity.showReleaseAndBackup() = with(ui) {
    body.section("版本与备份")
    val card = body.optionCard()
    val prefs = releasePrefs
    val note = when {
        BuildConfig.DEBUG -> "演练版不联网检查"
        prefs.getBoolean("failed", false) -> "检查失败，可重试或直接查看发布页"
        newTag() != null -> "发现新版本 " + newTag()
        prefs.getLong("checked", 0) > 0 -> "当前版本已是最新"
        else -> "查看更新说明和安装包"
    }
    card.option(R.drawable.ic_refresh, "Roost " + BuildConfig.VERSION_NAME, note) { openReleases() }
    if (!BuildConfig.DEBUG) {
        card.switchRow("自动检查新版", "每天最多检查一次，不会自动安装。", prefs.getBoolean("auto", true)) {
            prefs.edit().putBoolean("auto", it).apply()
            if (it) checkVersion()
        }
        card.link("立即检查更新") { checkVersion(true) }
    }
    card.rule(0)
    card.option(R.drawable.ic_shield, "加密备份与恢复", "配置、近期问答、记忆、人设和插件。密钥只留在本机。") {
        chooseBackup()
    }
    showSettingsTransfer()
}
