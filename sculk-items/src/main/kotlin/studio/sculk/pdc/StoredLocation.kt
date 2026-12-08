package studio.sculk.pdc

import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import studio.sculk.annotation.SculkExperimental

/**
 * A location as [PdcCodec.LOCATION] stores it: a position and facing, and the key of its world
 * rather than the world itself, so it outlives the world being unloaded.
 */
@SculkExperimental
public class StoredLocation(
    public val world: Key,
    public val x: Double,
    public val y: Double,
    public val z: Double,
    public val yaw: Float = 0f,
    public val pitch: Float = 0f,
) {
    /** This position and facing in [world], whichever world it was stored from. */
    public fun at(world: World): Location = Location(world, x, y, z, yaw, pitch)

    /**
     * This location in its world, or null while no world with that key is loaded: one another
     * plugin loads later, or one deleted since the location was stored. Reads only the server's list
     * of worlds, so any thread may call it; what touches the location's blocks needs its region's thread.
     */
    public fun toLocationOrNull(): Location? = Bukkit.getWorld(world)?.let(::at)

    override fun equals(other: Any?): Boolean = other is StoredLocation &&
        other.world == world &&
        other.x == x &&
        other.y == y &&
        other.z == z &&
        other.yaw == yaw &&
        other.pitch == pitch

    override fun hashCode(): Int = listOf(world, x, y, z, yaw, pitch).hashCode()

    override fun toString(): String = "StoredLocation(${world.asString()} $x $y $z, yaw $yaw, pitch $pitch)"

    @SculkExperimental
    public companion object {
        /** The stored form of [location]. It must have a world: a location without one is a programmer error. */
        public fun of(location: Location): StoredLocation {
            val world = requireNotNull(location.world) { "$location has no world to store" }
            return StoredLocation(world.key, location.x, location.y, location.z, location.yaw, location.pitch)
        }
    }
}
