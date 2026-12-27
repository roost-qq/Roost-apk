package io.github.roostqq.mobile

import org.json.JSONObject
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class DesktopPresence(val state: String, val supported: Boolean, val seen: Long = System.nanoTime()) {
    val recent get() = System.nanoTime() - seen in 0 until TimeUnit.SECONDS.toNanos(60)
}

/** Serialize all link traffic. A QQ transfer requires a separate, explicit user request. */
internal class LinkCoordinator(
    private val memory: LinkedMemory,
    private val book: () -> Book,
    private val permitted: () -> Boolean,
    private val changed: () -> Unit,
    private val client: ComputerClient = LinkTransport(),
    private val applyPersona: (Config, Config) -> Unit = { _, _ -> error("Persona storage unavailable") },
    private val handoff: LinkHandoff? = null,
    private val settings: LinkSettingsHook? = null,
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
    @Volatile var desktop: DesktopPresence? = null
        private set
    @Volatile var transferMessage = ""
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
        desktop = null
        transferMessage = ""
        active = enabled
        attempt = 0
        status("")
        resumeLink()
    }

    @Synchronized fun active(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        if (enabled) resumeLink()
        else if (!syncing) stopCurrent()
    }

    @Synchronized fun localChange() {
        if (syncing || !active || memory.state?.computer?.automatic != true) return
        stopCurrent()
        auto(1200L)
    }

    @Synchronized fun roleChanged() {
        if (syncing || handoff == null || config == null) return
        transferMessage = ""
        stopCurrent()
        if (active && memory.state?.computer?.automatic == true) auto(300L)
        else announce()
    }

    private fun resumeLink() {
        if (!active || syncing) return
        if (memory.state?.computer?.automatic == true) auto() else announce()
    }

    private fun info(peer: Computer) = JSONObject().put("v", 1).put("state", handoff?.state?.invoke() ?: "unknown")
        .put("automatic", peer.automatic).put("pending", memory.state?.changes?.size ?: 0)

    @Synchronized private fun observed(reply: JSONObject, generation: Long) {
        if (generation != epoch) return
        val frame = reply.optJSONObject("desktop")?.takeIf { it.optInt("v") == 1 }
        desktop = DesktopPresence(frame?.optString("state") ?: "unknown", frame?.optBoolean("supported") == true)
        changed()
    }

    // Manual mode reports readiness only. Never transmit memories, persona or settings here.
    private fun announce() {
        val peer = memory.state?.computer ?: return
        if (handoff == null || !permitted() || config == null) return
        val generation = epoch
        scheduled = worker.schedule({
            if (generation != epoch) return@schedule
            runCatching {
                val request = peer.envelope("presence").put("mobile", info(peer))
                if (generation == epoch) observed(client.send(peer, request), generation)
            }.onFailure { if (generation == epoch) { desktop = null; changed() } }
        }, 200, TimeUnit.MILLISECONDS)
    }

    private fun stopCurrent() {
        epoch++
        scheduled?.cancel(false)
        scheduled = null
        client.cancel()
    }

    @Synchronized fun manual() {
        if (syncing || memory.state == null) return
        transferMessage = ""
        stopCurrent()
        attempt = 0
        sync(true, 0L)
    }

    @Synchronized fun takeOver() {
        if (syncing || memory.state == null || handoff == null) return
        stopCurrent()
        transferMessage = ""
        sync(true, 0L, takeover = true)
    }

    private fun auto(delay: Long = 0L) {
        if (active && !syncing && memory.state?.computer?.automatic == true) sync(false, delay)
    }

    private fun sync(manual: Boolean, delay: Long, takeover: Boolean = false) {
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
        scheduled = worker.schedule({ exchange(current, peer, generation, takeover) }, delay, TimeUnit.MILLISECONDS)
    }

    private fun exchange(initial: Config, peer: Computer, generation: Long, takeover: Boolean) {
        if (generation != epoch) return
        try {
            var current = initial
            var before = memory.state ?: return
            if (before.computer != peer) return
            var note = ""
            if (peer.syncPersona) {
                fun negotiate() = exchangePersona(client, before, current) { generation == epoch && memory.state === before }
                var result = negotiate()
                if (result.flush) {
                    // Keep both old profile IDs until every edit has an acknowledgement.
                    check(before.computer.matches(current) && generation == epoch)
                    val old = client.send(peer, memory.request(before, current, book()).put("flush", true))
                    synchronized(this) {
                        if (generation != epoch) return
                        check(memory.accept(before, current, old))
                        before = memory.state!!
                        changed()
                    }
                    if (before.changes.isNotEmpty()) throw Problem("仍有旧人格记忆未被接受，请检查待同步的更改。", true)
                    if (old.optInt("waiting", -1) != 0) throw Problem("请等电脑收到对应会话的消息，再同步人格。")
                    result = negotiate()
                    if (result.flush) throw Problem("旧人格仍有待同步记忆，请稍后再试。", true)
                }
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
            val snapshot = book()
            val payload = memory.request(before, current, snapshot)
            if (handoff != null) payload.put("mobile", info(before.computer))
            if (takeover) payload.put("takeover", "phone")
            if (generation != epoch) return
            val sentAt = System.nanoTime()
            val reply = client.send(before.computer, payload)
            synchronized(this) {
                if (generation != epoch) return
                if (!memory.accept(before, current, reply)) return status("本机数据已变化，请再次同步。")
                observed(reply, generation)
                attempt = 0
            }
            val frame = reply.optJSONObject("desktop")
            if (takeover || frame?.has("target") == true) {
                transfer(current, before.computer, snapshot, generation, takeover, frame, sentAt)
                return
            }
            if (generation != epoch) return
            settings?.exchange(client, before.computer, reply)
            synchronized(this) {
                if (generation != epoch) return
                status(note)
                changed()
                if (!active || !peer.automatic) return
            }
            // Idle checks send no memory contents. A revision covers changes between sync and wait.
            val waiting = before.computer.envelope("wait").put("revision", reply.optString("revision"))
            while (generation == epoch) {
                if (handoff != null) waiting.put("mobile", info(before.computer))
                if (generation != epoch) return
                val update = client.send(peer, waiting)
                if (update.optBoolean("refresh", true)) break
                synchronized(this) {
                    if (update.has("desktop")) observed(update, generation)
                    else if (generation == epoch) desktop = desktop?.copy(seen = System.nanoTime())
                }
            }
            synchronized(this) { if (generation == epoch) auto(200L) }
        } catch (e: Exception) {
            synchronized(this) {
                if (generation != epoch) return
                desktop = null
                val permanent = e is Problem && e.permanent
                val retry = active && peer.automatic && !permanent
                val hint = (e as? Problem)?.hint ?: if (retry) "电脑暂时离线，已保留本机更改，稍后自动重试。"
                    else "暂时无法同步，请检查两端网络。电脑换网后可更新电脑地址。"
                status(hint)
                if (retry) auto((5000L shl attempt.coerceAtMost(5)).coerceAtMost(120000L))
                attempt = (attempt + 1).coerceAtMost(5)
            }
        }
    }

    private fun transfer(current: Config, peer: Computer, snapshot: Book, generation: Long,
        takeover: Boolean, frame: JSONObject?, sentAt: Long) {
        val target = if (takeover) "phone" else "desktop"
        val service = handoff
        fun valid() = generation == epoch && memory.state?.computer == peer &&
            memory.state?.changes?.isEmpty() == true && book() == snapshot &&
            System.nanoTime() - sentAt in 0 until TimeUnit.SECONDS.toNanos(17)
        synchronized(this) {
            if (generation != epoch) return
            status(if (takeover) "等待电脑停止回复…" else "正在切换到电脑…", true)
        }
        val result = runCatching {
            if (service == null || frame?.optInt("v") != 1 || !frame.optBoolean("supported"))
                throw Problem("请更新两端，或手动停止另一端后重新连接。")
            if (!valid() || frame.optString("target") != target ||
                frame.optString("state") != (if (takeover) "online" else "offline"))
                throw Problem("暂时无法切换。请确认一端在线，另一端已停止，且没有待回复消息或待同步更改。")
            val nonce = frame.getString("nonce")
            check(linkId.matches(nonce))
            if (!takeover) check(peer.automatic && service.switch(false, current, ::valid))
            val mobile = info(peer)
            check(valid() && mobile.getString("state") == "offline")
            val response = client.send(peer, peer.envelope("handoff").put("target", target)
                .put("nonce", nonce).put("mobile", mobile))
            check(valid() && response.getBoolean("ok") && response.getBoolean("stopped") &&
                response.getString("target") == target && response.getString("nonce") == nonce &&
                response.getJSONObject("desktop").getString("state") == (if (takeover) "offline" else "online"))
            observed(response, generation)
            if (takeover) check(service.switch(true, current, ::valid))
        }
        synchronized(this) {
            if (generation != epoch) return
            if (result.isFailure) desktop = null
            transferMessage = if (result.isSuccess) "" else (result.exceptionOrNull() as? Problem)?.hint ?:
                "未确认切换成功。请先检查两端实际在线状态，再在首页手动重新连接。"
            status("")
            changed()
            resumeLink()
        }
    }

    @Synchronized fun relocate(ip: String, port: Int) {
        val peer = memory.state?.computer ?: return
        if (syncing || config == null) return
        if (!lanAddress(ip) || port !in 1025..65535) return status("请核对电脑地址和端口。")
        if (!permitted()) return status("请允许 Roost 访问本地网络后再更新地址。")
        val candidate = peer.copy(ip = ip, port = port)
        stopCurrent()
        val generation = epoch
        status("正在验证原电脑…", true)
        worker.execute {
            try {
                // Keep the original certificate pin and paired token. Never pair by address alone.
                val request = candidate.envelope("presence").put("mobile", info(candidate))
                if (generation != epoch) return@execute
                val reply = client.send(candidate, request)
                check(reply.getBoolean("ok") && reply.getJSONObject("desktop").getInt("v") == 1)
                synchronized(this) {
                    if (generation != epoch) return@execute
                    memory.relocate(peer, ip, port)
                    observed(reply, generation)
                    attempt = 0
                    status("")
                    auto()
                }
            } catch (_: Exception) {
                synchronized(this) {
                    if (generation != epoch) return@execute
                    status("无法验证原电脑，请核对新地址。原配对和待同步更改已保留。")
                    auto(5000L)
                }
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
                desktop = null
                transferMessage = ""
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
