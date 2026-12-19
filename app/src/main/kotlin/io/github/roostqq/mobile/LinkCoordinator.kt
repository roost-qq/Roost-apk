package io.github.roostqq.mobile

import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One bounded worker for the link. No QQ or model connections, even if the robot is stopped. */
internal class LinkCoordinator(
    private val memory: LinkedMemory,
    private val book: () -> Book,
    private val permitted: () -> Boolean,
    private val changed: () -> Unit,
    private val client: ComputerClient = LinkTransport(),
    private val applyPersona: (Config, Config) -> Unit = { _, _ -> error("Persona storage unavailable") },
) : AutoCloseable {
    private val worker = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "roost-computer") }
        .apply { removeOnCancelPolicy = true }
    private var scheduled: ScheduledFuture<*>? = null
    private var active = false
    private var config: Config? = null
    private var attempt = 0
    @Volatile private var epoch = 0L
    @Volatile var syncing = false
        private set
    @Volatile var message = ""
        private set

    private fun status(text: String, busy: Boolean = false) {
        val different = busy != syncing || message != text
        syncing = busy
        message = text
        if (different) changed()
    }

    @Synchronized fun configure(next: Config?, enabled: Boolean) {
        stopCurrent()
        config = next
        active = enabled
        attempt = 0
        status("")
        auto()
    }

    @Synchronized fun active(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        if (enabled) auto()
        else if (!syncing) stopCurrent()
    }

    @Synchronized fun localChange() {
        if (syncing || !active || memory.state?.computer?.automatic != true) return
        stopCurrent()
        auto(1200L)
    }

    private fun stopCurrent() {
        epoch++
        scheduled?.cancel(false)
        scheduled = null
        client.cancel()
    }

    @Synchronized fun manual() {
        if (syncing || memory.state == null) return
        stopCurrent()
        attempt = 0
        sync(true, 0L)
    }

    private fun auto(delay: Long = 0L) {
        if (active && !syncing && memory.state?.computer?.automatic == true) sync(false, delay)
    }

    private fun sync(manual: Boolean, delay: Long) {
        val current = config ?: return
        val peer = memory.state?.computer ?: return
        if (peer.account != fingerprint("bot", current.account.appId)) {
            status("机器人账号已更改，请重新配对。")
            return
        }
        if (!peer.matches(current) && !peer.syncPersona) {
            status("当前人设与配对时不同，已暂停联动。切回原人设或重新配对。")
            return
        }
        if (!permitted()) {
            status("请允许 Roost 访问本地网络后再同步。")
            return
        }
        val generation = epoch
        if (manual) status("正在与电脑同步…", true)
        scheduled = worker.schedule({ exchange(current, peer, generation) }, delay, TimeUnit.MILLISECONDS)
    }

    private fun exchange(initial: Config, peer: Computer, generation: Long) {
        if (generation != epoch) return
        try {
            var current = initial
            var before = memory.state ?: return
            if (before.computer != peer) return
            var note = ""
            if (peer.syncPersona) {
                val result = exchangePersona(client, before, current) { generation == epoch && memory.state === before }
                synchronized(this) {
                    if (generation != epoch) return
                    before = memory.alignPersona(before, result) {
                        if (result.next != current) {
                            applyPersona(current, result.next)
                            config = result.next
                        }
                    }
                    current = result.next
                    changed()
                    if (result.off) {
                        note = "人格同步已关闭。要开启，请先在电脑“设置 → 手机联动”允许同步人格。"
                        if (!before.computer.matches(current)) return status(note)
                    }
                }
            }
            val payload = memory.request(before, current, book())
            if (generation != epoch) return
            val reply = client.send(before.computer, payload)
            synchronized(this) {
                if (generation != epoch) return
                val saved = memory.accept(before, current, reply)
                attempt = 0
                status(if (saved) note else "本机数据已变化，请再次同步。")
                changed()
                if (!active || !peer.automatic) return
            }
            // Idle checks send no memory contents. A revision covers changes between sync and wait.
            val waiting = before.computer.envelope("wait").put("revision", reply.optString("revision"))
            while (generation == epoch) {
                if (client.send(peer, waiting).optBoolean("refresh", true)) break
            }
            synchronized(this) { if (generation == epoch) auto(200L) }
        } catch (e: Exception) {
            synchronized(this) {
                if (generation != epoch) return
                val permanent = e is Problem && e.permanent
                val retry = active && peer.automatic && !permanent
                val hint = (e as? Problem)?.hint ?: if (retry) "电脑暂时离线，已保留本机更改，稍后自动重试。"
                    else "暂时无法同步，请确认两端连接同一局域网，电脑已开启联动。"
                status(hint)
                if (retry) auto((5000L shl attempt.coerceAtMost(5)).coerceAtMost(120000L))
                attempt = (attempt + 1).coerceAtMost(5)
            }
        }
    }

    @Synchronized fun pair(invite: Invitation) {
        val current = config ?: return
        if (syncing || memory.state != null) return
        if (!permitted()) return status("请允许 Roost 访问本地网络后再配对。")
        stopCurrent()
        val generation = epoch
        status("正在核对电脑和机器人…", true)
        worker.execute {
            try {
                val peer = client.pair(invite, current)
                synchronized(this) {
                    if (generation != epoch) return@execute
                    memory.pair(peer)
                    status("")
                    manual()
                }
            } catch (e: Exception) {
                synchronized(this) {
                    if (generation == epoch) status((e as? Problem)?.hint ?:
                        "无法完成配对。请检查同一局域网、电脑防火墙和配对码有效期。")
                }
            }
        }
    }

    @Synchronized fun unpair() {
        if (syncing) return
        val peer = memory.state?.computer ?: return
        stopCurrent()
        val generation = epoch
        status("正在解除配对…", true)
        worker.execute {
            val removed = runCatching {
                if (!permitted()) false else client.send(peer, peer.envelope("unlink")).getBoolean("ok")
            }.getOrDefault(false)
            synchronized(this) {
                if (generation != epoch) return@execute
                val completed = runCatching { memory.unpair() }.isSuccess
                status(when {
                    !completed -> "本机配对信息未能清除，请检查手机存储后重试。"
                    !removed -> "已清除本机联动数据。电脑未响应，请在电脑端也解除配对。"
                    else -> "已解除配对，电脑记忆库中的事实已保留。"
                })
                changed()
            }
        }
    }

    @Synchronized override fun close() {
        stopCurrent()
        active = false
        worker.shutdownNow()
    }
}
