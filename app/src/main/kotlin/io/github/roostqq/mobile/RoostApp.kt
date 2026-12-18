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
    internal val ledger by lazy { Ledger(vault, changed = ::notifyLater) }
    internal val plugins by lazy {
        PluginHost(vault, PluginEngine { path ->
            assets.open("plugins/$path").bufferedReader(Charsets.UTF_8).use { it.readText() }
        })
    }
    internal var ready = false
        private set
    internal var readError = false
        private set
    internal var config: Config? = null
        private set
    internal var service: BotService? = null
    @Volatile internal var lastPulse = 0L
    internal var pulseObserver: (() -> Unit)? = null
    internal var link = Link()
        private set
    internal var busy = false
        private set
    private val observers = mutableSetOf<() -> Unit>()
    private val onLoad = mutableListOf<() -> Unit>()
    private val dispatch = Runnable { observers.toList().forEach { it() } }

    override fun onCreate() {
        super.onCreate()
        load()
    }

    internal fun load() {
        if (busy) return
        ready = false
        busy = true
        io.execute {
            val result = runCatching { vault.config().also { config ->
                if (config != null) ledger.open(config)
                plugins.open(config)
            } }
            main.post {
                config = result.getOrNull()
                readError = result.isFailure
                ready = true
                busy = false
                val pending = onLoad.toList()
                onLoad.clear()
                pending.forEach { it() }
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
        link = next
        notifyLater()
    }

    internal fun pulse() {
        lastPulse = System.currentTimeMillis()
        pulseObserver?.invoke()
    }

    internal fun start() {
        if (busy || config == null || readError || link.running) return
        status(Link(Phase.STARTING, "正在启动后台服务…"))
        try { startForegroundService(Intent(this, BotService::class.java).setAction(BotService.START)) }
        catch (_: Exception) { status(Link(Phase.ERROR, "系统暂时禁止启动后台服务。请保持应用在前台，再点启动。")) }
    }

    internal fun stop() {
        service?.finishBot() ?: run {
            stopService(Intent(this, BotService::class.java))
            status(Link())
        }
    }

    internal fun interruptPending() {
        io.execute { runCatching { ledger.interrupted() } }
    }

    internal fun save(next: Config, resume: Boolean = false, complete: (Boolean) -> Unit) {
        if (busy) return complete(false)
        next.validate()
        val cleaned = next.copy(model = next.model.clean(), rules = next.rules.copy(
            context = next.rules.history && next.rules.context && next.model.provider != Provider.FIXED))
        busy = true
        if (link.running) stop()
        io.execute {
            val result = runCatching {
                vault.save(cleaned)
                ledger.open(cleaned)
                plugins.open(cleaned)
            }
            main.post {
                busy = false
                readError = result.isFailure
                if (result.isSuccess) {
                    config = cleaned
                    status(Link())
                    if (resume) start()
                }
                complete(result.isSuccess)
                notifyLater()
            }
        }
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

    internal fun erase(all: Boolean, complete: (Boolean) -> Unit) {
        if (busy) return complete(false)
        busy = true
        if (all && link.running) stop()
        io.execute {
            val result = runCatching {
                if (all) {
                    personas.clear()
                    plugins.forget()
                    vault.delete()
                    // Old data cannot be used after the key is removed.
                    ledger.forget()
                } else {
                    plugins.clearHistory()
                    ledger.clearHistory()
                }
            }
            main.post {
                busy = false
                if (result.isSuccess && all) {
                    config = null
                    readError = false
                    status(Link())
                }
                complete(result.isSuccess)
                notifyLater()
            }
        }
    }
}
