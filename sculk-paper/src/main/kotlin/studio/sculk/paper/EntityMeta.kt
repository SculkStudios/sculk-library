@file:OptIn(SculkExperimental::class)

package studio.sculk.paper

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.event.listen
import studio.sculk.state.MetaKey
import studio.sculk.state.Metadata
import studio.sculk.task.repeating
import java.util.UUID
import kotlin.time.Duration

/** This plugin's [EntityMeta], made on first use and closed with the runtime. */
@SculkExperimental
public fun EntityMeta(runtime: PaperRuntime): EntityMeta =
    runtime.service(EntityMeta::class) { EntityMeta(runtime, runtime.events) }

/**
 * Volatile [Metadata] on players and entities that clears itself: a player's values when they quit, any
 * other entity's when it leaves its world, by dying, despawning, unloading with its chunk or changing
 * dimension. Expired values are swept every minute. Thread-safe; values are plain memory, so reading
 * one needs no ownership, but what you do with an entity still does.
 *
 * ```kotlin
 * private val combo = MetaKey<Int>("combo", ttl = 3.seconds)
 * val hits = EntityMeta(sculk).update(player, combo) { (it ?: 0) + 1 }
 * ```
 */
@SculkExperimental
public class EntityMeta internal constructor(runtime: PaperRuntime, events: SculkEvents) {
    private val values = Metadata<UUID>(runtime.clock)

    init {
        events.listen<PlayerQuitEvent>(EventPriority.MONITOR, includeCancelled = true) { values.clear(it.player.uniqueId) }
        events.listen<EntityRemoveFromWorldEvent>(EventPriority.MONITOR, includeCancelled = true) { event ->
            if (event.entity !is Player) values.clear(event.entity.uniqueId)
        }
        runtime.scope.repeating(SWEEP_TICKS, initialDelayTicks = SWEEP_TICKS) { values.sweep() }
    }

    /** [entity]'s value for [key]; null when none is stored or it expired. */
    public fun <T : Any> find(entity: Entity, key: MetaKey<T>): T? = values.find(entity.uniqueId, key)

    /** Stores [value] as [entity]'s [key] for [ttl], or until the entity goes away when it is null. */
    public fun <T : Any> set(entity: Entity, key: MetaKey<T>, value: T, ttl: Duration? = key.ttl) {
        values.set(entity.uniqueId, key, value, ttl)
    }

    /** Atomically replaces [entity]'s [key] with what [transform] returns and returns it, null meaning removed; see [Metadata.update]. */
    public fun <T : Any> update(entity: Entity, key: MetaKey<T>, transform: (T?) -> T?): T? = values.update(entity.uniqueId, key, transform)

    /** Removes [entity]'s [key] and returns what it held, or null when it held nothing live. */
    public fun <T : Any> remove(entity: Entity, key: MetaKey<T>): T? = values.remove(entity.uniqueId, key)

    /** Forgets everything stored for [entity]. */
    public fun clear(entity: Entity) {
        values.clear(entity.uniqueId)
    }

    /** Players and entities with values stored, for diagnostics. */
    public val ownerCount: Int get() = values.ownerCount

    private companion object {
        const val SWEEP_TICKS = 1_200L
    }
}
