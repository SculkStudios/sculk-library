@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.velocity

import com.velocitypowered.api.event.EventHandler
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.ResultedEvent
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.event.AwaitableEvents
import studio.sculk.event.Cancellable
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.execution.CallSites
import studio.sculk.execution.SculkScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass
import kotlin.time.Duration

/**
 * Velocity events through Sculk's handler kinds. Velocity waits for an event's handlers before it
 * continues, so [await] handlers may suspend and still decide the outcome, such as denying a login
 * after a database check; the wait is bounded by each handler's timeout.
 *
 * [listen] handlers run on the thread that fired the event, which for some events is a network
 * event loop: they must not block. A resulted event whose result is denied counts as cancelled.
 */
@SculkStable
public class VelocityEvents internal constructor(private val runtime: VelocityRuntime) :
    SculkEvents,
    AwaitableEvents {
    @SculkExperimental
    override val scope: SculkScope get() = runtime.scope

    private val plugin: Any get() = runtime.container.instance.orElseThrow {
        IllegalStateException("${runtime.name} has no plugin instance yet.")
    }

    override fun <E : Any> listen(type: KClass<E>, priority: EventPriority, includeCancelled: Boolean, handler: (E) -> Unit): SculkHandle =
        register(type, priority.velocity, "listen", priority.name) { event ->
            if (includeCancelled || !event.isDenied) report(type) { handler(event) }
            null
        }

    /** Observers run after every other handler and are not waited for; they start on the plugin executor. */
    override fun <E : Any> observe(type: KClass<E>, includeCancelled: Boolean, handler: suspend (E) -> Unit): SculkHandle =
        register(type, Short.MIN_VALUE, "observe", EventPriority.MONITOR.name) { event ->
            if (includeCancelled || !event.isDenied) launchThenResume(runtime.scope, resume = {}) { report(type) { handler(event) } }
            null
        }

    override fun <E : Any> await(type: KClass<E>, priority: EventPriority, timeout: Duration, handler: suspend (E) -> Unit): SculkHandle {
        require(timeout.isPositive()) { "An await handler needs a positive timeout, but was $timeout." }
        return register(type, priority.velocity, "await", priority.name) { event ->
            if (event.isDenied) return@register null
            EventTask.withContinuation { continuation ->
                launchThenResume(runtime.scope, continuation::resume) {
                    report(type) {
                        withTimeoutOrNull(timeout) { handler(event) }
                            ?: throw TimeoutException(
                                "A ${type.simpleName} handler did not answer within $timeout; the event went on without it.",
                            )
                    }
                }
            }
        }
    }

    private val live = ConcurrentHashMap.newKeySet<HandlerSnapshot>()

    override fun handlers(): List<HandlerSnapshot> = ArrayList(live)

    private fun <E : Any> register(
        type: KClass<E>,
        priority: Short,
        kind: String,
        priorityName: String,
        task: (E) -> EventTask?,
    ): SculkHandle {
        val handler = object : EventHandler<E> {
            override fun execute(event: E) {
                executeAsync(event)
            }

            // Velocity delivers until the handler is unregistered, which waits for the plugin's last saves.
            override fun executeAsync(event: E): EventTask? = if (runtime.scope.isClosed) null else task(event)
        }
        val snapshot =
            HandlerSnapshot(
                type.qualifiedName ?: type.java.name,
                kind,
                priorityName,
                if (runtime.developmentMode) CallSites.caller() else null,
            )
        runtime.proxy.eventManager.register(plugin, type.java, priority, handler)
        live += snapshot
        return runtime.scope.resources.ownedHandle {
            live -= snapshot
            runtime.proxy.eventManager.unregister(plugin, handler)
        }
    }

    /** Fires [event] through the proxy's event manager and waits for its handlers; false when its result was denied. */
    @SculkExperimental
    override suspend fun call(event: Any): Boolean {
        val fired = runtime.proxy.eventManager.fire(event).await()
        return !fired.isDenied && (fired as? Cancellable)?.isCancelled != true
    }

    private inline fun report(type: KClass<*>, action: () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            runtime.log.error("A ${type.simpleName} handler in ${runtime.name} failed.", failure)
        }
    }

    private val Any.isDenied: Boolean get() = (this as? ResultedEvent<*>)?.result?.isAllowed == false
}

/** Velocity calls higher priorities first; Sculk's order, like Bukkit's, runs LOWEST first. */
private val EventPriority.velocity: Short
    get() = when (this) {
        EventPriority.LOWEST -> 2_000
        EventPriority.LOW -> 1_000
        EventPriority.NORMAL -> 0
        EventPriority.HIGH -> -1_000
        EventPriority.HIGHEST -> -2_000
        EventPriority.MONITOR -> -3_000
    }
