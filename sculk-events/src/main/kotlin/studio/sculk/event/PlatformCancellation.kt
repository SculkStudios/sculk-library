package studio.sculk.event

/**
 * Reads how each platform marks an event cancelled, without this neutral module depending on any of
 * them, so a [LocalEventBus] standing in for a platform's events in a test decides a plugin's events
 * as the server does: Paper by Bukkit's `org.bukkit.event.Cancellable`, Velocity by a
 * `com.velocitypowered.api.event.ResultedEvent` whose result is not allowed.
 */
internal object PlatformCancellation {
    private const val BUKKIT_CANCELLABLE = "org.bukkit.event.Cancellable"
    private const val VELOCITY_RESULTED = "com.velocitypowered.api.event.ResultedEvent"

    private val readers = object : ClassValue<((Any) -> Boolean)?>() {
        override fun computeValue(type: Class<*>): ((Any) -> Boolean)? = bukkit(type) ?: velocity(type)
    }

    /** Whether [event] is a platform's cancellable event that a handler cancelled or denied. */
    fun isCancelled(event: Any): Boolean = readers.get(event.javaClass)?.invoke(event) == true

    private fun bukkit(type: Class<*>): ((Any) -> Boolean)? {
        val isCancelled = supertype(type, BUKKIT_CANCELLABLE)?.getMethod("isCancelled") ?: return null
        return { event -> isCancelled.invoke(event) == true }
    }

    // As sculk-velocity decides it: denied only when a result is set and not allowed.
    private fun velocity(type: Class<*>): ((Any) -> Boolean)? {
        val getResult = supertype(type, VELOCITY_RESULTED)?.getMethod("getResult") ?: return null
        val isAllowed = getResult.returnType.getMethod("isAllowed")
        return { event -> getResult.invoke(event)?.let { result -> isAllowed.invoke(result) } == false }
    }

    private fun supertype(type: Class<*>?, name: String): Class<*>? = when {
        type == null -> null
        type.name == name -> type
        else -> type.interfaces.firstNotNullOfOrNull { supertype(it, name) } ?: supertype(type.superclass, name)
    }
}
