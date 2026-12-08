package studio.sculk.state

import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * A typed metadata key: [name] tells keys apart and [ttl], when set, is how long a value lives unless
 * the call that stores it says otherwise. Keys are compared by identity, so two plugins, or two
 * features, choosing the same name never read each other's values: declare each key once.
 */
@SculkExperimental
public class MetaKey<T : Any>(public val name: String, public val ttl: Duration? = null) {
    init {
        require(ttl == null || ttl.isPositive()) { "A metadata key's ttl must be positive, but was $ttl." }
    }

    override fun toString(): String = "MetaKey($name${ttl?.let { ", ttl=$it" }.orEmpty()})"
}

/**
 * Volatile values attached to owners, such as a combo counter on a player or the last attacker of an
 * entity: in memory only, typed by [MetaKey], each optionally expiring. An expired value reads as
 * absent. Clear an owner when it goes away, or use the platform's store that does it for you
 * (`EntityMeta` on Paper). Thread-safe; [update] is atomic per owner and key.
 */
@SculkExperimental
public class Metadata<O : Any>(private val clock: SculkClock = SculkClock.SYSTEM) {
    private class Entry(val value: Any, val expiresAt: Long?)

    private val owners = ConcurrentHashMap<O, ConcurrentHashMap<MetaKey<*>, Entry>>()

    /** [owner]'s value for [key], or null when it has none or it expired. */
    public fun <T : Any> find(owner: O, key: MetaKey<T>): T? {
        val entry = owners[owner]?.get(key) ?: return null
        if (expired(entry)) {
            owners[owner]?.remove(key, entry)
            return null
        }
        // Values are stored only under a key of their own type.
        @Suppress("UNCHECKED_CAST")
        return entry.value as T
    }

    /** Stores [value] as [owner]'s [key] for [ttl], or until removed when [ttl] is null. */
    public fun <T : Any> set(owner: O, key: MetaKey<T>, value: T, ttl: Duration? = key.ttl) {
        require(ttl == null || ttl.isPositive()) { "A metadata ttl must be positive, but was $ttl." }
        val entry = Entry(value, ttl?.let { clock.monotonicNanos() + it.inWholeNanoseconds })
        owners.compute(owner) { _, values -> (values ?: ConcurrentHashMap()).also { it[key] = entry } }
    }

    /**
     * Replaces [owner]'s [key] with what [transform] returns for the current value (null when absent or
     * expired), atomically, and returns it; null removes the value. A replaced value gets the key's ttl
     * afresh: `update(player, combo) { (it ?: 0) + 1 }`. [transform] runs under a lock and must not use this store.
     */
    public fun <T : Any> update(owner: O, key: MetaKey<T>, transform: (T?) -> T?): T? {
        var result: T? = null
        owners.compute(owner) { _, existing ->
            val values = existing ?: ConcurrentHashMap()
            values.compute(key) { _, entry ->
                // Values are stored only under a key of their own type.
                @Suppress("UNCHECKED_CAST")
                val current = entry?.takeUnless(::expired)?.value as T?
                result = transform(current)
                result?.let { Entry(it, key.ttl?.let { ttl -> clock.monotonicNanos() + ttl.inWholeNanoseconds }) }
            }
            values.takeIf { it.isNotEmpty() }
        }
        return result
    }

    /** Removes [owner]'s [key] and returns the value it had, or null. */
    public fun <T : Any> remove(owner: O, key: MetaKey<T>): T? {
        val entry = owners[owner]?.remove(key) ?: return null
        // Values are stored only under a key of their own type.
        @Suppress("UNCHECKED_CAST")
        return if (expired(entry)) null else entry.value as T
    }

    /** Forgets everything stored for [owner]. */
    public fun clear(owner: O) {
        owners.remove(owner)
    }

    /** The owners with at least one value stored, expired values included until [sweep] runs. */
    public val ownerCount: Int get() = owners.size

    /** Drops every expired value and every owner left with none. A platform store runs it periodically. */
    public fun sweep() {
        // Writers change an owner's values only inside compute on the owner, so emptiness is decided atomically here.
        owners.keys.forEach { owner ->
            owners.computeIfPresent(owner) { _, values ->
                values.entries.removeIf { expired(it.value) }
                values.takeIf { it.isNotEmpty() }
            }
        }
    }

    private fun expired(entry: Entry): Boolean = entry.expiresAt?.let { it - clock.monotonicNanos() <= 0 } ?: false
}
