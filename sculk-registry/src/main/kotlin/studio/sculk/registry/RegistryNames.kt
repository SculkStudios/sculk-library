package studio.sculk.registry

import net.kyori.adventure.key.Key
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.Locale

/**
 * Reads the names people type for the entries of one [registry]: `minecraft:diamond_sword`,
 * `diamond_sword`, `Diamond Sword`, `diamond-sword`, the Bukkit constant `DIAMOND_SWORD`, a sound
 * constant such as `ENTITY_EXPERIENCE_ORB_PICKUP`, an old Bukkit name such as `INCREASE_DAMAGE` or
 * `GENERIC_MAX_HEALTH` from the generated legacy-name table, and a key renamed within the supported
 * range through [Registries.aliases]. A name without a namespace is in `minecraft`.
 *
 * Holds the [keys] it was built from and never reads a server, so it works in tests and at load time
 * alike; [Registries.names] builds one from the running server's registry. Immutable and thread-safe.
 */
@SculkExperimental
public class RegistryNames private constructor(public val registry: Key, keys: Collection<Key>) {
    public val keys: Set<Key> = keys.toSet()

    // Constant form to the keys it names: DIAMOND_SWORD, ENTITY_EXPERIENCE_ORB_PICKUP.
    private val byConstant: Map<String, List<Key>> = this.keys.groupBy { constant(it.value()) }

    /**
     * The key [text] names, or an [UnknownEntry] with the closest names when nothing matches, or with
     * every match when the name is ambiguous. Tries, in order: the text as a key in lower case with
     * spaces and dashes as underscores, its renamed forms, the legacy-name table, then the Bukkit
     * constant form of every key.
     */
    public fun resolve(text: String): SculkResult<Key> {
        val raw = text.trim()
        if (raw.isEmpty()) return UnknownEntry(registry, text, emptyList())
        val namespace = if (':' in raw) raw.substringBefore(':').trim().lowercase(Locale.ROOT) else Key.MINECRAFT_NAMESPACE
        val path = raw.substringAfter(':').trim()
        val canonical = path.lowercase(Locale.ROOT).replace(SEPARATORS, "_")
        if (Key.parseableNamespace(namespace) && Key.parseableValue(canonical)) {
            val key = Key.key(namespace, canonical)
            if (key in keys) return SculkResult.success(key)
            renamed(key)?.let { return it }
            if (RegistryAliases.removed(registry, key)) {
                return UnknownEntry(registry, raw, emptyList(), "${key.asString()} was removed from Minecraft.")
            }
            missing(raw, key)?.let { return it }
        }
        val constant = constant(path)
        if (namespace == Key.MINECRAFT_NAMESPACE) {
            LegacyNames.lookup(registry, constant)?.let { legacy ->
                if (legacy in keys) return SculkResult.success(legacy)
                renamed(legacy)?.let { return it }
                if (RegistryAliases.removed(registry, legacy)) {
                    return UnknownEntry(
                        registry,
                        raw,
                        emptyList(),
                        "$raw is the old name of ${legacy.asString()}, which was removed from Minecraft.",
                    )
                }
                missing(raw, legacy)?.let { return it }
            }
        }
        val matches = byConstant[constant].orEmpty().filter { it.namespace() == namespace }
        matches.singleOrNull()?.let { return SculkResult.success(it) }
        if (matches.size > 1) return UnknownEntry(registry, raw, matches.sorted(), "'$raw' names several entries; write the key.")
        return UnknownEntry(registry, raw, closest(raw))
    }

    // A key some supported version has and this server lacks: say which versions have it.
    private fun missing(raw: String, key: Key): UnknownEntry? {
        val availability = Availability.of(registry, key) ?: return null
        return UnknownEntry(registry, raw, emptyList(), "${key.asString()} needs ${availability.describe()}; this server does not have it.")
    }

    /**
     * Up to [limit] keys whose name starts with [prefix], for tab completion: a bare prefix matches
     * `minecraft` paths and whole keys, `nexo:` the keys of that namespace. Sorted, `minecraft` first.
     */
    public fun suggest(prefix: String, limit: Int = DEFAULT_SUGGESTIONS): List<Key> {
        require(limit >= 0) { "limit is zero or more, not $limit" }
        val wanted = prefix.trim().lowercase(Locale.ROOT).replace(SEPARATORS, "_")
        return keys.asSequence()
            .filter { key ->
                key.asString().startsWith(wanted) || (key.namespace() == Key.MINECRAFT_NAMESPACE && key.value().startsWith(wanted))
            }
            .sortedWith(BY_NAMESPACE)
            .take(limit)
            .toList()
    }

    /**
     * Up to [limit] keys closest to [text], for a "did you mean": names that start with it, then names
     * that contain it, then names within a few typing mistakes. Empty when nothing is close.
     */
    public fun closest(text: String, limit: Int = DEFAULT_CLOSEST): List<Key> {
        val namespace = if (':' in text) text.substringBefore(':').trim().lowercase(Locale.ROOT) else Key.MINECRAFT_NAMESPACE
        val wanted = constant(text.substringAfter(':'))
        if (wanted.isEmpty()) return emptyList()
        val tolerance = maxOf(2, wanted.length / 3)
        return keys.asSequence()
            .filter { it.namespace() == namespace }
            .mapNotNull { key ->
                val name = constant(key.value())
                val rank = when {
                    wanted.length >= MIN_PREFIX && name.startsWith(wanted) -> 0
                    wanted.length >= MIN_PREFIX && wanted in name -> 1
                    else -> distance(wanted, name).takeIf { it <= tolerance }?.let { it + 1 } ?: return@mapNotNull null
                }
                Triple(rank, name.length, key)
            }
            .sortedWith(compareBy({ it.first }, { it.second }, { it.third.asString() }))
            .take(limit)
            .map { it.third }
            .toList()
    }

    // A key renamed on another supported version, when exactly one of its forms is here.
    private fun renamed(key: Key): SculkResult<Key>? {
        val found = RegistryAliases.candidates(registry, key).filter { it in keys }
        return when {
            found.size == 1 -> SculkResult.success(found.single())
            found.size > 1 -> UnknownEntry(registry, key.asString(), found, "${key.asString()} was split; name the entry you mean.")
            else -> null
        }
    }

    override fun toString(): String = "RegistryNames(${registry.asString()}, ${keys.size} keys)"

    @SculkExperimental
    public companion object {
        /** How many keys [suggest] returns unless told otherwise. */
        public const val DEFAULT_SUGGESTIONS: Int = 20

        /** How many keys [closest] returns unless told otherwise. */
        public const val DEFAULT_CLOSEST: Int = 5

        private const val MIN_PREFIX = 3
        private val SEPARATORS = Regex("[\\s-]+")
        private val NOT_CONSTANT = Regex("[^A-Z0-9]+")
        private val BY_NAMESPACE = compareBy<Key>({ it.namespace() != Key.MINECRAFT_NAMESPACE }, { it.asString() })

        /** Names for the entries [keys] of the registry [registry], such as `minecraft:enchantment`. */
        public fun of(registry: Key, keys: Collection<Key>): RegistryNames = RegistryNames(registry, keys)

        /**
         * [name] as a Bukkit constant: upper case, every run of other characters one underscore,
         * so `entity.experience_orb.pickup` and `Experience Orb` read as Bukkit writes them.
         */
        public fun constant(name: String): String = name.uppercase(Locale.ROOT).replace(NOT_CONSTANT, "_").trim('_')

        /**
         * Up to [limit] of [candidates] closest to [text], for a "did you mean" over names that are not
         * registry entries, such as the keys of a configuration section: the same rules as [closest]
         * on the names' constant forms. Empty when nothing is close.
         */
        public fun closest(text: String, candidates: Collection<String>, limit: Int = DEFAULT_CLOSEST): List<String> {
            val wanted = constant(text)
            if (wanted.isEmpty()) return emptyList()
            val tolerance = maxOf(2, wanted.length / 3)
            return candidates.mapNotNull { candidate ->
                val name = constant(candidate)
                val rank = when {
                    wanted.length >= MIN_PREFIX && name.startsWith(wanted) -> 0
                    wanted.length >= MIN_PREFIX && wanted in name -> 1
                    else -> distance(wanted, name).takeIf { it <= tolerance }?.let { it + 1 } ?: return@mapNotNull null
                }
                Triple(rank, name.length, candidate)
            }.sortedWith(compareBy({ it.first }, { it.second }, { it.third })).take(limit).map { it.third }
        }

        // Optimal string alignment distance: a swapped pair of letters is one mistake, as people make it.
        internal fun distance(a: String, b: String): Int {
            if (a == b) return 0
            val rows = Array(a.length + 1) { IntArray(b.length + 1) }
            for (i in 0..a.length) rows[i][0] = i
            for (j in 0..b.length) rows[0][j] = j
            for (i in 1..a.length) {
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    var best = minOf(rows[i - 1][j] + 1, rows[i][j - 1] + 1, rows[i - 1][j - 1] + cost)
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) best = minOf(best, rows[i - 2][j - 2] + 1)
                    rows[i][j] = best
                }
            }
            return rows[a.length][b.length]
        }
    }
}

/**
 * No entry of [registry] has the name [received]. [suggestions] are the closest names, or every
 * entry an ambiguous name matched; the [hint] shows them as a "did you mean" an operator can act on.
 */
@SculkExperimental
public class UnknownEntry(
    public val registry: Key,
    public val received: String,
    suggestions: List<Key>,
    /** Why the name is not there, such as a removal, shown before the suggestions. */
    public val reason: String? = null,
) : SculkFailure() {
    public val suggestions: List<Key> = suggestions.toList()

    override val message: String get() = "${registry.asString()}: nothing is named '$received'."

    override val hint: String?
        get() {
            val names = suggestions.map { if (it.namespace() == Key.MINECRAFT_NAMESPACE) it.value() else it.asString() }
            val didYouMean = when (names.size) {
                0 -> null
                1 -> "Did you mean ${names.single()}?"
                else -> "Did you mean ${names.dropLast(1).joinToString()} or ${names.last()}?"
            }
            return listOfNotNull(reason, didYouMean).joinToString(" ").ifEmpty { null }
        }
}
