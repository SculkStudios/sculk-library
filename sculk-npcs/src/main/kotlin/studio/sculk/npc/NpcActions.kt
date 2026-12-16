package studio.sculk.npc

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Material
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** One step of [NpcActions], run in order for the player who clicked. */
@SculkExperimental
public sealed class NpcStep {
    /** Sends [template], a trusted template in which `<player>` is the player's name, never parsed. */
    @SculkExperimental
    public data class Message(public val template: String) : NpcStep()

    /** Runs [line], without its `/`, as the player; `{player}` becomes their name. */
    @SculkExperimental
    public data class PlayerCommand(public val line: String) : NpcStep()

    /** Runs [line], without its `/`, as the console; `{player}` becomes the player's name. */
    @SculkExperimental
    public data class ConsoleCommand(public val line: String) : NpcStep()

    /** Plays [sound] to the player only. */
    @SculkExperimental
    public data class PlaySound(public val sound: Key, public val volume: Float = 1f, public val pitch: Float = 1f) : NpcStep()

    /** Waits [ticks] before the next step; the player leaving ends the run. */
    @SculkExperimental
    public data class Delay(public val ticks: Int) : NpcStep()

    /** Sends the player to the server at [host] and [port], which must accept transfers. */
    @SculkExperimental
    public data class Transfer(public val host: String, public val port: Int) : NpcStep()

    /** Stops the run, showing [otherwise] when given, unless the player has [node]. */
    @SculkExperimental
    public data class RequirePermission(public val node: String, public val otherwise: String? = null) : NpcStep()

    /**
     * Stops the run, showing [otherwise] when given, unless the player carries [amount] of [material]; with
     * [take], removes them before the next step, so two runs cannot spend the same items.
     */
    @SculkExperimental
    public data class RequireItem(
        public val material: Material,
        public val amount: Int = 1,
        public val take: Boolean = false,
        public val otherwise: String? = null,
    ) : NpcStep()
}

/**
 * What a click on an NPC does, as a list of steps: messages, commands, sounds, delays, a transfer, and
 * requirements that stop the run. Use [handler] as an NPC's click handler. A player runs one pipeline at a time:
 * a click while their run is waiting is ignored. Immutable.
 *
 * ```kotlin
 * val ferry = npcActions {
 *     requireItem(Material.GOLD_NUGGET, amount = 3, take = true, otherwise = "<danger>The ferry costs 3 gold.")
 *     message("<primary>All aboard, <player>!")
 *     sound(Key.key("entity.boat.paddle_water"))
 *     delay(2.seconds)
 *     command("warp island")
 * }
 * val ferryman = npc { onRightClick(ferry.handler(sculk)) }
 * ```
 */
@SculkExperimental
public class NpcActions internal constructor(steps: List<NpcStep>) {
    /** The steps, in the order they run. */
    public val steps: List<NpcStep> = steps.toList()

    private val running = ConcurrentHashMap.newKeySet<UUID>()

    /**
     * A click handler running the steps for the clicking player on their own thread, scheduled by [runtime], with
     * templates rendered by [text]. Console commands run on the global thread. A step that throws is logged to the
     * plugin's logger and ends the run.
     */
    @OptIn(SculkInternal::class)
    public fun handler(runtime: PaperRuntime, text: Text = Text.DEFAULT): (NpcClick) -> Unit {
        val tasks = runtime.ownerTasks
        val logger = runtime.plugin.logger
        return { click -> run(PaperTarget(click.player, tasks, text, logger)) }
    }

    internal fun run(target: NpcTarget) {
        if (!running.add(target.id)) return
        step(target, 0)
    }

    // Each step runs on the player's thread; a delay hands the rest to the player's next due tick.
    private fun step(target: NpcTarget, from: Int) {
        var index = from
        try {
            while (index < steps.size) {
                when (val step = steps[index]) {
                    is NpcStep.Delay -> {
                        val next = index + 1
                        if (!target.later(step.ticks, { step(target, next) }, { running.remove(target.id) })) running.remove(target.id)
                        return
                    }

                    else -> if (!target.perform(step)) break
                }
                index++
            }
        } catch (failure: RuntimeException) {
            target.failed(steps[index], failure)
        }
        running.remove(target.id)
    }

    @SculkExperimental
    public companion object {
        /**
         * Steps written as text, one per line, as a configuration file holds them: `message: <text>`,
         * `command: <line>`, `console: <line>`, `sound: <key> [volume] [pitch]`, `delay: <20t | 2s | 500ms>`,
         * `transfer: <host>:<port>`, `permission: <node> [| <message>]` and
         * `item: <material> [amount] [take] [| <message>]`. Fails with [SculkFailure.InvalidInput] naming the
         * first line that is not one of them.
         */
        public fun parse(lines: List<String>): SculkResult<NpcActions> = parse(lines) { it.isItem }

        // Whether a material is an item is a registry lookup: unit tests pass their own.
        internal fun parse(lines: List<String>, isItem: (Material) -> Boolean): SculkResult<NpcActions> {
            val steps = mutableListOf<NpcStep>()
            lines.forEachIndexed { index, line ->
                when (val step = parseStep(line, isItem)) {
                    null -> return SculkFailure.InvalidInput(
                        "NPC action ${index + 1}",
                        "one of ${KINDS.joinToString()}",
                        line.take(MAX_SHOWN),
                    )

                    else -> steps += step
                }
            }
            return SculkResult.success(NpcActions(steps))
        }

        private val KINDS = listOf("message", "command", "console", "sound", "delay", "transfer", "permission", "item")
        private const val MAX_SHOWN = 64
        private val NAME = Regex("[A-Za-z0-9_.]{1,16}")

        // A name is substituted into a command only when it cannot carry a second argument or a selector.
        internal fun command(line: String, player: String): String? = when {
            "{player}" !in line -> line
            NAME.matches(player) -> line.replace("{player}", player)
            else -> null
        }

        private fun parseStep(line: String, isItem: (Material) -> Boolean): NpcStep? {
            val kind = line.substringBefore(':', "").trim().lowercase()
            val rest = line.substringAfter(':', "").trim()
            if (rest.isEmpty()) return null
            val (body, otherwise) = rest.split('|', limit = 2).let { it[0].trim() to it.getOrNull(1)?.trim()?.ifEmpty { null } }
            val words = body.split(' ').filter { it.isNotEmpty() }
            return when (kind) {
                "message" -> NpcStep.Message(rest)
                "command" -> NpcStep.PlayerCommand(rest.removePrefix("/"))
                "console" -> NpcStep.ConsoleCommand(rest.removePrefix("/"))
                "sound" -> parseSound(words)
                "delay" -> parseTicks(rest)?.let { NpcStep.Delay(it) }
                "transfer" -> parseTransfer(rest)
                "permission" -> words.singleOrNull()?.let { NpcStep.RequirePermission(it, otherwise) }
                "item" -> parseItem(words, otherwise, isItem)
                else -> null
            }
        }

        private fun parseSound(words: List<String>): NpcStep? {
            val key = words.firstOrNull()?.takeIf { Key.parseable(it) } ?: return null
            val volume = words.getOrNull(1)?.let { it.toFloatOrNull() ?: return null } ?: 1f
            val pitch = words.getOrNull(2)?.let { it.toFloatOrNull() ?: return null } ?: 1f
            return NpcStep.PlaySound(Key.key(key), volume, pitch)
        }

        private fun parseTicks(text: String): Int? {
            val ticks = when {
                text.endsWith("ms") -> text.removeSuffix("ms").trim().toLongOrNull()?.milliseconds?.let {
                    it.inWholeMilliseconds /
                        MILLIS_PER_TICK
                }

                text.endsWith("t") -> text.removeSuffix("t").trim().toLongOrNull()

                text.endsWith("s") -> text.removeSuffix("s").trim().toDoubleOrNull()?.seconds?.let {
                    it.inWholeMilliseconds /
                        MILLIS_PER_TICK
                }

                else -> null
            }
            return ticks?.takeIf { it in 1..MAX_DELAY_TICKS }?.toInt()
        }

        private fun parseTransfer(text: String): NpcStep? {
            val host = text.substringBeforeLast(':', "")
            val port = text.substringAfterLast(':', "").toIntOrNull()
            if (host.isEmpty() || host.any { it.isWhitespace() } || port == null || port !in 1..MAX_PORT) return null
            return NpcStep.Transfer(host, port)
        }

        private fun parseItem(words: List<String>, otherwise: String?, isItem: (Material) -> Boolean): NpcStep? {
            val material =
                words.firstOrNull()?.let { Material.matchMaterial(it) }?.takeIf { it !in AIR && isItem(it) }
                    ?: return null
            val amount = words.getOrNull(1)?.let { it.toIntOrNull() ?: return null } ?: 1
            val take = when (words.getOrNull(2)) {
                null -> false
                "take" -> true
                else -> return null
            }
            if (amount < 1 || words.size > 3) return null
            return NpcStep.RequireItem(material, amount, take, otherwise)
        }

        private val AIR = setOf(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR)
        private const val MILLIS_PER_TICK = 50
        private const val MAX_DELAY_TICKS = 20L * 60 * 10
        private const val MAX_PORT = 65_535
    }
}

/** Builds [NpcActions]; see [npcActions]. */
@SculkExperimental
@NpcDsl
public class NpcActionsBuilder internal constructor() {
    private val steps = mutableListOf<NpcStep>()

    /** Sends [template], in which `<player>` is the player's name. */
    public fun message(template: String) {
        steps += NpcStep.Message(template)
    }

    /** Runs [line] as the player; `{player}` becomes their name. */
    public fun command(line: String) {
        steps += NpcStep.PlayerCommand(line.removePrefix("/"))
    }

    /** Runs [line] as the console; `{player}` becomes the player's name. */
    public fun console(line: String) {
        steps += NpcStep.ConsoleCommand(line.removePrefix("/"))
    }

    /** Plays [sound] to the player only. */
    public fun sound(sound: Key, volume: Float = 1f, pitch: Float = 1f) {
        steps += NpcStep.PlaySound(sound, volume, pitch)
    }

    /** Waits [duration], rounded down to whole ticks and at least one, before the next step. */
    public fun delay(duration: Duration) {
        steps += NpcStep.Delay((duration.inWholeMilliseconds / 50).coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
    }

    /** Sends the player to another server; see [NpcStep.Transfer]. */
    public fun transfer(host: String, port: Int) {
        require(port in 1..65_535) { "a port is 1 to 65535, not $port" }
        steps += NpcStep.Transfer(host, port)
    }

    /** Stops the run unless the player has [node]; see [NpcStep.RequirePermission]. */
    public fun requirePermission(node: String, otherwise: String? = null) {
        steps += NpcStep.RequirePermission(node, otherwise)
    }

    /** Stops the run unless the player carries the items; see [NpcStep.RequireItem]. */
    public fun requireItem(material: Material, amount: Int = 1, take: Boolean = false, otherwise: String? = null) {
        require(amount >= 1) { "an item requirement is at least one, not $amount" }
        steps += NpcStep.RequireItem(material, amount, take, otherwise)
    }

    internal fun build(): NpcActions = NpcActions(steps)
}

/** Declares [NpcActions]. */
@SculkExperimental
public fun npcActions(build: NpcActionsBuilder.() -> Unit): NpcActions = NpcActionsBuilder().apply(build).build()

/** Who a run acts on; the server's player, or a recording in tests. */
internal interface NpcTarget {
    val id: UUID

    /** Performs [step]; false stops the run. Never given a [NpcStep.Delay]. */
    fun perform(step: NpcStep): Boolean

    /** Runs [next] [ticks] later on the player's thread, or [ended] when it never will; false when refused at once. */
    fun later(ticks: Int, next: () -> Unit, ended: () -> Unit): Boolean

    fun failed(step: NpcStep, failure: RuntimeException)
}

private class PaperTarget(private val player: Player, private val tasks: OwnerTasks, private val text: Text, private val logger: Logger) :
    NpcTarget {
    override val id: UUID = player.uniqueId

    override fun perform(step: NpcStep): Boolean {
        when (step) {
            is NpcStep.Message -> player.sendMessage(text.render(step.template, "player" to player.name))

            is NpcStep.PlayerCommand -> NpcActions.command(step.line, player.name)?.let { player.performCommand(it) } ?: return false

            is NpcStep.ConsoleCommand -> {
                val line = NpcActions.command(step.line, player.name) ?: return false
                tasks.onGlobal { player.server.dispatchCommand(player.server.consoleSender, line) }
            }

            is NpcStep.PlaySound -> player.playSound(
                Sound.sound(step.sound, Sound.Source.MASTER, step.volume, step.pitch),
                Sound.Emitter.self(),
            )

            is NpcStep.Transfer -> player.transfer(step.host, step.port)

            is NpcStep.RequirePermission -> if (!player.hasPermission(step.node)) return refuse(step.otherwise)

            is NpcStep.RequireItem -> if (!carries(step)) return refuse(step.otherwise)

            is NpcStep.Delay -> error("a delay is scheduled, not performed")
        }
        return true
    }

    private fun refuse(otherwise: String?): Boolean {
        otherwise?.let { player.sendMessage(text.render(it, "player" to player.name)) }
        return false
    }

    // Counted and taken on the player's thread in one step, so nothing can move the items in between.
    private fun carries(step: NpcStep.RequireItem): Boolean {
        val inventory = player.inventory
        val slots = (0 until STORAGE).filter { inventory.getItem(it)?.type == step.material }
        if (slots.sumOf { inventory.getItem(it)?.amount ?: 0 } < step.amount) return false
        if (step.take) {
            var left = step.amount
            for (slot in slots) {
                val stack = inventory.getItem(slot) ?: continue
                val taken = minOf(left, stack.amount)
                inventory.setItem(slot, if (taken == stack.amount) null else stack.apply { amount -= taken })
                left -= taken
                if (left == 0) break
            }
        }
        return true
    }

    override fun later(ticks: Int, next: () -> Unit, ended: () -> Unit): Boolean {
        var ran = false
        tasks.onEntity(player, ticks, refused = ended, settled = { if (!ran) ended() }) {
            ran = true
            next()
        }
        return true
    }

    override fun failed(step: NpcStep, failure: RuntimeException) {
        logger.log(Level.WARNING, "An NPC action failed at $step", failure)
    }

    private companion object {
        // The hotbar and the main inventory; armour and the offhand are not spent.
        const val STORAGE = 36
    }
}
