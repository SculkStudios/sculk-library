package studio.sculk.inventory

import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.item.ItemSpec
import studio.sculk.text.Text
import java.util.concurrent.ConcurrentHashMap

/**
 * Icons a `Menus` built, shared by all its sessions, so a slot showing a spec seen before costs a lookup
 * instead of a MiniMessage render. Thread-safe: Folia draws menus on many region threads at once.
 *
 * An icon is kept only when its render resolved none of the menu's placeholders, and served only while the
 * resolver at hand has none of the tag names that render asked about: MiniMessage then parses the template
 * exactly as it did, so a cached icon is never stale. An icon that shows a placeholder is built every time.
 */
internal class IconCache<T : Any>(private val capacity: Int, private val build: (ItemSpec, Text, TagResolver) -> T?) {
    private class Key(val spec: ItemSpec, val text: Text) {
        override fun equals(other: Any?): Boolean = other is Key && other.text === text && other.spec == spec

        override fun hashCode(): Int = 31 * spec.hashCode() + System.identityHashCode(text)
    }

    private class Built<T>(val icon: T, val asked: Array<String>)

    private val entries = ConcurrentHashMap<Key, Built<T>>()

    val size: Int get() = entries.size

    /** [spec] built with [text] and [resolver], from the cache when that cannot differ from building it. */
    fun icon(spec: ItemSpec, text: Text, resolver: TagResolver): T? {
        val key = Key(spec, text)
        entries[key]?.takeIf { built -> built.asked.none(resolver::has) }?.let { return it.icon }
        val asking = Asking(resolver)
        val icon = build(spec, text, asking) ?: return null
        if (!asking.resolved && capacity > 0) keep(key, Built(icon, asking.names.toTypedArray()))
        return icon
    }

    private fun keep(key: Key, built: Built<T>) {
        // Racing writers may each make room and then insert, so the size can pass capacity by at most their number.
        while (entries.size >= capacity) {
            val dropped = entries.keys.firstOrNull() ?: break
            entries.remove(dropped)
        }
        entries[key] = built
    }

    /** Remembers every tag name one render asks [delegate] about, and whether any resolved. Confined to that render. */
    private class Asking(private val delegate: TagResolver) : TagResolver {
        val names = HashSet<String>()
        var resolved = false

        override fun has(name: String): Boolean {
            names += name
            return delegate.has(name).also { if (it) resolved = true }
        }

        override fun resolve(name: String, arguments: ArgumentQueue, context: Context): Tag? {
            names += name
            return delegate.resolve(name, arguments, context).also { if (it != null) resolved = true }
        }
    }
}
