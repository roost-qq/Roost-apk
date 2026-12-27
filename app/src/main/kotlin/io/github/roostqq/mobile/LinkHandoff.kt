package io.github.roostqq.mobile

import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal class LinkHandoff(
    val state: () -> String,
    val switch: (start: Boolean, expected: Config, valid: () -> Boolean) -> Boolean,
)

/** Called only by the link worker, always outside the coordinator lock. */
internal fun RoostApp.linkHandoff(): LinkHandoff {
    fun <T> onMain(action: () -> T): T {
        val task = FutureTask<T> { action() }
        check(main.post(task))
        return try { task.get(2, TimeUnit.SECONDS) } finally { task.cancel(false) }
    }

    fun state(): String = when {
        busy || !ready || readError -> "unknown"
        ledger.book.turns.any { it.stage == Stage.PENDING } -> "busy"
        link.phase == Phase.ONLINE && service != null -> "online"
        !link.running && service == null -> "offline"
        else -> "busy"
    }

    return LinkHandoff({ onMain { state() } }) { starting, expected, valid ->
        val accepted = onMain {
            if (!valid() || config != expected) false
            else if (starting && foreground && state() == "offline") {
                start()
                true
            } else if (!starting && state() == "online") {
                stop()
                state() == "offline"
            } else false
        }
        if (!accepted || !starting) accepted
        else {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            var current = onMain { state() }
            while (current == "busy" && valid() && System.nanoTime() < until) {
                Thread.sleep(150)
                current = onMain { state() }
            }
            current == "online"
        }
    }
}
