package studio.sculk.region

import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.world.ChunkArea
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.floor

/**
 * Named regions, found by name or by place. Each region is filed under every chunk it touches, so
 * [at] tests only the regions of one chunk however many there are; a region spanning more than
 * [LARGE_CHUNKS] chunks is kept in a short list per world, tested against its bounds first.
 *
 * Thread-safe: reads take no lock and see the index as of the last finished change, so they are fit
 * for movement handlers on every region thread at once. Changes are serialised and each rebuilds the
 * chunks of the worlds it touches; load many regions with [putAll] or [replaceAll], not one by one.
 * Holds no server resources: an index of its own is fine for a minigame, and [Regions] keeps one per
 * plugin whose players it follows.
 */
@SculkExperimental
public class RegionIndex {
    private class Buckets(val chunks: Map<Long, Array<Region>>, val large: Array<Region>)

    private class Snapshot(val byName: Map<String, Region>, val worlds: Map<WorldKey, Buckets>)

    @Volatile
    private var snapshot = Snapshot(emptyMap(), emptyMap())

    /** Capture before a lookup. A different token invalidates even an empty result. */
    internal val revision: Any get() = snapshot

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(Set<WorldKey>) -> Unit>()

    /** How many regions it holds. */
    public val size: Int get() = snapshot.byName.size

    /** Every region, by name. */
    public fun all(): List<Region> = snapshot.byName.values.sortedBy { it.name }

    /** The region named [name], or null when there is none. */
    public fun find(name: String): Region? = snapshot.byName[name]

    /** Adds [region], replacing the one with its name; returns the region replaced, or null. */
    public fun put(region: Region): Region? {
        var previous: Region? = null
        change { byName ->
            previous = byName.put(region.name, region)
            setOfNotNull(region.world, previous?.world)
        }
        return previous
    }

    /** Adds every one of [regions] in one change, each replacing the one with its name. Throws [IllegalArgumentException] when two share a name. */
    public fun putAll(regions: Collection<Region>) {
        requireDistinct(regions)
        change { byName ->
            regions.flatMapTo(HashSet()) { region -> listOfNotNull(region.world, byName.put(region.name, region)?.world) }
        }
    }

    /** Holds exactly [regions] from now on, in one change, as after loading a file. Throws [IllegalArgumentException] when two share a name. */
    public fun replaceAll(regions: Collection<Region>) {
        requireDistinct(regions)
        change { byName ->
            val worlds = byName.values.mapTo(HashSet()) { it.world }
            byName.clear()
            regions.forEach { byName[it.name] = it }
            worlds.apply { regions.forEach { add(it.world) } }
        }
    }

    /** Removes the region named [name]; returns it, or null when there was none. */
    public fun remove(name: String): Region? {
        var removed: Region? = null
        change { byName ->
            removed = byName.remove(name)
            setOfNotNull(removed?.world)
        }
        return removed
    }

    /** Removes every region. */
    public fun clear(): Unit = replaceAll(emptyList())

    /** The regions holding the block at [x], [y], [z] of [world]. */
    public fun at(world: WorldKey, x: Int, y: Int, z: Int): RegionSet {
        val buckets = snapshot.worlds[world] ?: return RegionSet.EMPTY
        val chunk = buckets.chunks[RegionShape.pack(x shr 4, z shr 4)]
        var found: ArrayList<Region>? = null
        chunk?.forEach { region -> if (region.shape.contains(x, y, z)) found = (found ?: ArrayList()).apply { add(region) } }
        val fromChunk = found?.size ?: 0
        buckets.large.forEach { region ->
            if (region.shape.bounds.contains(x, y, z) &&
                region.shape.contains(x, y, z)
            ) {
                found = (found ?: ArrayList()).apply { add(region) }
            }
        }
        val regions = found ?: return RegionSet.EMPTY
        if (fromChunk != 0 && regions.size > fromChunk) regions.sortWith(RegionSet.ORDER)
        return RegionSet(regions)
    }

    /** The regions holding the block containing the point [x], [y], [z] of [world]; none for a coordinate that is not finite. */
    public fun at(world: WorldKey, x: Double, y: Double, z: Double): RegionSet {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return RegionSet.EMPTY
        return at(world, floor(x).toInt(), floor(y).toInt(), floor(z).toInt())
    }

    /** The regions sharing at least one block with [shape], as for refusing a new claim that overlaps another. */
    public fun intersecting(shape: RegionShape): RegionSet {
        val current = snapshot
        val buckets = current.worlds[shape.world] ?: return RegionSet.EMPTY
        val candidates: Collection<Region> = if (shape.chunkArea.isLarge()) {
            current.byName.values.filter { it.world == shape.world }
        } else {
            LinkedHashSet<Region>().apply {
                shape.chunks().forEach { chunk -> buckets.chunks[RegionShape.pack(chunk.x, chunk.z)]?.let { addAll(it) } }
                addAll(buckets.large)
            }
        }
        return RegionSet.of(candidates.filter { it.shape.intersects(shape) })
    }

    /** Runs [listener] after each change with the worlds it touched, on the thread that made it; returns what stops it. */
    internal fun onChange(listener: (Set<WorldKey>) -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    private fun change(edit: (MutableMap<String, Region>) -> Set<WorldKey>) {
        val touched = synchronized(lock) {
            val current = snapshot
            val byName = LinkedHashMap(current.byName)
            val touched = edit(byName)
            val worlds = HashMap(current.worlds)
            touched.forEach { world ->
                val inWorld = byName.values.filter { it.world == world }
                if (inWorld.isEmpty()) worlds.remove(world) else worlds[world] = bucket(inWorld)
            }
            snapshot = Snapshot(byName, worlds)
            touched
        }
        if (touched.isNotEmpty()) listeners.forEach { it(touched) }
    }

    private fun bucket(regions: List<Region>): Buckets {
        val chunks = HashMap<Long, MutableList<Region>>()
        val large = ArrayList<Region>()
        regions.forEach { region ->
            if (region.shape.chunkArea.isLarge()) {
                large += region
            } else {
                region.shape.chunks().forEach { chunk -> chunks.getOrPut(RegionShape.pack(chunk.x, chunk.z)) { ArrayList(2) } += region }
            }
        }
        return Buckets(
            chunks.mapValuesTo(HashMap(chunks.size)) { (_, inChunk) -> inChunk.sortedWith(RegionSet.ORDER).toTypedArray() },
            large.sortedWith(RegionSet.ORDER).toTypedArray(),
        )
    }

    private fun requireDistinct(regions: Collection<Region>) {
        val duplicates = regions.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
        require(duplicates.isEmpty()) { "Regions share the names ${duplicates.sorted()}; a name is unique in an index." }
    }

    private fun ChunkArea.isLarge(): Boolean = (maxX - minX + 1L) * (maxZ - minZ + 1L) > LARGE_CHUNKS

    @SculkExperimental
    public companion object {
        /** Above this many chunks under its bounds, a region is tested by its bounds instead of being filed per chunk. */
        public const val LARGE_CHUNKS: Int = 1024
    }
}
