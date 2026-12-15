package studio.sculk.docs

import studio.sculk.annotation.SculkExperimental

/**
 * When a documented key, node or command appeared, was replaced or went away, each a version such
 * as `2.0.0`. [deprecated] names what replaces it. Every part is optional.
 */
@SculkExperimental
public class DocsHistory(public val since: String? = null, public val deprecated: String? = null, public val removed: String? = null) {
    override fun equals(other: Any?): Boolean =
        other is DocsHistory && other.since == since && other.deprecated == deprecated && other.removed == removed

    override fun hashCode(): Int = listOf(since, deprecated, removed).hashCode()

    override fun toString(): String = "DocsHistory(since=$since, deprecated=$deprecated, removed=$removed)"

    @SculkExperimental
    public companion object {
        /** No history: nothing is written. */
        public val NONE: DocsHistory = DocsHistory()
    }
}

/**
 * What a plugin exposes to server owners, as data a docs site renders its reference tables from:
 * config keys, permissions, commands and placeholders. Build it with [build], adding each part with
 * the builder's own methods or the extensions `sculk-config`, `sculk-permissions` and `sculk-commands`
 * add to [Builder], then write it with [json]. Built by the `sculkDocsManifest` Gradle task from a
 * function the plugin declares, or in a test. Immutable.
 */
@SculkExperimental
public class DocsManifest private constructor(
    config: List<ConfigKey>,
    permissions: List<PermissionNode>,
    commands: List<CommandForm>,
    placeholders: List<Placeholder>,
) {
    public val config: List<ConfigKey> = config.toList()
    public val permissions: List<PermissionNode> = permissions.toList()
    public val commands: List<CommandForm> = commands.toList()
    public val placeholders: List<Placeholder> = placeholders.toList()

    /**
     * One setting of a config [file], at its dotted [key] (`vote-party.required-votes`; a list's entries
     * as `rewards[].weight`, a map's as `menus.*.title`). [type] is `string`, `int`, `decimal`,
     * `boolean`, `choice`, `secret`, `list`, `map` or `section`; [default] is the typed value the file
     * is written with: a string, a number, a boolean, a list or map of those, or null, always null for
     * a secret and for keys inside entries.
     */
    @SculkExperimental
    public class ConfigKey(
        public val file: String,
        public val key: String,
        public val type: String,
        public val default: Any?,
        public val description: String?,
        public val history: DocsHistory = DocsHistory.NONE,
    ) {
        override fun toString(): String = "ConfigKey($file: $key, $type)"
    }

    /**
     * A permission [node], who holds it by default as `plugin.yml` writes it ([default]: `true`,
     * `false`, `op` or `not op`), and the nodes its holders also get.
     */
    @SculkExperimental
    public class PermissionNode(
        public val node: String,
        public val default: String,
        public val description: String?,
        children: List<String> = emptyList(),
        public val history: DocsHistory = DocsHistory.NONE,
    ) {
        public val children: List<String> = children.toList()

        override fun toString(): String = "PermissionNode($node, $default)"
    }

    /**
     * One runnable form of the command [name]: its [usage] line, the permission that decides whether a
     * sender may use it, whether the [console] may run it, and what it does.
     */
    @SculkExperimental
    public class CommandForm(
        public val name: String,
        aliases: List<String>,
        public val usage: String,
        public val permission: String?,
        public val console: Boolean,
        public val description: String?,
        public val history: DocsHistory = DocsHistory.NONE,
    ) {
        public val aliases: List<String> = aliases.toList()

        override fun toString(): String = "CommandForm($usage)"
    }

    /** A placeholder as a server owner writes it ([key]), a value it may show ([example]) and what it holds. */
    @SculkExperimental
    public class Placeholder(
        public val key: String,
        public val example: String,
        public val type: String,
        public val description: String?,
        public val history: DocsHistory = DocsHistory.NONE,
    ) {
        override fun toString(): String = "Placeholder($key)"
    }

    /**
     * The manifest as the JSON document a docs site reads: [plugin], [version] and the [source]
     * revision it was built from, then `config`, `permissions`, `commands` and `placeholders` in the
     * order they were added. `since`, `deprecated` and `removed` appear only when set.
     */
    public fun json(plugin: String, version: String, source: String?): String = buildString {
        append("{\n")
        append("  \"plugin\": ").append(Json.of(plugin)).append(",\n")
        append("  \"version\": ").append(Json.of(version)).append(",\n")
        append("  \"source\": ").append(Json.of(source)).append(",\n")
        section("config", config) { key ->
            listOf(
                "file" to key.file,
                "key" to key.key,
                "type" to key.type,
                "default" to key.default,
                "description" to key.description,
            ) + key.history.fields()
        }
        append(",\n")
        section("permissions", permissions) { node ->
            listOf("node" to node.node, "default" to node.default, "description" to node.description, "children" to node.children) +
                node.history.fields()
        }
        append(",\n")
        section("commands", commands) { form ->
            listOf(
                "name" to form.name,
                "aliases" to form.aliases,
                "usage" to form.usage,
                "permission" to form.permission,
                "console" to form.console,
                "description" to form.description,
            ) + form.history.fields()
        }
        append(",\n")
        section("placeholders", placeholders) { placeholder ->
            listOf(
                "key" to placeholder.key,
                "example" to placeholder.example,
                "type" to placeholder.type,
                "description" to placeholder.description,
            ) + placeholder.history.fields()
        }
        append("\n}\n")
    }

    private fun <T> StringBuilder.section(name: String, entries: List<T>, fields: (T) -> List<Pair<String, Any?>>) {
        append("  ").append(Json.of(name)).append(": [")
        entries.forEachIndexed { index, entry ->
            append(if (index == 0) "\n    " else ",\n    ")
            append(fields(entry).joinToString(", ", "{ ", " }") { (key, value) -> "${Json.of(key)}: ${Json.of(value)}" })
        }
        append(if (entries.isEmpty()) "]" else "\n  ]")
    }

    private fun DocsHistory.fields(): List<Pair<String, Any?>> =
        listOfNotNull(since?.let { "since" to it }, deprecated?.let { "deprecated" to it }, removed?.let { "removed" to it })

    override fun toString(): String =
        "DocsManifest(${config.size} config keys, ${permissions.size} permissions, ${commands.size} command forms, " +
            "${placeholders.size} placeholders)"

    /** Collects a [DocsManifest]; parts appear in the order they are added. Not thread-safe. */
    @SculkExperimental
    public class Builder internal constructor() {
        private val config = mutableListOf<ConfigKey>()
        private val permissions = mutableListOf<PermissionNode>()
        private val commands = mutableListOf<CommandForm>()
        private val placeholders = mutableListOf<Placeholder>()

        /** Adds config keys; one file and key twice is a wiring bug and throws. */
        public fun config(keys: Collection<ConfigKey>) {
            keys.forEach { key ->
                require(config.none { it.file == key.file && it.key == key.key }) { "${key.file}: ${key.key} is documented twice." }
                config += key
            }
        }

        /** Adds permission nodes; one node twice is a wiring bug and throws. */
        public fun permissions(nodes: Collection<PermissionNode>) {
            nodes.forEach { node ->
                require(permissions.none { it.node == node.node }) { "The permission ${node.node} is documented twice." }
                permissions += node
            }
        }

        /** Adds command forms; one usage twice is a wiring bug and throws. */
        public fun commands(forms: Collection<CommandForm>) {
            forms.forEach { form ->
                require(commands.none { it.usage == form.usage }) { "The command form ${form.usage} is documented twice." }
                commands += form
            }
        }

        /** Adds a placeholder; one key twice is a wiring bug and throws. */
        public fun placeholder(key: String, example: String, type: String, description: String?, history: DocsHistory = DocsHistory.NONE) {
            require(placeholders.none { it.key == key }) { "The placeholder $key is documented twice." }
            placeholders += Placeholder(key, example, type, description, history)
        }

        internal fun build(): DocsManifest = DocsManifest(config, permissions, commands, placeholders)
    }

    @SculkExperimental
    public companion object {
        /** A manifest of what [block] adds. */
        public fun build(block: Builder.() -> Unit): DocsManifest = Builder().apply(block).build()
    }
}

/** The JSON text of the values a manifest holds. */
private object Json {
    fun of(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Boolean -> value.toString()
        is Double -> if (value.isFinite()) value.toString() else quote(value.toString())
        is Float -> of(value.toDouble())
        is Number -> value.toString()
        is Map<*, *> -> value.entries.joinToString(", ", "{", "}") { (key, item) -> "${quote(key.toString())}: ${of(item)}" }
        is Iterable<*> -> value.joinToString(", ", "[", "]") { of(it) }
        else -> quote(value.toString())
    }

    private fun quote(text: String): String = buildString {
        append('"')
        text.forEach { character ->
            when {
                character == '"' -> append("\\\"")
                character == '\\' -> append("\\\\")
                character == '\n' -> append("\\n")
                character == '\r' -> append("\\r")
                character == '\t' -> append("\\t")
                character < ' ' -> append("\\u%04x".format(character.code))
                else -> append(character)
            }
        }
        append('"')
    }
}
