package studio.sculk.discord

import studio.sculk.annotation.SculkExperimental

/** Keeps an outer builder's members out of an inner block, so `text` inside a section never lands in the container. */
@SculkExperimental
@DslMarker
public annotation class DiscordDsl

/**
 * Builds a Components V2 message:
 *
 * ```kotlin
 * val message = componentsMessage {
 *     container(accentColor = 0x57F287) {
 *         text("## <server> is online", "server" to name)
 *         separator()
 *         row { link("Open the store", "https://example.com/store") }
 *     }
 * }
 * ```
 */
@SculkExperimental
public fun componentsMessage(build: ComponentsMessageBuilder.() -> Unit): ComponentsMessage =
    ComponentsMessageBuilder().apply(build).build()

/** What may be added wherever a container's children may stand. */
@SculkExperimental
@DiscordDsl
public abstract class ChildrenBuilder internal constructor() {
    internal abstract fun accept(child: ContainerChild)

    /** Adds [child] as built. */
    public fun add(child: ContainerChild) {
        accept(child)
    }

    /** Markdown rendered from the trusted [template] with [values] escaped; see [DiscordMarkdown.render]. */
    public fun text(template: String, vararg values: Pair<String, Any?>) {
        accept(TextDisplay(DiscordMarkdown.render(template, *values).source))
    }

    /** Adds [markdown] as it is, already escaped. */
    public fun text(markdown: Markdown) {
        accept(TextDisplay(markdown.source))
    }

    /** Adds space between the components around it, with a line across when [divider] is set. */
    public fun separator(divider: Boolean = true, spacing: Spacing = Spacing.SMALL) {
        accept(Separator(divider, spacing))
    }

    /** Images or videos in a grid; each item's description is its caption and alt text. */
    public fun gallery(vararg items: GalleryItem) {
        accept(MediaGallery(items.asList()))
    }

    /** The attached file [fileName] as a download. */
    public fun file(fileName: String, spoiler: Boolean = false) {
        accept(FileDisplay(fileName, spoiler))
    }

    /** Text with [accessory], a [Thumbnail] or a [Button], beside it. */
    public fun section(accessory: SectionAccessory, build: SectionBuilder.() -> Unit) {
        accept(Section(SectionBuilder().apply(build).texts, accessory))
    }

    /** Up to five buttons, or one select menu. */
    public fun row(build: RowBuilder.() -> Unit) {
        accept(ActionRow(RowBuilder().apply(build).items))
    }
}

/** The children of one container. */
@SculkExperimental
public class ContainerBuilder internal constructor() : ChildrenBuilder() {
    internal val children = mutableListOf<ContainerChild>()

    override fun accept(child: ContainerChild) {
        children += child
    }
}

/** The top of a Components V2 message: containers and anything a container may hold. */
@SculkExperimental
public class ComponentsMessageBuilder internal constructor() : ChildrenBuilder() {
    private val components = mutableListOf<MessageComponent>()
    private val attachments = mutableListOf<DiscordAttachment>()

    /** Who may be pinged; nobody unless set. */
    public var allowedMentions: AllowedMentions = AllowedMentions.NONE

    /** Delivered without a notification. */
    public var silent: Boolean = false

    override fun accept(child: ContainerChild) {
        components += child
    }

    /** A box with an accent bar of [accentColor], RGB, down its left edge. */
    public fun container(accentColor: Int? = null, spoiler: Boolean = false, build: ContainerBuilder.() -> Unit) {
        components += Container(ContainerBuilder().apply(build).children, accentColor, spoiler)
    }

    /** Sends [bytes] as [name], for `attachment://name` media and [file]. */
    public fun attach(name: String, bytes: ByteArray, description: String? = null) {
        attachments += DiscordAttachment(name, bytes, description)
    }

    internal fun build(): ComponentsMessage = ComponentsMessage(components, allowedMentions, attachments, silent)
}

/** The texts of a section. */
@SculkExperimental
@DiscordDsl
public class SectionBuilder internal constructor() {
    internal val texts = mutableListOf<TextDisplay>()

    /** Adds markdown rendered from the trusted [template] with [values] escaped; see [DiscordMarkdown.render]. */
    public fun text(template: String, vararg values: Pair<String, Any?>) {
        texts += TextDisplay(DiscordMarkdown.render(template, *values).source)
    }

    /** Adds [markdown] as it is, already escaped. */
    public fun text(markdown: Markdown) {
        texts += TextDisplay(markdown.source)
    }
}

/** The items of one action row. */
@SculkExperimental
@DiscordDsl
public class RowBuilder internal constructor() {
    internal val items = mutableListOf<RowItem>()

    /** Adds [item] at the end of the row. */
    public fun add(item: RowItem) {
        items += item
    }

    /** A button sending an interaction with [customId]. */
    public fun button(label: String, customId: String, style: ButtonStyle = ButtonStyle.SECONDARY, emoji: DiscordEmoji? = null) {
        items += InteractiveButton(customId, label, style, emoji)
    }

    /** A button opening [url]. */
    public fun link(label: String, url: String, emoji: DiscordEmoji? = null) {
        items += LinkButton(url, label, emoji)
    }
}
