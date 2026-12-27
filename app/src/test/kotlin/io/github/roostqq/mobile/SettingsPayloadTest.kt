package io.github.roostqq.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SettingsPayloadTest {
    private val direct = fingerprint("thread", "10000", "DIRECT", "friend", "friend")
    private val group = fingerprint("thread", "10000", "MENTION", "room", "friend")
    private val state = PluginState(account = "local", notes = "never share this", enabled = setOf(Plugin.DICE),
        bindings = mapOf(direct to Binding(Scene.DIRECT, localCard("A quiet friend.")),
            group to Binding(Scene.MENTION, localCard("Private group persona."))))
    @Test fun onlyCommonDirectBindingsTravel() {
        val data = SettingsPayload.export("bindings", Rules(), state)
        assertFalse(data.toString().contains("Private group"))
        assertFalse(data.toString().contains(group))
        assertFalse(data.toString().contains(state.notes))
        assertThrows(Problem::class.java) { SettingsPayload.merge("bindings", data, PluginState(), setOf(group)) }
        val imported = SettingsPayload.merge("bindings", data, PluginState(), setOf(direct))
        assertEquals(setOf(direct), imported.bindings.keys)
        assertEquals("A quiet friend.", imported.bindings.getValue(direct).persona.parts.body)
        assertTrue(Plugin.SCOPE in imported.enabled)
        data.getJSONArray("rows").put(data.getJSONArray("rows").getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { SettingsPayload.merge("bindings", data, state, setOf(direct)) }
    }
    @Test fun onlyReplyChannelsChange() {
        val rules = Rules(groupAt = false, context = false, perMinute = 7)
        val data = SettingsPayload.export("rules", Rules(privateChat = false), state)
        assertEquals(2, data.length())
        assertEquals(rules.copy(groupAt = true, privateChat = false), SettingsPayload.rules(rules, data))
        assertThrows(Problem::class.java) { SettingsPayload.rules(rules, data.put("group", false)) }
    }
    @Test fun onlyNamedPluginToggleChanges() {
        val data = SettingsPayload.export("dice", Rules(), state)
        assertEquals(1, data.length())
        assertTrue(data.getBoolean("enabled"))
        assertEquals(state.copy(enabled = setOf(Plugin.DICE, Plugin.ECHO)),
            SettingsPayload.merge("echo", data.put("notes", "replace notes"), state, emptySet()))
        assertThrows(IllegalStateException::class.java) {
            SettingsPayload.merge("knowledge", JSONObject().put("enabled", true), state, emptySet())
        }
    }
    @Test fun aRequestCannotOutliveItsIdentityOrTimeWindow() {
        val computer = Computer("192.168.1.3", 5555, newLinkId(), newLinkId(), "bot", "profile")
        val offer = SettingsOffer("request", "rules", true, "", fingerprint(computer.account, computer.token, computer.profile),
            System.currentTimeMillis())
        assertTrue(offer.matches(computer))
        assertFalse(offer.matches(computer.copy(token = newLinkId())))
        assertFalse(offer.matches(computer.copy(profile = "different")))
        assertFalse(offer.copy(at = 1).matches(computer))
    }
}
