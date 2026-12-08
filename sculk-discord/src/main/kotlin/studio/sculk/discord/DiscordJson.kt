package studio.sculk.discord

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import studio.sculk.annotation.SculkExperimental
import java.time.format.DateTimeFormatter

/**
 * Discord's JSON for messages and modals, as the HTTP API takes it: `flags` carries
 * `IS_COMPONENTS_V2` for a [ComponentsMessage], false and null fields are left out, and ids and
 * snowflakes are strings. For a client of Sculk's own, or for a backend that sends raw payloads.
 */
@SculkExperimental
public object DiscordJson {
    /** `IS_COMPONENTS_V2`, `1 << 15`: the message is laid out with components only, so it carries no content or embeds. */
    public const val FLAG_COMPONENTS_V2: Int = 1 shl 15

    /** `SUPPRESS_NOTIFICATIONS`, `1 << 12`: the message sends no push or desktop notification. */
    public const val FLAG_SUPPRESS_NOTIFICATIONS: Int = 1 shl 12

    /** `SUPPRESS_EMBEDS`, `1 << 2`: the message shows no link previews. */
    public const val FLAG_SUPPRESS_EMBEDS: Int = 1 shl 2

    /** `EPHEMERAL`, `1 << 6`: an interaction answer only its user sees. */
    public const val FLAG_EPHEMERAL: Int = 1 shl 6

    /** [message] as a JSON object. It is not validated; call [DiscordMessage.validate] first. */
    public fun encode(message: DiscordMessage): JsonObject = message(message, extra = emptyMap())

    /** [modal] as the `data` of a modal interaction response. */
    public fun encode(modal: Modal): JsonObject = buildJsonObject {
        put("custom_id", modal.customId)
        put("title", modal.title)
        putJsonArray("components") {
            modal.components.forEach { component ->
                add(
                    when (component) {
                        is TextDisplay -> component(component)
                        is Label -> label(component)
                    },
                )
            }
        }
    }

    internal fun message(message: DiscordMessage, extra: Map<String, String>, ephemeral: Boolean = false): JsonObject = buildJsonObject {
        var flags = 0
        if (message.silent) flags = flags or FLAG_SUPPRESS_NOTIFICATIONS
        if (ephemeral) flags = flags or FLAG_EPHEMERAL
        when (message) {
            is ComponentsMessage -> {
                flags = flags or FLAG_COMPONENTS_V2
                putJsonArray("components") {
                    message.components.forEach { component ->
                        add(
                            when (component) {
                                is Container -> container(component)
                                is ContainerChild -> component(component)
                            },
                        )
                    }
                }
            }

            is ClassicMessage -> {
                if (message.suppressEmbeds) flags = flags or FLAG_SUPPRESS_EMBEDS
                message.content?.let { put("content", it) }
                if (message.embeds.isNotEmpty()) putJsonArray("embeds") { message.embeds.forEach { add(embed(it)) } }
                if (message.rows.isNotEmpty()) putJsonArray("components") { message.rows.forEach { add(component(it)) } }
            }
        }
        extra.forEach { (key, value) -> put(key, value) }
        put("allowed_mentions", mentions(message.allowedMentions))
        if (message.attachments.isNotEmpty()) {
            putJsonArray("attachments") {
                message.attachments.forEachIndexed { index, file ->
                    addJsonObject {
                        put("id", index)
                        put("filename", file.name)
                        file.description?.let { put("description", it) }
                    }
                }
            }
        }
        if (flags != 0) put("flags", flags)
    }

    private fun mentions(mentions: AllowedMentions): JsonObject = buildJsonObject {
        putJsonArray("parse") {
            if (mentions.everyone) add("everyone")
            if (mentions.allUsers) add("users")
            if (mentions.allRoles) add("roles")
        }
        if (mentions.users.isNotEmpty()) putJsonArray("users") { mentions.users.forEach { add(it.toString()) } }
        if (mentions.roles.isNotEmpty()) putJsonArray("roles") { mentions.roles.forEach { add(it.toString()) } }
        if (mentions.repliedUser) put("replied_user", true)
    }

    private fun JsonObjectBuilder.head(type: Int, component: DiscordComponent) {
        put("type", type)
        component.id?.let { put("id", it) }
    }

    private fun JsonObjectBuilder.flag(name: String, value: Boolean) {
        if (value) put(name, true)
    }

    private fun container(container: Container): JsonObject = buildJsonObject {
        head(17, container)
        container.accentColor?.let { put("accent_color", it) }
        flag("spoiler", container.spoiler)
        putJsonArray("components") { container.children.forEach { add(component(it)) } }
    }

    private fun component(component: ContainerChild): JsonObject = when (component) {
        is TextDisplay -> buildJsonObject {
            head(10, component)
            put("content", component.content)
        }

        is Section -> buildJsonObject {
            head(9, component)
            putJsonArray("components") { component.texts.forEach { add(component(it)) } }
            put(
                "accessory",
                when (val accessory = component.accessory) {
                    is Thumbnail -> buildJsonObject {
                        head(11, accessory)
                        put("media", media(accessory.media))
                        accessory.description?.let { put("description", it) }
                        flag("spoiler", accessory.spoiler)
                    }

                    is Button -> button(accessory)
                },
            )
        }

        is MediaGallery -> buildJsonObject {
            head(12, component)
            putJsonArray("items") {
                component.items.forEach { item ->
                    addJsonObject {
                        put("media", media(item.media))
                        item.description?.let { put("description", it) }
                        flag("spoiler", item.spoiler)
                    }
                }
            }
        }

        is Separator -> buildJsonObject {
            head(14, component)
            put("divider", component.divider)
            put("spacing", component.spacing.wire)
        }

        is FileDisplay -> buildJsonObject {
            head(13, component)
            put("file", media(MediaItem.attachment(component.fileName)))
            flag("spoiler", component.spoiler)
        }

        is ActionRow -> buildJsonObject {
            head(1, component)
            putJsonArray("components") {
                component.items.forEach { item ->
                    add(
                        when (item) {
                            is Button -> button(item)
                            is SelectMenu -> select(item, inModal = false)
                        },
                    )
                }
            }
        }
    }

    private fun media(media: MediaItem): JsonObject = buildJsonObject { put("url", media.url) }

    private fun emoji(emoji: DiscordEmoji): JsonObject = buildJsonObject {
        emoji.customId?.let { put("id", it.toString()) }
        put("name", emoji.name)
        flag("animated", emoji.animated)
    }

    private fun button(button: Button): JsonObject = buildJsonObject {
        head(2, button)
        when (button) {
            is InteractiveButton -> {
                put("style", button.style.wire)
                button.label?.let { put("label", it) }
                button.emoji?.let { put("emoji", emoji(it)) }
                put("custom_id", button.customId)
            }

            is LinkButton -> {
                put("style", 5)
                button.label?.let { put("label", it) }
                button.emoji?.let { put("emoji", emoji(it)) }
                put("url", button.url)
            }

            is PremiumButton -> {
                put("style", 6)
                put("sku_id", button.skuId.toString())
            }
        }
        flag("disabled", button.disabled)
    }

    private fun select(select: SelectMenu, inModal: Boolean): JsonObject = buildJsonObject {
        when (select) {
            is StringSelect -> head(3, select)
            is EntitySelect -> head(select.kind.wire, select)
        }
        put("custom_id", select.customId)
        if (select is StringSelect) {
            putJsonArray("options") {
                select.options.forEach { option ->
                    addJsonObject {
                        put("label", option.label)
                        put("value", option.value)
                        option.description?.let { put("description", it) }
                        option.emoji?.let { put("emoji", emoji(it)) }
                        flag("default", option.default)
                    }
                }
            }
        }
        if (select is EntitySelect &&
            select.channelTypes.isNotEmpty()
        ) {
            putJsonArray("channel_types") { select.channelTypes.sorted().forEach { add(it) } }
        }
        select.placeholder?.let { put("placeholder", it) }
        put("min_values", select.minValues)
        put("max_values", select.maxValues)
        if (inModal) put("required", select.minValues > 0) else flag("disabled", select.disabled)
    }

    private fun label(label: Label): JsonObject = buildJsonObject {
        head(18, label)
        put("label", label.label)
        label.description?.let { put("description", it) }
        put("component", input(label.input))
    }

    private fun input(input: ModalInput): JsonObject = when (input) {
        is StringSelect -> select(input, inModal = true)

        is TextInput -> buildJsonObject {
            head(4, input)
            put("custom_id", input.customId)
            put("style", input.style.wire)
            input.minLength?.let { put("min_length", it) }
            input.maxLength?.let { put("max_length", it) }
            put("required", input.required)
            input.value?.let { put("value", it) }
            input.placeholder?.let { put("placeholder", it) }
        }

        is RadioGroup -> buildJsonObject {
            head(21, input)
            put("custom_id", input.customId)
            put("options", choices(input.options))
            put("required", input.required)
        }

        is CheckboxGroup -> buildJsonObject {
            head(22, input)
            put("custom_id", input.customId)
            put("options", choices(input.options))
            put("min_values", input.minValues)
            input.maxValues?.let { put("max_values", it) }
            put("required", input.required)
        }

        is Checkbox -> buildJsonObject {
            head(23, input)
            put("custom_id", input.customId)
            flag("default", input.default)
        }
    }

    private fun choices(options: List<ChoiceOption>): JsonArray = buildJsonArray {
        options.forEach { option ->
            addJsonObject {
                put("value", option.value)
                put("label", option.label)
                option.description?.let { put("description", it) }
                flag("default", option.default)
            }
        }
    }

    private fun embed(embed: Embed): JsonObject = buildJsonObject {
        embed.title?.let { put("title", it) }
        embed.description?.let { put("description", it) }
        embed.url?.let { put("url", it) }
        embed.color?.let { put("color", it) }
        embed.timestamp?.let { put("timestamp", DateTimeFormatter.ISO_INSTANT.format(it)) }
        if (embed.fields.isNotEmpty()) {
            putJsonArray("fields") {
                embed.fields.forEach { field ->
                    addJsonObject {
                        put("name", field.name)
                        put("value", field.value)
                        flag("inline", field.inline)
                    }
                }
            }
        }
        embed.footer?.let { footer ->
            putJsonObject("footer") {
                put("text", footer.text)
                footer.iconUrl?.let { put("icon_url", it) }
            }
        }
        embed.author?.let { author ->
            putJsonObject("author") {
                put("name", author.name)
                author.url?.let { put("url", it) }
                author.iconUrl?.let { put("icon_url", it) }
            }
        }
        embed.image?.let { putJsonObject("image") { put("url", it) } }
        embed.thumbnail?.let { putJsonObject("thumbnail") { put("url", it) } }
    }
}
