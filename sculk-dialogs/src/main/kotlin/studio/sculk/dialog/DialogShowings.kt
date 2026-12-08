package studio.sculk.dialog

import net.kyori.adventure.key.Key
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Which dialog showing each player may still answer. A client shows one dialog at a time, so only
 * the latest showing to a player counts, and it is answered once, by the first button press that
 * arrives: an exploit client that sends every button's callback, or a button of an older showing,
 * runs nothing. Shared by every [Dialogs] of the plugin, since they show to the same clients.
 */
internal object DialogShowings {
    class Showing(val player: UUID, val number: Long, val registered: Key?) {
        val answered = AtomicBoolean()
    }

    private val counter = AtomicLong()
    private val latest = ConcurrentHashMap<UUID, Showing>()

    /** Records a new showing to [player], replacing whatever it was shown before; [registered] names a registered dialog. */
    fun begin(player: UUID, registered: Key? = null): Showing =
        Showing(player, counter.incrementAndGet(), registered).also { latest[player] = it }

    /** True exactly once, for the first press of [showing] while it is still the player's latest. */
    fun answer(showing: Showing): Boolean {
        if (latest[showing.player] !== showing || !showing.answered.compareAndSet(false, true)) return false
        latest.remove(showing.player, showing)
        return true
    }

    /**
     * True exactly once, for the first press of registered dialog [key] that Sculk showed [player]
     * and that is still the player's latest showing.
     */
    fun answerRegistered(player: UUID, key: Key): Boolean {
        val showing = latest[player] ?: return false
        return showing.registered == key && answer(showing)
    }

    /** Forgets [player]'s showing, when the dialog closed or the player left. */
    fun forget(player: UUID) {
        latest.remove(player)
    }
}
