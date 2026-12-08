package studio.sculk.world

import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.WorldBorder
import org.bukkit.entity.Player
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.currentExecution
import studio.sculk.execution.withGlobal
import studio.sculk.paper.ref
import studio.sculk.paper.withEntity
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A world border: centred on [centerX], [centerZ], [size] blocks across. Outside it, past
 * [damageBuffer] blocks, a player takes [damagePerBlock] for every further block each second; the
 * screen tints within [warningDistance] blocks of it and [warningTime] before a shrinking
 * border reaches the player, counted in whole seconds.
 */
@SculkExperimental
public data class BorderSpec(
    public val centerX: Double,
    public val centerZ: Double,
    public val size: Double,
    public val damageBuffer: Double = 5.0,
    public val damagePerBlock: Double = 0.2,
    public val warningDistance: Int = 5,
    public val warningTime: Duration = 15.seconds,
) {
    init {
        require(size.isFinite() && size >= 1.0 && size <= MAX_SIZE) { "A border is 1 to $MAX_SIZE blocks across, but was $size." }
        require(centerX.isFinite() && centerZ.isFinite() && maxOf(-centerX, centerX, -centerZ, centerZ) <= MAX_CENTER) {
            "A border's centre is within $MAX_CENTER blocks of 0, but was $centerX, $centerZ."
        }
        require(damageBuffer >= 0 && damagePerBlock >= 0) { "Border damage values are zero or more." }
        require(warningDistance >= 0 && !warningTime.isNegative() && warningTime.inWholeSeconds <= Int.MAX_VALUE) {
            "Border warning values are zero or more, and the warning time fits in whole seconds."
        }
    }

    @SculkExperimental
    public companion object {
        /** The largest border Minecraft allows. */
        public const val MAX_SIZE: Double = 5.9999968E7

        /** The farthest a border's centre may be from 0 on either axis. */
        public const val MAX_CENTER: Double = 2.9999984E7
    }
}

/**
 * World borders, for a whole world and for single players. Every supported server has
 * both through the API.
 *
 * A world's border is global state: writes run on the global region (the main thread on Paper, the
 * global region thread on Folia and Canvas), which ticks it; reads run on any thread. A player's
 * own border is sent to that player only and changes on the player's thread. Paper fires its
 * border events for both, and a listener may cancel or change a change, so every write returns the
 * border as it reads afterwards.
 */
@SculkExperimental
public object WorldBorders {
    /** [world]'s border; while it moves, its size is where it stands now. Any thread. */
    public fun get(world: World): BorderSpec = read(world.worldBorder)

    /**
     * Sets [world]'s border to [spec] from any thread of a Sculk scope, on the global region, moving
     * its size there over [transition] (at once when zero). Returns the border afterwards.
     */
    public suspend fun set(world: World, spec: BorderSpec, transition: Duration = Duration.ZERO): SculkResult<BorderSpec> =
        withGlobal { setNow(world, spec, transition) }

    /**
     * As [set], on the calling thread, which must be the global region; anywhere else this throws
     * [IllegalStateException]. [SculkFailure.InvalidInput] for a negative [transition].
     */
    public fun setNow(world: World, spec: BorderSpec, transition: Duration = Duration.ZERO): SculkResult<BorderSpec> {
        if (transition.isNegative()) return negative(transition)
        requireGlobal("Changing a world border")
        val border = world.worldBorder
        apply(border, spec, transition)
        return SculkResult.success(read(border))
    }

    /** Puts [world]'s border back to the vanilla default, 60 million blocks across around 0, 0. On the global region. */
    public suspend fun reset(world: World): BorderSpec = withGlobal {
        world.worldBorder.reset()
        read(world.worldBorder)
    }

    /**
     * The border [player] sees: their own when a plugin gave them one, otherwise null, and they see
     * their world's. Any thread.
     */
    public fun of(player: Player): BorderSpec? = player.worldBorder?.let(::read)

    /**
     * Gives [player] a border of their own, which only they see and which replaces their world's
     * for them, moving to [spec] over [transition]. Runs on the player's thread and returns a
     * handle owned by [scope]: closing it gives the player their world's border back, unless
     * another border has replaced this one meanwhile. Paper keeps a player's border only while they
     * stay online.
     *
     * Fails with [SculkFailure.InvalidInput] when the player left before it could be shown or for a
     * negative [transition]. Throws [IllegalStateException] for a closed [scope].
     */
    public suspend fun show(
        player: Player,
        spec: BorderSpec,
        scope: ResourceScope,
        transition: Duration = Duration.ZERO,
    ): SculkResult<PlayerBorder> {
        check(!scope.isClosed) { "Cannot show a border for closed scope '${scope.name}'." }
        if (transition.isNegative()) return negative(transition)
        val executor = currentExecution().executor
        val shown = withEntity(player) {
            val border = Bukkit.createWorldBorder()
            if (transition == Duration.ZERO) {
                apply(border, spec, Duration.ZERO)
                player.worldBorder = border
            } else {
                // A move starts from the size the player sees now; Paper sends the move once the border is theirs.
                apply(border, spec.copy(size = player.worldBorder?.size ?: player.world.worldBorder.size), Duration.ZERO)
                player.worldBorder = border
                apply(border, spec, transition)
            }
            border
        }
        val border = (shown as? EntityResult.Ran)?.value ?: return gone(player)
        return SculkResult.success(scope.own(ShownBorder(player, border, executor)))
    }

    internal fun read(border: WorldBorder): BorderSpec {
        val center = border.center
        return BorderSpec(
            center.x,
            center.z,
            border.size,
            border.damageBuffer,
            border.damageAmount,
            border.warningDistance,
            border.warningTime.seconds,
        )
    }

    internal fun apply(border: WorldBorder, spec: BorderSpec, transition: Duration) {
        border.setCenter(spec.centerX, spec.centerZ)
        border.damageBuffer = spec.damageBuffer
        border.damageAmount = spec.damagePerBlock
        border.warningDistance = spec.warningDistance
        border.warningTime = spec.warningTime.inWholeSeconds.toInt()
        if (transition == Duration.ZERO) {
            border.size = spec.size
        } else {
            border.setSize(spec.size, TimeUnit.MILLISECONDS, transition.inWholeMilliseconds)
        }
    }

    private fun negative(transition: Duration): SculkFailure =
        SculkFailure.InvalidInput("border transition", "zero or a positive duration", transition.toString())

    private fun gone(player: Player): SculkFailure =
        SculkFailure.InvalidInput("player ${player.name}", "a player who is online", "a player who left")
}

/**
 * A border shown to one player by [WorldBorders.show]. Closing it, from any thread, gives the player
 * their world's border back on their thread; nothing happens if they left or see another border by
 * then. Idempotent.
 */
@SculkExperimental
public interface PlayerBorder : SculkHandle {
    /** The player who sees it. */
    public val player: UUID

    /** Whether it is still the border the player sees. Any thread. */
    public val isShown: Boolean

    /**
     * Moves this border to [spec] over [transition], on the player's thread. [SculkFailure.InvalidInput]
     * when it is no longer shown or for a negative [transition].
     */
    public suspend fun update(spec: BorderSpec, transition: Duration = Duration.ZERO): SculkResult<BorderSpec>
}

private class ShownBorder(private val bukkit: Player, private val border: WorldBorder, private val executor: SculkExecutor) :
    PlayerBorder {
    private val closed = AtomicBoolean()

    override val player: UUID = bukkit.uniqueId

    override val isShown: Boolean get() = !closed.get() && bukkit.isOnline && bukkit.worldBorder === border

    override suspend fun update(spec: BorderSpec, transition: Duration): SculkResult<BorderSpec> {
        if (transition.isNegative()) {
            return SculkFailure.InvalidInput("border transition", "zero or a positive duration", transition.toString())
        }
        val updated = withEntity(bukkit) {
            if (!isShown) return@withEntity null
            WorldBorders.apply(border, spec, transition)
            WorldBorders.read(border)
        }
        return (updated as? EntityResult.Ran)?.value?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("player border", "a border still shown", "one the player no longer sees")
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val context = ExecutionContext.Entity(bukkit.ref)
        if (executor.owns(context)) {
            restore()
            return
        }
        try {
            executor.schedule(
                context,
                0,
                object : SculkExecutor.Work {
                    override fun run() = restore()
                },
            )
        } catch (refused: IllegalStateException) {
            // The runtime is shutting down and schedules nothing; the player keeps the border until they leave.
        }
    }

    private fun restore() {
        if (bukkit.worldBorder === border) bukkit.worldBorder = null
    }
}
