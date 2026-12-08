package studio.sculk.itest.items

import net.kyori.adventure.key.Key
import net.kyori.adventure.key.Keyed

/**
 * The sound event a component member returned: a `Key` up to Paper 26.3, an `org.bukkit.Sound` from 26.4, whose
 * `location()` is the event it plays (an inline sound has no registry key).
 */
internal fun soundKey(value: Any?): Key? = when (value) {
    null -> null
    is Key -> value
    is Keyed -> runCatching { value.javaClass.getMethod("location").invoke(value) as? Key }.getOrNull() ?: value.key()
    else -> null
}
