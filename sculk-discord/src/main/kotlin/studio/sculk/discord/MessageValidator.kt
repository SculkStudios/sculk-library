package studio.sculk.discord

import studio.sculk.SculkResult
import studio.sculk.discord.DiscordLimits as L

/**
 * Checks a message or modal against [DiscordLimits] and collects every problem with its path.
 * Lengths are UTF-16 units, which is never fewer than Discord's count, so nothing that passes here
 * is rejected for length there.
 */
internal object MessageValidator {
    fun validate(message: DiscordMessage): SculkResult<DiscordMessage> {
        val check = Check()
        when (message) {
            is ComponentsMessage -> check.components(message)
            is ClassicMessage -> check.classic(message)
        }
        check.mentions(message.allowedMentions)
        check.attachments(message.attachments)
        return check.result("Discord message", message)
    }

    fun validate(modal: Modal): SculkResult<Modal> {
        val check = Check()
        check.customId("modal", modal.customId)
        check.length("modal title", modal.title, L.MODAL_TITLE_MAX, required = true)
        check.range("modal", "components", modal.components.size, 1, L.MODAL_COMPONENTS_MAX)
        modal.components.forEachIndexed { index, component -> check.modalComponent("components[$index]", component) }
        check.totals()
        return check.result("modal", modal)
    }

    fun webhookUsername(name: String): List<String> {
        val check = Check()
        check.length("username", name, L.WEBHOOK_USERNAME_MAX, required = true)
        return check.problems
    }

    /** Whether [message] holds a component that sends interactions, which only an application-owned webhook may send. */
    fun hasInteractive(message: DiscordMessage): Boolean {
        fun interactive(item: RowItem) = item !is LinkButton
        fun child(component: ContainerChild): Boolean = when (component) {
            is ActionRow -> component.items.any(::interactive)
            is Section -> component.accessory is InteractiveButton || component.accessory is PremiumButton
            else -> false
        }
        return when (message) {
            is ComponentsMessage -> message.components.any {
                when (it) {
                    is Container -> it.children.any(::child)
                    is ContainerChild -> child(it)
                }
            }

            is ClassicMessage -> message.rows.any { row -> row.items.any(::interactive) }
        }
    }

    private class Check {
        val problems = mutableListOf<String>()
        private val ids = HashSet<Int>()
        private val customIds = HashSet<String>()
        private var components = 0
        private var text = 0
        private var attachmentNames: Set<String> = emptySet()

        fun <T> result(what: String, value: T): SculkResult<T> =
            if (problems.isEmpty()) SculkResult.success(value) else DiscordFailure.Invalid(what, problems)

        fun problem(text: String) {
            problems += text
        }

        fun length(path: String, value: String?, max: Int, required: Boolean = false) {
            when {
                value == null -> if (required) problem("$path is missing")
                value.isEmpty() && required -> problem("$path is empty")
                value.length > max -> problem("$path is ${value.length} characters, at most $max")
            }
        }

        fun range(path: String, what: String, count: Int, min: Int, max: Int) {
            if (count < min || count > max) problem("$path has $count $what, ${if (min == max) "exactly $min" else "$min to $max"} allowed")
        }

        fun customId(path: String, id: String) {
            length("$path custom id", id, L.CUSTOM_ID_MAX, required = true)
            if (!customIds.add(id)) problem("$path custom id '$id' is used twice")
        }

        private fun component(path: String, component: DiscordComponent) {
            components++
            val id = component.id ?: return
            if (id <= 0) problem("$path id $id is not positive")
            if (!ids.add(id)) problem("$path id $id is used twice")
        }

        fun totals() {
            if (components > L.COMPONENTS_PER_MESSAGE) problem("$components components, at most ${L.COMPONENTS_PER_MESSAGE}")
            if (text > L.TEXT_DISPLAY_TOTAL) problem("text displays hold $text characters together, at most ${L.TEXT_DISPLAY_TOTAL}")
        }

        fun components(message: ComponentsMessage) {
            attachmentNames = message.attachments.mapTo(HashSet()) { it.name }
            if (message.components.isEmpty()) problem("the message has no components")
            message.components.forEachIndexed { index, component ->
                val path = "components[$index]"
                when (component) {
                    is Container -> container(path, component)
                    is ContainerChild -> child(path, component)
                }
            }
            totals()
        }

        private fun container(path: String, container: Container) {
            component("$path (container)", container)
            if (container.children.isEmpty()) problem("$path (container) is empty")
            container.accentColor?.let { if (it !in 0..L.ACCENT_COLOR_MAX) problem("$path accent colour $it is not an RGB value") }
            container.children.forEachIndexed { index, child -> child("$path.children[$index]", child) }
        }

        private fun child(path: String, child: ContainerChild) {
            when (child) {
                is TextDisplay -> textDisplay(path, child)

                is Section -> {
                    component("$path (section)", child)
                    range("$path (section)", "texts", child.texts.size, 1, L.SECTION_TEXTS_MAX)
                    child.texts.forEachIndexed { index, text -> textDisplay("$path.texts[$index]", text) }
                    when (val accessory = child.accessory) {
                        is Thumbnail -> {
                            component("$path.accessory (thumbnail)", accessory)
                            media("$path.accessory", accessory.media)
                            length("$path.accessory description", accessory.description, L.MEDIA_DESCRIPTION_MAX)
                        }

                        is Button -> button("$path.accessory", accessory)
                    }
                }

                is MediaGallery -> {
                    component("$path (gallery)", child)
                    range("$path (gallery)", "items", child.items.size, 1, L.GALLERY_ITEMS_MAX)
                    child.items.forEachIndexed { index, item ->
                        media("$path.items[$index]", item.media)
                        length("$path.items[$index] description", item.description, L.MEDIA_DESCRIPTION_MAX)
                    }
                }

                is Separator -> component("$path (separator)", child)

                is FileDisplay -> {
                    component("$path (file)", child)
                    if (child.fileName !in attachmentNames) problem("$path (file) names '${child.fileName}', which is not attached")
                }

                is ActionRow -> row(path, child)
            }
        }

        private fun textDisplay(path: String, display: TextDisplay) {
            component("$path (text)", display)
            length("$path (text)", display.content, L.TEXT_DISPLAY_TOTAL, required = true)
            text += display.content.length
        }

        private fun media(path: String, media: MediaItem) {
            val url = media.url
            when {
                url.startsWith("attachment://") -> {
                    val name = url.removePrefix("attachment://")
                    if (name !in attachmentNames) problem("$path refers to '$name', which is not attached")
                }

                !url.startsWith("https://") && !url.startsWith("http://") -> problem("$path URL is not http, https or attachment://")
            }
        }

        private fun row(path: String, row: ActionRow) {
            component("$path (row)", row)
            val selects = row.items.count { it is SelectMenu }
            when {
                row.items.isEmpty() -> problem("$path (row) is empty")

                selects > 0 && row.items.size > 1 -> problem(
                    "$path (row) holds a select menu beside other components; a select fills its row",
                )

                selects == 0 && row.items.size > L.ROW_BUTTONS_MAX -> problem(
                    "$path (row) has ${row.items.size} buttons, at most ${L.ROW_BUTTONS_MAX}",
                )
            }
            row.items.forEachIndexed { index, item ->
                when (item) {
                    is Button -> button("$path.items[$index]", item)
                    is SelectMenu -> select("$path.items[$index]", item, inModal = false)
                }
            }
        }

        private fun button(path: String, button: Button) {
            component("$path (button)", button)
            when (button) {
                is InteractiveButton -> {
                    customId(path, button.customId)
                    length("$path label", button.label, L.BUTTON_LABEL_MAX)
                    if (button.label.isNullOrEmpty() && button.emoji == null) problem("$path has neither a label nor an emoji")
                }

                is LinkButton -> {
                    length("$path label", button.label, L.BUTTON_LABEL_MAX)
                    length("$path URL", button.url, L.BUTTON_URL_MAX, required = true)
                    val scheme = button.url.substringBefore("://", "")
                    if (scheme !in LINK_SCHEMES) problem("$path URL is not http, https or discord")
                    if (button.label.isNullOrEmpty() && button.emoji == null) problem("$path has neither a label nor an emoji")
                }

                is PremiumButton -> Unit
            }
        }

        private fun select(path: String, select: SelectMenu, inModal: Boolean) {
            component("$path (select)", select)
            customId(path, select.customId)
            length("$path placeholder", select.placeholder, L.SELECT_PLACEHOLDER_MAX)
            if (select.minValues !in
                0..L.SELECT_VALUES_MAX
            ) {
                problem("$path minimum ${select.minValues} is outside 0 to ${L.SELECT_VALUES_MAX}")
            }
            if (select.maxValues !in
                1..L.SELECT_VALUES_MAX
            ) {
                problem("$path maximum ${select.maxValues} is outside 1 to ${L.SELECT_VALUES_MAX}")
            }
            if (select.minValues > select.maxValues) problem("$path minimum ${select.minValues} is above its maximum ${select.maxValues}")
            if (inModal && select.disabled) problem("$path is disabled, which a modal does not allow")
            if (select is StringSelect) {
                range(path, "options", select.options.size, 1, L.SELECT_OPTIONS_MAX)
                if (select.maxValues >
                    select.options.size
                ) {
                    problem("$path allows ${select.maxValues} choices of ${select.options.size} options")
                }
                val values = HashSet<String>()
                select.options.forEachIndexed { index, option ->
                    length("$path.options[$index] label", option.label, L.OPTION_TEXT_MAX, required = true)
                    length("$path.options[$index] value", option.value, L.OPTION_TEXT_MAX, required = true)
                    length("$path.options[$index] description", option.description, L.OPTION_TEXT_MAX)
                    if (!values.add(option.value)) problem("$path value '${option.value}' is used twice")
                }
                val defaults = select.options.count { it.default }
                if (defaults > select.maxValues) problem("$path has $defaults default options, more than its maximum ${select.maxValues}")
            }
            if (select is EntitySelect && select.kind != EntityKind.CHANNEL && select.channelTypes.isNotEmpty()) {
                problem("$path has channel types but does not select channels")
            }
        }

        fun modalComponent(path: String, component: ModalComponent) {
            when (component) {
                is TextDisplay -> textDisplay(path, component)

                is Label -> {
                    component("$path (label)", component)
                    length("$path label", component.label, L.LABEL_MAX, required = true)
                    length("$path description", component.description, L.LABEL_DESCRIPTION_MAX)
                    input("$path.input", component.input)
                }
            }
        }

        private fun input(path: String, input: ModalInput) {
            when (input) {
                is StringSelect -> select(path, input, inModal = true)

                is TextInput -> {
                    component("$path (text input)", input)
                    customId(path, input.customId)
                    input.minLength?.let { if (it !in 0..L.TEXT_INPUT_LENGTH_MAX) problem("$path minimum length $it is outside 0 to 4000") }
                    input.maxLength?.let { if (it !in 1..L.TEXT_INPUT_LENGTH_MAX) problem("$path maximum length $it is outside 1 to 4000") }
                    val min = input.minLength
                    val max = input.maxLength
                    if (min != null && max != null && min > max) problem("$path minimum length $min is above its maximum $max")
                    length("$path value", input.value, max ?: L.TEXT_INPUT_LENGTH_MAX)
                    length("$path placeholder", input.placeholder, L.TEXT_INPUT_PLACEHOLDER_MAX)
                }

                is RadioGroup -> {
                    component("$path (radio group)", input)
                    customId(path, input.customId)
                    range(path, "options", input.options.size, L.RADIO_OPTIONS_MIN, L.RADIO_OPTIONS_MAX)
                    choices(path, input.options)
                    if (input.options.count { it.default } > 1) problem("$path has more than one default option")
                }

                is CheckboxGroup -> {
                    component("$path (checkbox group)", input)
                    customId(path, input.customId)
                    range(path, "options", input.options.size, 1, L.CHECKBOX_OPTIONS_MAX)
                    choices(path, input.options)
                    val max = input.maxValues ?: input.options.size
                    if (input.minValues !in 0..L.CHECKBOX_OPTIONS_MAX) problem("$path minimum ${input.minValues} is outside 0 to 10")
                    if (max !in 1..L.CHECKBOX_OPTIONS_MAX) problem("$path maximum $max is outside 1 to 10")
                    if (input.minValues > max) problem("$path minimum ${input.minValues} is above its maximum $max")
                    if (input.required && input.minValues == 0) problem("$path is required but allows no choice")
                }

                is Checkbox -> {
                    component("$path (checkbox)", input)
                    customId(path, input.customId)
                }
            }
        }

        private fun choices(path: String, options: List<ChoiceOption>) {
            val values = HashSet<String>()
            options.forEachIndexed { index, option ->
                length("$path.options[$index] label", option.label, L.OPTION_TEXT_MAX, required = true)
                length("$path.options[$index] value", option.value, L.OPTION_TEXT_MAX, required = true)
                length("$path.options[$index] description", option.description, L.OPTION_TEXT_MAX)
                if (!values.add(option.value)) problem("$path value '${option.value}' is used twice")
            }
        }

        fun classic(message: ClassicMessage) {
            length("content", message.content, L.CONTENT_MAX)
            if (message.content.isNullOrEmpty() && message.embeds.isEmpty() && message.rows.isEmpty() && message.attachments.isEmpty()) {
                problem("the message has no content, embeds, components or files")
            }
            if (message.rows.size > L.CLASSIC_ROWS_MAX) problem("${message.rows.size} rows, at most ${L.CLASSIC_ROWS_MAX}")
            message.rows.forEachIndexed { index, row -> row("rows[$index]", row) }
            if (message.embeds.size > L.EMBEDS_MAX) problem("${message.embeds.size} embeds, at most ${L.EMBEDS_MAX}")
            var total = 0
            message.embeds.forEachIndexed { index, embed ->
                val path = "embeds[$index]"
                length("$path title", embed.title, L.EMBED_TITLE_MAX)
                length("$path description", embed.description, L.EMBED_DESCRIPTION_MAX)
                embed.color?.let { if (it !in 0..L.ACCENT_COLOR_MAX) problem("$path colour $it is not an RGB value") }
                if (embed.fields.size > L.EMBED_FIELDS_MAX) problem("$path has ${embed.fields.size} fields, at most ${L.EMBED_FIELDS_MAX}")
                embed.fields.forEachIndexed { field, value ->
                    length("$path.fields[$field] name", value.name, L.EMBED_FIELD_NAME_MAX, required = true)
                    length("$path.fields[$field] value", value.value, L.EMBED_FIELD_VALUE_MAX, required = true)
                    total += value.name.trim().length + value.value.trim().length
                }
                length("$path footer", embed.footer?.text, L.EMBED_FOOTER_MAX)
                length("$path author", embed.author?.name, L.EMBED_AUTHOR_MAX)
                total += listOfNotNull(embed.title, embed.description, embed.footer?.text, embed.author?.name).sumOf { it.trim().length }
            }
            if (total > L.EMBED_TOTAL_MAX) problem("embeds hold $total characters together, at most ${L.EMBED_TOTAL_MAX}")
        }

        fun mentions(mentions: AllowedMentions) {
            if (mentions.users.size > L.MENTION_IDS_MAX) problem("${mentions.users.size} allowed users, at most ${L.MENTION_IDS_MAX}")
            if (mentions.roles.size > L.MENTION_IDS_MAX) problem("${mentions.roles.size} allowed roles, at most ${L.MENTION_IDS_MAX}")
        }

        fun attachments(attachments: List<DiscordAttachment>) {
            val names = HashSet<String>()
            attachments.forEach { file ->
                if (file.name.isBlank() ||
                    file.name.any { it == '/' || it == '\\' || it.code < 0x20 }
                ) {
                    problem("attachment '${file.name}' has an unusable name")
                }
                if (!names.add(file.name)) problem("attachment '${file.name}' is attached twice")
                if (file.size >
                    L.ATTACHMENT_BYTES_MAX
                ) {
                    problem("attachment '${file.name}' is ${file.size} bytes, at most ${L.ATTACHMENT_BYTES_MAX}")
                }
            }
        }

        private companion object {
            val LINK_SCHEMES = setOf("https", "http", "discord")
        }
    }
}
