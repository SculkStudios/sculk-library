package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal

/**
 * Checks and writes `plugin.yml`, `paper-plugin.yml` and `velocity-plugin.json`. Values are always written as
 * quoted scalars, so a name or description can never change the file's structure.
 */
@SculkInternal
public object PluginMetadataFiles {
    private val BUKKIT_NAME = Regex("^[A-Za-z0-9 _.-]+$")
    private val VELOCITY_ID = Regex("^[a-z][a-z0-9-_]{0,63}$")
    private val CLASS_NAME = Regex("""^([\p{L}_$][\p{L}\p{N}_$]*\.)*[\p{L}_$][\p{L}\p{N}_$]*$""")
    private val COORDINATES = Regex("^[^:\\s]+:[^:\\s]+:[^:\\s]+(:[^:\\s]+)?$")

    /** A Velocity plugin id derived from a display name: lower case, other characters replaced by `-`. */
    public fun velocityId(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9-_]"), "-").trimStart('-', '_', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9').take(64)

    /** Why [metadata] cannot be written for its flavour. Empty when it can. */
    public fun problems(metadata: PluginMetadata): List<String> = buildList {
        val flavour = metadata.flavour
        if (!CLASS_NAME.matches(metadata.main)) add("The main class '${metadata.main}' is not a Java class name.")
        if (metadata.version.isBlank()) add("The plugin version is empty.")
        metadata.libraries.filterNot(COORDINATES::matches).forEach { add("The library '$it' is not group:artifact:version.") }
        when (flavour) {
            PluginFlavour.BUKKIT, PluginFlavour.PAPER -> {
                if (!BUKKIT_NAME.matches(
                        metadata.name,
                    )
                ) {
                    add("The plugin name '${metadata.name}' may use only letters, digits, spaces, '_', '.' and '-'.")
                }
                val api = metadata.apiVersion
                when {
                    api == null -> add(
                        "${flavour.metadataFile} needs an api-version; without one Paper loads the plugin as a legacy plugin.",
                    )

                    !MinecraftVersions.isApiVersion(api) -> add("The api-version '$api' is not a Minecraft version such as 1.21.4 or 26.3.")
                }
                listOfNotNull(metadata.bootstrapper, metadata.loader).filterNot(CLASS_NAME::matches)
                    .forEach { add("'$it' is not a Java class name.") }
            }

            PluginFlavour.VELOCITY -> {
                val id = metadata.id ?: velocityId(metadata.name)
                if (!VELOCITY_ID.matches(id)) add("The Velocity plugin id '$id' must match ${VELOCITY_ID.pattern}.")
                if (metadata.libraries.isNotEmpty()) add("Velocity has no library loader; shade the libraries instead.")
                if (metadata.bootstrapper != null ||
                    metadata.loader != null
                ) {
                    add("A bootstrapper and a loader exist only for Paper plugins.")
                }
            }
        }
        if (flavour == PluginFlavour.BUKKIT && (metadata.bootstrapper != null)) add("A bootstrapper needs the PAPER flavour.")
        metadata.dependencies.forEach { dependency -> addAll(dependencyProblems(flavour, dependency)) }
    }

    private fun dependencyProblems(flavour: PluginFlavour, dependency: PluginDependency): List<String> = buildList {
        val name = dependency.name
        if (dependency.bootstrap && flavour != PluginFlavour.PAPER) add("$name: bootstrap dependencies exist only for Paper plugins.")
        when (flavour) {
            PluginFlavour.BUKKIT -> if (dependency.required && dependency.load == LoadOrder.AFTER) {
                add("$name: plugin.yml cannot require a plugin that loads after this one; use the PAPER flavour or make it optional.")
            }

            PluginFlavour.VELOCITY -> {
                if (dependency.load == LoadOrder.AFTER) add("$name: Velocity always loads dependencies first.")
                if (!VELOCITY_ID.matches(name)) add("$name: a Velocity dependency is a plugin id matching ${VELOCITY_ID.pattern}.")
            }

            PluginFlavour.PAPER -> Unit
        }
    }

    /** The file's text. Call only when [problems] is empty. */
    public fun write(metadata: PluginMetadata): String {
        val problems = problems(metadata)
        require(problems.isEmpty()) { problems.joinToString("\n") }
        return when (metadata.flavour) {
            PluginFlavour.BUKKIT -> bukkit(metadata)
            PluginFlavour.PAPER -> paper(metadata)
            PluginFlavour.VELOCITY -> velocity(metadata)
        }
    }

    private fun YamlWriter.common(metadata: PluginMetadata) {
        scalar("name", metadata.name)
        scalar("version", metadata.version)
        scalar("main", metadata.main)
        scalar("api-version", metadata.apiVersion)
        scalar("description", metadata.description)
        list("authors", metadata.authors)
        scalar("website", metadata.website)
        if (metadata.foliaSupported) flag("folia-supported", true)
    }

    private fun bukkit(metadata: PluginMetadata): String = YamlWriter().apply {
        common(metadata)
        val dependencies = metadata.dependencies
        list("depend", dependencies.filter { it.required && it.load != LoadOrder.AFTER }.map { it.name })
        list("softdepend", dependencies.filter { !it.required && it.load != LoadOrder.AFTER }.map { it.name })
        list("loadbefore", dependencies.filter { it.load == LoadOrder.AFTER }.map { it.name })
        list("libraries", metadata.libraries)
    }.toString()

    private fun paper(metadata: PluginMetadata): String = YamlWriter().apply {
        common(metadata)
        scalar("bootstrapper", metadata.bootstrapper)
        scalar("loader", metadata.loader)
        val (bootstrap, server) = metadata.dependencies.partition { it.bootstrap }
        if (metadata.dependencies.isNotEmpty()) {
            line(0, "dependencies:")
            listOf("bootstrap" to bootstrap, "server" to server).filter { it.second.isNotEmpty() }.forEach { (phase, entries) ->
                line(1, "$phase:")
                entries.forEach { dependency ->
                    line(2, "${YamlWriter.quote(dependency.name)}:")
                    line(3, "load: ${dependency.load.name}")
                    line(3, "required: ${dependency.required}")
                    line(3, "join-classpath: ${dependency.joinClasspath}")
                }
            }
        }
    }.toString()

    private fun velocity(metadata: PluginMetadata): String = buildString {
        val fields = linkedMapOf<String, String>()
        fields["id"] = JsonText.string(metadata.id ?: velocityId(metadata.name))
        fields["name"] = JsonText.string(metadata.name)
        fields["version"] = JsonText.string(metadata.version)
        metadata.description?.let { fields["description"] = JsonText.string(it) }
        metadata.website?.let { fields["url"] = JsonText.string(it) }
        if (metadata.authors.isNotEmpty()) fields["authors"] = metadata.authors.joinToString(", ", "[", "]", transform = JsonText::string)
        if (metadata.dependencies.isNotEmpty()) {
            fields["dependencies"] = metadata.dependencies.joinToString(", ", "[", "]") { dependency ->
                "{\"id\": ${JsonText.string(dependency.name)}, \"optional\": ${!dependency.required}}"
            }
        }
        fields["main"] = JsonText.string(metadata.main)
        append(fields.entries.joinToString(",\n", "{\n", "\n}\n") { (key, value) -> "  \"$key\": $value" })
    }
}

/** Writes the YAML subset the metadata files need: quoted scalars, booleans, block lists and nested maps. */
private class YamlWriter {
    private val text = StringBuilder()

    fun line(depth: Int, content: String) {
        text.append("  ".repeat(depth)).append(content).append('\n')
    }

    fun scalar(key: String, value: String?) {
        if (value != null) line(0, "$key: ${quote(value)}")
    }

    fun flag(key: String, value: Boolean) = line(0, "$key: $value")

    fun list(key: String, values: List<String>) {
        if (values.isEmpty()) return
        line(0, "$key:")
        values.forEach { line(1, "- ${quote(it)}") }
    }

    override fun toString(): String = text.toString()

    companion object {
        // A double-quoted YAML scalar accepts JSON string escapes, so one escaper serves both formats.
        fun quote(value: String): String = JsonText.string(value)
    }
}

/** JSON string literals, which are also valid double-quoted YAML scalars. */
internal object JsonText {
    fun string(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when {
                char == '"' -> append("\\\"")

                char == '\\' -> append("\\\\")

                char == '\n' -> append("\\n")

                char == '\r' -> append("\\r")

                char == '\t' -> append("\\t")

                // YAML forbids unescaped C0 and C1 controls; the line separators break JavaScript readers.
                char < ' ' || char in '\u007f'..'\u009f' || char == ' ' || char == ' ' -> append("\\u%04x".format(char.code))

                else -> append(char)
            }
        }
        append('"')
    }
}
