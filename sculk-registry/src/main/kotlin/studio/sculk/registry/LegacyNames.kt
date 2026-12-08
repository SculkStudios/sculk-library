package studio.sculk.registry

import net.kyori.adventure.key.Key

/**
 * Old Bukkit constant names to the keys they stand for today, `legacy-names.txt` beside this class.
 * The boot suite generates the table from the field renames each supported Paper server applies to
 * old plugins and fails when the committed copy differs or a target is missing from an anchor.
 */
internal object LegacyNames {
    private val table: Map<Key, Map<String, Key>> by lazy {
        val text = checkNotNull(LegacyNames::class.java.getResourceAsStream("legacy-names.txt")) {
            "legacy-names.txt is missing from the jar"
        }
            .bufferedReader().use { it.readText() }
        parse(text)
    }

    /** The key the constant [name] of [registry] stood for, or null when it is not an old name. */
    fun lookup(registry: Key, name: String): Key? = table[registry]?.get(name)

    /**
     * Parses `<registry> <OLD_NAME> -> <key>` lines; `#` starts a comment and keys without a namespace
     * are `minecraft:`. Throws [IllegalArgumentException] naming the line.
     */
    fun parse(text: String): Map<Key, Map<String, Key>> {
        val result = linkedMapOf<Key, MutableMap<String, Key>>()
        text.lineSequence().forEachIndexed { index, raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val parts = line.split(Regex("\\s+"))
            require(parts.size == 4 && parts[2] == "->") {
                "legacy-names.txt line ${index + 1}: expected '<registry> <OLD_NAME> -> <key>', found '$raw'"
            }
            result.getOrPut(key(parts[0])) { linkedMapOf() }[parts[1]] = key(parts[3])
        }
        return result
    }

    private fun key(text: String): Key = Key.key(if (':' in text) text else "minecraft:$text")
}
