package studio.sculk.effect

import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * How an emitter draws a [shape] in [particle] over time: a frame every [periodTicks], for
 * [durationTicks] or until closed, to players within [range] blocks of its origin. Immutable.
 *
 * Each frame is sampled at its tick, counted from the emitter's start: the shape is scaled by
 * [scale], turned by [rotation] and moved by [offset], then turned with the origin's entity if it
 * follows one. [color] recolours dust and coloured particles frame by frame. With [pointsPerFrame]
 * the emitter draws like a pen: that many points per frame, walking the shape in order and wrapping.
 *
 * ```kotlin
 * val halo = emitter(Shape.circle(0.6), ParticleSpec.dust(Color.YELLOW, 0.6f)) {
 *     periodTicks = 2
 *     offset = Track.constant(Vec3d(0.0, 2.2, 0.0))
 *     rotation = Track.spin(periodTicks = 80)
 * }
 * ```
 */
@SculkExperimental
public class EmitterSpec internal constructor(
    public val shape: Shape,
    public val particle: ParticleSpec,
    public val periodTicks: Int,
    public val durationTicks: Int?,
    public val range: Double,
    public val offset: Track<Vec3d>,
    public val rotation: Track<Rotation3d>,
    public val scale: Track<Double>,
    public val color: Track<Int>?,
    public val pointsPerFrame: Int?,
) {
    init {
        require(periodTicks >= 1) { "an emitter draws at most once a tick, so its period is at least 1, not $periodTicks" }
        require(durationTicks == null || durationTicks >= 1) { "an emitter lasts at least one tick, not $durationTicks" }
        require(range.isFinite() && range > 0.0 && range <= MAX_RANGE) {
            "an emitter's range is above 0 and at most $MAX_RANGE, not $range"
        }
        require(pointsPerFrame == null || pointsPerFrame >= 1) { "a pen draws at least one point a frame, not $pointsPerFrame" }
        require(color == null || particle.isColored) { "${particle.particle.key} with ${particle.data} has no colour for a colour track" }
    }

    /**
     * Whether players beyond [NORMAL_RANGE] are reached: Minecraft sends a particle that far only when
     * told to force it, which also shows it to players whose particle setting is minimal.
     */
    public val isForced: Boolean get() = range > NORMAL_RANGE

    /** The points drawn in the frame at [tick], relative to the origin and before turning with a followed entity. */
    public fun pointsAt(tick: Long): List<Vec3d> {
        val drawn = pointsPerFrame?.let { pen ->
            val frame = Math.floorDiv(tick, periodTicks.toLong())
            val size = shape.size.toLong()
            List(minOf(pen.toLong(), size).toInt()) { i -> shape.points[Math.floorMod(frame * pen + i, size).toInt()] }
        } ?: shape.points
        val transform = Transform3d(offset.sample(tick), rotation.sample(tick), Vec3d.of(scale.sample(tick)))
        return if (transform.isIdentity) drawn else drawn.map(transform::apply)
    }

    /** The particle drawn in the frame at [tick]: [particle], recoloured when there is a [color] track. */
    public fun particleAt(tick: Long): ParticleSpec = color?.let { particle.recolored(it.sample(tick)) } ?: particle

    /** Whether every frame is the same, so the emitter computes it once. */
    public val isStill: Boolean
        get() = pointsPerFrame == null && offset.isConstant && rotation.isConstant && scale.isConstant && color == null

    /** A copy with [change] applied. */
    public fun with(change: EmitterBuilder.() -> Unit): EmitterSpec = EmitterBuilder(this).apply(change).build()

    override fun toString(): String =
        "EmitterSpec($shape, ${particle.particle.key}, every $periodTicks ticks, for ${durationTicks ?: "ever"}, range $range)"

    @SculkExperimental
    public companion object {
        /** How far Minecraft sends a particle that is not forced. */
        public const val NORMAL_RANGE: Double = 32.0

        /** How far Minecraft sends a forced particle. */
        public const val MAX_RANGE: Double = 512.0
    }
}

/** Builds an [EmitterSpec]; see [emitter]. */
@SculkExperimental
@EffectDsl
public class EmitterBuilder internal constructor(from: EmitterSpec) {
    public var shape: Shape = from.shape
    public var particle: ParticleSpec = from.particle

    /** Ticks between frames, at least 1. */
    public var periodTicks: Int = from.periodTicks

    /** How long the emitter runs, or null to run until it is closed. */
    public var durationTicks: Int? = from.durationTicks

    /** How far from the origin players see it, in blocks, up to [EmitterSpec.MAX_RANGE]. */
    public var range: Double = from.range
    public var offset: Track<Vec3d> = from.offset
    public var rotation: Track<Rotation3d> = from.rotation

    /** A uniform scale; 1 draws the shape as made. */
    public var scale: Track<Double> = from.scale

    /** A colour as `0xAARRGGBB` per frame, blended by `Interpolator.ARGB`, or null to keep the particle's own. */
    public var color: Track<Int>? = from.color

    /** Points drawn per frame, walking the shape like a pen, or null to draw it whole. */
    public var pointsPerFrame: Int? = from.pointsPerFrame

    internal fun build(): EmitterSpec =
        EmitterSpec(shape, particle, periodTicks, durationTicks, range, offset, rotation, scale, color, pointsPerFrame)
}

/** Declares an [EmitterSpec] drawing [shape] in [particle]: by default every tick, until closed, to players within 32 blocks. */
@SculkExperimental
public fun emitter(shape: Shape, particle: ParticleSpec, build: EmitterBuilder.() -> Unit = {}): EmitterSpec {
    val defaults = EmitterSpec(
        shape,
        particle,
        periodTicks = 1,
        durationTicks = null,
        range = EmitterSpec.NORMAL_RANGE,
        offset = Track.constant(Vec3d.ZERO),
        rotation = Track.constant(Rotation3d.IDENTITY),
        scale = Track.constant(1.0),
        color = null,
        pointsPerFrame = null,
    )
    return EmitterBuilder(defaults).apply(build).build()
}

/** Where an emitter or a sound plays: a fixed place, or following an entity. */
@SculkExperimental
public sealed class Origin {
    /** A fixed [location]. Effects here run on the region owning its chunk and draw nothing while that chunk is unloaded. */
    @SculkExperimental
    public class At internal constructor(location: Location) : Origin() {
        private val at: Location = location.clone()

        /** A copy of the location; changing it moves nothing. */
        public val location: Location get() = at.clone()

        override fun toString(): String = "At(${if (at.isWorldLoaded) at.world?.name else "unloaded world"} ${at.x}, ${at.y}, ${at.z})"
    }

    /**
     * [offset] blocks from [entity]'s position, in world axes. Effects here run on the entity's own
     * thread and follow it across regions and worlds; they end when it leaves the world. With
     * [turnWithEntity] a shape also turns with the entity's yaw, so +Z of the shape is where it faces.
     */
    @SculkExperimental
    public class Following internal constructor(public val entity: Entity, public val offset: Vec3d, public val turnWithEntity: Boolean) :
        Origin() {
        override fun toString(): String = "Following(${entity.uniqueId}, $offset${if (turnWithEntity) ", turning" else ""})"
    }

    @SculkExperimental
    public companion object {
        /** A fixed place; throws [IllegalArgumentException] for a location without a world. */
        public fun at(location: Location): At {
            requireNotNull(location.world) { "an effect's origin needs a location in a world: $location" }
            return At(location)
        }

        /** Follows [entity] at [offset], turning with it when [turnWithEntity] is true. */
        public fun following(entity: Entity, offset: Vec3d = Vec3d.ZERO, turnWithEntity: Boolean = false): Following =
            Following(entity, offset, turnWithEntity)
    }
}

/**
 * Who receives an effect: [Everyone] within its range, or [Only] the chosen players, kept by id so a
 * player who leaves and joins again receives it again. Chosen players still have to be in range.
 */
@SculkExperimental
public sealed class Viewers {
    /** Every player in range. */
    @SculkExperimental
    public data object Everyone : Viewers()

    /** The players [ids] names, when in range. */
    @SculkExperimental
    public class Only internal constructor(ids: Collection<UUID>) : Viewers() {
        public val ids: Set<UUID> = ids.toSet()

        override fun equals(other: Any?): Boolean = other is Only && other.ids == ids

        override fun hashCode(): Int = ids.hashCode()

        override fun toString(): String = "Only($ids)"
    }

    @SculkExperimental
    public companion object {
        /** Only [players]. */
        public fun only(vararg players: Player): Only = Only(players.map { it.uniqueId })

        /** Only the players with these ids, online now or later. */
        public fun only(ids: Collection<UUID>): Only = Only(ids)
    }
}
