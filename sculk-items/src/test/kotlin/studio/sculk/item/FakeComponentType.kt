package studio.sculk.item

import io.papermc.paper.datacomponent.DataComponentType
import org.bukkit.NamespacedKey

/** Data component types for specs built without a server, equal by key as the server's registered ones are unique by key. */
internal object FakeComponentType {
    fun <T : Any> valued(key: String): DataComponentType.Valued<T> = Valued(NamespacedKey.fromString(key) ?: error("bad key $key"))

    fun flag(key: String): DataComponentType.NonValued = Flag(NamespacedKey.fromString(key) ?: error("bad key $key"))

    private class Valued<T : Any>(private val key: NamespacedKey) : DataComponentType.Valued<T> {
        override fun getKey(): NamespacedKey = key

        override fun isPersistent(): Boolean = true

        override fun equals(other: Any?): Boolean = other is Valued<*> && other.key == key

        override fun hashCode(): Int = key.hashCode()
    }

    private class Flag(private val key: NamespacedKey) : DataComponentType.NonValued {
        override fun getKey(): NamespacedKey = key

        override fun isPersistent(): Boolean = true

        override fun equals(other: Any?): Boolean = other is Flag && other.key == key

        override fun hashCode(): Int = key.hashCode()
    }
}
