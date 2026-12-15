package studio.sculk.valkey

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.cancellation.CancellationException

/** Whether a [ValkeyConnection]'s sockets are up. */
@SculkExperimental
public enum class ValkeyStatus {
    /** Every connection opened on the client is up. */
    CONNECTED,

    /** At least one connection dropped and Lettuce is reconnecting it; commands on it fail meanwhile. */
    DISCONNECTED,

    /** The connection was closed, directly or with its scope. */
    CLOSED,
}

/**
 * Which connections of one client are down, fed by Lettuce's connection events, and the listeners to
 * run once all of them are back. Connections are any object compared by identity, so tests need no Lettuce.
 */
internal class ConnectionWatch(private val events: CoroutineScope, private val failures: FailureReporter) {
    private val lock = Any()
    private val down = IdentityHashMap<Any, () -> Boolean>()
    private val listeners = CopyOnWriteArrayList<suspend () -> Unit>()

    fun listen(listener: suspend () -> Unit): SculkHandle {
        listeners += listener
        return SculkHandle.once { listeners.remove(listener) }
    }

    /** [connection] dropped; one closed on purpose, as [isClosed] says, is not waited for. */
    fun disconnected(connection: Any, isClosed: () -> Boolean) {
        if (isClosed()) return
        synchronized(lock) { down[connection] = isClosed }
    }

    fun connected(connection: Any) {
        // Under the lock, so two connections coming back at once run the listeners once.
        val back = synchronized(lock) { down.remove(connection) != null && live().isEmpty() }
        if (back) listeners.forEach(::run)
    }

    fun isDown(): Boolean = synchronized(lock) { live().isNotEmpty() }

    fun close() = events.cancel()

    // A connection closed while it was down never reconnects, so it stops counting.
    private fun live(): Map<Any, () -> Boolean> = down.apply { values.removeIf { closed -> closed() } }

    private fun run(listener: suspend () -> Unit) {
        events.launch {
            try {
                listener()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failures.report(SculkFailure.OperationFailed("run a Valkey reconnect listener", error))
            }
        }
    }
}
