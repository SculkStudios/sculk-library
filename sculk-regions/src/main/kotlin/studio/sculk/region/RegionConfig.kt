package studio.sculk.region

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigSection
import studio.sculk.config.SculkConfig
import studio.sculk.execution.WorldKey
import studio.sculk.flatMap
import studio.sculk.world.WorldKeys
import java.nio.file.Path
import java.util.Locale

/**
 * [RegionShape]s in configuration files, in a shape an operator can write:
 *
 * ```yaml
 * spawn:  { shape: cuboid, world: minecraft:overworld, min: [-50, -64, -50], max: [50, 320, 50] }
 * arena:  { shape: sphere, world: minecraft:overworld, center: [200, 70, 0], radius: 30 }
 * pit:    { shape: cylinder, world: minecraft:overworld, center: [0, 400], radius: 12, min-y: 0, max-y: 80 }
 * plot:   { shape: polygon, world: minecraft:overworld, points: [[0, 0], [20, 0], [20, 10], [0, 20]], min-y: -64, max-y: 320 }
 * ```
 *
 * A position is a list (`[x, y, z]`, a column `[x, z]`) or the same numbers in text, `"x, y, z"`. A
 * world without a namespace is in `minecraft`. A cuboid's corners may come in any order and may be
 * called `from` and `to`. Keys match without regard to case, `-` or `_`; an unknown key is an error.
 */
@SculkExperimental
public object ShapeConfig {
    /** The shape [section] describes, or an [SculkFailure.InvalidInput] naming the first key that is wrong. */
    public fun read(section: Map<String, Any?>): SculkResult<RegionShape> = Reader(section, "shape").run { result { shape(finish = true) } }

    /** [shape] as a section [read] turns back into an equal shape. */
    public fun write(shape: RegionShape): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        when (shape) {
            is Cuboid -> {
                put("shape", "cuboid")
                put("world", shape.world.value)
                put("min", listOf(shape.minX, shape.minY, shape.minZ))
                put("max", listOf(shape.maxX, shape.maxY, shape.maxZ))
            }

            is Sphere -> {
                put("shape", "sphere")
                put("world", shape.world.value)
                put("center", listOf(shape.centerX, shape.centerY, shape.centerZ))
                put("radius", shape.radius)
            }

            is Cylinder -> {
                put("shape", "cylinder")
                put("world", shape.world.value)
                put("center", listOf(shape.centerX, shape.centerZ))
                put("radius", shape.radius)
                put("min-y", shape.minY)
                put("max-y", shape.maxY)
            }

            is Polygon -> {
                put("shape", "polygon")
                put("world", shape.world.value)
                put("points", shape.points.map { listOf(it.x, it.z) })
                put("min-y", shape.minY)
                put("max-y", shape.maxY)
            }
        }
    }

    /** Reads and writes a [RegionShape] through [read] and [write]; register it with [serializers]. */
    public val serializer: KSerializer<RegionShape> = ShapeSerializer

    /** A module with [serializer] for `@Contextual RegionShape` properties: `serializers = ShapeConfig.serializers`. */
    public val serializers: SerializersModule = SerializersModule { contextual(RegionShape::class, ShapeSerializer) }
}

/**
 * [Region]s in configuration files: a section per region, under its name, holding its shape as
 * [ShapeConfig] writes it, its `priority` (0 when left out) and its `flags`, each under the flag's name.
 *
 * ```yaml
 * spawn:
 *   shape: cuboid
 *   world: minecraft:overworld
 *   min: [-50, -64, -50]
 *   max: [50, 320, 50]
 *   priority: 10
 *   flags:
 *     pvp: false
 *     greeting: "<primary>Welcome to spawn"
 * ```
 *
 * Reading takes the flags the plugin declares; a flag name none of them has is an error, so a typo is
 * caught at load rather than ignored.
 */
@SculkExperimental
public object RegionConfig {
    /** The region named [name] that [section] describes, or an [SculkFailure.InvalidInput] naming the first key that is wrong. */
    public fun read(name: String, section: Map<String, Any?>, flags: Collection<RegionFlag<*>>): SculkResult<Region> =
        Reader(section, "region '$name'").run {
            result {
                if (!Region.isValidName(name)) reject("region name", "1 to 64 lower-case letters, digits, - and _", "'$name'")
                val shape = shape(finish = false)
                val priority = take("priority")?.let { whole(it, "priority") } ?: 0
                val flagSection = take("flags")?.let { section(it, "flags") } ?: emptyMap()
                finish()
                val read = when (val read = RegionFlags.read(flagSection, flags)) {
                    is SculkResult.Success -> read.value
                    is SculkFailure -> throw Rejected(read)
                }
                Region(name, shape, priority, read)
            }
        }

    /** [region] as a section [read] turns back into an equal region; the name is the key it is written under. */
    public fun write(region: Region): Map<String, Any?> = ShapeConfig.write(region.shape).toMutableMap().apply {
        if (region.priority != 0) put("priority", region.priority)
        if (!region.flags.isEmpty()) put("flags", region.flags.toSection())
    }

    /** The regions in [section], each under its name, in file order; the first failure stops it. */
    public fun readAll(section: Map<String, Any?>, flags: Collection<RegionFlag<*>>): SculkResult<List<Region>> {
        val regions = ArrayList<Region>(section.size)
        for ((name, value) in section) {
            @Suppress("UNCHECKED_CAST")
            val body = value as? Map<String, Any?> ?: return SculkFailure.InvalidInput("region '$name'", "a section", describe(value))
            when (val read = read(name, body, flags)) {
                is SculkResult.Success -> regions += read.value
                is SculkFailure -> return read
            }
        }
        return SculkResult.success(regions)
    }

    /** [regions] as one section, each under its name, in the order given. */
    public fun writeAll(regions: Collection<Region>): Map<String, Any?> = regions.associateTo(LinkedHashMap()) { it.name to write(it) }

    /**
     * The regions in the file at [path], under its `regions` key; the file is created empty when it
     * does not exist. Blocks on file I/O: never call it on a tick thread.
     */
    public fun load(path: Path, flags: Collection<RegionFlag<*>>): SculkResult<List<Region>> =
        SculkConfig.load(path, RegionFile.serializer()).flatMap { file -> readAll(file.value.regions, flags) }

    /**
     * Writes [regions] to the file at [path], under its `regions` key, keeping its comments and other
     * keys. Blocks on file I/O: never call it on a tick thread.
     */
    public fun save(path: Path, regions: Collection<Region>): SculkResult<Unit> =
        SculkConfig.load(path, RegionFile.serializer()).flatMap { file -> file.save(RegionFile(writeAll(regions))) }
}

@Serializable
internal class RegionFile(@Serializable(with = ConfigSection::class) val regions: Map<String, Any?> = emptyMap())

private object ShapeSerializer : KSerializer<RegionShape> {
    override val descriptor: SerialDescriptor = ConfigSection.descriptor

    override fun deserialize(decoder: Decoder): RegionShape =
        when (val read = ShapeConfig.read(decoder.decodeSerializableValue(ConfigSection))) {
            is SculkResult.Success -> read.value
            is SculkFailure -> throw IllegalArgumentException(read.describe())
        }

    override fun serialize(encoder: Encoder, value: RegionShape): Unit =
        encoder.encodeSerializableValue(ConfigSection, ShapeConfig.write(value))
}

private class Rejected(val failure: SculkFailure) : RuntimeException(null, null, false, false)

private fun describe(value: Any?): String = when (value) {
    null -> "nothing"
    is String -> "'$value'"
    is Map<*, *> -> "a section"
    is List<*> -> "a list"
    else -> value.toString()
}

/** Reads one section, taking keys as it goes so [finish] can name the ones left over. */
private class Reader(section: Map<String, Any?>, private val where: String) {
    private val entries: MutableMap<String, Pair<String, Any?>> =
        section.entries.associateTo(LinkedHashMap()) { (key, value) -> normalise(key) to (key to value) }

    fun <T> result(read: () -> T): SculkResult<T> = try {
        SculkResult.success(read())
    } catch (rejected: Rejected) {
        rejected.failure
    } catch (invalid: IllegalArgumentException) {
        SculkFailure.InvalidInput(where, "a valid ${where.substringBefore(' ')}", invalid.message ?: "an invalid one")
    }

    fun reject(key: String, expected: String, received: String): Nothing =
        throw Rejected(SculkFailure.InvalidInput("$where: $key", expected, received))

    fun take(key: String): Any? = entries.remove(normalise(key))?.second

    fun require(key: String, expected: String): Any = take(key) ?: reject(key, expected, "nothing")

    fun finish() {
        val left = entries.values.firstOrNull() ?: return
        reject(left.first, "a key this section knows", "an unknown key")
    }

    fun shape(finish: Boolean): RegionShape {
        val kind = text(require("shape", SHAPES), "shape").lowercase(Locale.ROOT)
        val world = world(require("world", "a world key like minecraft:overworld"))
        val shape = when (kind) {
            "cuboid" -> {
                val a = numbers(take("min") ?: take("from") ?: reject("min", "a corner [x, y, z]", "nothing"), 3, "min")
                val b = numbers(take("max") ?: take("to") ?: reject("max", "a corner [x, y, z]", "nothing"), 3, "max")
                Cuboid.between(world, a[0], a[1], a[2], b[0], b[1], b[2])
            }

            "sphere" -> {
                val center = numbers(require("center", "a block [x, y, z]"), 3, "center")
                Sphere(world, center[0], center[1], center[2], decimal(require("radius", "a radius in blocks"), "radius"))
            }

            "cylinder" -> {
                val center = numbers(require("center", "a column [x, z]"), 2, "center")
                val radius = decimal(require("radius", "a radius in blocks"), "radius")
                val (minY, maxY) = height()
                Cylinder(world, center[0], center[1], radius, minY, maxY)
            }

            "polygon" -> {
                val points = require("points", "a list of columns [[x, z], ...]") as? List<*>
                    ?: reject("points", "a list of columns [[x, z], ...]", "something else")
                val (minY, maxY) = height()
                Polygon(
                    world,
                    points.mapIndexed { index, point -> numbers(point, 2, "points[$index]").let { ColumnPosition(it[0], it[1]) } },
                    minY,
                    maxY,
                )
            }

            else -> reject("shape", SHAPES, "'$kind'")
        }
        if (finish) finish()
        return shape
    }

    fun whole(value: Any?, key: String): Int = when (value) {
        is Int -> value
        is Long -> value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    } ?: reject(key, "a whole number", describe(value))

    @Suppress("UNCHECKED_CAST")
    fun section(value: Any?, key: String): Map<String, Any?> = value as? Map<String, Any?> ?: reject(key, "a section", describe(value))

    private fun height(): Pair<Int, Int> =
        whole(require("min-y", "the lowest y"), "min-y") to whole(require("max-y", "the highest y"), "max-y")

    private fun text(value: Any, key: String): String = value as? String ?: reject(key, "text", describe(value))

    private fun world(value: Any): WorldKey = when (val parsed = WorldKeys.parse(text(value, "world"))) {
        is SculkResult.Success -> parsed.value
        is SculkFailure -> reject("world", "a world key like minecraft:overworld", describe(value))
    }

    private fun decimal(value: Any, key: String): Double = when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
    } ?: reject(key, "a number", describe(value))

    private fun numbers(value: Any?, count: Int, key: String): IntArray {
        val parts: List<Any?> = when (value) {
            is List<*> -> value
            is String -> value.split(',', ' ').filter { it.isNotBlank() }
            else -> reject(key, "$count whole numbers", describe(value))
        }
        if (parts.size != count) reject(key, "$count whole numbers", "${parts.size}")
        return IntArray(count) { whole(parts[it], key) }
    }

    private companion object {
        const val SHAPES = "cuboid, sphere, cylinder or polygon"

        fun normalise(key: String): String = key.lowercase(Locale.ROOT).replace("-", "").replace("_", "")
    }
}
