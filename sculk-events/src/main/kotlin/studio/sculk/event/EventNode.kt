@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.execution.SculkScope
import kotlin.reflect.KClass

/**
 * A view of these events whose handlers belong to [scope] and see only the events [accepts] lets
 * through. Closing [scope], a player's session or a minigame round, unregisters every handler made
 * through the view, and nothing of it stays behind in the parent's scope; closing the parent's scope
 * ends them too. [accepts] runs before each handler, on the thread that runs it, and must be thread-safe.
 *
 * The view's [SculkEvents.scope] is [scope], so one-shot waits and expiry timers made through it
 * end with it as well. Views nest: a view of a view applies both filters.
 */
@SculkExperimental
public fun SculkEvents.node(scope: SculkScope, accepts: (Any) -> Boolean = { true }): SculkEvents = EventNode(this, scope, accepts)

private class EventNode(private val parent: SculkEvents, override val scope: SculkScope, private val accepts: (Any) -> Boolean) :
    SculkEvents {
    override fun <E : Any> listen(type: KClass<E>, priority: EventPriority, includeCancelled: Boolean, handler: (E) -> Unit): SculkHandle =
        own(parent.listen(type, priority, includeCancelled) { event -> if (accepts(event)) handler(event) })

    override fun <E : Any> observe(type: KClass<E>, includeCancelled: Boolean, handler: suspend (E) -> Unit): SculkHandle =
        own(parent.observe(type, includeCancelled) { event -> if (accepts(event)) handler(event) })

    // On a closed scope ownedHandle() closes the registration at once and throws, as registering on a closed scope must.
    private fun own(registration: SculkHandle): SculkHandle = scope.resources.ownedHandle(registration::close)

    override fun handlers(): List<HandlerSnapshot> = parent.handlers()

    // Firing reaches every handler of the parent: the filter chooses what this view's handlers see, not what others hear.
    override suspend fun call(event: Any): Boolean = parent.call(event)

    override fun toString(): String = "EventNode(${scope.name} of $parent)"
}
