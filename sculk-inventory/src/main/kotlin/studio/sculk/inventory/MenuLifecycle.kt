package studio.sculk.inventory

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.task.Answer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Why a menu session ended; see [MenuBuilder.onLeave]. */
@SculkExperimental
public enum class MenuLeaveReason {
    /** The player closed it, a handler or the plugin closed it, or it never opened. */
    CLOSED,

    /** The player left the server. */
    LEFT,

    /** Another menu or inventory took its place, such as through `show`, `push` or `back`. */
    REPLACED,

    /** The runtime closed, as the plugin disabled or reloaded. */
    SHUT_DOWN,
    ;

    internal fun toAnswer(): Answer.Reason = when (this) {
        CLOSED -> Answer.Reason.CLOSED
        LEFT -> Answer.Reason.LEFT
        REPLACED -> Answer.Reason.REPLACED
        SHUT_DOWN -> Answer.Reason.SHUT_DOWN
    }
}

/**
 * One tick of a ticking menu, handed to [MenuBuilder.onTick] on the player's own thread once per interval, before
 * the menu draws again. [update] changes the state that draw shows; the rest reach the session as a click's do.
 */
@SculkExperimental
public class MenuTick<S : Any> internal constructor(
    public val player: Player,
    /** The state as the tick began. */
    public val state: S,
    /** The ticks the menu has ticked through since it opened, this one included. */
    public val ticks: Long,
    private val control: MenuControl<S>,
) {
    /** Replaces the state with [transform] of it; this tick's draw shows it. */
    public fun update(transform: (S) -> S) {
        control.update(transform)
    }

    /** Closes the menu after this tick. */
    public fun close() {
        control.close()
    }

    /** Replaces this menu with [menu] at [state] after this tick. */
    public fun <T : Any> show(menu: MenuSpec<T>, state: T) {
        control.show(menu, state)
    }

    /** Starts [block] as [MenuClick.launch] does. */
    public fun launch(block: suspend CoroutineScope.() -> Unit): Job = control.launch(block)
}

/** A slot a click acts on and what it shows; see [MenuRender.buttons]. */
@SculkExperimental
public class MenuButton internal constructor(public val slot: Int, public val item: ItemSpec) {
    override fun equals(other: Any?): Boolean = other is MenuButton && other.slot == slot && other.item == item

    override fun hashCode(): Int = 31 * slot + item.hashCode()

    override fun toString(): String = "MenuButton($slot, $item)"
}

/**
 * The work each player started with [MenuClick.launchExclusive], by key, so a second click finds the first still
 * running. A key is taken before its job starts and released only when that job completes, so no two jobs with one
 * key ever run at once for a player.
 */
internal class ExclusiveJobs {
    private val running = ConcurrentHashMap<Pair<UUID, Any>, Job>()

    /** Starts the lazy job [launch] returns unless [player] holds [key]; null, and nothing starts, when they do. */
    fun start(player: UUID, key: Any, launch: (CoroutineStart) -> Job): Job? {
        val slot = player to key
        val job = launch(CoroutineStart.LAZY)
        if (running.putIfAbsent(slot, job) != null) {
            job.cancel()
            return null
        }
        job.invokeOnCompletion { running.remove(slot, job) }
        job.start()
        return job
    }

    /** Whether [player] holds [key] now. */
    fun holds(player: UUID, key: Any): Boolean = running.containsKey(player to key)

    /** The key clicks share when they name none. */
    internal object AnyClick {
        override fun toString(): String = "any click"
    }
}
