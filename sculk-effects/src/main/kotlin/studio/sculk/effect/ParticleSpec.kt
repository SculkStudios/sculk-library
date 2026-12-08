package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.block.data.BlockData
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.RegistryNames

/**
 * What a particle carries besides its type, as Sculk values that never change once made. Each kind
 * fits the particles whose Paper data type it compiles to; [ParticleSpec] refuses any other pairing.
 */
@SculkExperimental
public sealed class ParticleData {
    internal abstract fun fits(type: Class<*>): Boolean

    /** The value Paper's particle API takes. Builds block data, so a server must be running. */
    internal abstract fun toBukkit(): Any?

    /** No data, for particles such as `flame` and `end_rod`. */
    @SculkExperimental
    public data object None : ParticleData() {
        override fun fits(type: Class<*>): Boolean = type == Void::class.java

        override fun toBukkit(): Any? = null
    }

    /** A coloured dust mote of [size], 0.01 to 4 as Minecraft allows; 1 is the size redstone dust shows. */
    @SculkExperimental
    public data class Dust(public val color: Color, public val size: Float = 1f) : ParticleData() {
        init {
            requireDustSize(size)
        }

        override fun fits(type: Class<*>): Boolean = type == Particle.DustOptions::class.java

        override fun toBukkit(): Any = Particle.DustOptions(color, size)
    }

    /** A dust mote that fades from [from] to [to] as it lives. */
    @SculkExperimental
    public data class DustTransition(public val from: Color, public val to: Color, public val size: Float = 1f) : ParticleData() {
        init {
            requireDustSize(size)
        }

        override fun fits(type: Class<*>): Boolean = type == Particle.DustTransition::class.java

        override fun toBukkit(): Any = Particle.DustTransition(from, to, size)
    }

    /**
     * A block's look, kept as its [state] string such as `minecraft:oak_log[axis=y]`, so the data stays
     * the same whatever happens to the [BlockData] it was made from.
     */
    @SculkExperimental
    public class Block private constructor(public val state: String) : ParticleData() {
        public constructor(block: BlockData) : this(block.asString)

        override fun fits(type: Class<*>): Boolean = type == BlockData::class.java

        override fun toBukkit(): Any = Bukkit.createBlockData(state)

        override fun equals(other: Any?): Boolean = other is Block && other.state == state

        override fun hashCode(): Int = state.hashCode()

        override fun toString(): String = "Block($state)"

        @SculkExperimental
        public companion object {
            /** The block a state string such as `minecraft:stone` names; checked against the server when first drawn. */
            public fun of(state: String): Block {
                require(state.isNotBlank()) { "a block state is not blank" }
                return Block(state.trim())
            }
        }
    }

    /** An item's look, from a copy of [stack] taken now; later changes to [stack] do not reach it. */
    @SculkExperimental
    public class Item(stack: ItemStack) : ParticleData() {
        private val copy: ItemStack = stack.clone()

        /** A copy of the item; changing it changes nothing. */
        public val stack: ItemStack get() = copy.clone()

        override fun fits(type: Class<*>): Boolean = type == ItemStack::class.java

        // Paper reads the item to build the packet and never keeps or changes it.
        override fun toBukkit(): Any = copy

        override fun equals(other: Any?): Boolean = other is Item && other.copy == copy

        override fun hashCode(): Int = copy.hashCode()

        override fun toString(): String = "Item(${copy.type})"
    }

    /** A plain colour, for particles whose Paper data type is `Color`, such as `entity_effect` on 1.21.4. */
    @SculkExperimental
    public data class Colored(public val color: Color) : ParticleData() {
        override fun fits(type: Class<*>): Boolean = type == Color::class.java

        override fun toBukkit(): Any = color
    }

    /**
     * A `trail` particle drifting toward [target] in [color] over [durationTicks], as a creaking heart
     * draws one. Every supported version has it. [target] is copied.
     */
    @SculkExperimental
    public class Trail(target: Location, public val color: Color, public val durationTicks: Int) : ParticleData() {
        private val to: Location = target.clone()

        /** Where the trail goes; a copy. */
        public val target: Location get() = to.clone()

        init {
            require(durationTicks > 0) { "a trail lasts at least a tick, not $durationTicks" }
        }

        override fun fits(type: Class<*>): Boolean = type == Particle.Trail::class.java

        override fun toBukkit(): Any = Particle.Trail(to.clone(), color, durationTicks)

        override fun equals(other: Any?): Boolean =
            other is Trail && other.to == to && other.color == color && other.durationTicks == durationTicks

        override fun hashCode(): Int = (to.hashCode() * 31 + color.hashCode()) * 31 + durationTicks

        override fun toString(): String = "Trail(to ${to.x}, ${to.y}, ${to.z}, $color, $durationTicks ticks)"
    }

    /**
     * A `vibration` particle travelling to the block at [destination] in [arrivalTicks], as a sculk
     * sensor shows a vibration it heard. [destination] is copied.
     */
    @SculkExperimental
    public class Vibration(destination: Location, public val arrivalTicks: Int) : ParticleData() {
        private val to: Location = destination.clone()

        /** The block the vibration travels to; a copy. */
        public val destination: Location get() = to.clone()

        init {
            require(arrivalTicks > 0) { "a vibration arrives after at least a tick, not $arrivalTicks" }
        }

        override fun fits(type: Class<*>): Boolean = type == org.bukkit.Vibration::class.java

        override fun toBukkit(): Any = org.bukkit.Vibration(org.bukkit.Vibration.Destination.BlockDestination(to.clone()), arrivalTicks)

        override fun equals(other: Any?): Boolean = other is Vibration && other.to == to && other.arrivalTicks == arrivalTicks

        override fun hashCode(): Int = to.hashCode() * 31 + arrivalTicks

        override fun toString(): String = "Vibration(to ${to.blockX}, ${to.blockY}, ${to.blockZ}, $arrivalTicks ticks)"
    }

    /** A `shriek` ring, as a sculk shrieker sends, appearing [delayTicks] after it is spawned. */
    @SculkExperimental
    public data class Shriek(public val delayTicks: Int) : ParticleData() {
        init {
            require(delayTicks >= 0) { "a shriek's delay is zero ticks or more, not $delayTicks" }
        }

        override fun fits(type: Class<*>): Boolean = type == Int::class.javaObjectType

        override fun toBukkit(): Any = delayTicks
    }

    /** A `sculk_charge` particle turned [roll] radians, as sculk spreading over a face shows. */
    @SculkExperimental
    public data class SculkCharge(public val roll: Float) : ParticleData() {
        init {
            require(roll.isFinite()) { "a roll is finite, not $roll" }
        }

        override fun fits(type: Class<*>): Boolean = type == Float::class.javaObjectType

        override fun toBukkit(): Any = roll
    }

    /**
     * Any other Paper particle data, such as `Particle.Spell` (26.x) or a `Float`, passed
     * through as it is. [value] must be immutable, as Paper's own particle data classes are.
     */
    @SculkExperimental
    public class Other(public val value: Any) : ParticleData() {
        override fun fits(type: Class<*>): Boolean = type.isInstance(value)

        override fun toBukkit(): Any = value

        override fun equals(other: Any?): Boolean = other is Other && other.value == value

        override fun hashCode(): Int = value.hashCode()

        override fun toString(): String = "Other($value)"
    }

    internal companion object {
        fun requireDustSize(size: Float) {
            require(size in 0.01f..4f) { "a dust size is 0.01 to 4, not $size" }
        }
    }
}

/**
 * One particle as an emitter draws it at each point of a shape: the [particle] type with its [data],
 * and Minecraft's own spawn parameters. [count] particles appear around the point, each moved at
 * random up to [spread] blocks on each axis and given a random speed up to [speed]. With [count] 0
 * Minecraft spawns exactly one particle and treats [spread] as its direction of travel, scaled by
 * [speed]. Immutable and safe to share; making one touches no world, so any thread may, even for the
 * factories that take a [Location].
 *
 * ```kotlin
 * val red = ParticleSpec.dust(Color.RED, size = 1.5f)
 * val sparks = ParticleSpec.of(Particle.FLAME).with(count = 3, spread = Vec3d.of(0.05))
 * ```
 */
@SculkExperimental
public class ParticleSpec(
    public val particle: Particle,
    public val data: ParticleData = ParticleData.None,
    public val count: Int = 1,
    public val spread: Vec3d = Vec3d.ZERO,
    public val speed: Double = 0.0,
) {
    init {
        require(data.fits(particle.dataType)) {
            "${particle.key} takes ${particle.dataType.simpleName} data, so $data does not fit it"
        }
        require(count >= 0) { "a particle count is zero or more, not $count" }
        require(speed.isFinite() && speed >= 0.0) { "a particle speed is zero or more, not $speed" }
    }

    /** What one point of a shape costs a viewer's budget: [count], or one when [count] is zero. */
    public val particlesPerPoint: Int get() = maxOf(count, 1)

    // Built once, on the first draw: block data needs the server, and Paper never mutates what it is given.
    private val compiled: Any? by lazy(LazyThreadSafetyMode.PUBLICATION) { data.toBukkit() }

    internal fun bukkitData(): Any? = compiled

    /** This particle with other spawn parameters. */
    public fun with(count: Int = this.count, spread: Vec3d = this.spread, speed: Double = this.speed): ParticleSpec =
        ParticleSpec(particle, data, count, spread, speed)

    /**
     * This particle in colour [argb], packed as `0xAARRGGBB`, for animating a colour with a track.
     * Throws [IllegalArgumentException] unless its data is [ParticleData.Dust], [ParticleData.DustTransition]
     * (whose starting colour changes) or [ParticleData.Colored].
     */
    public fun recolored(argb: Int): ParticleSpec {
        val color = Color.fromARGB(argb)
        val next = when (data) {
            is ParticleData.Dust -> data.copy(color = color)
            is ParticleData.DustTransition -> data.copy(from = color)
            is ParticleData.Colored -> data.copy(color = color)
            else -> throw IllegalArgumentException("${particle.key} with $data has no colour to animate")
        }
        return ParticleSpec(particle, next, count, spread, speed)
    }

    /** Whether [recolored] works on this particle. */
    public val isColored: Boolean
        get() = data is ParticleData.Dust || data is ParticleData.DustTransition || data is ParticleData.Colored

    override fun equals(other: Any?): Boolean = other is ParticleSpec && other.identity() == identity()

    override fun hashCode(): Int = identity().hashCode()

    private fun identity(): List<Any> = listOf(particle, data, count, spread, speed)

    override fun toString(): String = "ParticleSpec(${particle.key}, $data, count=$count, spread=$spread, speed=$speed)"

    @SculkExperimental
    public companion object {
        /** [particle], which must take no data, such as `Particle.FLAME`. */
        public fun of(particle: Particle): ParticleSpec = ParticleSpec(particle)

        /** Redstone-like dust in [color]. */
        public fun dust(color: Color, size: Float = 1f): ParticleSpec = ParticleSpec(Particle.DUST, ParticleData.Dust(color, size))

        /** Dust fading from [from] to [to]. */
        public fun dustTransition(from: Color, to: Color, size: Float = 1f): ParticleSpec =
            ParticleSpec(Particle.DUST_COLOR_TRANSITION, ParticleData.DustTransition(from, to, size))

        /** Fragments of [block]; [particle] may be any that takes block data, such as `BLOCK_MARKER` or `FALLING_DUST`. */
        public fun block(block: BlockData, particle: Particle = Particle.BLOCK): ParticleSpec =
            ParticleSpec(particle, ParticleData.Block(block))

        /** Fragments of [stack], as when an item breaks. */
        public fun item(stack: ItemStack): ParticleSpec = ParticleSpec(Particle.ITEM, ParticleData.Item(stack))

        /** A trail toward [target] in [color], lasting [durationTicks]. */
        public fun trail(target: Location, color: Color, durationTicks: Int): ParticleSpec =
            ParticleSpec(Particle.TRAIL, ParticleData.Trail(target, color, durationTicks))

        /** A vibration travelling to the block at [destination] in [arrivalTicks]. */
        public fun vibration(destination: Location, arrivalTicks: Int): ParticleSpec =
            ParticleSpec(Particle.VIBRATION, ParticleData.Vibration(destination, arrivalTicks))

        /** A sculk shrieker's ring, [delayTicks] after it spawns. */
        public fun shriek(delayTicks: Int = 0): ParticleSpec = ParticleSpec(Particle.SHRIEK, ParticleData.Shriek(delayTicks))

        /** A sculk charge turned [roll] radians. */
        public fun sculkCharge(roll: Float = 0f): ParticleSpec = ParticleSpec(Particle.SCULK_CHARGE, ParticleData.SculkCharge(roll))

        /** [particle], whose data is a colour, in [color]. */
        public fun colored(particle: Particle, color: Color): ParticleSpec = ParticleSpec(particle, ParticleData.Colored(color))

        /**
         * The particle [text] describes, as configuration writes it: a name, the particle's data, then
         * optionally `count=`, `spread=` (one number, or `x,y,z`) and `speed=`.
         *
         * `flame` · `dust #ff0000 1.5` · `dust_color_transition #ff0000 #0000ff` · `block stone` ·
         * `falling_dust oak_log[axis=y]` · `item diamond` · `entity_effect #8000ff` · `shriek 10` ·
         * `sculk_charge 0.5` · `end_rod count=5 spread=0.2 speed=0.01`
         *
         * Colours are `#rrggbb` or `r,g,b`. Names are read as `Registries.parse` reads them, so
         * `REDSTONE` and `SPELL_MOB` from older configurations find the particles they became, and a
         * misspelt name fails with the closest real ones. An [SculkFailure.InvalidInput] for a particle
         * this server does not have, malformed data, or data only code can build (trails, vibrations).
         * `item` data builds an item stack, so a server must be running for it; nothing else needs one.
         */
        public fun parse(text: String): SculkResult<ParticleSpec> {
            val tokens = text.trim().split(' ', '\t').filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return invalid(text, "a particle name such as flame", "nothing")
            val key = when (val resolved = NAMES.resolve(tokens.first())) {
                is SculkResult.Success -> resolved.value
                is SculkFailure -> return resolved
            }
            val particle = Particle.entries.first { it.key == key }
            val (options, values) = tokens.drop(1).partition { '=' in it && '[' !in it }
            val data = when (val read = data(particle, values, text)) {
                is SculkResult.Success -> read.value
                is SculkFailure -> return read
            }
            var spec = ParticleSpec(particle, data)
            for (option in options) {
                val name = option.substringBefore('=').lowercase()
                val value = option.substringAfter('=')
                spec = when (name) {
                    "count" -> value.toIntOrNull()?.takeIf { it >= 0 }?.let { spec.with(count = it) }
                    "speed" -> value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let { spec.with(speed = it) }
                    "spread" -> vector(value)?.let { spec.with(spread = it) }
                    else -> null
                } ?: return invalid(text, "count=, spread= or speed= with a number", "'$option'")
            }
            return SculkResult.success(spec)
        }

        private val NAMES: RegistryNames by lazy(LazyThreadSafetyMode.PUBLICATION) {
            RegistryNames.of(Key.key("minecraft:particle_type"), Particle.entries.map { it.key })
        }

        private fun data(particle: Particle, values: List<String>, text: String): SculkResult<ParticleData> {
            val type = particle.dataType
            val wrong = invalid(text, "${particle.key.key} followed by ${expected(type)}", values.joinToString(" ").ifEmpty { "nothing" })
            return when (type) {
                Void::class.java -> if (values.isEmpty()) SculkResult.success(ParticleData.None) else wrong

                Particle.DustOptions::class.java -> {
                    val color = values.getOrNull(0)?.let(::color)
                    val size = values.getOrNull(1)?.let(::size) ?: 1f.takeIf { values.size == 1 }
                    if (values.size in 1..2 && color != null && size != null) SculkResult.success(ParticleData.Dust(color, size)) else wrong
                }

                Particle.DustTransition::class.java -> {
                    val from = values.getOrNull(0)?.let(::color)
                    val to = values.getOrNull(1)?.let(::color)
                    val size = values.getOrNull(2)?.let(::size) ?: 1f.takeIf { values.size == 2 }
                    if (values.size in 2..3 && from != null && to != null && size != null) {
                        SculkResult.success(ParticleData.DustTransition(from, to, size))
                    } else {
                        wrong
                    }
                }

                BlockData::class.java -> if (values.size == 1) SculkResult.success(ParticleData.Block.of(values[0].lowercase())) else wrong

                Color::class.java -> values.singleOrNull()?.let(::color)?.let { SculkResult.success(ParticleData.Colored(it)) } ?: wrong

                Int::class.javaObjectType ->
                    values.singleOrNull()?.toIntOrNull()?.takeIf { it >= 0 }?.let { SculkResult.success(ParticleData.Shriek(it)) } ?: wrong

                Float::class.javaObjectType ->
                    values.singleOrNull()?.toFloatOrNull()?.takeIf {
                        it.isFinite()
                    }?.let { SculkResult.success(ParticleData.SculkCharge(it)) }
                        ?: wrong

                ItemStack::class.java -> {
                    val material = values.singleOrNull()?.let { Material.matchMaterial(it) }?.takeIf { it.isItem }
                    material?.let { SculkResult.success(ParticleData.Item(ItemStack(it))) } ?: wrong
                }

                else -> SculkFailure.InvalidInput(
                    "particle ${particle.key}",
                    "a particle configuration can describe",
                    "one that takes ${type.simpleName}",
                    hint = "Build it in code with ParticleSpec.trail, vibration or ParticleData.Other.",
                )
            }
        }

        private fun expected(type: Class<*>): String = when (type) {
            Void::class.java -> "nothing"
            Particle.DustOptions::class.java -> "a colour and an optional size"
            Particle.DustTransition::class.java -> "two colours and an optional size"
            BlockData::class.java -> "a block such as stone or oak_log[axis=y]"
            Color::class.java -> "a colour"
            Int::class.javaObjectType -> "a delay in ticks"
            Float::class.javaObjectType -> "a roll in radians"
            ItemStack::class.java -> "an item such as diamond"
            else -> type.simpleName
        }

        private fun color(text: String): Color? {
            if (text.startsWith("#") && text.length == 7) return text.drop(1).toIntOrNull(16)?.let(Color::fromRGB)
            val parts = text.split(',').map { it.trim().toIntOrNull() }
            if (parts.size != 3 || parts.any { it == null || it !in 0..255 }) return null
            return Color.fromRGB(parts[0] ?: 0, parts[1] ?: 0, parts[2] ?: 0)
        }

        private fun size(text: String): Float? = text.toFloatOrNull()?.takeIf { it in 0.01f..4f }

        private fun vector(text: String): Vec3d? {
            val parts = text.split(',').map { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
            return when {
                parts.any { it == null } -> null
                parts.size == 1 -> Vec3d.of(parts[0] ?: 0.0)
                parts.size == 3 -> Vec3d(parts[0] ?: 0.0, parts[1] ?: 0.0, parts[2] ?: 0.0)
                else -> null
            }
        }

        private fun invalid(text: String, expected: String, received: String): SculkFailure =
            SculkFailure.InvalidInput("particle '${text.trim()}'", expected, received)
    }
}
