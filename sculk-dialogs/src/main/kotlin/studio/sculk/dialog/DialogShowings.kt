@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import net.kyori.adventure.key.Key
import studio.sculk.annotation.SculkInternal
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** One button press as a client reports it: [entry] names the list entry it came from, null for the dialog itself. Not API. */
@SculkInternal
public class DialogPress(public val entry: Int?, public val button: Int, public val values: Map<String, Any?>)

/**
 * Which dialog showing each player may still answer. A client shows one dialog at a time, so only
 * the latest showing to a player counts, and it is answered once, by the first button press that
 * arrives: an exploit client that sends every button's callback, or a button of an older showing,
 * runs nothing. One per [Dialogs], which is one per runtime.
 */
internal class DialogShowings {
    /**
     * One dialog shown to [player]. [registered] holds the registered dialogs a press may come from: the
     * one shown by key, and those a list opens on the client without telling the server.
     */
    class Showing(val player: UUID, val number: Long, val registered: Set<Key>, val asked: AnswerOnce<DialogPress>) {
        // Paper keeps a showing's callbacks until they expire; only this field reaches the handler, and it is cleared early.
        @Volatile
        var onAnswer: ((DialogPress) -> Unit)? = null
    }

    private val counter = AtomicLong()
    private val latest = ConcurrentHashMap<UUID, Showing>()

    /** Records a new showing to [player], answering [asked] and replacing whatever it was shown before. */
    fun begin(player: UUID, registered: Set<Key> = emptySet(), asked: AnswerOnce<DialogPress> = AnswerOnce()): Showing {
        val showing = Showing(player, counter.incrementAndGet(), registered.toSet(), asked)
        latest.put(player, showing)?.let { drop(it, Answer.Reason.REPLACED) }
        return showing
    }

    /** Records a new showing of the registered dialog [key] to [player]. */
    fun begin(player: UUID, key: Key, opens: Set<Key> = emptySet()): Showing = begin(player, opens + key)

    /** True exactly once, for the first [press] of [showing] while it is still the player's latest. */
    fun answer(showing: Showing, press: DialogPress): Boolean {
        if (latest[showing.player] !== showing || !showing.asked.answer(press)) return false
        latest.remove(showing.player, showing)
        return true
    }

    /** Runs [showing]'s handler for [press] if [answer] lets it through, and drops the handler. */
    fun press(showing: Showing, press: DialogPress) {
        if (!answer(showing, press)) return
        val handler = showing.onAnswer ?: return
        showing.onAnswer = null
        handler(press)
    }

    /** Forgets every showing and drops their handlers, when the plugin disables. */
    fun clear() {
        latest.values.forEach { drop(it, Answer.Reason.SHUT_DOWN) }
        latest.clear()
    }

    /**
     * The showing a press of registered dialog [key] by [player] answers, exactly once: the player's latest
     * showing, when Sculk showed them that dialog or a list that opens it; null otherwise.
     */
    fun answerRegistered(player: UUID, key: Key, press: DialogPress): Showing? {
        val showing = latest[player] ?: return null
        return showing.takeIf { key in it.registered && answer(it, press) }
    }

    /** Forgets [player]'s showing, when the dialog closed ([Answer.Reason.CLOSED]) or the player left ([Answer.Reason.LEFT]). */
    fun forget(player: UUID, reason: Answer.Reason) {
        latest.remove(player)?.let { drop(it, reason) }
    }

    /** Forgets [player]'s showing if it still answers [asked]; true when it did, so the dialog should close. */
    fun forget(player: UUID, asked: AnswerOnce<DialogPress>): Boolean {
        val showing = latest[player]?.takeIf { it.asked === asked } ?: return false
        if (!latest.remove(player, showing)) return false
        drop(showing, Answer.Reason.CLOSED)
        return true
    }

    private fun drop(showing: Showing, reason: Answer.Reason) {
        showing.onAnswer = null
        showing.asked.cancel(reason)
    }
}
