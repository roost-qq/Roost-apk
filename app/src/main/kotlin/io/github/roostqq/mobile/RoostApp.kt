package io.github.roostqq.mobile

import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import okhttp3.WebSocket
import java.io.File
import java.util.concurrent.Executors

open class RoostApp : Application() {
    internal open fun newCalls(): Calls = Calls()
    internal open fun sockets(calls: Calls): WebSocket.Factory = calls.client
    internal val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "roost-storage") }
    private val vault by lazy { Vault(this) }
    internal val personas by lazy {
        PersonaLibrary(File(cacheDir, "roost-personas")) {
            fun read(id: Int) = resources.openRawResource(id).bufferedReader(Charsets.UTF_8).use { it.readText() }
            BundledPersonas(read(R.raw.persona_index), read(R.raw.persona_seed))
        }
    }
    internal val ledger: Ledger by lazy {
        Ledger(vault, changed = {
            notifyLater()
            main.post { if (ready && !busy) coordinator.localChange() }
        })
    }
    internal val linked by lazy { LinkedMemory(vault) }
    internal val settingsLink by lazy { LinkSettingsHook(this) }
    internal val coordinator by lazy {
        LinkCoordinator(linked, { ledger.book }, ::lanPermission, ::notifyLater, applyPersona = { expected, next ->
            // Runs on the serialized link worker while the coordinator owns its generation.
            // Only the persona changes. Keep the QQ socket and any ongoing replies alive.
            check(config == expected && !busy && next == expected.copy(model = expected.model.copy(persona = next.model.persona)))
            next.validate()
            vault.save(next)
            config = next
            notifyLater()
        }, handoff = linkHandoff(), settings = settingsLink)
    }
    internal var foreground = false
        private set
    private val runtime by lazy { getSharedPreferences("qq-runtime", MODE_PRIVATE) }
    internal var restoreOnBoot: Boolean
        get() = runtime.getBoolean("restore-on-boot", false)
        set(value) { runtime.edit().putBoolean("restore-on-boot", value).apply() }

    internal val recovery by lazy {
        ConnectionRecovery(runtime.getString("connection", null)) { value ->
            runtime.edit().putString("connection", value).apply()
        }
    }

    internal fun endConnection(takenOver: Boolean = false) {
        recovery.stop(if (takenOver) config?.account?.appId else null)
    }

    private fun restoreWhenVisible() {
        val saved = config ?: return
        if (!foreground || !ready || busy || readError || link.running || service != null) return
        if (recovery.paused(saved.account.appId)) {
            if (!link.takenOver) status(Link(Phase.ERROR, "机器人已在其他设备登录。", takenOver = true))
        } else if (recovery.canRestore(saved.account.appId)) {
            launchService()
        }
    }

    // Android permits an app to resume its own visible service during MY_PACKAGE_REPLACED.
    // If a vendor denies it, wait for the next visible activity instead of scheduling retries.
    internal fun packageReplaced() {
        if (recovery.recoverable && !link.running && service == null) launchService()
    }

    internal fun bootCompleted() {
        // BotService verifies the saved AppID after the encrypted config has loaded.
        if (recovery.shouldResumeOnBoot(restoreOnBoot) && !link.running && service == null) launchService()
    }
    internal var linkReadError = false
        private set

    internal fun lanPermission() = android.os.Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) == android.content.pm.PackageManager.PERMISSION_GRANTED

    internal fun visible(value: Boolean) {
        foreground = value
        if (ready && !busy) coordinator.active(foreground || link.running)
        if (value) restoreWhenVisible()
    }

    internal fun displayedTurns(): List<Turn> {
        val extra = config?.let(linked::remote).orEmpty()
        if (extra.isEmpty()) return ledger.book.turns
        return (ledger.book.turns + extra).distinctBy { it.key }.sortedByDescending { it.at }
    }

    private fun startSync() {
        coordinator.configure(if (readError || linkReadError) null else config, foreground || link.running)
    }
    internal val plugins by lazy {
        PluginHost(vault, PluginEngine { path ->
            assets.open("plugins/$path").bufferedReader(Charsets.UTF_8).use { it.readText() }
        })
    }
    internal var ready = false
        private set
    internal var readError = false
        private set
    @Volatile internal var config: Config? = null
        private set
    internal var service: BotService? = null
    @Volatile internal var lastPulse = 0L
    internal var pulseObserver: (() -> Unit)? = null
    internal var link = Link()
        private set
    @Volatile internal var busy = false
        private set
    private val observers = mutableSetOf<() -> Unit>()
    private val onLoad = mutableListOf<() -> Unit>()
    private val dispatch = Runnable { observers.toList().forEach { it() } }

    override fun onCreate() {
        super.onCreate()
        load()
    }

    internal fun load() {
        // Opening the whole ledger recovers interrupted turns. Never do that while
        // retrying an optional module with an active reply in flight.
        if (busy || (ready && !readError)) return
        coordinator.configure(null, false)
        ready = false
        busy = true
        io.execute {
            val result = runCatching { vault.config().also { config ->
                if (config != null) ledger.open(config)
                plugins.open(config)
                linkReadError = runCatching { linked.open(config) }.isFailure
            } }
            main.post {
                config = result.getOrNull()
                readError = result.isFailure
                ready = true
                busy = false
                startSync()
                val pending = onLoad.toList()
                onLoad.clear()
                pending.forEach { it() }
                restoreWhenVisible()
                notifyLater()
            }
        }
    }

    internal fun afterLoad(work: () -> Unit) {
        if (ready) work() else onLoad.add(work)
    }

    internal fun observe(callback: () -> Unit) { observers.add(callback) }
    internal fun detach(callback: () -> Unit) { observers.remove(callback) }

    private fun notifyLater() {
        main.removeCallbacks(dispatch)
        main.postDelayed(dispatch, 70L)
    }

    internal fun status(next: Link) {
        if (next.phase != Phase.ONLINE) lastPulse = 0L
        val changed = link.running != next.running || (link.phase == Phase.ONLINE) != (next.phase == Phase.ONLINE)
        link = next
        if (ready && !busy) {
            coordinator.active(foreground || next.running)
            if (changed) coordinator.roleChanged()
        }
        notifyLater()
    }

    internal fun pulse() {
        lastPulse = System.currentTimeMillis()
        pulseObserver?.invoke()
    }

    internal fun start() {
        val saved = config ?: return
        if (busy || readError || link.running) return
        recovery.request(saved.account.appId)
        launchService()
    }

    private fun launchService() {
        status(Link(Phase.STARTING, "正在启动后台服务…"))
        try { startForegroundService(Intent(this, BotService::class.java).setAction(BotService.START)) }
        catch (_: Exception) {
            if (foreground) endConnection() else recovery.interrupted()
            status(Link(Phase.ERROR, "系统暂时禁止启动后台服务。请保持应用在前台，再点启动。"))
        }
    }

    internal fun stop() {
        service?.finishBot() ?: run {
            endConnection()
            stopService(Intent(this, BotService::class.java))
            status(Link())
        }
    }

    internal fun interruptPending() {
        io.execute { runCatching { ledger.interrupted() } }
    }

    // Keep live checks in the same write queue as settings and resets without restarting QQ.
    internal fun recordTest(qq: Boolean, result: CheckReceipt, failed: () -> Unit) {
        val saved = config ?: return
        if (!saved.recordCheck(qq, result)) return
        io.execute {
            runCatching { vault.flushChecks(saved.checks) }.onFailure { main.post { failed() } }
        }
        notifyLater()
    }

    internal fun save(next: Config, resume: Boolean = false, complete: (Boolean) -> Unit) {
        if (busy) return complete(false)
        next.validate()
        val cleaned = next.forStorage()
        val resumeRunning = resume && link.running && config?.account?.appId == cleaned.account.appId
        busy = true
        coordinator.configure(null, false)
        if (!readError && config?.canApplyLive(cleaned) == true) {
            io.execute {
                val result = runCatching { vault.save(cleaned) }
                main.post {
                    if (result.isSuccess) config = cleaned
                    busy = false
                    startSync()
                    complete(result.isSuccess)
                    notifyLater()
                }
            }
            return
        }
        if (link.running) stop()
        io.execute {
            val result = runCatching {
                vault.save(cleaned)
                ledger.open(cleaned)
                plugins.open(cleaned)
                linkReadError = runCatching { linked.open(cleaned) }.isFailure
            }
            main.post {
                busy = false
                readError = result.isFailure
                if (result.isSuccess) {
                    if (config?.account?.appId != cleaned.account.appId) {
                        if (config != null) restoreOnBoot = false
                        endConnection()
                    }
                    config = cleaned
                    if (!recovery.paused(cleaned.account.appId)) status(Link())
                    if (resumeRunning) start()
                }
                startSync()
                complete(result.isSuccess)
                notifyLater()
            }
        }
    }

    internal fun snapshot(): LocalSnapshot {
        if (!ready || busy || readError || linkReadError || plugins.unreadable || coordinator.syncing)
            throw Problem("请等保存和同步完成，并检查本机数据能否读取。")
        if (link.running || service != null) throw Problem("请先在工作台停止机器人，避免遗漏正在发送的消息。")
        return LocalSnapshot(config ?: throw Problem("请先完成本机配置。"), ledger.book, plugins.state, linked.state)
    }

    internal fun restoreData(before: LocalSnapshot, next: LocalSnapshot, done: (Boolean) -> Unit) {
        if (runCatching { snapshot() }.getOrNull() != before) return done(false)
        busy = true
        coordinator.configure(null, false)
        io.execute {
            val result = runCatching {
                check(before == LocalSnapshot(checkNotNull(config), ledger.book, plugins.state, linked.state))
                vault.restore(next)
            }
            main.post {
                busy = false
                afterReload(result.isSuccess, done)
            }
        }
    }

    private fun afterReload(ok: Boolean, done: (Boolean) -> Unit) {
        ready = false
        load()
        afterLoad { done(ok && !readError && !linkReadError && !plugins.unreadable) }
    }

    internal fun reloadPlugins(complete: (Boolean) -> Unit) {
        if (!plugins.unreadable) return complete(true)
        editPlugins({ open(config) }) { complete(it.isSuccess && !plugins.unreadable) }
    }

    internal fun reloadLink() {
        if (linkReadError) editLink({ open(config) }) {}
    }

    internal fun editPlugins(edit: PluginHost.() -> Unit, complete: (Result<Unit>) -> Unit) {
        if (busy) return complete(Result.failure(Problem("请稍等，上一次操作还在保存。")))
        busy = true
        io.execute {
            val result = runCatching { plugins.edit() }
            main.post {
                busy = false
                complete(result)
                notifyLater()
            }
        }
    }

    internal fun editLink(edit: LinkedMemory.() -> Unit, complete: (Result<Unit>) -> Unit) {
        if (busy || coordinator.syncing) return complete(Result.failure(Problem("正在同步，请稍后再试。")))
        busy = true
        coordinator.configure(null, false)
        io.execute {
            val result = runCatching { linked.edit() }
            main.post {
                if (result.isSuccess) linkReadError = false
                busy = false
                startSync()
                complete(result)
                notifyLater()
            }
        }
    }

    internal fun erase(all: Boolean, complete: (Boolean) -> Unit) {
        if (busy) return complete(false)
        busy = true
        coordinator.configure(null, false)
        if (all) stop()
        io.execute {
            val result = runCatching {
                if (all) {
                    personas.clear()
                    plugins.forget()
                    linked.forget()
                    vault.delete()
                    // Old data cannot be used after the key is removed.
                    ledger.forget()
                } else {
                    linked.clearTurns()
                    plugins.clearHistory()
                    ledger.clearHistory()
                }
            }
            main.post {
                busy = false
                if (result.isSuccess && all) {
                    config = null
                    restoreOnBoot = false
                    readError = false
                    linkReadError = false
                    status(Link())
                }
                startSync()
                complete(result.isSuccess)
                notifyLater()
            }
        }
    }
}
