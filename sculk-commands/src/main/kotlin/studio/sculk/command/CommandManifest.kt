package studio.sculk.command

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/**
 * The commands a platform registry holds, for tools that read them: [CommandManifest] and the
 * runtime Doctor's command audit. Paper's and Velocity's registries are also registered as this
 * service, so `runtime.services.find<CommandRegistry>()` finds them without the platform module.
 */
@SculkStable
public interface CommandRegistry {
    /** The registered commands, in registration order. */
    public val commands: List<CommandSpec>
}

/**
 * Every form of [commands] as data, whoever may use it: usage, description, the senders it runs for,
 * the permissions on its path and its arguments. For a docs site, a wiki page or a review of what a
 * plugin exposes; write [json] to `commands.json` or [markdown] to a page.
 */
@SculkStable
public class CommandManifest(commands: List<CommandSpec>) {
    public val commands: List<CommandSpec> = commands.toList()

    /** The forms of [spec], in declaration order, each with the permissions on its path. */
    @OptIn(SculkExperimental::class)
    public fun forms(spec: CommandSpec): List<ManifestForm> = spec.walk { true }.map { (path, entry) ->
        ManifestForm(entry, path.flatMap { node -> node.requirement.checks.map { it.node } }.distinct())
    }

    /** The manifest as a JSON document: `{"commands": [{"name", "aliases", "description", "forms": [...]}]}`. */
    public fun json(): String = buildString {
        append("{\n  \"commands\": [")
        commands.forEachIndexed { index, spec ->
            append(if (index == 0) "\n" else ",\n")
            append("    {\"name\": ").append(quote(spec.name))
            append(", \"aliases\": ").append(spec.aliases.joinToString(", ", "[", "]", transform = ::quote))
            append(", \"description\": ").append(spec.description?.let(::quote) ?: "null")
            append(", \"forms\": [")
            forms(spec).forEachIndexed { formIndex, form ->
                append(if (formIndex == 0) "\n" else ",\n")
                val entry = form.entry
                append("      {\"usage\": ").append(quote(entry.usage))
                append(", \"description\": ").append(entry.description?.let(::quote) ?: "null")
                append(", \"senders\": ").append(entry.accepts.joinToString(", ", "[", "]") { quote(it.name.lowercase()) })
                append(", \"permissions\": ").append(form.permissions.joinToString(", ", "[", "]", transform = ::quote))
                append(", \"arguments\": ").append(
                    entry.arguments.joinToString(", ", "[", "]") { argument ->
                        "{\"name\": ${quote(argument.name)}, \"expects\": ${quote(argument.expected)}, " +
                            "\"optional\": ${argument.isOptional}, \"description\": ${argument.description?.let(::quote) ?: "null"}}"
                    },
                )
                append('}')
            }
            append("\n    ]}")
        }
        append("\n  ]\n}\n")
    }

    /** The manifest as Markdown: a section per command and a table of its forms. Descriptions keep their MiniMessage tags. */
    public fun markdown(): String = buildString {
        commands.forEach { spec ->
            append("## /").append(spec.name).append("\n\n")
            if (spec.aliases.isNotEmpty()) append("Aliases: ").append(spec.aliases.joinToString { "`/$it`" }).append("\n\n")
            spec.description?.let { append(it).append("\n\n") }
            append("| Usage | Description | Permission |\n| --- | --- | --- |\n")
            forms(spec).forEach { form ->
                append("| `").append(form.entry.usage).append("` | ")
                append(form.entry.description.orEmpty().replace("|", "\\|")).append(" | ")
                append(form.permissions.joinToString(", ") { "`$it`" }.ifEmpty { "none" }).append(" |\n")
            }
            append('\n')
        }
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { character ->
            when {
                character == '"' -> append("\\\"")
                character == '\\' -> append("\\\\")
                character == '\n' -> append("\\n")
                character < ' ' -> append("\\u%04x".format(character.code))
                else -> append(character)
            }
        }
        append('"')
    }
}

/** One form in a [CommandManifest]: its help [entry] and every permission on its path, outermost first. */
@SculkStable
public class ManifestForm internal constructor(public val entry: HelpEntry, permissions: List<String>) {
    public val permissions: List<String> = permissions.toList()

    override fun toString(): String = "ManifestForm(${entry.usage})"
}
