package studio.sculk.scene

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * Which clicks on a scene's interactions reach its handlers: only a viewer's, and per player,
 * interaction and action at most one per cooldown, whichever hand made it, so alternating hands or
 * an auto-clicker cannot run a handler faster. The cooldown is at least [MIN_NANOS], which also
 * counts the two events of one right click once. Thread-safe: clicks arrive on each player's thread.
 */
internal class ClickGate(private val nanos: () -> Long = System::nanoTime) {
    private val until = ConcurrentHashMap<UUID, ConcurrentHashMap<Pair<UUID, SceneClick.Action>, Long>>()

    fun admit(player: UUID, viewers: Viewers, entity: UUID, action: SceneClick.Action, cooldown: Duration): Boolean {
        if (!viewers.sees(player)) return false
        val now = nanos()
        val window = maxOf(cooldown.inWholeNanoseconds, MIN_NANOS)
        val clicks = until.computeIfAbsent(player) { ConcurrentHashMap() }
        var admitted = false
        clicks.compute(entity to action) { _, open ->
            val running = open != null && now - open < 0
            if (running) open else (now + window).also { admitted = true }
        }
        // Interactions respawn under new ids, so a long session would otherwise keep every one it clicked.
        if (admitted && clicks.size > PRUNE_ABOVE) clicks.values.removeIf { now - it >= 0 }
        return admitted
    }

    fun forget(player: UUID) {
        until.remove(player)
    }

    internal companion object {
        // One tick: both halves of one right click arrive within it.
        const val MIN_NANOS: Long = 50_000_000
        const val PRUNE_ABOVE: Int = 32
    }
}
