package studio.sculk.connection

import kotlinx.coroutines.CoroutineScope
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.runtime.SculkLog
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Where configuration steps run on this server. */
@SculkExperimental
public enum class StepPhase {
    /** In the configuration phase, before the player enters the world, on the loading screen (Paper 1.21.7+, Velocity). */
    CONFIGURATION,

    /** Right after join, with the player already in the world: the fallback where the configuration hook is missing (Paper 1.21.4). */
    JOIN,
}

/** What a step decides. */
@SculkExperimental
public sealed interface StepResult {
    /** Goes on to the next step, and into the world after the last. */
    @SculkExperimental
    public data object Continue : StepResult

    /** Disconnects the player with [reason]; later steps do not run. */
    @SculkExperimental
    public class Disconnect(public val reason: Component) : StepResult {
        override fun toString(): String = "Disconnect($reason)"
    }
}

/** A player going through the configuration steps. */
@SculkExperimental
public interface ConfiguringPlayer {
    public val playerId: UUID
    public val name: String

    /**
     * Sends to the player's client: resource packs, dialogs, messages. Before join this is the
     * configuration connection's audience, which shows no chat or titles in the configuration phase.
     */
    public val audience: Audience

    /** The brand the client announced, or null where it is not known yet or the platform cannot read it there. */
    public val clientBrand: String?

    public val isConnected: Boolean

    /** The value [key] preloaded at login, or null. */
    public fun <T : Any> preloaded(key: PreloadKey<T>): T?

    /** Reads [key] from the client, as [Cookies.read] does. */
    public suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?>

    /** Stores [value] under [key] on the client, as [Cookies.store] does. */
    public fun <T : Any> storeCookie(key: CookieKey<T>, value: T): SculkResult<Unit>
}

/**
 * Ordered steps every connecting player goes through before playing: load a profile, check a pack,
 * show the rules. Steps run lowest `order` first, then in the order added; each is bounded by its
 * timeout and handled by its [OnFailure] when it throws or overruns.
 *
 * On Paper the steps run after `sculk-resourcepack` has settled its join packs, so a step may rely on
 * them. [phase] says whether they run before the world ([StepPhase.CONFIGURATION]) or just after join.
 * Context: [studio.sculk.execution.ExecutionContext.Async]; a step may suspend for as long as its timeout.
 */
@SculkExperimental
public interface ConfigurationSteps {
    public val phase: StepPhase

    /**
     * Adds a step called [name]. [run] gets the player once per connection and is bounded by [timeout];
     * when it throws or overruns, [onFailure] decides whether they may still join. Closing the handle
     * removes the step for later connections.
     */
    public fun step(
        name: String,
        order: Int = 0,
        timeout: Duration = DEFAULT_TIMEOUT,
        onFailure: OnFailure = OnFailure.deny,
        run: suspend (ConfiguringPlayer) -> StepResult,
    ): SculkHandle

    @SculkExperimental
    public companion object {
        public val DEFAULT_TIMEOUT: Duration = 10.seconds
    }
}

/** The step runner every platform shares. */
@SculkInternal
public class StepPipeline(
    private val scope: CoroutineScope,
    /** Where step bodies run: a pool that may block. */
    private val work: CoroutineContext,
    private val log: SculkLog,
    override val phase: StepPhase,
) : ConfigurationSteps {
    private class Step(
        val name: String,
        val order: Int,
        val sequence: Long,
        val timeout: Duration,
        val onFailure: OnFailure,
        val run: suspend (ConfiguringPlayer) -> StepResult,
    )

    private val steps = CopyOnWriteArrayList<Step>()
    private val sequence = AtomicLong()

    public val isEmpty: Boolean get() = steps.isEmpty()

    /** The longest [run] can take: every step's timeout in turn. */
    public fun worstCase(): Duration = steps.fold(Duration.ZERO) { total, step -> total + step.timeout }

    override fun step(
        name: String,
        order: Int,
        timeout: Duration,
        onFailure: OnFailure,
        run: suspend (ConfiguringPlayer) -> StepResult,
    ): SculkHandle {
        require(timeout.isPositive()) { "A step needs a positive timeout, but '$name' had $timeout." }
        val step = Step(name, order, sequence.getAndIncrement(), timeout, onFailure, run)
        steps += step
        return SculkHandle.once { steps.remove(step) }
    }

    /** Runs every step for [player] in order; the first disconnect ends the run. */
    public suspend fun run(player: ConfiguringPlayer): StepResult {
        val ordered = steps.sortedWith(compareBy<Step> { it.order }.thenBy { it.sequence })
        for (step in ordered) {
            if (!player.isConnected) return StepResult.Continue
            val result = when (
                val outcome =
                    guarded(scope, work, log, player.name, "Configuration step '${step.name}'", step.timeout, step.onFailure) {
                        step.run(player)
                    }
            ) {
                is Guarded.Done -> outcome.value
                is Guarded.Skipped -> StepResult.Continue
                is Guarded.Refused -> StepResult.Disconnect(outcome.reason)
            }
            if (result is StepResult.Disconnect) return result
        }
        return StepResult.Continue
    }
}
