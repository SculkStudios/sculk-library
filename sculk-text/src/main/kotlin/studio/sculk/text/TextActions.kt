@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID

/**
 * What clicking a piece of text does, built only by [TextActions] or a [ClickCallbacks], so every
 * value in it has been checked. The same object works on Adventure 4 (Paper 1.21.x) and 5 (26.2+):
 * Sculk builds the click through factories both lines share and never switches over the action type.
 */
@SculkExperimental
public class TextAction private constructor(
    /** What the client does when the text is clicked. */
    public val kind: Kind,
    /**
     * The checked URL, command or text; for [Kind.CALLBACK], the callback's id. For a [TextActions.link]
     * whose URL was refused, that URL as given, and the text has no click.
     */
    public val value: String,
    // Null for a refused link: the text it encloses shows without a click.
    internal val event: ClickEvent?,
) {
    /** A tag that puts this click on the text it encloses, or only encloses it for a refused link. */
    internal fun tag(): Tag = if (event == null) Tag.styling() else Tag.styling(event)

    /** The click kinds Sculk builds. Insertion, `change_page` and dialog clicks are not offered here. */
    @SculkExperimental
    public enum class Kind { OPEN_URL, RUN_COMMAND, SUGGEST_COMMAND, COPY_TO_CLIPBOARD, CALLBACK }

    override fun toString(): String = "TextAction($kind, $value)"

    @SculkExperimental
    public companion object {
        /**
         * A click that a [ClickCallbacks] implementation routes back to its callback [id]. [event] is
         * the platform's click, passed as `Any` because Adventure 5 made the type generic.
         */
        @SculkInternal
        public fun callback(id: String, event: Any): TextAction = TextAction(Kind.CALLBACK, id, event as ClickEvent)

        internal fun of(kind: Kind, value: String, event: ClickEvent?): TextAction = TextAction(kind, value, event)
    }
}

/**
 * What hovering over a piece of text shows. Built here rather than through `<hover>` so a value can
 * be shown without ever being parsed.
 */
@SculkExperimental
public class TextHover private constructor(internal val event: HoverEvent<*>) {
    @SculkExperimental
    public companion object {
        /** Shows [text], already built; render a template with [Text.render] first. */
        public fun text(text: Component): TextHover = TextHover(HoverEvent.showText(text))

        /** Shows the tooltip of [count] of item [item], by registry key, without components. */
        public fun item(item: Key, count: Int = 1): TextHover {
            require(count in 1..MAX_STACK) { "Hover item count $count must be 1 to $MAX_STACK." }
            return TextHover(HoverEvent.showItem(item, count))
        }

        /** Shows the entity [id] of type [type], with [name] as its name when given. */
        public fun entity(type: Key, id: UUID, name: Component? = null): TextHover = TextHover(HoverEvent.showEntity(type, id, name))

        private const val MAX_STACK = 99
    }
}

/**
 * Checked click actions. Every value is validated before it reaches the client, because a click
 * carries text the server never sees again: a URL must be `http` or `https` with a host, and no
 * value may hold a line break, another control character, the `§` formatting sign or a lone
 * surrogate. Invalid input is a [SculkFailure.InvalidInput], never an exception, so values from
 * players and configuration can be passed straight in.
 *
 * `run_command` sends the command as the player who clicks, so build it from code and use
 * [run] with separate arguments: each argument must be one token, which keeps a value from adding
 * arguments of its own. Since Minecraft 1.19.1 a click cannot run a command with signed arguments
 * (`/msg`, `/say`); the client asks for confirmation or refuses.
 */
@SculkExperimental
public object TextActions {
    /** Longest command a click may run or suggest; the chat box holds 256 characters. */
    public const val MAX_COMMAND_LENGTH: Int = 256

    /** Longest URL a click may open. */
    public const val MAX_URL_LENGTH: Int = 2048

    /** Longest text a click may copy. */
    public const val MAX_COPY_LENGTH: Int = 4096

    /** Opens [url] after the client's confirmation screen. Only `http` and `https` with a host are accepted. */
    public fun openUrl(url: String): SculkResult<TextAction> {
        plain("url", url, MAX_URL_LENGTH)?.let { return it }
        if (url.any { it.isWhitespace() }) return invalid("url", "a URL without spaces", url)
        val parsed = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return invalid("url", "an http or https URL", url)
        }
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return invalid("url", "an http or https URL", url)
        if (parsed.host.isNullOrEmpty()) return invalid("url", "a URL with a host", url)
        return SculkResult.success(TextAction.of(TextAction.Kind.OPEN_URL, url, ClickEvent.openUrl(url)))
    }

    /**
     * Opens [url] as [openUrl] does, for a link from a config file or a translation: when [url] is not one
     * [openUrl] accepts, the text it encloses still shows and only the click is left out, so a mistyped link
     * never costs a message. Nothing to unwrap: `render("Vote <site>here</site>", "site" to TextActions.link(url))`.
     * Check the URL with [openUrl] where a bad one should be reported.
     */
    public fun link(url: String): TextAction = when (val checked = openUrl(url)) {
        is SculkResult.Success -> checked.value
        is SculkFailure -> TextAction.of(TextAction.Kind.OPEN_URL, url, null)
    }

    /** Copies [value] to the clicking player's clipboard. */
    public fun copy(value: String): SculkResult<TextAction> {
        plain("clipboard text", value, MAX_COPY_LENGTH)?.let { return it }
        return SculkResult.success(TextAction.of(TextAction.Kind.COPY_TO_CLIPBOARD, value, ClickEvent.copyToClipboard(value)))
    }

    /** Puts [command] into the clicking player's chat box without sending it. Need not start with `/`. */
    public fun suggest(command: String): SculkResult<TextAction> {
        plain("suggested command", command, MAX_COMMAND_LENGTH)?.let { return it }
        return SculkResult.success(TextAction.of(TextAction.Kind.SUGGEST_COMMAND, command, ClickEvent.suggestCommand(command)))
    }

    /**
     * Runs [command], written in code with its leading `/`, followed by [arguments], as the player who
     * clicks: `run("/warp", warpName)`. Each argument must be one token: no spaces, and not empty.
     */
    public fun run(command: String, vararg arguments: String): SculkResult<TextAction> {
        if (!command.startsWith("/") || command.length < 2) return invalid("command", "a command starting with '/'", command)
        arguments.forEachIndexed { index, argument ->
            if (argument.isEmpty() || argument.any { it.isWhitespace() }) {
                return invalid("command argument ${index + 1}", "one word with no spaces", argument)
            }
        }
        val full = if (arguments.isEmpty()) command else command + " " + arguments.joinToString(" ")
        plain("command", full, MAX_COMMAND_LENGTH)?.let { return it }
        return SculkResult.success(TextAction.of(TextAction.Kind.RUN_COMMAND, full, ClickEvent.runCommand(full)))
    }

    /**
     * [actions] as `<action:name>` tags for a template, so configuration can place a click that code
     * built: `render("<action:buy>[Buy]</action>", resolver)`. Names follow the placeholder naming
     * rule; anything else throws [IllegalArgumentException].
     */
    public fun tags(actions: Map<String, TextAction>): TagResolver {
        actions.keys.forEach { TagNames.requireValid(it, "Action") }
        val copy = actions.toMap()
        return TagResolver.resolver(ACTION_TAG) { arguments, context ->
            val name = arguments.popOr("<action> needs a name, as <action:name>").value()
            val action = copy[name] ?: throw context.newException("No action named '$name'.")
            action.tag()
        }
    }

    // A value that reaches the client verbatim: bounded, and free of anything that formats or breaks a line.
    private fun plain(what: String, value: String, max: Int): SculkResult<TextAction>? {
        if (value.isEmpty()) return invalid(what, "text", "nothing")
        if (value.length > max) return invalid(what, "at most $max characters", "${value.length}")
        var index = 0
        while (index < value.length) {
            val char = value[index]
            when {
                char.isISOControl() -> return invalid(what, "text without control characters or line breaks", "U+%04X".format(char.code))

                char == SECTION_SIGN -> return invalid(what, "text without the § formatting sign", "§")

                char.isHighSurrogate() -> {
                    val paired = index + 1 < value.length && value[index + 1].isLowSurrogate()
                    if (!paired) return invalid(what, "valid UTF-16", "a lone surrogate")
                    index++
                }

                char.isLowSurrogate() -> return invalid(what, "valid UTF-16", "a lone surrogate")
            }
            index++
        }
        return null
    }

    private fun invalid(what: String, expected: String, received: String): SculkResult<TextAction> =
        SculkFailure.InvalidInput("Click $what", expected, received.take(MAX_SHOWN))

    private const val SECTION_SIGN = '§'
    private const val ACTION_TAG = "action"
    private const val MAX_SHOWN = 64
}

/** This component with [action] as its click; unchanged for a [TextActions.link] whose URL was refused. */
@SculkExperimental
public fun Component.onClick(action: TextAction): Component = action.event?.let(::clickEvent) ?: this

/** This component with [hover] as its hover. */
@SculkExperimental
public fun Component.onHover(hover: TextHover): Component = hoverEvent(hover.event)
