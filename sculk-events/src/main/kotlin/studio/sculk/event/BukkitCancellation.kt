package studio.sculk.event

import java.lang.reflect.Method

/**
 * Reads Bukkit's `org.bukkit.event.Cancellable`, which Paper decides events by, without this neutral
 * module depending on Bukkit: a [LocalEventBus] standing in for Paper's events in a test then decides a
 * plugin's Bukkit events as the server does.
 */
internal object BukkitCancellation {
    private const val CANCELLABLE = "org.bukkit.event.Cancellable"

    private val readers = object : ClassValue<Method?>() {
        override fun computeValue(type: Class<*>): Method? = cancellable(type)?.getMethod("isCancelled")
    }

    /** Whether [event] is a Bukkit `Cancellable` that a handler cancelled. */
    fun isCancelled(event: Any): Boolean = readers.get(event.javaClass)?.invoke(event) == true

    private fun cancellable(type: Class<*>?): Class<*>? = when {
        type == null -> null
        type.name == CANCELLABLE -> type
        else -> type.interfaces.firstNotNullOfOrNull(::cancellable) ?: cancellable(type.superclass)
    }
}
