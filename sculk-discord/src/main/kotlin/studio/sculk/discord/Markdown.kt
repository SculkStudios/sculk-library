package studio.sculk.discord

import studio.sculk.annotation.SculkExperimental
import java.time.Instant

/**
 * Discord markdown that is trusted as it stands: a template from code or configuration, or the
 * output of [DiscordMarkdown]. Inserted into another template as built, never escaped again.
 * Never wrap a value from a player, a database or another plugin in it; pass the value to
 * [DiscordMarkdown.render] instead.
 */
@SculkExperimental
@JvmInline
public value class Markdown(public val source: String) {
    override fun toString(): String = source
}

/** How Discord shows a [DiscordMarkdown.timestamp] in each reader's own time zone and language. */
@SculkExperimental
public enum class TimestampStyle(internal val code: Char) {
    /** `16:20` */
    SHORT_TIME('t'),

    /** `16:20:30` */
    LONG_TIME('T'),

    /** `20/04/2021` */
    SHORT_DATE('d'),

    /** `20 April 2021` */
    LONG_DATE('D'),

    /** `20 April 2021 16:20` */
    SHORT_DATE_TIME('f'),

    /** `Tuesday, 20 April 2021 16:20` */
    LONG_DATE_TIME('F'),

    /** `2 months ago`, updated live. */
    RELATIVE('R'),
}

/**
 * The one place Sculk turns a template into Discord markdown, by the rule `sculk-text` applies to
 * MiniMessage: templates are trusted, values are data. A value enters only through a `<name>`
 * placeholder and is escaped, so `**`, `# `, `[link](url)`, `<@id>` or `@everyone` in a player's
 * name is printed, not obeyed. Never concatenate a value into a template before calling [render].
 *
 * Mentions are text only: whether one pings is decided by the message's `AllowedMentions`, which
 * allow none by default.
 */
@SculkExperimental
public object DiscordMarkdown {
    // Every ASCII character Discord's markdown gives a meaning to. A backslash before any ASCII
    // punctuation is consumed by the renderer, so over-escaping never shows.
    private const val SPECIAL = "\\*_~`|><#-[]()@:.!+"
    private val PLACEHOLDER = Regex("<([a-z0-9_-]+)>")
    private val NAME = Regex("[a-z0-9_-]+")

    /** [value] with every markdown, mention and emoji character escaped, so Discord shows it exactly as written. */
    public fun escape(value: String): String {
        val out = StringBuilder(value.length + 8)
        for (char in value) {
            if (char in SPECIAL) out.append('\\')
            out.append(char)
        }
        return out.toString()
    }

    /**
     * Renders [template] with [values] as `<name>` placeholders: `render("**<player>** joined", "player" to name)`.
     * A [Markdown] value is inserted as built; null inserts nothing; anything else is its string form,
     * escaped. A placeholder with no value is left as written, as MiniMessage leaves an unknown tag. A
     * name that is not lower-case letters, digits, `_` or `-`, or a name given twice, throws
     * [IllegalArgumentException].
     */
    public fun render(template: String, vararg values: Pair<String, Any?>): Markdown = render(template, values.asList())

    /** Renders [template] with the entries of [values], exactly as the vararg overload does. */
    public fun render(template: String, values: Map<String, Any?>): Markdown = render(template, values.toList())

    private fun render(template: String, values: List<Pair<String, Any?>>): Markdown {
        if (values.isEmpty()) return Markdown(template)
        val byName = HashMap<String, String>(values.size * 2)
        for ((name, value) in values) {
            require(NAME.matches(name)) { "Placeholder '$name' must be lower-case letters, digits, '_' or '-'." }
            val text = when (value) {
                is Markdown -> value.source
                null -> ""
                else -> escape(value.toString())
            }
            require(byName.put(name, text) == null) { "Placeholder '$name' is given twice." }
        }
        return Markdown(PLACEHOLDER.replace(template) { match -> byName[match.groupValues[1]] ?: match.value })
    }

    /** A time every reader sees in their own zone and language. */
    public fun timestamp(instant: Instant, style: TimestampStyle = TimestampStyle.SHORT_DATE_TIME): Markdown =
        Markdown("<t:${instant.epochSecond}:${style.code}>")

    /** A user mention; it pings only if the message's allowed mentions name the user. */
    public fun user(id: Snowflake): Markdown = Markdown("<@$id>")

    /** A role mention; it pings only if the message's allowed mentions name the role. */
    public fun role(id: Snowflake): Markdown = Markdown("<@&$id>")

    /** A channel link. */
    public fun channel(id: Snowflake): Markdown = Markdown("<#$id>")

    /**
     * A masked link showing [label], escaped, that opens [url]. A [url] that is not `http` or `https`,
     * or holds whitespace, renders the label alone: a value never becomes a link Discord would refuse
     * or a reader could not see the target of.
     */
    public fun link(label: String, url: String): Markdown {
        val safe = url.startsWith("https://") || url.startsWith("http://")
        if (!safe || url.any { it.isWhitespace() || it.code < 0x20 }) return Markdown(escape(label))
        val target = url.replace("(", "%28").replace(")", "%29").replace("<", "%3C").replace(">", "%3E")
        return Markdown("[${escape(label)}](<$target>)")
    }

    /**
     * [value] as inline code. Code spans show backslashes literally, so escaping cannot be used
     * inside one; a backtick in [value] becomes `ˋ` (U+02CB) instead, which cannot close the span.
     */
    public fun code(value: String): Markdown = Markdown("`${value.replace('`', 'ˋ').ifEmpty { " " }}`")
}
