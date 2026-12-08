package studio.sculk.discord.jda

import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.components.MessageTopLevelComponent
import net.dv8tion.jda.api.components.ModalTopLevelComponent
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.checkboxgroup.CheckboxGroupOption
import net.dv8tion.jda.api.components.container.ContainerChildComponent
import net.dv8tion.jda.api.components.label.LabelChildComponent
import net.dv8tion.jda.api.components.mediagallery.MediaGalleryItem
import net.dv8tion.jda.api.components.radiogroup.RadioGroupOption
import net.dv8tion.jda.api.components.section.SectionAccessoryComponent
import net.dv8tion.jda.api.components.selections.EntitySelectMenu.SelectTarget
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.SkuSnowflake
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.emoji.Emoji
import net.dv8tion.jda.api.interactions.DiscordLocale
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandGroupData
import net.dv8tion.jda.api.utils.FileUpload
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import studio.sculk.annotation.SculkExperimental
import studio.sculk.discord.ActionRow
import studio.sculk.discord.AllowedMentions
import studio.sculk.discord.Button
import studio.sculk.discord.ButtonStyle
import studio.sculk.discord.Checkbox
import studio.sculk.discord.CheckboxGroup
import studio.sculk.discord.ClassicMessage
import studio.sculk.discord.InteractionContext
import studio.sculk.discord.CommandOption
import studio.sculk.discord.DiscordCommandSpec
import studio.sculk.discord.ComponentsMessage
import studio.sculk.discord.Container
import studio.sculk.discord.ContainerChild
import studio.sculk.discord.ContextMenuCommand
import studio.sculk.discord.DiscordEmoji
import studio.sculk.discord.DiscordMessage
import studio.sculk.discord.Embed
import studio.sculk.discord.EntityKind
import studio.sculk.discord.EntitySelect
import studio.sculk.discord.FileDisplay
import studio.sculk.discord.InstallType
import studio.sculk.discord.InteractiveButton
import studio.sculk.discord.Label
import studio.sculk.discord.LinkButton
import studio.sculk.discord.MediaGallery
import studio.sculk.discord.Modal
import studio.sculk.discord.ModalInput
import studio.sculk.discord.PremiumButton
import studio.sculk.discord.RadioGroup
import studio.sculk.discord.RowItem
import studio.sculk.discord.Section
import studio.sculk.discord.SectionAccessory
import studio.sculk.discord.SelectMenu
import studio.sculk.discord.Separator
import studio.sculk.discord.SlashCommand
import studio.sculk.discord.Spacing
import studio.sculk.discord.StringSelect
import studio.sculk.discord.TextDisplay
import studio.sculk.discord.TextInput
import studio.sculk.discord.TextInputStyle
import studio.sculk.discord.Thumbnail
import net.dv8tion.jda.api.components.actionrow.ActionRow as JdaActionRow
import net.dv8tion.jda.api.components.buttons.Button as JdaButton
import net.dv8tion.jda.api.components.buttons.ButtonStyle as JdaButtonStyle
import net.dv8tion.jda.api.components.checkbox.Checkbox as JdaCheckbox
import net.dv8tion.jda.api.components.checkboxgroup.CheckboxGroup as JdaCheckboxGroup
import net.dv8tion.jda.api.components.container.Container as JdaContainer
import net.dv8tion.jda.api.components.filedisplay.FileDisplay as JdaFileDisplay
import net.dv8tion.jda.api.components.label.Label as JdaLabel
import net.dv8tion.jda.api.components.mediagallery.MediaGallery as JdaMediaGallery
import net.dv8tion.jda.api.components.radiogroup.RadioGroup as JdaRadioGroup
import net.dv8tion.jda.api.components.section.Section as JdaSection
import net.dv8tion.jda.api.components.selections.EntitySelectMenu as JdaEntitySelect
import net.dv8tion.jda.api.components.selections.SelectOption as JdaSelectOption
import net.dv8tion.jda.api.components.selections.StringSelectMenu as JdaStringSelect
import net.dv8tion.jda.api.components.separator.Separator as JdaSeparator
import net.dv8tion.jda.api.components.textdisplay.TextDisplay as JdaTextDisplay
import net.dv8tion.jda.api.components.textinput.TextInput as JdaTextInput
import net.dv8tion.jda.api.components.textinput.TextInputStyle as JdaTextInputStyle
import net.dv8tion.jda.api.components.thumbnail.Thumbnail as JdaThumbnail
import net.dv8tion.jda.api.modals.Modal as JdaModal

/**
 * The Sculk message tree, modals and command specs as JDA 6.7 objects, for code that also talks
 * to JDA directly. Input is assumed valid: the bot validates before mapping, and JDA's own checks
 * throw on anything that slipped through.
 */
@SculkExperimental
public object JdaMapping {
    /** [message] as JDA create data, with `useComponentsV2` set for a [ComponentsMessage]. */
    public fun create(message: DiscordMessage): MessageCreateData {
        val builder = MessageCreateBuilder()
        when (message) {
            is ComponentsMessage -> {
                builder.useComponentsV2(true)
                builder.setComponents(message.components.map(::top))
            }

            is ClassicMessage -> {
                builder.useComponentsV2(false)
                message.content?.let(builder::setContent)
                builder.setEmbeds(message.embeds.map(::embed))
                builder.setComponents(message.rows.map(::row))
                builder.setSuppressEmbeds(message.suppressEmbeds)
            }
        }
        builder.setSuppressedNotifications(message.silent)
        mentions(builder, message.allowedMentions)
        builder.setFiles(
            message.attachments.map { file ->
                FileUpload.fromData(file.bytes(), file.name).also { it.setDescription(file.description) }
            },
        )
        return builder.build()
    }

    /** [message] as JDA edit data, replacing the whole message. */
    public fun edit(message: DiscordMessage): MessageEditData = MessageEditData.fromCreateData(create(message))

    /** [modal] as a JDA modal, with its inputs in order. */
    public fun modal(modal: Modal): JdaModal = JdaModal.create(modal.customId, modal.title)
        .addComponents(
            modal.components.map { component ->
                when (component) {
                    is TextDisplay -> text(component) as ModalTopLevelComponent
                    is Label -> withId(JdaLabel.of(component.label, component.description, input(component.input)), component.id)
                }
            },
        )
        .build()

    /** [spec] as JDA command data, with its options, contexts, install types and default permissions. */
    public fun command(spec: DiscordCommandSpec): CommandData {
        val data: CommandData = when (spec) {
            is SlashCommand -> Commands.slash(spec.name, spec.description).also { slash ->
                val nested = spec.options.filter { it is CommandOption.Subcommand || it is CommandOption.SubcommandGroup }
                if (nested.isEmpty()) {
                    slash.addOptions(spec.options.map(::option))
                } else {
                    nested.forEach { option ->
                        when (option) {
                            is CommandOption.Subcommand -> slash.addSubcommands(subcommand(option))

                            is CommandOption.SubcommandGroup -> slash.addSubcommandGroups(
                                SubcommandGroupData(option.name, option.description).addSubcommands(option.subcommands.map(::subcommand)),
                            )

                            else -> Unit
                        }
                    }
                }
                slash.setNameLocalizations(locales(spec.nameLocalizations))
                slash.setDescriptionLocalizations(locales(spec.descriptionLocalizations))
            }

            is ContextMenuCommand -> when (spec.target) {
                ContextMenuCommand.Target.USER -> Commands.user(spec.name)
                ContextMenuCommand.Target.MESSAGE -> Commands.message(spec.name)
            }
        }
        data.setDefaultPermissions(
            spec.defaultPermissions?.let {
                DefaultMemberPermissions.enabledFor(it.bits)
            } ?: DefaultMemberPermissions.ENABLED,
        )
        data.setContexts(spec.contexts.map(::context))
        data.setIntegrationTypes(spec.installTypes.map(::installType))
        data.setNSFW(spec.nsfw)
        return data
    }

    private fun locales(map: Map<String, String>): Map<DiscordLocale, String> =
        map.mapKeys { DiscordLocale.from(it.key) }.filterKeys { it != DiscordLocale.UNKNOWN }

    private fun context(context: InteractionContext): InteractionContextType = when (context) {
        InteractionContext.GUILD -> InteractionContextType.GUILD
        InteractionContext.BOT_DM -> InteractionContextType.BOT_DM
        InteractionContext.PRIVATE_CHANNEL -> InteractionContextType.PRIVATE_CHANNEL
    }

    private fun installType(type: InstallType): IntegrationType = when (type) {
        InstallType.GUILD_INSTALL -> IntegrationType.GUILD_INSTALL
        InstallType.USER_INSTALL -> IntegrationType.USER_INSTALL
    }

    private fun subcommand(option: CommandOption.Subcommand): SubcommandData =
        SubcommandData(option.name, option.description).addOptions(option.options.map(::option))

    private fun option(option: CommandOption): OptionData = when (option) {
        is CommandOption.Text -> OptionData(
            OptionType.STRING,
            option.name,
            option.description,
            option.required,
            option.autocomplete,
        ).apply {
            option.choices.forEach { addChoice(it.name, it.value) }
            option.minLength?.let(::setMinLength)
            option.maxLength?.let(::setMaxLength)
        }

        is CommandOption.Integer -> OptionData(
            OptionType.INTEGER,
            option.name,
            option.description,
            option.required,
            option.autocomplete,
        ).apply {
            option.choices.forEach { addChoice(it.name, it.value) }
            option.min?.let { setMinValue(it) }
            option.max?.let { setMaxValue(it) }
        }

        is CommandOption.Number -> OptionData(
            OptionType.NUMBER,
            option.name,
            option.description,
            option.required,
            option.autocomplete,
        ).apply {
            option.choices.forEach { addChoice(it.name, it.value) }
            option.min?.let { setMinValue(it) }
            option.max?.let { setMaxValue(it) }
        }

        is CommandOption.Bool -> OptionData(OptionType.BOOLEAN, option.name, option.description, option.required)

        is CommandOption.User -> OptionData(OptionType.USER, option.name, option.description, option.required)

        is CommandOption.Role -> OptionData(OptionType.ROLE, option.name, option.description, option.required)

        is CommandOption.Mentionable -> OptionData(OptionType.MENTIONABLE, option.name, option.description, option.required)

        is CommandOption.Channel -> OptionData(OptionType.CHANNEL, option.name, option.description, option.required).apply {
            if (option.channelTypes.isNotEmpty()) setChannelTypes(option.channelTypes.map(ChannelType::fromId))
        }

        is CommandOption.Attachment -> OptionData(OptionType.ATTACHMENT, option.name, option.description, option.required)

        is CommandOption.Subcommand, is CommandOption.SubcommandGroup ->
            throw IllegalArgumentException("Subcommand '${option.name}' is not a plain option; CommandSet.validate refuses mixing them.")
    }

    private fun mentions(builder: MessageCreateBuilder, mentions: AllowedMentions) {
        val types = buildList {
            if (mentions.allUsers) add(Message.MentionType.USER)
            if (mentions.allRoles) add(Message.MentionType.ROLE)
            if (mentions.everyone) {
                add(Message.MentionType.EVERYONE)
                add(Message.MentionType.HERE)
            }
        }
        builder.setAllowedMentions(types)
        if (mentions.users.isNotEmpty()) builder.mentionUsers(mentions.users.map { it.toString() })
        if (mentions.roles.isNotEmpty()) builder.mentionRoles(mentions.roles.map { it.toString() })
        builder.mentionRepliedUser(mentions.repliedUser)
    }

    private fun top(component: studio.sculk.discord.MessageComponent): MessageTopLevelComponent = when (component) {
        is Container -> withId(
            JdaContainer.of(component.children.map(::child)).withAccentColor(component.accentColor).withSpoiler(component.spoiler),
            component.id,
        )

        is ContainerChild -> child(component) as MessageTopLevelComponent
    }

    private fun child(component: ContainerChild): ContainerChildComponent = when (component) {
        is TextDisplay -> text(component)

        is Section -> withId(JdaSection.of(accessory(component.accessory), component.texts.map(::text)), component.id)

        is MediaGallery -> withId(
            JdaMediaGallery.of(
                component.items.map { item ->
                    MediaGalleryItem.fromUrl(item.media.url).withDescription(item.description).withSpoiler(item.spoiler)
                },
            ),
            component.id,
        )

        is Separator -> withId(
            JdaSeparator.create(
                component.divider,
                if (component.spacing == Spacing.LARGE) {
                    JdaSeparator.Spacing.LARGE
                } else {
                    JdaSeparator.Spacing.SMALL
                },
            ),
            component.id,
        )

        is FileDisplay -> withId(JdaFileDisplay.fromFileName(component.fileName).withSpoiler(component.spoiler), component.id)

        is ActionRow -> row(component)
    }

    private fun text(display: TextDisplay): JdaTextDisplay = withId(JdaTextDisplay.of(display.content), display.id)

    private fun row(row: ActionRow): JdaActionRow = withId(JdaActionRow.of(row.items.map(::rowItem)), row.id)

    private fun rowItem(item: RowItem): ActionRowChildComponent = when (item) {
        is Button -> button(item)
        is SelectMenu -> select(item, inModal = false)
    }

    private fun accessory(accessory: SectionAccessory): SectionAccessoryComponent = when (accessory) {
        is Thumbnail -> withId(
            JdaThumbnail.fromUrl(accessory.media.url).withDescription(accessory.description).withSpoiler(accessory.spoiler),
            accessory.id,
        )

        is Button -> button(accessory)
    }

    private fun button(button: Button): JdaButton {
        val mapped = when (button) {
            is InteractiveButton -> JdaButton.of(style(button.style), button.customId, button.label, button.emoji?.let(::emoji))
            is LinkButton -> JdaButton.of(JdaButtonStyle.LINK, button.url, button.label, button.emoji?.let(::emoji))
            is PremiumButton -> JdaButton.premium(SkuSnowflake.fromId(button.skuId.raw))
        }
        return withId(mapped.withDisabled(button.disabled), button.id)
    }

    private fun style(style: ButtonStyle): JdaButtonStyle = when (style) {
        ButtonStyle.PRIMARY -> JdaButtonStyle.PRIMARY
        ButtonStyle.SECONDARY -> JdaButtonStyle.SECONDARY
        ButtonStyle.SUCCESS -> JdaButtonStyle.SUCCESS
        ButtonStyle.DANGER -> JdaButtonStyle.DANGER
    }

    private fun emoji(emoji: DiscordEmoji): Emoji =
        emoji.customId?.let { Emoji.fromCustom(emoji.name, it.raw, emoji.animated) } ?: Emoji.fromUnicode(emoji.name)

    private fun select(select: SelectMenu, inModal: Boolean): net.dv8tion.jda.api.components.selections.SelectMenu = when (select) {
        is StringSelect -> JdaStringSelect.create(select.customId).apply {
            addOptions(
                select.options.map { option ->
                    JdaSelectOption.of(option.label, option.value)
                        .withDescription(option.description)
                        .withEmoji(option.emoji?.let(::emoji))
                        .withDefault(option.default)
                },
            )
            select.placeholder?.let(::setPlaceholder)
            setRequiredRange(select.minValues, select.maxValues)
            if (inModal) setRequired(select.minValues > 0) else setDisabled(select.disabled)
            select.id?.let(::setUniqueId)
        }.build()

        is EntitySelect -> JdaEntitySelect.create(select.customId, targets(select.kind)).apply {
            if (select.channelTypes.isNotEmpty()) setChannelTypes(select.channelTypes.map(ChannelType::fromId))
            select.placeholder?.let(::setPlaceholder)
            setRequiredRange(select.minValues, select.maxValues)
            if (inModal) setRequired(select.minValues > 0) else setDisabled(select.disabled)
            select.id?.let(::setUniqueId)
        }.build()
    }

    private fun targets(kind: EntityKind): List<SelectTarget> = when (kind) {
        EntityKind.USER -> listOf(SelectTarget.USER)
        EntityKind.ROLE -> listOf(SelectTarget.ROLE)
        EntityKind.MENTIONABLE -> listOf(SelectTarget.USER, SelectTarget.ROLE)
        EntityKind.CHANNEL -> listOf(SelectTarget.CHANNEL)
    }

    private fun input(input: ModalInput): LabelChildComponent = when (input) {
        is StringSelect -> select(input, inModal = true) as LabelChildComponent

        is TextInput -> JdaTextInput.create(
            input.customId,
            if (input.style == TextInputStyle.PARAGRAPH) JdaTextInputStyle.PARAGRAPH else JdaTextInputStyle.SHORT,
        ).apply {
            setRequired(input.required)
            input.minLength?.let(::setMinLength)
            input.maxLength?.let(::setMaxLength)
            input.value?.let(::setValue)
            input.placeholder?.let(::setPlaceholder)
            input.id?.let(::setUniqueId)
        }.build()

        is RadioGroup -> JdaRadioGroup.create(input.customId).apply {
            addOptions(input.options.map { RadioGroupOption.of(it.label, it.value, it.description, it.default) })
            setRequired(input.required)
            input.id?.let(::setUniqueId)
        }.build()

        is CheckboxGroup -> JdaCheckboxGroup.create(input.customId).apply {
            addOptions(input.options.map { CheckboxGroupOption.of(it.label, it.value, it.description, it.default) })
            setRequiredRange(input.minValues, input.maxValues ?: input.options.size)
            setRequired(input.required)
            input.id?.let(::setUniqueId)
        }.build()

        is Checkbox -> withId(JdaCheckbox.of(input.customId, input.default), input.id)
    }

    private fun embed(embed: Embed): MessageEmbed = EmbedBuilder().apply {
        setTitle(embed.title, embed.url)
        setDescription(embed.description)
        embed.color?.let(::setColor)
        embed.timestamp?.let(::setTimestamp)
        embed.fields.forEach { addField(it.name, it.value, it.inline) }
        embed.footer?.let { setFooter(it.text, it.iconUrl) }
        embed.author?.let { setAuthor(it.name, it.url, it.iconUrl) }
        embed.image?.let(::setImage)
        embed.thumbnail?.let(::setThumbnail)
    }.build()

    // JDA's withUniqueId returns a copy of the component's own type.
    @Suppress("UNCHECKED_CAST")
    private fun <T : net.dv8tion.jda.api.components.Component> withId(component: T, id: Int?): T =
        if (id == null) component else component.withUniqueId(id) as T
}
