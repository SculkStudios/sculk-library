package studio.sculk.command

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import studio.sculk.annotation.SculkStable
import studio.sculk.text.Text

/** One form of a command in help, as [CommandSpec.help] lists it for one sender. */
@SculkStable
public class HelpEntry internal constructor(
    /** `/pay <player> <amount>`, with optional arguments in brackets and flags as `[--name]`. */
    public val usage: String,
    /** A MiniMessage template saying what the form does, or null when nothing on it is described. */
    public val description: String?,
    arguments: List<HelpArgument>,
    accepts: Set<SenderKind>,
) {
    /** The arguments and flags on the form, in order. */
    public val arguments: List<HelpArgument> = arguments.toList()

    /** The kinds of sender the form runs for. */
    public val accepts: Set<SenderKind> = accepts.toSet()

    /** What a click puts in the chat box: the words up to the first argument, followed by a space when one follows. */
    public val suggestion: String
        get() {
            val first = usage.indexOfAny(charArrayOf('<', '['))
            return if (first < 0) usage else usage.substring(0, first)
        }

    override fun toString(): String = "HelpEntry($usage)"

    internal companion object {
        fun of(spec: CommandSpec, path: List<CommandNode>, executor: CommandExecutor): HelpEntry {
            val words = path.joinToString(" ") { node ->
                when {
                    node is CommandNode.Literal -> node.name

                    node is CommandNode.Argument<*> && node.type is FlagsArgument -> node.type.flags.joinToString(" ") { flag ->
                        "[--${flag.name}" + (flag.type?.let { " <value>" }.orEmpty()) + "]"
                    }

                    node is CommandNode.Argument<*> && node.handle.isOptional -> "[${node.name}]"

                    else -> "<${node.name}>"
                }
            }
            val arguments = path.filterIsInstance<CommandNode.Argument<*>>().flatMap { node ->
                val type = node.type
                if (type is FlagsArgument) {
                    type.flags.map { flag -> HelpArgument("--${flag.name}", flag.description, flag.type?.expected ?: "nothing", true) }
                } else {
                    listOf(HelpArgument(node.name, node.description, type.expected, node.handle.isOptional))
                }
            }
            val description = path.lastOrNull { it is CommandNode.Literal && it.description != null }?.description ?: spec.description
            return HelpEntry("/$words", description, arguments, executor.accepts)
        }
    }
}

/** One argument or flag of a [HelpEntry]: its [description] template, or what it [expected] when undescribed. */
@SculkStable
public class HelpArgument internal constructor(
    public val name: String,
    public val description: String?,
    public val expected: String,
    public val isOptional: Boolean,
) {
    override fun toString(): String = "HelpArgument($name)"
}

/**
 * Renders help pages from [HelpEntry] lists with the [CommandMessages] help templates: each form
 * puts itself in the sender's chat box when clicked and shows its arguments on hover, and the
 * arrows under a page run [page]'s `pageCommand` with the next page number.
 */
@SculkStable
public object CommandHelp {
    public const val DEFAULT_PAGE_SIZE: Int = 8

    /**
     * The lines of page [page], counted from 1, of [entries] at [pageSize] a page under the header for
     * [title]; a page past the last, or no entries, gives the one-line message for it.
     */
    public fun page(
        entries: List<HelpEntry>,
        page: Int,
        pageSize: Int,
        title: String,
        pageCommand: String,
        text: Text,
        messages: CommandMessages,
    ): List<Component> {
        require(pageSize > 0) { "A help page holds at least one entry, but was $pageSize." }
        if (entries.isEmpty()) return listOf(text.render(messages.helpEmpty))
        val pages = (entries.size + pageSize - 1) / pageSize
        if (page !in 1..pages) return listOf(text.render(messages.helpNoPage, "pages" to pages))
        return buildList {
            add(text.render(messages.helpHeader, "command" to title, "page" to page, "pages" to pages))
            entries.drop((page - 1) * pageSize).take(pageSize).forEach { add(entry(it, text, messages)) }
            val arrows = listOfNotNull(
                if (page > 1) arrow(messages.helpPrevious, "$pageCommand ${page - 1}", text) else null,
                if (page < pages) arrow(messages.helpNext, "$pageCommand ${page + 1}", text) else null,
            )
            if (arrows.isNotEmpty()) add(Component.join(JoinConfiguration.separator(Component.text("  ")), arrows))
        }
    }

    /** One form as a help line: clicking it suggests [HelpEntry.suggestion]; hovering lists its arguments. */
    public fun entry(entry: HelpEntry, text: Text, messages: CommandMessages): Component {
        val description = entry.description?.let { text.render(messages.helpDescription, "description" to text.render(it)) }
        val hover = buildList {
            add(text.render(messages.helpClick, "usage" to entry.usage))
            entry.arguments.forEach { argument ->
                val about = argument.description?.let(text::render) ?: Component.text(argument.expected)
                add(text.render(messages.helpArgument, "argument" to argument.name, "description" to about))
            }
        }
        return text.render(messages.helpEntry, "usage" to entry.usage, "description" to description)
            .clickEvent(ClickEvent.suggestCommand(entry.suggestion))
            .hoverEvent(HoverEvent.showText(Component.join(JoinConfiguration.newlines(), hover)))
    }

    private fun arrow(template: String, command: String, text: Text): Component =
        text.render(template).clickEvent(ClickEvent.runCommand(command))
}
