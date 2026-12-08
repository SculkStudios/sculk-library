package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkInternal

/** Paper's `PlayerPostEffects`, from Minecraft 26.3 (ADR-0028, ADR-0035). Not API. Every call runs on the player's thread. */
@SculkInternal
public interface PostEffectAdapter {
    /** Appends [effect] to [player]'s list; false when it is already there. */
    public fun add(player: Player, effect: Key): Boolean

    /** Removes [effect] from [player]'s list; false when it was not there. */
    public fun remove(player: Player, effect: Key): Boolean
}

/** Paper's waypoint style, colour and range attributes, from Minecraft 1.21.11 here (ADR-0028, ADR-0035). Not API. Entity's thread. */
@SculkInternal
public interface WaypointAdapter {
    public fun style(entity: LivingEntity): Key

    public fun color(entity: LivingEntity): Color?

    public fun setStyle(entity: LivingEntity, style: Key)

    public fun setColor(entity: LivingEntity, color: Color?)

    /**
     * Puts a transient modifier [key] on [entity]'s waypoint transmit range, replacing one with that
     * key: [amount] added, or with [multiply] the total multiplied by `1 + amount`. False when the
     * entity has no such attribute.
     */
    public fun modifyRange(entity: LivingEntity, key: NamespacedKey, amount: Double, multiply: Boolean): Boolean

    /** Removes the modifier [key] from [entity]'s waypoint transmit range, if it has one. */
    public fun unmodifyRange(entity: LivingEntity, key: NamespacedKey)
}

/**
 * Loads each adapter by name after probing for every type and member it links against, so an adapter
 * compiled against the newest anchor is never linked on a server without them.
 */
internal object EffectAdapters {
    private const val POST_EFFECTS = "studio.sculk.effect.adapter.PaperPostEffectAdapter"
    private const val WAYPOINTS = "studio.sculk.effect.adapter.PaperWaypointAdapter"

    // Folia and Canvas builds fork Paper at their own commit, so the API is probed, never the version.
    fun postEffects(): PostEffectAdapter? {
        val present = classExists("io.papermc.paper.entity.PlayerPostEffects") && methodExists(Player::class.java, "postEffects")
        return if (present) load(POST_EFFECTS) else null
    }

    fun waypoints(): WaypointAdapter? {
        val present = methodExists(LivingEntity::class.java, "setWaypointColor", Color::class.java) &&
            methodExists(LivingEntity::class.java, "setWaypointStyle", Key::class.java) &&
            fieldExists(Attribute::class.java, "WAYPOINT_TRANSMIT_RANGE")
        return if (present) load(WAYPOINTS) else null
    }

    private inline fun <reified T> load(name: String): T =
        Class.forName(name, true, EffectAdapters::class.java.classLoader).getDeclaredConstructor().newInstance() as T

    private fun classExists(name: String): Boolean = try {
        Class.forName(name, false, EffectAdapters::class.java.classLoader)
        true
    } catch (missing: ClassNotFoundException) {
        false
    }

    private fun methodExists(type: Class<*>, name: String, vararg parameters: Class<*>): Boolean = try {
        type.getMethod(name, *parameters)
        true
    } catch (missing: NoSuchMethodException) {
        false
    }

    private fun fieldExists(type: Class<*>, name: String): Boolean = try {
        type.getField(name)
        true
    } catch (missing: NoSuchFieldException) {
        false
    }
}
