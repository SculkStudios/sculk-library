package studio.sculk.world

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import kotlinx.coroutines.withContext
import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.GameEvent
import org.bukkit.NamespacedKey
import org.bukkit.entity.Entity
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockReceiveGameEvent
import org.bukkit.event.world.GenericGameEvent
import org.bukkit.plugin.Plugin
import org.bukkit.util.Vector
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.paper.PaperRuntime
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor

/**
 * A game event as it is emitted, such as `minecraft:step` or `minecraft:block_place`: what sculk
 * sensors, wardens and allays hear. Valid only inside the handler, which runs on the thread that
 * emits it, the region owning [x], [y], [z].
 */
@SculkExperimental
public interface GameEventHeard {
    public val event: Key
    public val world: WorldKey
    public val x: Double
    public val y: Double
    public val z: Double

    /** The entity behind it, such as the player who stepped; null for none. */
    public val source: Entity?

    /** How far it carries, in blocks; lowering it hides it from sensors further away. */
    public var radius: Int

    /** Set to stop it reaching any listener in the world. */
    public var cancelled: Boolean
}

/**
 * A sculk sensor or another vibration listener at block [x], [y], [z] receiving [event]. Valid only
 * inside the handler, which runs on the region owning that block.
 */
@SculkExperimental
public interface VibrationReceived {
    public val event: Key
    public val world: WorldKey
    public val x: Int
    public val y: Int
    public val z: Int
    public val source: Entity?

    /** Set to keep the sensor from reacting. */
    public var cancelled: Boolean
}

/** Game events on Paper, Folia and Canvas: emitting through the world, hearing through Paper's two events. */
internal class PaperGameEvents(private val runtime: PaperRuntime) {
    private val plugin: Plugin = runtime.plugin

    suspend fun emit(event: Key, world: WorldKey, x: Double, y: Double, z: Double, source: Entity?): SculkResult<Unit> {
        val bukkit = WorldKeys.world(world) ?: return notLoaded(world)
        val type = gameEvent(event) ?: return SculkFailure.UnsupportedCapability(
            "Game event ${event.asString()}",
            "this server's game event registry has no such entry",
            hint = "Check the key against the server version; custom game events must be registered at bootstrap.",
        )
        val region = ExecutionContext.Region(world, floor(x).toInt() shr CHUNK_SHIFT, floor(z).toInt() shr CHUNK_SHIFT)
        return withContext(runtime.scope.execution.dispatcher(region)) {
            if (source != null && !Bukkit.isOwnedByCurrentRegion(source)) {
                return@withContext SculkFailure.InvalidInput(
                    "source of ${event.asString()}",
                    "an entity in the region that owns $x, $y, $z",
                    "one in another region",
                )
            }
            bukkit.sendGameEvent(source, type, Vector(x, y, z))
            SculkResult.ok()
        }
    }

    fun onHeard(events: Set<Key>, scope: ResourceScope, handler: (GameEventHeard) -> Unit): SculkHandle =
        listen(GenericGameEvent::class.java, scope) { event ->
            val key = keyOf(event.event)
            if (events.isEmpty() || key in events) handler(Heard(event, key))
        }

    fun onVibration(events: Set<Key>, scope: ResourceScope, handler: (VibrationReceived) -> Unit): SculkHandle =
        listen(BlockReceiveGameEvent::class.java, scope) { event ->
            val key = keyOf(event.event)
            if (events.isEmpty() || key in events) handler(Received(event, key))
        }

    private fun <E : Event> listen(type: Class<E>, scope: ResourceScope, run: (E) -> Unit): SculkHandle {
        check(!scope.isClosed) { "Cannot listen in closed scope '${scope.name}'." }
        val listener = object : Listener {}
        val registration = Registration(listener)
        plugin.server.pluginManager.registerEvent(type, listener, EventPriority.NORMAL, { _, event ->
            if (type.isInstance(event)) run(type.cast(event))
        }, plugin, false)
        scope.own(registration)
        return SculkHandle {
            registration.close()
            scope.release(registration)
        }
    }

    private class Registration(private val listener: Listener) : AutoCloseable {
        private val closed = AtomicBoolean()

        override fun close() {
            if (closed.compareAndSet(false, true)) HandlerList.unregisterAll(listener)
        }
    }

    private class Heard(private val bukkit: GenericGameEvent, override val event: Key) : GameEventHeard {
        private val at = bukkit.location
        override val world: WorldKey = WorldKeys.of(bukkit.world)
        override val x: Double get() = at.x
        override val y: Double get() = at.y
        override val z: Double get() = at.z
        override val source: Entity? get() = bukkit.entity
        override var radius: Int
            get() = bukkit.radius
            set(value) {
                bukkit.radius = value
            }
        override var cancelled: Boolean
            get() = bukkit.isCancelled
            set(value) {
                bukkit.isCancelled = value
            }
    }

    private class Received(private val bukkit: BlockReceiveGameEvent, override val event: Key) : VibrationReceived {
        override val world: WorldKey = WorldKeys.of(bukkit.block.world)
        override val x: Int get() = bukkit.block.x
        override val y: Int get() = bukkit.block.y
        override val z: Int get() = bukkit.block.z
        override val source: Entity? get() = bukkit.entity
        override var cancelled: Boolean
            get() = bukkit.isCancelled
            set(value) {
                bukkit.isCancelled = value
            }
    }

    private companion object {
        const val CHUNK_SHIFT = 4

        fun gameEvent(key: Key): GameEvent? =
            RegistryAccess.registryAccess().getRegistry(RegistryKey.GAME_EVENT).get(NamespacedKey(key.namespace(), key.value()))

        fun keyOf(event: GameEvent): Key {
            val key = RegistryAccess.registryAccess().getRegistry(RegistryKey.GAME_EVENT).getKey(event)
            return if (key == null) Key.key("minecraft", "unknown") else Key.key(key.namespace, key.key)
        }
    }
}
