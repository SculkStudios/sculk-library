package studio.sculk.command

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.text.Text
import studio.sculk.text.Translations
import studio.sculk.time.SculkClock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * What an executor sees: who ran the command, the values of its arguments, and a way to answer.
 * Runs in the sender's execution context; see [CommandSource.executionContext]. [text], [messages]
 * and [clock] are the registry's, so middleware that answers or measures time follows the plugin's
 * theme, wording and clock.
 */
@SculkStable
public open class CommandContext internal constructor(
    public val source: CommandSource,
    /** The full input, without the leading slash. */
    public val input: String,
    /** The command name or alias the sender typed. */
    public val label: String,
    private val values: Map<ArgumentDeclaration, Any?>,
    public val text: Text,
    /** The templates for outcomes Sculk produces itself, such as a cooldown still running. */
    public val messages: CommandMessages,
    /** The clock time-based middleware reads; a fake one in tests. */
    public val clock: SculkClock,
    // Shared with the views made of this context, so middleware and the body read one value for an argument left out.
    private val defaults: MutableMap<ArgumentDeclaration, Any?> = HashMap(),
) {
    internal constructor(context: CommandContext) : this(
        context.source,
        context.input,
        context.label,
        context.values,
        context.text,
        context.messages,
        context.clock,
        context.defaults,
    )

    /**
     * The value of [argument]. An optional argument the sender left out reads as its default, or
     * null; a default worked out per run is worked out at the first read and kept for the run. Reading an argument that is not on the path that ran is a wiring bug and throws.
     */
    public operator fun <T> get(argument: ArgumentRef<T>): T {
        val declaration = argument.declaration
        val group = declaration.flags
        val value = when {
            group != null -> (values[group] as? FlagValues)?.value(declaration.name) ?: declaration.default
            declaration in values -> values[declaration]
            declaration.optional -> defaultOf(declaration)
            else -> throw IllegalStateException("$argument is not part of the command path that ran.")
        }
        // Each argument stores only values its own type produced.
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    // A default may read another argument, which the lock allows since it is reentrant.
    private fun defaultOf(declaration: ArgumentDeclaration): Any? = synchronized(defaults) {
        if (declaration in defaults) defaults[declaration] else declaration.defaultFor(this).also { defaults[declaration] = it }
    }

    @SculkStable
    public companion object {
        /**
         * A context for a platform compiler that has read the argument [values] itself. Arguments
         * left out are absent from [values] and read as their defaults.
         */
        @SculkInternal
        public fun of(
            source: CommandSource,
            input: String,
            label: String,
            values: Map<ArgumentRef<*>, Any?>,
            text: Text,
            messages: CommandMessages,
            clock: SculkClock,
        ): CommandContext = CommandContext(source, input, label, values.mapKeys { it.key.declaration }, text, messages, clock)
    }

    /** True when a value was left unresolved because the command's gate was closed when it was read. */
    internal fun holdsUnresolved(): Boolean = values.values.any { it === UnresolvedArgument || (it is FlagValues && it.holdsUnresolved()) }

    /** True when the sender typed [argument], rather than leaving an optional one out. */
    public fun isPresent(argument: ArgumentRef<*>): Boolean {
        val group = argument.declaration.flags ?: return argument.declaration in values
        return (values[group] as? FlagValues)?.contains(argument.name) == true
    }

    /** Sends [template], rendered with the plugin's theme, to the sender. Values are never parsed as markup. */
    public fun reply(template: String, vararg values: Pair<String, Any?>) {
        source.audience.sendMessage(text.render(template, *values))
    }

    /** Sends [message] to the sender unchanged; the theme is not applied. */
    public fun reply(message: Component) {
        source.audience.sendMessage(message)
    }

    /** Stops the command and shows [template] to the sender as its outcome. */
    public fun fail(template: String, vararg values: Pair<String, Any?>): Nothing =
        throw CommandFailedException(text.render(template, *values))
}

/**
 * What a `player { }` body sees: a context whose sender is a player, so [uniqueId] is never null.
 * The platform modules add the player itself: `player` is Paper's or Velocity's player object.
 */
@SculkStable
public class PlayerContext internal constructor(context: CommandContext) : CommandContext(context) {
    /** The player's unique id. */
    public val uniqueId: UUID = checkNotNull(context.source.uniqueId) { "${context.source} is a player without a unique id." }
}

/**
 * What an `entity { }` body sees: a context whose sender is an entity other than a player, such as
 * one running a command through `/execute as`. Paper adds the entity itself as `entity`.
 */
@SculkStable
public class EntityContext internal constructor(context: CommandContext) : CommandContext(context)

/**
 * Thrown by [CommandContext.fail] to end a command with a message. Not an error: the dispatcher
 * shows the message and logs nothing.
 */
@SculkStable
public class CommandFailedException(public val reason: Component) : RuntimeException(null, null, false, false)

/** The templates Sculk uses for command outcomes it produces itself. Plugins replace them to match their voice. */
@SculkStable
public class CommandMessages(
    public val unknownCommand: String = "<danger>Unknown command. <muted>Type /help for a list.",
    public val incompleteCommand: String = "<danger>Incomplete command. <muted>Usage: <usage>",
    public val invalidArgument: String = "<danger>Invalid <argument>: expected <expected>, found <found>.",
    /** Under an error, where input went wrong: `<before>` is up to ten characters before it, `<after>` the rest. */
    public val errorContext: String = "<muted><before><danger><underlined><after></underlined><italic>\\<--[HERE]",
    /** Under an unknown word or command; `<suggestion>` is the corrected command, which a click puts in the chat box. */
    public val didYouMean: String = "<muted>Did you mean <secondary><suggestion></secondary>?",
    public val playersOnly: String = "<danger>Only players can run this command.",
    public val consoleOnly: String = "<danger>Only the console can run this command.",
    /** For a command no other template fits; `<senders>` lists who may run it. */
    public val wrongSender: String = "<danger>This command is for <senders> only.",
    public val cooldown: String = "<warning>You can use this again in <remaining>.",
    /** For a sender over a rate limit; `<remaining>` is the time until they may run it again. */
    public val rateLimited: String = "<warning>You are using this too often; try again in <remaining>.",
    public val confirm: String = "<warning>Run the command again within <window> to confirm.",
    public val internalError: String = "<danger>Something went wrong running this command; the server log has the details.",
    /** Above a help page; `<command>` is the command's name, `<page>` and `<pages>` say where the sender is. */
    public val helpHeader: String = "<primary>/<command> <muted>· page <page> of <pages>",
    /** One form in help: `<usage>`, then `<description>`, which is [helpDescription] or nothing for a form without one. */
    public val helpEntry: String = "<secondary><usage></secondary><description>",
    /** What a described form shows after its usage; `<description>` is the form's own template. */
    public val helpDescription: String = "<muted> · <description>",
    /** One argument in a form's hover text: `<argument>`, `<description>` (or what it expects when undescribed). */
    public val helpArgument: String = "<secondary><argument></secondary><muted>: <description>",
    /** The hover text of a form's click, which puts the form in the sender's chat box. */
    public val helpClick: String = "<muted>Click to fill in <usage>",
    public val helpPrevious: String = "<secondary>« previous",
    public val helpNext: String = "<secondary>next »",
    /** For a page number past the last; `<pages>` is how many there are. */
    public val helpNoPage: String = "<danger>There is no such page; help has <pages>.",
    /** For a sender who may use none of the forms. */
    public val helpEmpty: String = "<muted>There is nothing here you can use.",
) {
    // Set only on messages made by translated(), before they are shared.
    @Volatile
    private var localize: ((Locale) -> CommandMessages)? = null

    /** These messages in [source]'s language; see [of] with a locale. */
    public fun of(source: CommandSource): CommandMessages = of(source.locale)

    /**
     * These messages in [locale]: for messages from [translated], the templates of that locale after
     * the translations' fallback; for any others, or a null locale, these messages unchanged.
     */
    public fun of(locale: Locale?): CommandMessages = locale?.let { localize?.invoke(it) } ?: this

    private fun map(template: (key: String, current: String) -> String): CommandMessages = CommandMessages(
        unknownCommand = template("unknown-command", unknownCommand),
        incompleteCommand = template("incomplete-command", incompleteCommand),
        invalidArgument = template("invalid-argument", invalidArgument),
        errorContext = template("error-context", errorContext),
        didYouMean = template("did-you-mean", didYouMean),
        playersOnly = template("players-only", playersOnly),
        consoleOnly = template("console-only", consoleOnly),
        wrongSender = template("wrong-sender", wrongSender),
        cooldown = template("cooldown", cooldown),
        rateLimited = template("rate-limited", rateLimited),
        confirm = template("confirm", confirm),
        internalError = template("internal-error", internalError),
        helpHeader = template("help-header", helpHeader),
        helpEntry = template("help-entry", helpEntry),
        helpDescription = template("help-description", helpDescription),
        helpArgument = template("help-argument", helpArgument),
        helpClick = template("help-click", helpClick),
        helpPrevious = template("help-previous", helpPrevious),
        helpNext = template("help-next", helpNext),
        helpNoPage = template("help-no-page", helpNoPage),
        helpEmpty = template("help-empty", helpEmpty),
    )

    @SculkStable
    public companion object {
        public val DEFAULT: CommandMessages = CommandMessages()

        /** The prefix of every key [translated] reads. */
        public const val KEY_PREFIX: String = "sculk.command."

        /**
         * Messages read from [translations], one key per template: the property's name in kebab case
         * after [KEY_PREFIX], such as `sculk.command.players-only`. A key no bundle has keeps
         * [fallback]'s template. The result holds the default locale's templates; Sculk answers each
         * sender through [of], in the locale their client reports.
         */
        public fun translated(translations: Translations, fallback: CommandMessages = DEFAULT): CommandMessages {
            val byLocale = ConcurrentHashMap<Locale, CommandMessages>()
            val at = { locale: Locale -> fallback.map { key, template -> translations.template(KEY_PREFIX + key, locale) ?: template } }
            return at(translations.defaultLocale).also { messages ->
                messages.localize = { locale -> byLocale.computeIfAbsent(locale, at) }
            }
        }
    }
}
