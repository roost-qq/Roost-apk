package io.github.roostqq.mobile

/** One policy per running bot. Reconnecting the socket does not grant another first reply. */
internal class FirstReply {
    // Turn.thread is already scoped to the bot, scene and conversation participant.
    // Keep this separate from history, which may be disabled, cleared or synced.
    private val seen = LinkedHashSet<String>()

    @Synchronized
    fun begin(turn: Turn, text: String): Boolean {
        if (PluginCommand(text, turn.scene == Scene.MENTION).command.isNotEmpty()) return false
        if (!seen.add(turn.thread)) return false
        if (seen.size > 4096) seen.remove(seen.first())
        return !decline.containsMatchIn(text)
    }

    companion object {
        const val HINT = "【本次会话提示】这是手机端启动后第一次收到对方直接发来的消息。请回应当前消息，即使只是打招呼也请简短接话。不要因为历史会话已经结束就跳过。对方明确要求安静时请尊重。"
        const val ACK = "在，消息收到了。"
        private val decline = Regex(
            """(?:不用|不要|不必|无需|别|请勿|禁止|不需要|不想让你)[^。！？\n]{0,16}(?:回|答|理我|说话|出声|接话|讲话|发言)|保持(?:沉默|安静)|(?:do not|don['’]t|no need to)\s+(?:respond|reply|answer)|no (?:reply|response) (?:needed|required)""",
            RegexOption.IGNORE_CASE,
        )
        private val skip = Regex("""\s*<<\s*skip\s*>>\s*""", RegexOption.IGNORE_CASE)
        fun isSkip(text: String) = skip.matches(text)
    }
}
