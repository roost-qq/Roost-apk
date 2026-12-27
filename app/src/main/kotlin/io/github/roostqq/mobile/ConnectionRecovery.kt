package io.github.roostqq.mobile

/** Only a confirmed QQ login is durable. A start request belongs to this process. */
internal class ConnectionRecovery(initial: String?, private val save: (String?) -> Unit) {
    private var pending: String? = null
    private var record = initial
        set(value) {
            if (field != value) {
                field = value
                save(value)
            }
        }

    private fun onlineKey(appId: String) = "online:" + fingerprint("bot", appId)
    private fun pausedKey(appId: String) = "taken-over:" + fingerprint("bot", appId)
    val recoverable get() = record?.let { it.startsWith("online:") && it.length == "online:".length + 43 } == true
    val requested get() = pending != null || recoverable
    fun canRestore(appId: String) = record == onlineKey(appId)
    fun shouldResumeOnBoot(enabled: Boolean) = enabled && recoverable
    fun paused(appId: String) = record == pausedKey(appId)
    fun canConnect(appId: String) = pending == onlineKey(appId) || canRestore(appId)

    fun request(appId: String) {
        if (!canRestore(appId) && !paused(appId)) record = null
        pending = onlineKey(appId)
    }

    fun confirmed(appId: String) {
        if (!canConnect(appId)) return
        record = onlineKey(appId)
        pending = null
    }

    fun interrupted() { pending = null }

    fun stop(takenOverAppId: String? = null) {
        pending = null
        record = takenOverAppId?.let(::pausedKey)
    }
}
