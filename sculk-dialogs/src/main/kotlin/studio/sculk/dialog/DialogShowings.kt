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

        // Paper keeps a showing's callbacks until they expire; only this field reaches the handler, and it is cleared early.
        @Volatile
        var onAnswer: ((button: Int, values: Map<String, Any?>) -> Unit)? = null
    }

    private val counter = AtomicLong()
    private val latest = ConcurrentHashMap<UUID, Showing>()

    /** Records a new showing to [player], replacing whatever it was shown before; [registered] names a registered dialog. */
    fun begin(player: UUID, registered: Key? = null): Showing {
        val showing = Showing(player, counter.incrementAndGet(), registered)
        latest.put(player, showing)?.onAnswer = null
        return showing
    }

    /** True exactly once, for the first press of [showing] while it is still the player's latest. */
    fun answer(showing: Showing): Boolean {
        if (latest[showing.player] !== showing || !showing.answered.compareAndSet(false, true)) return false
        latest.remove(showing.player, showing)
        return true
    }

    /** Runs [showing]'s handler for the press of [button] if [answer] lets it through, and drops the handler. */
    fun press(showing: Showing, button: Int, values: Map<String, Any?>) {
        if (!answer(showing)) return
        val handler = showing.onAnswer ?: return
        showing.onAnswer = null
        handler(button, values)
    }

    /** Forgets every showing and drops their handlers, when the plugin disables. */
    fun clear() {
        latest.values.forEach { it.onAnswer = null }
        latest.clear()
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
        latest.remove(player)?.onAnswer = null
    }
}
