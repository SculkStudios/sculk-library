package studio.sculk.effect.testing

import org.bukkit.Location
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.EffectHandle
import studio.sculk.effect.Effects
import studio.sculk.effect.Emitter
import studio.sculk.effect.EmitterSpec
import studio.sculk.effect.FireworkSpec
import studio.sculk.effect.Origin
import studio.sculk.effect.Playback
import studio.sculk.effect.PostEffect
import studio.sculk.effect.PostEffects
import studio.sculk.effect.SoundCue
import studio.sculk.effect.Viewers
import studio.sculk.effect.VisualBudget
import studio.sculk.effect.WaypointSpec
import studio.sculk.effect.Waypoints
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * An [Effects] for tests of code that starts emitters, plays cues and changes screens and waypoints,
 * without a server. It keeps everything asked of it, and answers [PostEffects.isAvailable] and
 * [Waypoints.isAvailable] as told, failing with the same [SculkFailure.UnsupportedCapability] the
 * real one returns when they are false.
 *
 * It has no world and no clock, so it cannot know who is in range, what the budget let through, or
 * when an emitter or cue ends: [EffectHandle.isRunning] and [remainingBudget] throw. Test the frames
 * themselves with `EmitterSpec.pointsAt`, and what a client sees on a server, as
 * `integration-tests/effects` does. Thread-safe.
 */
@SculkExperimental
public class FakeEffects(
    override val budget: VisualBudget = VisualBudget.DEFAULT,
    postEffectsAvailable: Boolean = true,
    waypointsAvailable: Boolean = true,
) : Effects {
    private val started = CopyOnWriteArrayList<FakeEmitter>()
    private val cues = CopyOnWriteArrayList<FakePlayback>()
    private val launched = CopyOnWriteArrayList<FakeFirework>()

    /** Every emitter started here, closed or not, in start order. */
    public val emitted: List<FakeEmitter> get() = started.toList()

    /** Every cue played here, closed or not, in play order. */
    public val played: List<FakePlayback> get() = cues.toList()

    /** Every firework launched or burst here, closed or not, in order. */
    public val fireworks: List<FakeFirework> get() = launched.toList()

    override val emitters: Collection<Emitter> get() = started.filter { !it.isClosed }

    override val postEffects: FakePostEffects = FakePostEffects(postEffectsAvailable)

    override val waypoints: FakeWaypoints = FakeWaypoints(waypointsAvailable)

    override fun emit(spec: EmitterSpec, origin: Origin, viewers: Viewers): Emitter =
        FakeEmitter(spec, origin, viewers).also { started += it }

    override fun play(cue: SoundCue, player: Player): Playback =
        FakePlayback(cue, player.uniqueId, null, Viewers.only(player)).also { cues += it }

    override fun play(cue: SoundCue, origin: Origin, viewers: Viewers): Playback =
        FakePlayback(cue, null, origin, viewers).also { cues += it }

    override fun remainingBudget(player: Player): Long =
        throw UnsupportedOperationException("FakeEffects sends no particles, so it keeps no budget; test thinning on a server.")

    override fun launch(spec: FireworkSpec, at: Location): EffectHandle = FakeFirework(spec, at, burst = false).also { launched += it }

    override fun burst(spec: FireworkSpec, at: Location): EffectHandle = FakeFirework(spec, at, burst = true).also { launched += it }
}

// Shared by the fake emitter and playback: closing is all a fake can follow.
internal class FakeClosing : EffectHandle {
    @Volatile var isClosed: Boolean = false
        private set

    override val isRunning: Boolean
        get() = throw UnsupportedOperationException(
            "A fake cannot tell when an effect ends by itself (its duration, its entity leaving); check isClosed, or test on a server.",
        )

    override fun close() {
        isClosed = true
    }
}

/** An emitter of [FakeEffects]: what was asked of it. */
@SculkExperimental
public class FakeEmitter internal constructor(
    override val spec: EmitterSpec,
    override val origin: Origin,
    override val viewers: Viewers,
    private val closing: FakeClosing = FakeClosing(),
) : Emitter,
    EffectHandle by closing {
    /** Whether [close] was called. */
    public val isClosed: Boolean get() = closing.isClosed

    override fun toString(): String = "FakeEmitter($spec at $origin)"
}

/** A cue of [FakeEffects]: to one [player] by id, or at an [origin] for [viewers]. */
@SculkExperimental
public class FakePlayback internal constructor(
    override val cue: SoundCue,
    public val player: UUID?,
    public val origin: Origin?,
    public val viewers: Viewers,
    private val closing: FakeClosing = FakeClosing(),
) : Playback,
    EffectHandle by closing {
    /** Whether [close] was called. */
    public val isClosed: Boolean get() = closing.isClosed

    override fun toString(): String = "FakePlayback($cue to ${player ?: origin})"
}

/** The post effects of [FakeEffects]: kept per player, refused when not [isAvailable]. */
@SculkExperimental
public class FakePostEffects internal constructor(override val isAvailable: Boolean) : PostEffects {
    private val shown = ConcurrentHashMap<UUID, MutableList<PostEffect>>()

    override fun show(player: Player, effect: PostEffect): SculkResult<SculkHandle> {
        if (!isAvailable) return SculkFailure.UnsupportedCapability("Post effects", "this fake was made without them")
        val list = shown.computeIfAbsent(player.uniqueId) { CopyOnWriteArrayList() }
        list += effect
        return SculkResult.success(SculkHandle.once { list.remove(effect) })
    }

    override fun shownTo(player: Player): List<PostEffect> = shown[player.uniqueId]?.distinct().orEmpty()

    override fun clear(player: Player) {
        shown.remove(player.uniqueId)
    }
}

/** The waypoints of [FakeEffects]: what each entity was shown as and how often it is hidden, by id. */
@SculkExperimental
public class FakeWaypoints internal constructor(override val isAvailable: Boolean) : Waypoints {
    private val shown = ConcurrentHashMap<UUID, WaypointSpec>()
    private val hides = ConcurrentHashMap<UUID, Int>()

    override fun show(entity: LivingEntity, waypoint: WaypointSpec): SculkResult<SculkHandle> {
        if (!isAvailable) return unsupported()
        val id = entity.uniqueId
        shown[id] = waypoint
        return SculkResult.success(SculkHandle.once { shown.remove(id, waypoint) })
    }

    override fun hide(entity: LivingEntity): SculkResult<SculkHandle> {
        if (!isAvailable) return unsupported()
        val id = entity.uniqueId
        hides.merge(id, 1, Int::plus)
        return SculkResult.success(SculkHandle.once { hides.computeIfPresent(id) { _, count -> (count - 1).takeIf { it > 0 } } })
    }

    /** How the entity with [id] is shown, or null when it is not, or is hidden: hiding wins as on a server. */
    public fun shownAs(id: UUID): WaypointSpec? = if (isHidden(id)) null else shown[id]

    /** Whether the entity with [id] is hidden from every locator bar. */
    public fun isHidden(id: UUID): Boolean = (hides[id] ?: 0) > 0

    private fun unsupported(): SculkFailure = SculkFailure.UnsupportedCapability("Waypoints", "this fake was made without them")
}

/** A firework of [FakeEffects]: what was asked, and whether it was to [burst] in place rather than fly. */
@SculkExperimental
public class FakeFirework internal constructor(
    public val spec: FireworkSpec,
    at: Location,
    public val burst: Boolean,
    private val closing: FakeClosing = FakeClosing(),
) : EffectHandle by closing {
    private val place: Location = at.clone()

    /** Where it was launched or burst; a copy. */
    public val at: Location get() = place.clone()

    /** Whether [close] was called. */
    public val isClosed: Boolean get() = closing.isClosed

    override fun toString(): String = "FakeFirework($spec at ${at.x}, ${at.y}, ${at.z}, burst=$burst)"
}
