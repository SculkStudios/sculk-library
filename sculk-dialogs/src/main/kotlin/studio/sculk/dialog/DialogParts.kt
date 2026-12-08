package studio.sculk.dialog

import net.kyori.adventure.key.Key
import org.bukkit.Material
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import java.net.URI
import java.net.URISyntaxException

/** What the client does with a dialog once a button that is not a link, copy or command button is pressed. */
@SculkExperimental
public enum class DialogAfterAction {
    /** Closes the dialog. */
    CLOSE,

    /** Leaves the dialog open; Sculk still answers its showing once, so a handler shows it again to take another press. */
    NONE,

    /** Replaces the dialog with a waiting screen until the server shows another dialog or closes it. */
    WAIT_FOR_RESPONSE,
}

/** How the client lays a dialog out, decided by what the spec holds. */
@SculkExperimental
public enum class DialogType {
    /** One button. */
    NOTICE,

    /** Two buttons; Escape presses the second. */
    CONFIRMATION,

    /** Three or more buttons, in [DialogSpec.columns] columns. */
    MULTI_ACTION,

    /** A button per entry, each opening that dialog, and an optional exit button. */
    DIALOG_LIST,

    /** The server's links, which the client opens in a browser after asking, and an optional exit button. */
    SERVER_LINKS,
}

/** One element of a dialog's body, shown above its inputs in order. */
@SculkExperimental
public sealed class DialogBody {
    /** A paragraph [template], wrapped at [width] pixels. */
    @SculkExperimental
    public class Paragraph(public val template: String, public val width: Int = DEFAULT_WIDTH) : DialogBody() {
        init {
            require(width in 1..MAX_WIDTH) { "a paragraph's width is 1 to $MAX_WIDTH, was $width" }
        }
    }

    /**
     * [item] drawn [width] by [height] pixels, with its count and durability bar where [showDecorations]
     * and its tooltip on hover where [showTooltip], and [description], a template, beside it.
     */
    @SculkExperimental
    public class Item(
        public val item: ItemSpec,
        public val description: String? = null,
        public val showDecorations: Boolean = true,
        public val showTooltip: Boolean = true,
        public val width: Int = DEFAULT_ITEM_SIZE,
        public val height: Int = DEFAULT_ITEM_SIZE,
    ) : DialogBody() {
        init {
            // An empty item body is refused by the codec, which fails the whole dialog (Paper #13555).
            require(item.type !in AIR) { "a dialog item body needs an item, not ${item.type}" }
            require(width in 1..MAX_ITEM_SIZE && height in 1..MAX_ITEM_SIZE) { "an item body is 1 to $MAX_ITEM_SIZE pixels each way" }
        }
    }

    @SculkExperimental
    public companion object {
        public const val DEFAULT_WIDTH: Int = 200
        public const val MAX_WIDTH: Int = 1024
        public const val DEFAULT_ITEM_SIZE: Int = 16
        public const val MAX_ITEM_SIZE: Int = 256

        // By identity: Material.isAir reads the server's registries, which a spec built in a test does not have.
        private val AIR = setOf(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR)
    }
}

/** A dialog a [DialogType.DIALOG_LIST] dialog opens: a spec shown inline, or a dialog registered by key. */
@SculkExperimental
public sealed class DialogEntry {
    /** [spec], sent with the list; its buttons answer through the list's showing. */
    @SculkExperimental
    public class Inline(public val spec: DialogSpec) : DialogEntry()

    /** The dialog registered as [key], by this plugin or the game. */
    @SculkExperimental
    public class Registered(public val key: Key) : DialogEntry()
}

/**
 * A web address a dialog button opens: `http` or `https` with a host and no user name or password,
 * which a link like `https://shop.example@evil.example` would use to disguise where it leads. The
 * client asks the player before opening it.
 */
@SculkExperimental
public class DialogUrl private constructor(public val uri: URI) {
    override fun equals(other: Any?): Boolean = other is DialogUrl && other.uri == uri

    override fun hashCode(): Int = uri.hashCode()

    override fun toString(): String = uri.toString()

    @SculkExperimental
    public companion object {
        public const val MAX_LENGTH: Int = 2048

        /** [text] as a dialog link, or [SculkFailure.InvalidInput] saying why it is not one; for addresses from configuration or players. */
        public fun parse(text: String): SculkResult<DialogUrl> {
            fun invalid(reason: String) = SculkFailure.InvalidInput("url", reason, text.take(PREVIEW))
            if (text.length > MAX_LENGTH) return invalid("at most $MAX_LENGTH characters")
            if (text.any { it.isWhitespace() || it.isISOControl() }) return invalid("no spaces or control characters")
            val uri = try {
                URI(text)
            } catch (_: URISyntaxException) {
                return invalid("a well-formed address")
            }
            val scheme = uri.scheme?.lowercase()
            return when {
                scheme != "http" && scheme != "https" -> invalid("an http or https address")
                uri.host.isNullOrEmpty() -> invalid("an address with a host")
                uri.rawUserInfo != null -> invalid("an address without a user name or password")
                else -> SculkResult.success(DialogUrl(uri))
            }
        }

        /** [text] as a dialog link; throws [IllegalArgumentException] when [parse] refuses it. For addresses written in code. */
        public fun of(text: String): DialogUrl = when (val parsed = parse(text)) {
            is SculkResult.Success -> parsed.value
            is SculkFailure -> throw IllegalArgumentException("'$text' is not a dialog link: ${parsed.message}")
        }

        private const val PREVIEW = 64
    }
}

/**
 * A command line a dialog button runs or suggests, built so a player's text can never become more
 * than one argument. The client runs it as the player who presses, with that player's permissions:
 * a button an operator presses runs as an operator, so a value spliced in raw could make an operator
 * run `op` or `ban` for whoever wrote the value. Literal tokens come from code; values a player or
 * configuration supplied enter only through [withArgument], quoted and escaped.
 *
 * A quoted argument reads as one string only for commands whose argument is a quotable string; a
 * greedy or single-word argument receives the quotes too. Prefer a button handler, which runs on the
 * server with the checked answer, to any command.
 */
@SculkExperimental
public class DialogCommand private constructor(public val line: String) {
    /**
     * This command with [value] appended as one double-quoted argument, `\` and `"` escaped. Fails with
     * [SculkFailure.InvalidInput] when [value] holds a control or formatting character, or the line would
     * pass [MAX_LENGTH], which the client refuses to send (Paper #14212).
     */
    public fun withArgument(value: String): SculkResult<DialogCommand> {
        if (value.any { it.isISOControl() || it == SECTION } || hasLoneSurrogate(value)) {
            return SculkFailure.InvalidInput("argument", "text without control or formatting characters", value.take(PREVIEW))
        }
        val quoted = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val next = "$line $quoted"
        if (next.length > MAX_LENGTH) return SculkFailure.InvalidInput("command", "at most $MAX_LENGTH characters", next.take(PREVIEW))
        return SculkResult.success(DialogCommand(next))
    }

    override fun equals(other: Any?): Boolean = other is DialogCommand && other.line == line

    override fun hashCode(): Int = line.hashCode()

    override fun toString(): String = "/$line"

    @SculkExperimental
    public companion object {
        /** The longest command a client sends from a click. */
        public const val MAX_LENGTH: Int = 256

        /**
         * The command made of [tokens], written in code: the first is the command, with or without its
         * slash, and each is one plain word. Throws for a token with spaces, quotes, `\`, control or
         * formatting characters, since a token holding them is a value and belongs in [withArgument].
         */
        public fun of(vararg tokens: String): DialogCommand {
            require(tokens.isNotEmpty()) { "a command needs at least its name" }
            val words = tokens.mapIndexed { index, token -> if (index == 0) token.removePrefix("/") else token }
            words.forEach { word ->
                require(TOKEN.matches(word)) { "'$word' is not a plain command token; pass values through withArgument" }
            }
            val line = words.joinToString(" ")
            require(line.length <= MAX_LENGTH) { "a command is at most $MAX_LENGTH characters" }
            return DialogCommand(line)
        }

        private val TOKEN = Regex("[A-Za-z0-9_.:+\\-~^@=#,\\[\\]{}!*/]+")
        private const val SECTION = '§'
        private const val PREVIEW = 64

        private fun hasLoneSurrogate(text: String): Boolean {
            var index = 0
            while (index < text.length) {
                val char = text[index]
                when {
                    char.isHighSurrogate() -> if (index + 1 < text.length && text[index + 1].isLowSurrogate()) index++ else return true
                    char.isLowSurrogate() -> return true
                }
                index++
            }
            return false
        }
    }
}

/** What pressing a [DialogButton] does. */
@SculkExperimental
public sealed class DialogButtonAction {
    /** Answers the dialog on the server with the checked inputs; without a handler it only closes. */
    @SculkExperimental
    public class Answer internal constructor(internal val onPress: ((DialogResponse) -> Unit)?) : DialogButtonAction()

    /**
     * Answers the dialog, runs the handler if any, then shows [target] and remembers this dialog, so a
     * [Back] button there shows it again.
     */
    @SculkExperimental
    public class Show internal constructor(public val target: DialogEntry, internal val onPress: ((DialogResponse) -> Unit)?) :
        DialogButtonAction()

    /** Answers the dialog and shows the one the player came from through a [Show] button, or closes when there is none. */
    @SculkExperimental
    public data object Back : DialogButtonAction()

    /** Opens [url] in the player's browser after the client asks; the server hears nothing. */
    @SculkExperimental
    public class OpenUrl internal constructor(public val url: DialogUrl) : DialogButtonAction()

    /** Copies [text] to the player's clipboard; the server hears nothing. */
    @SculkExperimental
    public class CopyToClipboard internal constructor(public val text: String) : DialogButtonAction()

    /** Runs [command] as the pressing player, or puts it in their chat box when [suggest]; see [DialogCommand]. */
    @SculkExperimental
    public class Command internal constructor(public val command: DialogCommand, public val suggest: Boolean) : DialogButtonAction()

    /** Whether pressing it reaches the server as an answer to the dialog. */
    public val answers: Boolean get() = this is Answer || this is Show || this == Back
}
