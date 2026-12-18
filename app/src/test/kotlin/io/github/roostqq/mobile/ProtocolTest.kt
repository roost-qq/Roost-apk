package io.github.roostqq.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    private val group = "GROUP_AT_MESSAGE_CREATE"
    private val direct = "C2C_MESSAGE_CREATE"
    private val data get() = JSONObject("""{"id":"message","group_openid":"group_2","content":" <@!12345> 早上好 &amp; &lt;QQ&gt;","author":{"member_openid":"member_1","user_openid":"private_1","id":"other"}}""")

    @Test fun correctOpenIdAndOnlyMentionRouting() {
        val g = Incoming.parse(group, data, Rules())!!
        val d = Incoming.parse(direct, data, Rules())!!
        assertEquals("group_2", g.peer)
        assertEquals("member_1", g.sender)
        assertEquals("private_1", d.peer)
        assertEquals("早上好 & <QQ>", g.text)
        assertTrue(d.text.startsWith("<@!12345>"))
        assertNull(Incoming.parse("GROUP_MESSAGE_CREATE", data, Rules()))
        assertNull(Incoming.parse("AT_MESSAGE_CREATE", data, Rules()))
        assertNull(Incoming.parse(group, data, Rules(groupAt = false)))
        assertNull(Incoming.parse(direct, data, Rules(privateChat = false)))
        assertNotEquals(d.threadKey("app"), g.threadKey("app"))
        assertNotEquals(d.dedupeKey("app"), g.dedupeKey("app"))
        assertNotEquals(g.threadKey("app"), g.copy(sender = "other").threadKey("app"))
        assertNotEquals(g.threadKey("app"), g.threadKey("different"))
        assertEquals(g.dedupeKey("app"), g.copy(text = "replay").dedupeKey("app"))
        val payload = g.replyBody("你好")
        assertEquals("message", payload.getString("msg_id"))
        assertEquals(1, payload.getInt("msg_seq"))
        assertEquals(0, payload.getInt("msg_type"))
        assertEquals("你好", payload.getString("content"))
    }

    @Test fun rejectBotEventsAndBrokenMessages() {
        assertNull(Incoming.parse(group, data, Rules(), "other"))
        assertNull(Incoming.parse(group, data.put("author", JSONObject("""{"bot":true,"id":"x"}""")), Rules()))
        assertNull(Incoming.parse(group, data.put("group_openid", "/wrong"), Rules()))
        assertNull(Incoming.parse(group, data.put("id", JSONObject.NULL), Rules()))
        assertNull(Incoming.parse(direct, JSONObject(), Rules()))
    }

    @Test fun resumeDropsReplayAndNewSessionStartsWithFreshSequence() {
        val session = Session()
        val first = session.auth("token")
        assertEquals(2, first.getInt("op"))
        assertEquals(33554432, first.getJSONObject("d").getInt("intents"))
        assertEquals("QQBot token", first.getJSONObject("d").getString("token"))
        assertTrue(session.heartbeat().has("d") && session.heartbeat().isNull("d"))
        fun event(t: String, s: Int, id: String = "session") = JSONObject()
            .put("t", t).put("s", s).put("d", data.put("session_id", id))
        assertFalse(session.accept(event(direct, 1)))
        assertTrue(session.accept(event("READY", 1)))
        assertTrue(session.accept(event(group, 499)))
        assertFalse(session.accept(event(group, 499)))
        val resume = session.auth("fresh")
        assertEquals(6, resume.getInt("op"))
        assertEquals(499L, resume.getJSONObject("d").getLong("seq"))
        assertEquals(499L, session.heartbeat().getLong("d"))
        assertTrue(session.accept(event("RESUMED", 498)))
        assertFalse(session.accept(event(group, 499)))
        assertTrue(session.accept(event(group, 500)))
        assertNull(session.closeReason(4006))
        assertEquals(2, session.auth("new").getInt("op"))
        assertFalse(session.resumable)
        assertTrue(session.accept(event("READY", 1, "new-session")))
        assertTrue(session.accept(event(group, 2)))
        assertTrue(session.closeReason(4902)!!.permanent)
        assertFalse(session.resumable)
    }

    @Test fun compatibleUrlsAndNoCredentialsInDisplay() {
        val model = Model(Provider.COMPATIBLE, "dummy-key", "https://service.example")
        for (suffix in listOf("", "/", "/v1", "/v1/", "/v1/chat/completions", "/v1/models")) {
            assertEquals("https://service.example/v1/", model.copy(base = model.base + suffix).endpoint().toString())
        }
        assertEquals("https://service.example/custom/v2/", model.copy(base = "https://service.example/custom/v2").endpoint().toString())
        for (address in listOf("http://service.example", "https://a:b@service.example", "https://service.example/v1/v1",
            "https://service.example/a?key=abcd", "https://service.example#x", "https://service.example/v1/messages")) {
            assertThrows(Problem::class.java) { model.copy(base = address).validate() }
        }
        val config = Config(Account("12345", "dummy-secret"), model)
        assertEquals(config, Config.decode(config.encode()))
        assertFalse(config.toString().contains("dummy-"))
        assertFalse(config.model.toString().contains("dummy-"))
        assertFalse(config.account.toString().contains("dummy-"))
        assertFalse(RuntimeException("dummy-secret").hint().contains("dummy-"))
        assertEquals("abc", "abc🐥".limit(4))
    }
}
