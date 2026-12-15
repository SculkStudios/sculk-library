package studio.sculk.item

import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope

/**
 * A custom-item plugin such as Nexo, Oraxen, ItemsAdder or CraftEngine, as an integration module
 * gives it. Register it with [CustomItems.register] and its items join every lookup by
 * id.
 *
 * These plugins load their items asynchronously after they enable, and again on each reload. Until
 * the first load [isLoaded] is false, [ids] is empty and [create] returns null; read items from
 * [onLoad], never from `onEnable`.
 */
@SculkExperimental
public interface CustomItemSource : CustomItemProvider {
    /** The plugin's name as the server knows it, such as `Nexo`. */
    public val plugin: String

    /**
     * Whether ids carry the plugin's own namespaces (ItemsAdder's `iasurvival:ruby`, CraftEngine's
     * `default:topaz`) instead of [namespace] (`nexo:ruby`).
     */
    public val ownNamespaces: Boolean

    /** Whether the plugin has finished loading its items at least once. */
    public val isLoaded: Boolean

    /** Every item id the plugin defines now; empty until loaded. Ids that are not valid keys are left out. */
    public fun ids(): Set<Key>

    /**
     * Runs [action] once the items are loaded, at once when they already are, and again after every
     * reload, until the handle or [scope] closes. Immediate delivery runs on the registering thread.
     * If it throws, registration is undone. Later deliveries run on the plugin's load event thread,
     * usually the global region. A failure is rethrown after the remaining listeners have run.
     */
    public fun onLoad(scope: SculkScope, action: () -> Unit): SculkHandle

    /** The plugin's custom blocks, or null when it has none. */
    public val blocks: CustomBlocks?

    /** The plugin's furniture, or null when it has none. */
    public val furniture: CustomFurniture?
}

/**
 * A plugin's custom blocks. Every member that reads or changes a block runs on the thread that owns
 * it: the main thread on Paper, the owning region on Folia and Canvas (THREADING.md).
 */
@SculkExperimental
public interface CustomBlocks {
    /** Every custom block id; empty until the plugin has loaded. */
    public fun ids(): Set<Key>

    /** The id of the custom block [block] is, or null when it is not one. */
    public fun identify(block: Block): Key?

    /**
     * Places the custom block [id] at [location]. An [SculkFailure.InvalidInput] when the plugin has
     * no such block, [ItemsNotLoaded] before it has loaded.
     */
    public fun place(id: Key, location: Location): SculkResult<Unit>

    /** Removes the custom block at [block] without drops; true when there was one. */
    public fun remove(block: Block): Boolean
}

/**
 * A plugin's furniture: entities the plugin places and recognises. Every member runs on the thread
 * that owns the location or entity (THREADING.md).
 */
@SculkExperimental
public interface CustomFurniture {
    /** Every furniture id; empty until the plugin has loaded. */
    public fun ids(): Set<Key>

    /** The furniture id of [entity], or null when it is not part of a piece of furniture. */
    public fun identify(entity: Entity): Key?

    /**
     * Places the furniture [id] at [location], facing the location's yaw, and returns its base
     * entity. An [SculkFailure.InvalidInput] when the plugin has no such furniture or refuses the
     * spot, [ItemsNotLoaded] before it has loaded.
     */
    public fun place(id: Key, location: Location): SculkResult<Entity>

    /** Removes the furniture [entity] belongs to, without drops; true when it was furniture. */
    public fun remove(entity: Entity): Boolean
}

/** A custom-item plugin was asked for an item before it finished loading its items. */
@SculkExperimental
public class ItemsNotLoaded(public val plugin: String) : SculkFailure() {
    override val message: String get() = "$plugin has not finished loading its items."
    override val hint: String
        get() = "Read $plugin items from CustomItemSource.onLoad, which runs once they are loaded, never from onEnable."
}

/**
 * The loaded state and load listeners of a [CustomItemSource], shared by the integration modules and
 * their fakes. Thread-safe: the plugin fires its event on one thread while readers ask from others.
 */
@SculkInternal
public class ItemLoadSignal {
    private class Listener(val action: () -> Unit)

    private val listeners = mutableListOf<Listener>()

    @Volatile
    public var isLoaded: Boolean = false
        private set

    /** Records a load and runs every listener, in registration order, on the calling thread. */
    public fun loaded() {
        val snapshot = synchronized(listeners) {
            isLoaded = true
            listeners.toList()
        }
        var failure: Throwable? = null
        for (listener in snapshot) {
            try {
                listener.action()
            } catch (error: Throwable) {
                val first = failure
                if (first == null) {
                    failure = error
                } else if (first !== error) {
                    first.addSuppressed(error)
                }
            }
        }
        failure?.let { throw it }
    }

    /** See [CustomItemSource.onLoad]. */
    @OptIn(SculkExperimental::class)
    public fun onLoad(scope: SculkScope, action: () -> Unit): SculkHandle {
        val listener = Listener(action)
        val handle: SculkHandle
        // Registration either joins the first load's snapshot or replays it, never both.
        val replay = synchronized(listeners) {
            handle = scope.resources.ownedHandle { synchronized(listeners) { listeners.remove(listener) } }
            listeners += listener
            isLoaded
        }
        try {
            if (replay) action()
        } catch (failure: Throwable) {
            handle.close()
            throw failure
        }
        return handle
    }
}
