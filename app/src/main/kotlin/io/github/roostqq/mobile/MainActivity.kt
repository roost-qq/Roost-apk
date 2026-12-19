package io.github.roostqq.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal enum class Page { HOME, CHATS, PLUGINS, OPTIONS, THREAD, WIZARD, PERSONAS, PLUGIN_DETAIL, BACKGROUND, DIAGNOSTICS, PRIVACY, COMPUTER, FACTS }
internal class Route {
    var page: Page? = null
    var from = Page.HOME
    var wizard: Draft? = null
    var library: PersonaBrowser? = null
    var editor: PluginEditor? = null
    var thread = ""
    var filter = 0
    var pairing = PairingDraft()
    var factsFrom = Page.COMPUTER
    var factRoom = "all"
    var factScene = "ALL"
    var factLimit = 24
    var waitingForNotification = false
    var confirmStart = false
}

class MainActivity : Activity() {
    internal val app get() = application as RoostApp
    internal lateinit var ui: Ui
    internal lateinit var route: Route
    internal lateinit var body: LinearLayout
    internal lateinit var dock: LinearLayout
    private lateinit var frame: LinearLayout
    private lateinit var scroll: ScrollView
    private val pool = Executors.newFixedThreadPool(2)
    private var task: Calls? = null
    private var token = 0
    private var started = false
    private val heartbeatChanged: () -> Unit = {
        if (started && route.page == Page.DIAGNOSTICS) draw(keep = true)
    }
    private var drawn = false
    internal var dialog: AlertDialog? = null
    private var navCallback: Any? = null
    private val updated: () -> Unit = {
        if (started && (!drawn || app.readError || route.page in listOf(
                Page.HOME, Page.CHATS, Page.OPTIONS, Page.THREAD, Page.DIAGNOSTICS, Page.PLUGINS,
                Page.COMPUTER, Page.FACTS
            ) && !(route.page == Page.COMPUTER && route.pairing.manual &&
                app.linked.state == null && !route.pairing.submitted))) {
            draw(keep = drawn && !(route.page == Page.COMPUTER && route.pairing.submitted))
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ui = Ui(this)
        route = lastNonConfigurationInstance as? Route ?: Route()
        frame = ui.column()
        frame.setBackgroundColor(ui.bg)
        frame.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        // PhoneWindow.getInsetsController() can dereference an uninitialized DecorView
        // before the first setContentView, even when the caller uses a Kotlin safe call.
        setContentView(frame)
        if (Build.VERSION.SDK_INT >= 30) {
            frame.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            window.setDecorFitsSystemWindows(false)
            val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.decorView.windowInsetsController?.setSystemBarsAppearance(if (ui.dark) 0 else light, light)
            frame.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        } else {
            window.decorView.systemUiVisibility = if (ui.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = if (Build.VERSION.SDK_INT >= 30) Color.TRANSPARENT else ui.bg
            window.navigationBarColor = ui.bg
        }
        frame.requestApplyInsets()
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { navigateBack() }
            navCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
        draw()
    }

    override fun onStart() {
        super.onStart()
        started = true
        app.observe(updated)
        app.visible(true)
        app.pulseObserver = heartbeatChanged
        if (!drawn || route.page !in listOf(Page.WIZARD, Page.PERSONAS) || app.readError) draw(keep = drawn)
        else if (route.page == Page.WIZARD) resumeBinding()
    }

    override fun onResume() {
        super.onResume()
        if (route.waitingForNotification && route.confirmStart) {
            route.waitingForNotification = false
            route.confirmStart = false
            app.start()
        }
    }

    override fun onStop() {
        started = false
        app.detach(updated)
        app.visible(false)
        if (app.pulseObserver === heartbeatChanged) app.pulseObserver = null
        super.onStop()
    }

    @Deprecated("Secrets are retained in memory only, never written to savedInstanceState")
    override fun onRetainNonConfigurationInstance(): Any = route

    override fun onDestroy() {
        cancelOperation()
        if (!isChangingConfigurations) route.wizard?.destroy()
        dialog?.dismiss()
        pool.shutdownNow()
        if (Build.VERSION.SDK_INT >= 33) {
            (navCallback as? android.window.OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        super.onDestroy()
    }

    // API 33+ uses the platform OnBackInvokedDispatcher registered in onCreate above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Used on Android 10–12 only")
    override fun onBackPressed() { navigateBack() }

    private fun navigateBack() {
        if (app.busy) return
        when (route.page) {
            Page.PERSONAS -> {
                val browser = route.library ?: return go(Page.OPTIONS)
                if (browser.detail == null) leavePersonas() else {
                    browser.detail = null
                    browser.preview = null
                    draw()
                }
            }
            Page.WIZARD -> {
                val state = route.wizard ?: return go(Page.HOME)
                if (state.step > 0 && !state.editing) {
                    state.step--
                    draw()
                } else go(if (state.editing) Page.OPTIONS else Page.HOME)
            }
            Page.THREAD -> go(route.from)
            Page.COMPUTER -> go(Page.OPTIONS)
            Page.FACTS -> go(route.factsFrom)
            Page.DIAGNOSTICS, Page.PRIVACY, Page.BACKGROUND -> go(route.from)
            Page.PLUGIN_DETAIL -> {
                val editor = route.editor
                fun leave() {
                    go(Page.PLUGINS)
                    val parent = scroll
                    parent.post { if (scroll === parent) parent.scrollTo(0, editor?.parentY ?: 0) }
                }
                if (editor?.plugin == Plugin.KNOWLEDGE && editor.notes.trim() != app.plugins.state.notes)
                    ask("放弃未保存的修改？", "已保存的资料会保留。", "放弃修改") { leave() }
                else leave()
            }
            Page.CHATS, Page.PLUGINS, Page.OPTIONS -> go(Page.HOME)
            else -> moveTaskToBack(true)
        }
    }

    internal fun go(next: Page) {
        hideKeyboard()
        if (next != Page.COMPUTER) route.pairing = PairingDraft()
        if (next != Page.PERSONAS) route.library = null
        if (next != Page.PLUGIN_DETAIL && next != Page.PERSONAS) route.editor = null
        if (next != Page.WIZARD && next != Page.PERSONAS) {
            route.wizard?.destroy()
            route.wizard = null
        }
        if ((next == Page.THREAD && route.page != Page.FACTS) || next == Page.DIAGNOSTICS || next == Page.BACKGROUND || next == Page.PRIVACY)
            route.from = route.page?.takeIf { it in listOf(Page.HOME, Page.CHATS, Page.OPTIONS) } ?: Page.HOME
        route.page = next
        draw()
    }

    internal fun openPlugin(plugin: Plugin) {
        route.editor = PluginEditor(plugin, scroll.scrollY, if (plugin == Plugin.KNOWLEDGE) app.plugins.state.notes else "")
        go(Page.PLUGIN_DETAIL)
    }

    internal fun openPersonas() {
        val from = route.page ?: return
        if (from !in listOf(Page.WIZARD, Page.OPTIONS, Page.PLUGIN_DETAIL) || app.busy) return
        route.library = PersonaBrowser(from, scroll.scrollY)
        go(Page.PERSONAS)
    }

    internal fun leavePersonas() {
        val library = route.library ?: return
        go(library.from)
        val parent = scroll
        parent.post { if (scroll === parent) parent.scrollTo(0, library.parentY) }
    }

    internal fun configure(step: Int = 0) {
        route.wizard?.destroy()
        route.wizard = Draft(app.config, step)
        go(Page.WIZARD)
    }

    internal fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(frame.windowToken, 0)
        frame.requestFocus()
    }

    private fun protect(sensitive: Boolean) {
        if (sensitive && !BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    internal fun draw(keep: Boolean = false) {
        if (isDestroyed || isFinishing) return
        val y = if (keep && ::scroll.isInitialized) scroll.scrollY else 0
        cancelOperation()
        frame.removeAllViews()
        frame.isFocusableInTouchMode = true
        frame.requestFocus()
        if (!app.ready) {
            drawn = false
            val root = FrameLayout(this)
            root.addView(ProgressBar(this), FrameLayout.LayoutParams(ui.dp(36), ui.dp(36), Gravity.CENTER))
            frame.addView(root, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            return
        }
        drawn = true
        if (route.page == null) route.page = if (app.config == null) Page.WIZARD else Page.HOME
        val page = route.page!!
        protect(page == Page.WIZARD || page == Page.THREAD || page == Page.CHATS ||
            page == Page.PLUGIN_DETAIL || (page == Page.PERSONAS && route.editor != null) ||
            page == Page.COMPUTER || page == Page.FACTS || (page == Page.HOME && app.displayedTurns().isNotEmpty()))
        if (page == Page.WIZARD && route.wizard == null) route.wizard = Draft(app.config)
        with(ui) {
            val maxWidth = dp(630).coerceAtMost(resources.displayMetrics.widthPixels)
            val header = column()
            frame.addView(header, LinearLayout.LayoutParams(maxWidth, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
            scroll = ScrollView(this@MainActivity).apply {
                isFillViewport = true
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                isSaveEnabled = false
            }
            frame.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            body = column().apply { setPadding(dp(pad), dp(4), dp(pad), dp(25)) }
            scroll.addView(body, FrameLayout.LayoutParams(maxWidth, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
            if (app.readError) {
                body.gap(36)
                body.hero("无法读取配置", "本机密钥或存储暂时不可用。", true)
                body.notice("请先重新解锁手机并重试。重置会删除本机凭据和会话，无法恢复。", 2)
                body.button("重新读取") { app.load(); draw() }
                body.link("重置本机数据", color = danger) { confirmErase(true) }
                return
            }
            val topLevel = page in listOf(Page.HOME, Page.CHATS, Page.PLUGINS, Page.OPTIONS)
            val bar = header.row(height = if (bigType) WRAP_CONTENT else if (compact) 54 else 61)
            bar.setPadding(dp(if (topLevel) pad else 5), dp(4), dp(if (topLevel) pad else 8), dp(4))
            if (!topLevel) bar.iconButton(R.drawable.ic_back, "返回") { navigateBack() }
            if (page == Page.HOME) {
                bar.put(android.widget.ImageView(ctx).apply {
                    setImageResource(R.drawable.bird)
                    background = rounded(0xff144f40.toInt(), 12)
                }, 36, 36)
            }
            val title = when (page) {
                Page.WIZARD -> if (route.wizard?.editing == true) "修改配置" else "配置向导"
                Page.PERSONAS -> if (route.library?.detail == null) "人设库" else "人设预览"
                Page.HOME -> "Roost"
                Page.CHATS -> "会话"
                Page.PLUGINS -> "插件"
                Page.PLUGIN_DETAIL -> route.editor?.plugin?.title ?: "插件详情"
                Page.OPTIONS -> "设置"
                Page.COMPUTER -> "电脑联动"
                Page.FACTS -> "长期记忆"
                Page.THREAD -> "会话详情"
                Page.BACKGROUND -> "后台运行"
                Page.PRIVACY -> "数据与隐私"
                Page.DIAGNOSTICS -> "连接诊断"
            }
            bar.label(title, if (topLevel) 23 else 18, ink, true, weight = 1f, start = if (page == Page.HOME) 10 else 0)
            when (page) {
                Page.WIZARD -> {
                    dock = column()
                    val draft = route.wizard!!
                    if (!draft.editing) bar.link("稍后设置", 0, sub) { if (!app.busy) go(Page.HOME) }
                    else bar.label("Roost", 15, accent, true).pad(11, 0)
                    showWizard(draft)
                    if (dock.childCount > 0) {
                        if (resources.configuration.screenHeightDp < 440 || bigType) {
                            body.put(dock, top = 8)
                        } else {
                            dock.setPadding(dp(pad), dp(6), dp(pad), dp(11))
                            frame.addView(dock, LinearLayout.LayoutParams(maxWidth, WRAP_CONTENT).apply {
                                gravity = Gravity.CENTER_HORIZONTAL
                            })
                        }
                    }
                }
                Page.HOME -> {
                    bar.chip(if (BuildConfig.DEBUG) "本机调试" else "手机独立版")
                    home()
                }
                Page.CHATS -> {
                    if (app.displayedTurns().isNotEmpty()) bar.link("清空", 0, sub) { confirmErase(false) }
                    chats()
                }
                Page.PLUGINS -> showPlugins(bar)
                Page.PLUGIN_DETAIL -> route.editor?.let { showPlugin(it) }
                Page.OPTIONS -> options()
                Page.COMPUTER -> showComputer()
                Page.FACTS -> showFacts()
                Page.THREAD -> thread()
                Page.DIAGNOSTICS -> diagnostics()
                Page.PRIVACY -> privacy()
                Page.PERSONAS -> showPersonas(frame, scroll, bar, maxWidth)
                Page.BACKGROUND -> backgroundHelp()
            }
            if (topLevel) {
                frame.rule()
                val tabs = frame.row().apply {
                    setBackgroundColor(paper)
                    pad(6, 5)
                }
                listOf(Triple(Page.HOME, "工作台", R.drawable.ic_home), Triple(Page.CHATS, "会话", R.drawable.ic_chats),
                    Triple(Page.PLUGINS, "插件", R.drawable.ic_plugins),
                    Triple(Page.OPTIONS, "设置", R.drawable.ic_settings)).forEach { (id, name, icon) ->
                    val on = page == id
                    tabs.col(weight = 1f).apply {
                        gravity = Gravity.CENTER
                        pad(0, 5)
                        val color = if (on) accent else dim
                        val pill = row().apply { gravity = Gravity.CENTER }
                        val symbol = pill.pic(icon, 27, color, pad = 2)
                        if (on) {
                            symbol.layoutParams.width = dp(57)
                            symbol.background = rounded(pale, 20)
                        }
                        label(name, 12, color, on, 3, center = true)
                        contentDescription = name
                        isSelected = on
                        tap { if (!on) go(id) }
                    }
                }
            }
        }
        if (y > 0) scroll.post { scroll.scrollTo(0, y) }
        else if (page == Page.THREAD) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    internal fun ask(title: String, note: String, positive: String, onYes: () -> Unit) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this, if (ui.dark) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title).setMessage(note).setNegativeButton("取消", null)
            .setPositiveButton(positive) { _, _ -> onYes() }.show()
    }

    internal fun select(title: String, items: List<String>, choose: (Int) -> Unit) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this, if (ui.dark) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title).setItems(items.toTypedArray()) { _, index -> choose(index) }
            .setNegativeButton("取消", null).show()
    }

    internal fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    internal fun openPage(intent: Intent) {
        try { startActivity(intent) }
        catch (_: Exception) { toast("找不到对应页面，请在系统设置或浏览器中打开。") }
    }

    internal fun systemSettings() = openPage(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    internal fun shouldAskForNotifications() = Build.VERSION.SDK_INT >= 33 &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    internal fun notificationsOn(): Boolean {
        val service = getSystemService(NotificationManager::class.java)
        return service.areNotificationsEnabled() &&
            service.getNotificationChannel("roost_runtime")?.importance != NotificationManager.IMPORTANCE_NONE
    }

    internal fun launchBot() {
        if (shouldAskForNotifications()) {
            route.waitingForNotification = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 103)
        } else app.start()
    }

    @Deprecated("Platform permission callback for API 29+")
    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        if (code == REQUEST_LINK && route.page == Page.COMPUTER) {
            if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) continueLink()
            else {
                route.pairing.intent = null
                toast("未获授权。可在应用权限中允许本地网络，或不用相机手动配对。")
            }
        }
        if (code == 103 && route.waitingForNotification) {
            if (hasWindowFocus() && started) {
                route.waitingForNotification = false
                app.start()
            } else {
                route.confirmStart = true
                frame.postDelayed({
                    if (route.waitingForNotification && route.confirmStart && started && !isDestroyed) {
                        route.waitingForNotification = false
                        route.confirmStart = false
                        app.start()
                    }
                }, 150)
            }
        }
    }

    @Deprecated("Internal scanner result on Android 10+")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == REQUEST_SCAN && route.page == Page.COMPUTER && result == RESULT_OK) {
            data?.getStringExtra("invitation")?.let { connectComputer(it) }
        } else if (code == REQUEST_SCAN && route.page == Page.COMPUTER && data?.getBooleanExtra("manual", false) == true) {
            route.pairing.manual = true
            draw()
        }
    }

    internal fun confirmErase(all: Boolean) {
        ask(if (all) "重置 Roost？" else "清空本机会话？",
            if (all) "将删除本机的凭据、模型设置、人设、插件、会话及联动数据。请在已配对的电脑上同步解除配对。无法恢复。"
            else "将清除本机会话、同步问答、今日统计、骰子战绩和专属人设绑定。保留长期事实和知识库，电脑原会话与 QQ 消息不受影响。", if (all) "重置" else "清空") {
            app.erase(all) { good ->
                if (isDestroyed) return@erase
                if (!good) toast("未完成清理，请检查本机存储。")
                else {
                    if (all) {
                        route.wizard?.destroy()
                        route.wizard = null
                        go(Page.HOME)
                    } else go(Page.CHATS)
                }
            }
        }
    }

    internal fun isVisible() = started && !isFinishing && !isDestroyed
    internal fun ensureVisible(view: View) { view.post { view.requestRectangleOnScreen(android.graphics.Rect(0, 0, view.width, view.height)) } }
    internal fun cancelOperation() {
        token++
        task?.close()
        task = null
        bindingTimer?.let { app.main.removeCallbacks(it) }
        bindingTimer = null
    }
    internal var bindingTimer: Runnable? = null
    internal fun working() = task != null

    internal fun <T> async(block: (Calls) -> T, done: (Result<T>) -> Unit) {
        cancelOperation()
        val captured = ++token
        val calls = app.newCalls()
        task = calls
        try {
            pool.execute {
                val result = runCatching { calls.use(block) }
                app.main.post {
                    if (captured == token && !isDestroyed && !isFinishing) {
                        task = null
                        done(result)
                    } else if (result.getOrNull() is BindTask) (result.getOrNull() as BindTask).destroy()
                }
            }
        } catch (_: RejectedExecutionException) { calls.close() }
    }
}
