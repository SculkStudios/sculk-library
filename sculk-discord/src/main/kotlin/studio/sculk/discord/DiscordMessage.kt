package studio.sculk.discord

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.time.Instant

/**
 * A message to send: [ComponentsMessage], laid out with Components V2, or [ClassicMessage], with
 * content and embeds. Immutable; check it with [validate] before sending, which every Sculk send
 * path does itself.
 */
@SculkExperimental
public sealed interface DiscordMessage {
    /** Who may be pinged. [AllowedMentions.NONE] unless set: text never pings by accident. */
    public val allowedMentions: AllowedMentions

    /** Files sent with the message, referenced by components as `attachment://name`. */
    public val attachments: List<DiscordAttachment>

    /** Delivered without a push or desktop notification. */
    public val silent: Boolean

    /** Every problem Discord would reject this message for, or the message itself when there is none. */
    public fun validate(): SculkResult<DiscordMessage> = MessageValidator.validate(this)
}

/**
 * A Components V2 message (flag `IS_COMPONENTS_V2`): [components] are the whole message. It has no
 * content and no embeds, and attachments appear only through [FileDisplay], [Thumbnail] or
 * [MediaGallery]. A message sent this way can never be edited back into a classic one.
 */
@SculkExperimental
public class ComponentsMessage(
    components: List<MessageComponent>,
    override val allowedMentions: AllowedMentions = AllowedMentions.NONE,
    attachments: List<DiscordAttachment> = emptyList(),
    override val silent: Boolean = false,
) : DiscordMessage {
    public val components: List<MessageComponent> = components.toList()
    override val attachments: List<DiscordAttachment> = attachments.toList()
}

/** A message with [content], up to ten [embeds] and up to five rows of buttons or selects. */
@SculkExperimental
public class ClassicMessage(
    public val content: String? = null,
    embeds: List<Embed> = emptyList(),
    rows: List<ActionRow> = emptyList(),
    override val allowedMentions: AllowedMentions = AllowedMentions.NONE,
    attachments: List<DiscordAttachment> = emptyList(),
    override val silent: Boolean = false,
    /** Link previews are not generated for URLs in [content]. */
    public val suppressEmbeds: Boolean = false,
) : DiscordMessage {
    public val embeds: List<Embed> = embeds.toList()
    public val rows: List<ActionRow> = rows.toList()
    override val attachments: List<DiscordAttachment> = attachments.toList()

    public constructor(content: Markdown) : this(content = content.source)
}

/**
 * Who a message may ping. Discord's two forms are exclusive: a category ([everyone], every
 * mentioned [users] or [roles]) or named ids, never both for the same kind.
 */
@SculkExperimental
public class AllowedMentions private constructor(
    public val everyone: Boolean,
    public val allUsers: Boolean,
    public val allRoles: Boolean,
    users: Set<Snowflake>,
    roles: Set<Snowflake>,
    public val repliedUser: Boolean,
) {
    public val users: Set<Snowflake> = users.toSet()
    public val roles: Set<Snowflake> = roles.toSet()

    @SculkExperimental
    public companion object {
        /** Nothing pings. */
        public val NONE: AllowedMentions = AllowedMentions(false, false, false, emptySet(), emptySet(), false)

        /** Only these users and roles ping, whatever else the text mentions. */
        public fun only(users: Set<Snowflake> = emptySet(), roles: Set<Snowflake> = emptySet()): AllowedMentions =
            AllowedMentions(false, false, false, users, roles, false)

        /** Any mentioned user or role pings, and `@everyone` and `@here` too if [everyone]. */
        public fun all(everyone: Boolean = false): AllowedMentions = AllowedMentions(everyone, true, true, emptySet(), emptySet(), false)
    }
}

/** A file sent with a message, at most 20 MiB. [bytes] is copied in and out. */
@SculkExperimental
public class DiscordAttachment(public val name: String, bytes: ByteArray, public val description: String? = null) {
    private val content = bytes.copyOf()

    public val size: Int get() = content.size

    /** A copy of the file's bytes. */
    public fun bytes(): ByteArray = content.copyOf()

    internal fun raw(): ByteArray = content

    override fun toString(): String = "DiscordAttachment($name, ${content.size} bytes)"
}

/** A classic embed. Every text is trusted markdown except [footer] and [author] names, which Discord shows as plain text. */
@SculkExperimental
public class Embed(
    public val title: String? = null,
    public val description: String? = null,
    public val url: String? = null,
    /** RGB from `0x000000` to `0xFFFFFF`. */
    public val color: Int? = null,
    public val timestamp: Instant? = null,
    fields: List<EmbedField> = emptyList(),
    public val footer: EmbedFooter? = null,
    public val author: EmbedAuthor? = null,
    public val image: String? = null,
    public val thumbnail: String? = null,
) {
    public val fields: List<EmbedField> = fields.toList()
}

/** One name and value pair of an embed; [inline] fields share a row. */
@SculkExperimental
public class EmbedField(public val name: String, public val value: String, public val inline: Boolean = false)

/** The small line under an embed, with an optional icon. */
@SculkExperimental
public class EmbedFooter(public val text: String, public val iconUrl: String? = null)

/** The line above an embed's title, optionally linked to [url] and with an icon. */
@SculkExperimental
public class EmbedAuthor(public val name: String, public val url: String? = null, public val iconUrl: String? = null)
