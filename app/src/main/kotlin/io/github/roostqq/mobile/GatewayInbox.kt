package io.github.roostqq.mobile

import org.json.JSONObject

/**
 * Owned by the gateway event loop. An Identify can race the first dispatch.
 * Hold parsed messages only until we know our own bot ID. During Resume the ID
 * is already known, so replayed messages do not have to wait for RESUMED.
 */
internal class GatewayInbox(private val rules: Rules, private val receive: (Incoming) -> Unit) {
    private data class Pending(val message: Incoming, val author: String, val sequence: Long?)
    private val pending = LinkedHashMap<String, Pending>()
    private val delivered = LinkedHashSet<String>()

    fun message(session: Session, packet: JSONObject) {
        val waiting = session.sessionId.isEmpty()
        if (!waiting && !session.accept(packet)) return
        val data = packet.optJSONObject("d") ?: return
        val msg = Incoming.parse(packet.text("t"), data, rules, session.botId) ?: return
        // One Gateway instance belongs to one account. The durable ledger also
        // checks the account-specific ID before scheduling any model work.
        val key = msg.dedupeKey("")
        if (key in delivered) return
        if (waiting) {
            if (pending.size < 32 && key !in pending) {
                pending[key] = Pending(msg, data.optJSONObject("author")?.identifier("id").orEmpty(),
                    (packet.opt("s") as? Number)?.toLong())
            }
        } else deliver(key, msg)
    }

    fun ready(session: Session) {
        if (session.sessionId.isEmpty()) return
        for ((key, event) in pending) {
            // READY may advertise the highest sequence before handing us
            // the earlier dispatches. Preserve the maximum for future Resume.
            event.sequence?.let { session.accept(JSONObject().put("s", it)) }
            if (session.botId.isNotEmpty() && event.author == session.botId) continue
            deliver(key, event.message)
        }
        pending.clear()
    }

    fun disconnected() = pending.clear()

    private fun deliver(key: String, message: Incoming) {
        if (!delivered.add(key)) return
        if (delivered.size > 256) delivered.remove(delivered.first())
        receive(message)
    }
}
