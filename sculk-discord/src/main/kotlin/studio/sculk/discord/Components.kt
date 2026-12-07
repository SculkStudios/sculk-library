package studio.sculk.discord

import studio.sculk.annotation.SculkExperimental

/**
 * A Components V2 component. The tree is immutable and sealed: what a type accepts as a child is
 * what Discord accepts, so a misplaced component does not compile. Counts and lengths are checked
 * by [DiscordMessage.validate], because they usually depend on data.
 *
 * [id] is Discord's optional numeric identifier, unique within a message; null lets Discord number
 * the component.
 */
@SculkExperimental
public sealed interface DiscordComponent {
    public val id: Int?
}

/** A component that may stand at the top of a Components V2 message. */
@SculkExperimental
public sealed interface MessageComponent : DiscordComponent

/** A component a [Container] may hold: anything that may stand at the top except another container. */
@SculkExperimental
public sealed interface ContainerChild : MessageComponent

/** What a [Section] shows beside its text: a [Thumbnail] or a [Button]. */
@SculkExperimental
public sealed interface SectionAccessory : DiscordComponent

/** What an [ActionRow] holds: up to five buttons, or exactly one select menu. */
@SculkExperimental
public sealed interface RowItem : DiscordComponent

/** A box with an optional accent bar down its left edge, holding the message's content. */
@SculkExperimental
public class Container(
    children: List<ContainerChild>,
    /** RGB from `0x000000` to `0xFFFFFF`, or null for no accent bar. */
    public val accentColor: Int? = null,
    public val spoiler: Boolean = false,
    override val id: Int? = null,
) : MessageComponent {
    public val children: List<ContainerChild> = children.toList()
}

/** Markdown text. [content] is trusted; build it with [DiscordMarkdown.render] when it holds values. */
@SculkExperimental
public class TextDisplay(public val content: String, override val id: Int? = null) :
    ContainerChild,
    ModalComponent

/** One to three [texts] with an [accessory] beside them. */
@SculkExperimental
public class Section(texts: List<TextDisplay>, public val accessory: SectionAccessory, override val id: Int? = null) : ContainerChild {
    public val texts: List<TextDisplay> = texts.toList()
}

/**
 * An image or video: an `https://` or `http://` URL Discord fetches, or `attachment://name` for a
 * file sent with the message.
 */
@SculkExperimental
public class MediaItem(public val url: String) {
    override fun toString(): String = "MediaItem($url)"

    @SculkExperimental
    public companion object {
        /** The file named [fileName] attached to the same message. */
        public fun attachment(fileName: String): MediaItem = MediaItem("attachment://$fileName")
    }
}

/** A small image beside a section's text. Images only, animated included; no video. */
@SculkExperimental
public class Thumbnail(
    public val media: MediaItem,
    /** Alt text, at most 1024 characters. */
    public val description: String? = null,
    public val spoiler: Boolean = false,
    override val id: Int? = null,
) : SectionAccessory

/** One to ten images or videos in a grid. */
@SculkExperimental
public class MediaGallery(items: List<GalleryItem>, override val id: Int? = null) : ContainerChild {
    public val items: List<GalleryItem> = items.toList()
}

/** One entry of a [MediaGallery], with its caption as alt text. */
@SculkExperimental
public class GalleryItem(public val media: MediaItem, public val description: String? = null, public val spoiler: Boolean = false)

/** Space between components, with a line ([divider]) or without. */
@SculkExperimental
public class Separator(public val divider: Boolean = true, public val spacing: Spacing = Spacing.SMALL, override val id: Int? = null) :
    ContainerChild

/** How much space a [Separator] adds. */
@SculkExperimental
public enum class Spacing(internal val wire: Int) {
    SMALL(1),
    LARGE(2),
}

/** A file attached to the same message, shown as a download. [fileName] names a [DiscordAttachment]. */
@SculkExperimental
public class FileDisplay(public val fileName: String, public val spoiler: Boolean = false, override val id: Int? = null) : ContainerChild

/** A row of up to five buttons, or exactly one select menu. */
@SculkExperimental
public class ActionRow(items: List<RowItem>, override val id: Int? = null) : ContainerChild {
    public val items: List<RowItem> = items.toList()
}

/** An emoji on a button or option: a Unicode emoji by itself, or a custom one with its [customId]. */
@SculkExperimental
public class DiscordEmoji private constructor(public val name: String, public val customId: Snowflake?, public val animated: Boolean) {
    override fun toString(): String = if (customId == null) name else "$name:$customId"

    @SculkExperimental
    public companion object {
        /** A Unicode emoji such as `"✅"`. */
        public fun unicode(emoji: String): DiscordEmoji = DiscordEmoji(emoji, null, false)

        /** A server's custom emoji. */
        public fun custom(name: String, id: Snowflake, animated: Boolean = false): DiscordEmoji = DiscordEmoji(name, id, animated)
    }
}

/** A button: [InteractiveButton] sends an interaction, [LinkButton] opens a URL, [PremiumButton] offers a SKU. */
@SculkExperimental
public sealed interface Button :
    RowItem,
    SectionAccessory {
    public val disabled: Boolean
}

/** The colours of an [InteractiveButton]. */
@SculkExperimental
public enum class ButtonStyle(internal val wire: Int) {
    PRIMARY(1),
    SECONDARY(2),
    SUCCESS(3),
    DANGER(4),
}

/** A button that sends an interaction carrying [customId]. Needs a [label], an [emoji] or both. */
@SculkExperimental
public class InteractiveButton(
    public val customId: String,
    public val label: String? = null,
    public val style: ButtonStyle = ButtonStyle.SECONDARY,
    public val emoji: DiscordEmoji? = null,
    override val disabled: Boolean = false,
    override val id: Int? = null,
) : Button

/** A button that opens [url] and sends no interaction. Needs a [label], an [emoji] or both. */
@SculkExperimental
public class LinkButton(
    public val url: String,
    public val label: String? = null,
    public val emoji: DiscordEmoji? = null,
    override val disabled: Boolean = false,
    override val id: Int? = null,
) : Button

/** A button that offers the app's SKU [skuId] for purchase; Discord draws its label. */
@SculkExperimental
public class PremiumButton(public val skuId: Snowflake, override val disabled: Boolean = false, override val id: Int? = null) : Button

/** A select menu: [StringSelect] of fixed options, or [EntitySelect] of users, roles or channels. */
@SculkExperimental
public sealed interface SelectMenu : RowItem {
    public val customId: String
    public val placeholder: String?
    public val minValues: Int
    public val maxValues: Int
    public val disabled: Boolean
}

/**
 * A menu of up to 25 fixed [options]. In a modal, inside a [Label], it is required when [minValues]
 * is above zero and must not be [disabled].
 */
@SculkExperimental
public class StringSelect(
    override val customId: String,
    options: List<SelectOption>,
    override val placeholder: String? = null,
    override val minValues: Int = 1,
    override val maxValues: Int = 1,
    override val disabled: Boolean = false,
    override val id: Int? = null,
) : SelectMenu,
    ModalInput {
    public val options: List<SelectOption> = options.toList()
}

/** One entry of a [StringSelect]. [value] is what the interaction carries; [label] is what readers see. */
@SculkExperimental
public class SelectOption(
    public val label: String,
    public val value: String,
    public val description: String? = null,
    public val emoji: DiscordEmoji? = null,
    public val default: Boolean = false,
)

/** What an [EntitySelect] offers. */
@SculkExperimental
public enum class EntityKind(internal val wire: Int) {
    USER(5),
    ROLE(6),
    MENTIONABLE(7),
    CHANNEL(8),
}

/** A menu of the server's users, roles, both, or channels, which Discord fills itself. */
@SculkExperimental
public class EntitySelect(
    public val kind: EntityKind,
    override val customId: String,
    override val placeholder: String? = null,
    override val minValues: Int = 1,
    override val maxValues: Int = 1,
    override val disabled: Boolean = false,
    /** For [EntityKind.CHANNEL] only: the channel types offered, by Discord's numbers; empty offers all. */
    channelTypes: Set<Int> = emptySet(),
    override val id: Int? = null,
) : SelectMenu {
    public val channelTypes: Set<Int> = channelTypes.toSet()
}
