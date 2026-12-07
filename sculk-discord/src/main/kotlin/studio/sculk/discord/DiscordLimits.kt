package studio.sculk.discord

import studio.sculk.annotation.SculkExperimental

/**
 * The limits [DiscordMessage.validate], [Modal.validate] and [CommandSet.validate] enforce, as
 * Discord's developer documentation stated them on 2026-12-07 (Component Reference, Message
 * resource, Execute Webhook, Application Commands, Receiving and Responding). Discord may raise a
 * limit before Sculk does; it rarely lowers one.
 */
@SculkExperimental
public object DiscordLimits {
    /** Every component in a Components V2 message or modal, nested ones included. */
    public const val COMPONENTS_PER_MESSAGE: Int = 40

    /** Characters across every text display of a message or modal together. */
    public const val TEXT_DISPLAY_TOTAL: Int = 4000
    public const val SECTION_TEXTS_MAX: Int = 3
    public const val GALLERY_ITEMS_MAX: Int = 10
    public const val MEDIA_DESCRIPTION_MAX: Int = 1024
    public const val ROW_BUTTONS_MAX: Int = 5
    public const val CUSTOM_ID_MAX: Int = 100
    public const val BUTTON_LABEL_MAX: Int = 80
    public const val BUTTON_URL_MAX: Int = 512
    public const val SELECT_OPTIONS_MAX: Int = 25
    public const val SELECT_PLACEHOLDER_MAX: Int = 150
    public const val SELECT_VALUES_MAX: Int = 25
    public const val OPTION_TEXT_MAX: Int = 100
    public const val ACCENT_COLOR_MAX: Int = 0xFFFFFF

    public const val CONTENT_MAX: Int = 2000
    public const val CLASSIC_ROWS_MAX: Int = 5
    public const val EMBEDS_MAX: Int = 10
    public const val EMBED_TITLE_MAX: Int = 256
    public const val EMBED_DESCRIPTION_MAX: Int = 4096
    public const val EMBED_FIELDS_MAX: Int = 25
    public const val EMBED_FIELD_NAME_MAX: Int = 256
    public const val EMBED_FIELD_VALUE_MAX: Int = 1024
    public const val EMBED_FOOTER_MAX: Int = 2048
    public const val EMBED_AUTHOR_MAX: Int = 256

    /** Title, description, field names and values, footer and author names across every embed. */
    public const val EMBED_TOTAL_MAX: Int = 6000
    public const val MENTION_IDS_MAX: Int = 100

    /** Per file, including webhooks, since September 2026. */
    public const val ATTACHMENT_BYTES_MAX: Int = 20 * 1024 * 1024

    /** The webhook name rule; Discord documents it for names and applies it to the per-message override. */
    public const val WEBHOOK_USERNAME_MAX: Int = 80

    public const val MODAL_TITLE_MAX: Int = 45
    public const val MODAL_COMPONENTS_MAX: Int = 5
    public const val LABEL_MAX: Int = 45
    public const val LABEL_DESCRIPTION_MAX: Int = 100
    public const val TEXT_INPUT_LENGTH_MAX: Int = 4000
    public const val TEXT_INPUT_PLACEHOLDER_MAX: Int = 100
    public const val RADIO_OPTIONS_MIN: Int = 2
    public const val RADIO_OPTIONS_MAX: Int = 10
    public const val CHECKBOX_OPTIONS_MAX: Int = 10

    public const val COMMAND_NAME_MAX: Int = 32
    public const val COMMAND_DESCRIPTION_MAX: Int = 100
    public const val COMMAND_OPTIONS_MAX: Int = 25
    public const val COMMAND_CHOICES_MAX: Int = 25
    public const val COMMAND_CHOICE_MAX: Int = 100
    public const val COMMAND_STRING_LENGTH_MAX: Int = 6000

    /** Names, descriptions and choice values of one slash command with everything under it. */
    public const val COMMAND_TOTAL_MAX: Int = 8000
    public const val SLASH_COMMANDS_MAX: Int = 100
    public const val CONTEXT_COMMANDS_MAX: Int = 15

    /** The range Discord accepts for integer options: ±(2^53 − 1). */
    public const val COMMAND_INTEGER_MAX: Long = (1L shl 53) - 1
}
