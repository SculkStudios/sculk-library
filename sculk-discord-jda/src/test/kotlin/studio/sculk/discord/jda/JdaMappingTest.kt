package studio.sculk.discord.jda

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.discord.ActionRow
import studio.sculk.discord.AllowedMentions
import studio.sculk.discord.ButtonStyle
import studio.sculk.discord.Checkbox
import studio.sculk.discord.CheckboxGroup
import studio.sculk.discord.Choice
import studio.sculk.discord.ChoiceOption
import studio.sculk.discord.ClassicMessage
import studio.sculk.discord.CommandOption
import studio.sculk.discord.ComponentsMessage
import studio.sculk.discord.ContextMenuCommand
import studio.sculk.discord.DiscordEmoji
import studio.sculk.discord.DiscordJson
import studio.sculk.discord.DiscordMarkdown
import studio.sculk.discord.DiscordPermissions
import studio.sculk.discord.Embed
import studio.sculk.discord.EmbedField
import studio.sculk.discord.EntityKind
import studio.sculk.discord.EntitySelect
import studio.sculk.discord.GalleryItem
import studio.sculk.discord.InteractionContext
import studio.sculk.discord.InteractiveButton
import studio.sculk.discord.Label
import studio.sculk.discord.MediaItem
import studio.sculk.discord.Modal
import studio.sculk.discord.RadioGroup
import studio.sculk.discord.SelectOption
import studio.sculk.discord.SlashCommand
import studio.sculk.discord.Snowflake
import studio.sculk.discord.StringSelect
import studio.sculk.discord.TextDisplay
import studio.sculk.discord.TextInput
import studio.sculk.discord.TextInputStyle
import studio.sculk.discord.Thumbnail
import studio.sculk.discord.componentsMessage
import java.time.Instant

/** The JDA mapping checked against Sculk's own JSON, with JDA serialising its objects offline; no gateway, no token. */
class JdaMappingTest {
    private fun premium(): ComponentsMessage = componentsMessage {
        container(accentColor = 0x57F287) {
            section(Thumbnail(MediaItem("https://cdn.example.com/icons/server.png"), description = "Server icon")) {
                text("## <server> is online", "server" to "Sculk_SMP")
                text("All systems normal · <players> players", "players" to 42)
            }
            separator()
            gallery(GalleryItem(MediaItem("https://cdn.example.com/shots/spawn.png"), "The new spawn at dusk"))
            row {
                link("Open the store", "https://store.example.com")
                button("Ping", "status:ping", ButtonStyle.PRIMARY, DiscordEmoji.unicode("🔔"))
            }
            row { add(EntitySelect(EntityKind.CHANNEL, "status:channel", placeholder = "Where", channelTypes = setOf(0))) }
            separator(divider = false)
            text("-# Sculk Studios · <time>", "time" to DiscordMarkdown.timestamp(Instant.ofEpochSecond(1_796_000_000)))
        }
    }

    private fun parse(text: String): JsonElement = Json.parseToJsonElement(text)

    /** [element] without the fields a side sends only to restate Discord's default. */
    private fun normalise(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.filter { (key, value) ->
                val primitive = value as? JsonPrimitive
                when {
                    value is JsonNull -> false
                    key == "id" && primitive?.intOrNull == -1 -> false
                    key == "required" && primitive?.booleanOrNull == true -> false
                    key in setOf("spoiler", "disabled", "default", "animated") && primitive?.booleanOrNull == false -> false
                    value is JsonArray && value.isEmpty() && key in setOf("default_values", "channel_types") -> false
                    else -> true
                }
            }.mapValues { normalise(it.value) },
        )

        is JsonArray -> JsonArray(element.map(::normalise))

        else -> element
    }

    @Test
    fun `the premium message maps to JDA components that serialise as Sculk does`() {
        val message = premium()
        val data = JdaMapping.create(message)
        assertTrue(data.isUsingComponentsV2)
        val jda = parse(data.toData().toString()) as JsonObject
        val sculk = DiscordJson.encode(message)
        assertEquals(normalise(sculk["components"] as JsonElement), normalise(jda["components"] as JsonElement))
        assertEquals(DiscordJson.FLAG_COMPONENTS_V2, (jda["flags"] as JsonPrimitive).intOrNull?.and(DiscordJson.FLAG_COMPONENTS_V2))
        assertEquals(JsonArray(emptyList()), (jda["allowed_mentions"] as JsonObject)["parse"])
    }

    @Test
    fun `a classic message keeps content embeds rows and only the allowed mentions`() {
        val message = ClassicMessage(
            content = "Hi <@1>",
            embeds = listOf(
                Embed(title = "Title", description = "Body", color = 0xED4245, fields = listOf(EmbedField("A", "B", inline = true))),
            ),
            rows = listOf(
                ActionRow(listOf(StringSelect("pick", listOf(SelectOption("One", "1", default = true), SelectOption("Two", "2"))))),
            ),
            allowedMentions = AllowedMentions.only(users = setOf(Snowflake(1))),
            silent = true,
        )
        val data = JdaMapping.create(message)
        assertFalse(data.isUsingComponentsV2)
        assertTrue(data.isSuppressedNotifications)
        assertEquals("Hi <@1>", data.content)
        assertEquals(0xED4245, data.embeds.single().colorRaw)
        assertEquals(setOf("1"), data.mentionedUsers)
        assertTrue(data.allowedMentions.isEmpty())
        val sculk = DiscordJson.encode(message)
        val jda = parse(data.toData().toString()) as JsonObject
        assertEquals(normalise(sculk["components"] as JsonElement), normalise(jda["components"] as JsonElement))
    }

    @Test
    fun `a modal maps labels around text radio checkbox group and checkbox inputs`() {
        val modal = Modal(
            "report",
            "Report a player",
            listOf(
                TextDisplay("Tell staff what happened."),
                Label(
                    "Who",
                    TextInput("who", TextInputStyle.SHORT, maxLength = 16, placeholder = "Player name"),
                    description = "Their in-game name",
                ),
                Label(
                    "Reason",
                    RadioGroup("reason", listOf(ChoiceOption("grief", "Griefing"), ChoiceOption("chat", "Chat abuse", default = true))),
                ),
                Label(
                    "Evidence",
                    CheckboxGroup(
                        "evidence",
                        listOf(ChoiceOption("video", "Video"), ChoiceOption("logs", "Logs")),
                        minValues = 1,
                        maxValues = 2,
                    ),
                ),
                Label("Urgent", Checkbox("urgent", default = true)),
            ),
        )
        val jda = parse(JdaMapping.modal(modal).toData().toString())
        assertEquals(normalise(DiscordJson.encode(modal)), normalise(jda))
    }

    @Test
    fun `slash and context menu commands map with options choices permissions and contexts`() {
        val slash = SlashCommand(
            "punish",
            "Punish a player",
            listOf(
                CommandOption.Subcommand(
                    "ban",
                    "Ban a player",
                    listOf(
                        CommandOption.User("player", "Who", required = true),
                        CommandOption.Text("reason", "Why", choices = listOf(Choice("Cheating", "cheating"))),
                        CommandOption.Integer("days", "How long", min = 1, max = 365),
                    ),
                ),
                CommandOption.SubcommandGroup("history", "History", listOf(CommandOption.Subcommand("show", "Show history"))),
            ),
            defaultPermissions = DiscordPermissions.BAN_MEMBERS and DiscordPermissions.MODERATE_MEMBERS,
            contexts = setOf(InteractionContext.GUILD),
        )
        val data = parse(JdaMapping.command(slash).toData().toString()) as JsonObject
        assertEquals("punish", (data["name"] as JsonPrimitive).content)
        assertEquals(((1L shl 2) or (1L shl 40)).toString(), (data["default_member_permissions"] as JsonPrimitive).content)
        assertEquals(listOf("0"), (data["contexts"] as JsonArray).map { (it as JsonPrimitive).content })
        val options = data["options"].toString()
        assertTrue(""""name":"ban"""" in options && """"name":"history"""" in options, options)
        assertTrue(""""min_value":1""" in options && """"max_value":365""" in options, options)
        assertTrue(""""name":"Cheating","value":"cheating"""" in options, options)
        val menu = parse(
            JdaMapping.command(ContextMenuCommand(ContextMenuCommand.Target.USER, "Report user")).toData().toString(),
        ) as JsonObject
        assertEquals(2, (menu["type"] as JsonPrimitive).intOrNull)
    }

    @Test
    fun `an interactive button on a section maps as the section's accessory`() {
        val message = ComponentsMessage(
            listOf(
                studio.sculk.discord.Section(
                    listOf(TextDisplay("Accept the rules?")),
                    InteractiveButton("rules:accept", "Accept", ButtonStyle.SUCCESS),
                ),
            ),
        )
        val jda = parse(JdaMapping.create(message).toData().toString()) as JsonObject
        assertEquals(normalise(DiscordJson.encode(message)["components"] as JsonElement), normalise(jda["components"] as JsonElement))
    }
}
