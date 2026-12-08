package studio.sculk.registry

import net.kyori.adventure.key.Key
import studio.sculk.annotation.SculkExperimental

/**
 * The supported Minecraft versions that have a registry entry: from [since] to [until], or to the
 * newest supported version when [until] is null. Read from `availability.txt`, which the boot suite
 * generates from the real registries of every supported Paper anchor and checks on each run.
 */
@SculkExperimental
public class Availability internal constructor(public val since: String, public val until: String?) {
    /** The range as a reader would say it: `Minecraft 26.2 and later`, `Minecraft 1.21.4 to 26.3`. */
    public fun describe(): String = when {
        until == null -> "Minecraft $since and later"
        until == since -> "Minecraft $since only"
        else -> "Minecraft $since to $until"
    }

    override fun equals(other: Any?): Boolean = other is Availability && other.since == since && other.until == until

    override fun hashCode(): Int = since.hashCode() * 31 + until.hashCode()

    override fun toString(): String = "Availability(${describe()})"

    @SculkExperimental
    public companion object {
        private val table: Map<Key, Map<Key, Availability>> by lazy {
            val text = checkNotNull(Availability::class.java.getResourceAsStream("availability.txt")) {
                "availability.txt is missing from the jar"
            }.bufferedReader().use { it.readText() }
            parse(text)
        }

        /**
         * Which supported versions have [key] in [registry], such as `minecraft:item`; null when every
         * supported version has it, or none does. Needs no server.
         */
        public fun of(registry: Key, key: Key): Availability? = table[registry]?.get(key)

        /** Parses `<registry> <key> <since> <until|->` lines; `#` starts a comment. Throws [IllegalArgumentException] naming the line. */
        internal fun parse(text: String): Map<Key, Map<Key, Availability>> {
            val result = linkedMapOf<Key, MutableMap<Key, Availability>>()
            text.lineSequence().forEachIndexed { index, raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEachIndexed
                val parts = line.split(Regex("\\s+"))
                require(parts.size == 4) { "availability.txt line ${index + 1}: expected '<registry> <key> <since> <until>', found '$raw'" }
                val registry = Key.key(if (':' in parts[0]) parts[0] else "minecraft:${parts[0]}")
                val key = Key.key(if (':' in parts[1]) parts[1] else "minecraft:${parts[1]}")
                result.getOrPut(registry) { linkedMapOf() }[key] = Availability(parts[2], parts[3].takeUnless { it == "-" })
            }
            return result
        }
    }
}
