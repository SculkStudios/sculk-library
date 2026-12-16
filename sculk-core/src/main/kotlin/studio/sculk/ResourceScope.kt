package studio.sculk

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.diagnostics.ScopeSnapshot
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns resources and closes them together, newest first. Scopes nest: a child is itself a resource
 * of its parent, so closing a plugin scope closes every player and session scope below it.
 *
 * Thread-safe. A resource handed to a closed scope is closed at once and the call throws, because
 * whatever created it is running after shutdown and would otherwise leak.
 */
@SculkStable
public class ResourceScope private constructor(public val name: String, private val parent: ResourceScope?) : SculkHandle {
    private val lock = Any()
    private val resources = LinkedHashSet<AutoCloseable>()
    private val closing = mutableListOf<AutoCloseable>()

    // Written holding [lock]; read without it, since every event handler asks.
    @Volatile
    private var closed = false

    public val isClosed: Boolean get() = closed

    /** Registers [resource] to be closed with this scope and returns it. */
    public fun <T : AutoCloseable> own(resource: T): T {
        val accepted = synchronized(lock) {
            if (!closed) resources.add(resource)
            !closed
        }
        if (!accepted) {
            resource.close()
            throw IllegalStateException(
                "Scope '$name' is already closed, so the ${resource.javaClass.simpleName} given to it was closed instead of registered. " +
                    "Create it in a scope that is still open, such as the plugin's scope before it disables.",
            )
        }
        return resource
    }

    /** Runs [action] when this scope closes. Closing the returned handle cancels the registration. */
    public fun onClose(action: () -> Unit): SculkHandle {
        val registration = Registration(action)
        own(registration)
        return SculkHandle { release(registration) }
    }

    /**
     * Runs [action] as soon as closing begins, before any owned resource closes, in registration
     * order. For stopping intake first: cancelling coroutines so none runs against a resource that
     * is already closed. On a closed scope [action] runs at once and the call throws.
     */
    public fun onClosing(action: () -> Unit): SculkHandle {
        val registration = Registration(action)
        val accepted = synchronized(lock) {
            if (!closed) closing += registration
            !closed
        }
        if (!accepted) {
            action()
            throw IllegalStateException("Scope '$name' is closed; the action ran at once instead of being registered.")
        }
        return SculkHandle { synchronized(lock) { closing.remove(registration) } }
    }

    /**
     * A handle owned by this scope that runs [action] once, when the caller closes it or the scope
     * does, and stops being owned as it closes: registrations a plugin makes and ends by the thousand,
     * such as per-player handlers, never pile up in a long-lived scope. On a closed scope [action]
     * runs at once and the call throws, as [own] does.
     */
    @SculkExperimental
    public fun ownedHandle(action: () -> Unit): SculkHandle = own(OwnedHandle(this, action))

    /** Stops owning [resource] without closing it. */
    public fun release(resource: AutoCloseable) {
        synchronized(lock) { resources.remove(resource) }
    }

    /** A scope closed with this one, or earlier on its own. */
    public fun child(name: String): ResourceScope = own(ResourceScope("${this.name}/$name", this))

    /** The child scopes still open, oldest first. */
    @SculkExperimental
    public val children: List<ResourceScope> get() = synchronized(lock) { resources.filterIsInstance<ResourceScope>() }

    /**
     * This scope and its children as they are now: owned resources other than child scopes, and each
     * child in turn. Coroutines are counted by `SculkScope.snapshot`; a plain scope has none.
     */
    @SculkExperimental
    public fun snapshot(): ScopeSnapshot {
        val (owned, scopes) = synchronized(lock) { resources.size to resources.filterIsInstance<ResourceScope>() }
        return ScopeSnapshot(name, isClosed, owned - scopes.size, 0, scopes.map(ResourceScope::snapshot))
    }

    /**
     * Runs the [onClosing] actions, then closes every owned resource, newest first. Everything runs
     * even when one throws; the first exception is rethrown afterwards with the rest suppressed.
     * Closing twice does nothing.
     */
    override fun close() {
        val snapshot = synchronized(lock) {
            if (closed) return
            closed = true
            (closing.toList() + resources.toList().asReversed()).also {
                closing.clear()
                resources.clear()
            }
        }
        try {
            closeAll(snapshot)
        } finally {
            parent?.release(this)
        }
    }

    override fun toString(): String = "ResourceScope($name${if (isClosed) ", closed" else ""})"

    private class OwnedHandle(private val owner: ResourceScope, private val action: () -> Unit) : SculkHandle {
        private val closed = AtomicBoolean()

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            owner.release(this)
            action()
        }
    }

    private class Registration(private val action: () -> Unit) : AutoCloseable {
        override fun close() = action()
    }

    @SculkStable
    public companion object {
        /** A scope with no parent; the caller is responsible for closing it. */
        public fun root(name: String): ResourceScope = ResourceScope(name, null)
    }
}
