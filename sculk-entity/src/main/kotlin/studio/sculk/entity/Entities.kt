package studio.sculk.entity

import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.text.Text
import java.util.UUID

/**
 * Spawns [EntitySpec]s and keeps a handle on each entity for as long as it exists. One per plugin;
 * every handle ends when its scope closes, and all of them when the runtime's scope does.
 *
 * Thread-safe: call it from any thread. Entities are only ever touched on the thread that owns
 * them, the main thread on Paper and the owning region on Folia and Canvas.
 */
@SculkExperimental
public interface Entities {
    /** Where handles belong unless [spawn] names another scope: the runtime's own. */
    public val scope: ResourceScope

    /** The handles that have not ended yet, loaded or unloaded. */
    public val tracked: Collection<EntityHandle<*>>

    /** The live handle of the entity with [id], or null when it is not one of these or has ended. */
    public fun handle(id: UUID): EntityHandle<*>?

    /**
     * Spawns [spec] at [location] and returns its handle once the entity stands in the world. Call
     * from a coroutine in a Sculk scope, on any thread: the chunk is loaded without blocking a tick,
     * the entity is built, set up and added on the region that owns [location], and the caller
     * resumes in its own context.
     *
     * The handle belongs to [scope]: when it closes, the entity is removed, unless the spec is
     * persistent, in which case it stays in the world and the handle lets go of it.
     *
     * Fails, with nothing spawned, with [SculkFailure.UnsupportedCapability] for an attribute the
     * server does not have, [SculkFailure.InvalidInput] for equipment the server cannot build or the
     * entity cannot wear, or a chunk that unloaded again before the entity could stand in it, and
     * [EntitySpawnRefused] when another plugin or the server cancelled the spawn. Throws
     * [IllegalArgumentException] for a location without a world or a type Paper cannot spawn, and
     * [IllegalStateException] when [scope] or the runtime is already closed.
     */
    public suspend fun <T : Entity> spawn(
        spec: EntitySpec<T>,
        location: Location,
        scope: ResourceScope = this.scope,
    ): SculkResult<EntityHandle<T>>

    /**
     * Sits [rider] on an invisible seat at [at], such as the middle of a stair or a chair block, and
     * returns the seat once they sit. Call from a coroutine in a Sculk scope, on any thread: the seat
     * is spawned and mounted on the region that owns [at].
     *
     * The seat ends, and its entity is removed, when the player stands up, quits, dies or is
     * teleported, when its chunk unloads, and when the handle or [scope] closes; the plugin disabling
     * closes every seat. A player who stands up is put back where they stood when they sat down, unless
     * they quit or died, so a seat inside a block never leaves them in it.
     *
     * Fails with [SculkFailure.InvalidInput] when [rider] is offline, already sitting or riding, or,
     * on Folia and Canvas, in another region than [at]; and with [MountRefused] when a plugin refuses
     * the mount. Throws [IllegalArgumentException] for a location without a world and
     * [IllegalStateException] for a closed [scope].
     */
    public suspend fun sit(rider: Player, at: Location, scope: ResourceScope = this.scope): SculkResult<Seat>

    /**
     * Puts [modifier] on [entity]'s [attribute] until the returned handle closes, [scope] closes, the
     * player leaves, or the entity leaves the world. The modifier is transient, so Minecraft never
     * saves it; a modifier already there under the same key is replaced, and the handle that added it
     * ends. Call from a coroutine in a Sculk scope, on any thread: it is added and removed on the
     * thread that owns [entity].
     *
     * Fails with [SculkFailure.UnsupportedCapability] for an attribute the server does not have, and
     * [SculkFailure.InvalidInput] when [entity] is gone. Throws [IllegalStateException] for a closed [scope].
     */
    public suspend fun modify(
        entity: LivingEntity,
        attribute: AttributeKey,
        modifier: ScopedModifier,
        scope: ResourceScope = this.scope,
    ): SculkResult<ModifierHandle>

    /**
     * Gives [mob] [goal] at [priority] (lower runs first) until the returned handle closes, [scope]
     * closes or the mob leaves the world, replacing a goal under the same key. Unlike `addGoal`, the
     * goal never outlives the plugin: closing removes it on the mob's thread, unless another goal has
     * replaced it since. A chunk unload ends the handle, as the reloaded mob has none of its goals.
     * Call from a coroutine in a Sculk scope, on any thread.
     *
     * Fails with [SculkFailure.InvalidInput] when [mob] is gone. Throws [IllegalArgumentException] for
     * a negative [priority] and [IllegalStateException] for a closed [scope].
     */
    public suspend fun <T : Mob> goal(
        mob: T,
        priority: Int,
        goal: MobGoal<in T>,
        scope: ResourceScope = this.scope,
    ): SculkResult<GoalHandle>

    /**
     * Follows the movement keys [rider] holds until the returned handle closes, [scope] closes or the
     * player quits, for a custom rideable or a seat that steers. [onChange] runs on the rider's thread:
     * once at the start with the keys held then, and again each time they change. A callback that
     * throws is logged and the handle keeps delivering. Call from a coroutine in a Sculk scope, on any
     * thread.
     *
     * Sneaking still takes a rider off whatever they ride; cancel `EntityDismountEvent` to keep them
     * on. Fails with [SculkFailure.InvalidInput] when [rider] is offline. Throws [IllegalStateException]
     * for a closed [scope].
     */
    public suspend fun controls(rider: Player, scope: ResourceScope = this.scope, onChange: (Steering) -> Unit = {}): SculkResult<Controls>
}

/**
 * One spawned entity, followed by UUID while its chunk unloads and loads again. Every member is
 * thread-safe. Closing the handle removes the entity on its own thread, or, for a persistent spec,
 * leaves it in the world and stops following it; both are safe to repeat.
 *
 * What it does not follow: an entity that turns into another (a zombie drowning into a drowned)
 * ends the handle with [EntityRemoval.Reason.TRANSFORMED]; the new entity is not tracked. A
 * persistent entity found again after a restart is not handed back to a handle.
 */
@SculkExperimental
public interface EntityHandle<T : Entity> : SculkHandle {
    /** The entity's UUID, the same across chunk loads and dimension changes. */
    public val id: UUID

    public val spec: EntitySpec<T>

    public val state: EntityState

    /**
     * The live entity while [state] is [EntityState.LOADED], otherwise null. A chunk reload makes a
     * new object for the same entity, so read this again rather than keeping it. Touch the entity only
     * on its own thread, inside `withEntity(entity)`.
     */
    public val entity: T?

    /** Why the entity is gone, once it is; null while it exists, and for a handle that let go of a persistent entity. */
    public val removal: EntityRemoval?

    /**
     * Suspends until the handle ends and returns why: the entity's [removal], or null when the handle
     * was closed and let go of a persistent entity that is still in the world.
     */
    public suspend fun awaitEnd(): EntityRemoval?

    /**
     * Removes the entity on its own thread, persistent or not, and suspends until it is gone. Returns
     * false, removing nothing, while its chunk is unloaded or after the handle ended. Call from a
     * coroutine in a Sculk scope.
     */
    public suspend fun remove(): Boolean
}

/** Where a handle's entity is. */
@SculkExperimental
public enum class EntityState {
    /** In the world, in a loaded chunk. */
    LOADED,

    /** Saved with a chunk that is not loaded; it comes back when the chunk loads. Only a persistent entity unloads. */
    UNLOADED,

    /** Gone from the world for good; [EntityHandle.removal] says why. */
    REMOVED,

    /** Still in the world, but the handle was closed and no longer follows it. */
    RELEASED,
}

/** Why a handle's entity left the world for good, with the server's own wording in [detail]. */
@SculkExperimental
public class EntityRemoval(public val reason: Reason, public val detail: String) {
    /** The kind of removal, as Paper reports it. */
    @SculkExperimental
    public enum class Reason {
        /** It died. */
        DIED,

        /** Minecraft despawned it, such as a mob far from every player. */
        DESPAWNED,

        /** Its chunk unloaded and, not being persistent, it was not saved. */
        UNLOADED,

        /** It became another entity, such as a zombie that drowned. */
        TRANSFORMED,

        /** It merged into another entity, such as experience orbs or items. */
        MERGED,

        /** A plugin or a command removed it, other than through its handle. */
        REMOVED,

        /** Its handle removed it: [EntityHandle.close], [EntityHandle.remove] or its scope closing. */
        CLOSED,

        /** Any other way the server removes entities, named in [detail]. */
        OTHER,
    }

    override fun equals(other: Any?): Boolean = other is EntityRemoval && other.reason == reason && other.detail == detail

    override fun hashCode(): Int = 31 * reason.hashCode() + detail.hashCode()

    override fun toString(): String = "EntityRemoval($reason, $detail)"
}

/** Another plugin or the server cancelled a spawn, such as a protection plugin or a mob cap. */
@SculkExperimental
public class EntitySpawnRefused(public val type: String) : SculkFailure() {
    override val message: String get() = "Spawning $type was refused: the entity never entered the world."
    override val hint: String get() = "A plugin cancelling CreatureSpawnEvent or EntitySpawnEvent, or the world's difficulty, refused it."
}

/**
 * The [Entities] of [runtime]'s plugin: made on the first call, the same instance on every later one,
 * and closed with the runtime, which removes everything it spawned that is not persistent. Names
 * render with [text], `Text.DEFAULT` unless the first call gave one; a later call naming a different one
 * throws [IllegalStateException].
 */
@SculkExperimental
public fun Entities(runtime: PaperRuntime, text: Text? = null): Entities {
    val entities = runtime.service(PaperEntities::class) { PaperEntities(runtime, runtime.plugin, text ?: Text.DEFAULT) }
    requireSameOption("Entities", "text", text, entities.text)
    return entities
}
