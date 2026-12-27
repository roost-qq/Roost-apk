package io.github.roostqq.mobile

/** No lifecycle shared with the QQ socket. Published snapshots change only after a successful write. */
internal class PluginHost(private val storage: PluginStorage, engine: PluginEngine) {
    private val commands = PluginCommands(engine)
    @Volatile var state = PluginState()
        private set
    @Volatile var unreadable = false
        private set

    @Synchronized
    fun open(config: Config?) {
        val account = config?.let { fingerprint("bot", it.account.appId) }.orEmpty()
        try {
            val saved = storage.readPlugins()
            val next = when {
                saved == null -> PluginState(account)
                saved.account.isEmpty() -> saved.copy(account = account)
                saved.account != account -> PluginState(account)
                else -> saved
            }
            val current = if (config?.rules?.history == false)
                next.copy(bindings = emptyMap(), scores = emptyMap(), enabled = next.enabled - Plugin.SCOPE) else next
            if (saved != null && saved != current) storage.writePlugins(current)
            state = current
            unreadable = false
        } catch (_: Exception) {
            // A damaged optional file must not make the user's QQ credentials inaccessible.
            state = PluginState(account)
            unreadable = true
        }
    }

    @Synchronized
    fun forget() { state = PluginState(); unreadable = false }

    @Synchronized
    fun reset() {
        val empty = PluginState(state.account)
        storage.writePlugins(empty)
        state = empty
        unreadable = false
    }

    @Synchronized
    private fun update(next: PluginState) {
        check(!unreadable)
        if (next == state) return
        storage.writePlugins(next)
        state = next
    }

    @Synchronized
    fun applyLinkedSettings(kind: String, data: org.json.JSONObject, direct: Set<String>) {
        update(SettingsPayload.merge(kind, data, state, direct))
    }

    @Synchronized
    fun enable(plugin: Plugin, on: Boolean) {
        if (on && plugin == Plugin.KNOWLEDGE && state.notes.isBlank())
            throw Problem("请先添加可以公开查询的资料。")
        if (on && plugin == Plugin.SCOPE && state.bindings.isEmpty())
            throw Problem("请先为一个会话绑定人设。")
        update(state.copy(enabled = if (on) state.enabled + plugin else state.enabled - plugin))
    }

    @Synchronized
    fun saveNotes(notes: String, activate: Boolean = false) {
        if (notes.length > NOTES_LIMIT) throw Problem("资料不能超过 $NOTES_LIMIT 字。")
        val value = notes.trim()
        val enabled = when {
            value.isBlank() -> state.enabled - Plugin.KNOWLEDGE
            activate -> state.enabled + Plugin.KNOWLEDGE
            else -> state.enabled
        }
        update(state.copy(notes = value, enabled = enabled))
    }

    @Synchronized
    fun bind(thread: String, binding: Binding?) {
        require(thread.isNotBlank())
        val next = if (binding == null) state.bindings - thread else state.bindings + (thread to binding)
        if (next.size > MAX_BINDINGS) throw Problem("最多可绑定 $MAX_BINDINGS 个会话，请先解除一项绑定。")
        val enabled = when {
            next.isEmpty() -> state.enabled - Plugin.SCOPE
            binding != null -> state.enabled + Plugin.SCOPE
            else -> state.enabled
        }
        update(state.copy(bindings = next, enabled = enabled))
    }

    @Synchronized
    fun clearScores() = update(state.copy(scores = emptyMap()))

    @Synchronized
    fun clearHistory() {
        if (!unreadable) update(state.copy(bindings = emptyMap(), scores = emptyMap(), enabled = state.enabled - Plugin.SCOPE))
    }

    /** Same code as a real command, but no access to live scores, bindings, credentials or QQ. */
    fun preview(plugin: Plugin, text: String, notes: String = ""): String {
        val input = PluginCommand(text.trim(), group = true)
        if (!input.matches(plugin)) throw Problem("请按示例输入，例如 " + plugin.example)
        require(input.text.length <= 4096 && notes.length <= NOTES_LIMIT)
        return safely { commands.reply(plugin, input, notes) }
    }

    fun dispatch(config: Config, message: Incoming, thread: String): PluginResult? {
        val snapshot = state
        if (snapshot.enabled.isEmpty() || message.text.isBlank() || message.text.length > 4096 ||
            snapshot.account != fingerprint("bot", config.account.appId)) return null
        val input = PluginCommand(message.text, message.scene == Scene.MENTION)
        if (input.command == "help") {
            val lines = Plugin.entries.filter { it in snapshot.enabled }.map { it.menu }.filter { it.isNotBlank() }
            if (lines.isNotEmpty()) return PluginResult.Reply("可用指令\n" + lines.joinToString("\n"))
        }
        val plugin = snapshot.enabled.firstOrNull { input.matches(it) }
        if (plugin != null) return safely {
            val text = if (plugin == Plugin.DICE) {
                roll(config, message, thread, input)
            } else commands.reply(plugin, input, snapshot.notes)
            PluginResult.Reply(text, plugin)
        }
        if (Plugin.SCOPE !in snapshot.enabled || !config.rules.history || config.model.provider == Provider.FIXED) return null
        val binding = snapshot.bindings[thread] ?: return null
        if (binding.scene != message.scene) return null
        return safely { commands.scoped(binding, thread, message.text) }
    }

    // Different members of a group may be on different lanes. Serialize the read-modify-write.
    @Synchronized
    private fun roll(config: Config, message: Incoming, user: String, input: PluginCommand): String {
        if (state.account != fingerprint("bot", config.account.appId) || Plugin.DICE !in state.enabled)
            throw Problem("掷骰子已停用，本次未执行。")
        val board = fingerprint("dice", state.account, message.scene.name, message.peer)
        val scores = if (config.rules.history) state.scores else emptyMap()
        return commands.reply(Plugin.DICE, input, "", user, board, scores) { value ->
            if (config.rules.history) {
                val next = LinkedHashMap(scores)
                next.remove(user)
                next[user] = value
                while (next.size > MAX_SCORES) next.remove(next.keys.first())
                update(state.copy(scores = next))
            }
        }
    }

    private inline fun <T> safely(work: () -> T): T {
        val error = "插件未能完成操作，请在插件页试用或暂时关闭。"
        return try { work() }
        catch (e: Problem) { throw e }
        catch (_: Exception) { throw Problem(error) }
        catch (_: LinkageError) { throw Problem("这台设备无法加载插件运行库，请检查安装包。") }
    }
}
