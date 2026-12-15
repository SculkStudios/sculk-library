@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperProbes
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce
import studio.sculk.text.TypedText
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level

/**
 * Asks a player for up to four lines of text on a sign that exists only on their client. What they
 * type is plain text, never markup: control characters and `§` are removed and each line is cut to
 * [maxLength] characters. Closing the editor, by Done or Escape, answers with what the sign holds.
 */
@SculkExperimental
public class SignPrompt internal constructor(
    lines: List<String>,
    public val maxLength: Int,
    internal val answer: ((Player, List<String>) -> Unit)?,
    internal val cancel: ((Player) -> Unit)?,
) {
    /** The lines the sign shows when the editor opens, cleaned as what the player types is. */
    public val lines: List<String> = lines.map { TypedText.clean(it) }

    init {
        require(this.lines.size <= LINES) { "a sign has $LINES lines, not ${this.lines.size}" }
        require(maxLength in 1..MAX_LENGTH) { "maxLength must be 1 to $MAX_LENGTH" }
        this.lines.forEach { require(it.length <= maxLength) { "the initial line '$it' is longer than maxLength" } }
    }

    /** [typed] as plain text the plugin can trust to be bounded: four lines, no control characters, each at most [maxLength]. */
    internal fun clean(typed: List<String>): List<String> = List(LINES) { index ->
        val line = TypedText.clean(typed.getOrNull(index).orEmpty())
        if (line.codePointCount(0, line.length) <= maxLength) line else line.substring(0, line.offsetByCodePoints(0, maxLength))
    }

    @SculkExperimental
    public companion object {
        /** How many lines a sign has. */
        public const val LINES: Int = 4

        /** The longest line a prompt accepts; Paper's own limit for a sign line is 80 by default. */
        public const val MAX_LENGTH: Int = 384
    }
}

/** Builds a [SignPrompt]; see [signPrompt]. */
@SculkExperimental
public class SignPromptBuilder internal constructor() {
    /** What the sign shows when the editor opens, top line first, as plain text. */
    public var lines: List<String> = emptyList()

    /** The most characters kept of each line. */
    public var maxLength: Int = DEFAULT_MAX_LENGTH

    private var answer: ((Player, List<String>) -> Unit)? = null
    private var cancel: ((Player) -> Unit)? = null

    /**
     * Runs on the player's thread with the four lines as the player left them, exactly once and never
     * together with [onCancel]. Required by [Menus.sign]; [Menus.ask] returns the lines instead.
     */
    public fun onAnswer(action: (player: Player, lines: List<String>) -> Unit) {
        answer = action
    }

    /** Runs when the prompt ends without an answer: the player left, another prompt replaced it, or the menus closed. */
    public fun onCancel(action: (player: Player) -> Unit) {
        cancel = action
    }

    internal fun build(): SignPrompt = SignPrompt(lines, maxLength, answer, cancel)

    private companion object {
        const val DEFAULT_MAX_LENGTH = 64
    }
}

/**
 * ```kotlin
 * menus.sign(player, signPrompt {
 *     lines = listOf("", "^^^^^^^^", "Enter an amount", "")
 *     onAnswer { player, lines -> bank.deposit(player, lines[0]) }
 * })
 * ```
 */
@SculkExperimental
public fun signPrompt(build: SignPromptBuilder.() -> Unit): SignPrompt = SignPromptBuilder().apply(build).build()

/** Shows a client-only sign and reports its edits, where Paper can. */
@SculkInternal
public interface SignAdapter {
    /** Shows a sign holding [lines] to [player] near them, on their client only, opens its editor and returns where; on the player's thread. */
    public fun open(player: Player, lines: List<String>): Location

    /** Shows [player] the real block at [at] again; on the thread owning [at]'s region. */
    public fun restore(player: Player, at: Location)

    /** A listener passing each sign edit to [edited], which cancels it when it returns true. */
    public fun listener(edited: (player: Player, x: Int, y: Int, z: Int, lines: List<String>) -> Boolean): Listener
}

internal object SignAdapters {
    private const val ADAPTER = "studio.sculk.inventory.adapter.PaperSignAdapter"

    /** Replaces the probed adapter, for tests without a server. */
    @Volatile var forced: SignAdapter? = null

    val adapter: SignAdapter? get() = forced ?: probed

    // Probed once: the client-only sign editor and its unchecked edit event exist on newer Paper only.
    private val probed: SignAdapter? by lazy {
        val loader = SignAdapters::class.java.classLoader
        val present = PaperProbes.classExists("io.papermc.paper.event.packet.UncheckedSignChangeEvent") &&
            runCatching {
                PaperProbes.methodExists(
                    Player::class.java,
                    "openVirtualSign",
                    Class.forName("io.papermc.paper.math.Position", false, loader),
                    Class.forName("org.bukkit.block.sign.Side", false, loader),
                )
            }.getOrDefault(false)
        PaperProbes.loadIf(present, SignAdapter::class, ADAPTER)
    }
}

/**
 * The sign prompts [Menus] has open, one per player. Exactly one of a prompt's answer and cancel runs:
 * an edit of the prompt's sign answers it, and a quit, a newer prompt or the menus closing cancel it.
 */
internal class SignPrompts(private val plugin: Plugin, private val tasks: OwnerTasks, private val adapter: SignAdapter) : Listener {
    class Open(val player: Player, val prompt: SignPrompt, val at: Location, val asked: AnswerOnce<List<String>>)

    private val open = ConcurrentHashMap<UUID, Open>()

    val edits: Listener = adapter.listener(::edited)

    /** Opens [prompt] for [player], answering [asked] and cancelling one they had; on the player's thread. */
    fun show(player: Player, prompt: SignPrompt, asked: AnswerOnce<List<String>>) {
        val at = adapter.open(player, prompt.lines)
        open.put(player.uniqueId, Open(player, prompt, at, asked))?.let { cancel(it, restore = true, Answer.Reason.REPLACED) }
    }

    /** Closes [player]'s sign editor when it still asks [asked], whose caller gave up; on the player's thread. */
    fun dismiss(player: Player, asked: AnswerOnce<List<String>>) {
        val shown = open[player.uniqueId]?.takeIf { it.asked === asked } ?: return
        if (!open.remove(player.uniqueId, shown)) return
        // A close names no window the editor has, and the client closes whatever screen it shows.
        player.closeInventory()
        restore(player, shown.at)
    }

    /**
     * An edit [player] made of the sign at [x], [y], [z]; true when it was their prompt's sign
     * and is consumed. Called on whatever thread Paper reports edits on.
     */
    fun edited(player: Player, x: Int, y: Int, z: Int, lines: List<String>): Boolean {
        val shown = open[player.uniqueId] ?: return false
        if (shown.at.blockX != x || shown.at.blockY != y || shown.at.blockZ != z) return false
        open.remove(player.uniqueId, shown)
        restore(player, shown.at)
        val answer = shown.prompt.clean(lines)
        if (!shown.asked.answer(answer)) return true
        shown.prompt.answer?.let { action -> tasks.onEntity(player) { guarded(player, "sign prompt answer") { action(player, answer) } } }
        return true
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        open.remove(event.player.uniqueId)?.let { cancel(it, restore = false, Answer.Reason.LEFT) }
    }

    /** Cancels every open prompt and closes its editor on the player's thread; [reserve] and [settled] count as for the views. */
    fun closeAll(reserve: () -> Unit, settled: () -> Unit) {
        open.values.toList().forEach { shown ->
            if (!open.remove(shown.player.uniqueId, shown)) return@forEach
            reserve()
            tasks.onEntity(
                shown.player,
                refused = { cancel(shown, restore = false, Answer.Reason.SHUT_DOWN) },
                settled = settled,
                action = {
                    // A close names no window the editor has, and the client closes whatever screen it shows.
                    shown.player.closeInventory()
                    cancel(shown, restore = true, Answer.Reason.SHUT_DOWN)
                },
            )
        }
    }

    private fun cancel(shown: Open, restore: Boolean, reason: Answer.Reason) {
        if (restore) restore(shown.player, shown.at)
        if (!shown.asked.cancel(reason)) return
        shown.prompt.cancel?.let { cancel -> guarded(shown.player, "sign prompt cancel") { cancel(shown.player) } }
    }

    // The real block is read on the thread that owns its region, which on Folia is not the player's.
    private fun restore(player: Player, at: Location) {
        tasks.onRegion(at) { if (player.isOnline) adapter.restore(player, at) }
    }

    private fun guarded(player: Player, what: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            plugin.logger.log(Level.SEVERE, "A $what failed for ${player.name}", failure)
        }
    }
}
