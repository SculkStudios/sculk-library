package studio.sculk.discord

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkResult
import studio.sculk.failureOrNull

class MessageTest {
    private fun problems(message: DiscordMessage): List<String> =
        (message.validate().failureOrNull() as? DiscordFailure.Invalid)?.problems ?: emptyList()

    private fun golden(name: String) = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/golden/$name")).readText())

    @Test
    fun `the premium status post serialises to the golden Components V2 payload`() {
        val message = premiumStatus("Sculk_SMP", 42, "26.3", EXAMPLE_TIME)
        assertInstanceOf(SculkResult.Success::class.java, message.validate())
        assertEquals(golden("premium-status.json"), DiscordJson.encode(message))
    }

    @Test
    fun `a value is escaped so markdown mentions and links in it are printed not obeyed`() {
        val hostile = "**bold** @everyone <@123> [click](https://evil.example) # heading `code` :skull:"
        val rendered = DiscordMarkdown.render("Player: <name>", "name" to hostile).source
        assertEquals(
            "Player: \\*\\*bold\\*\\* \\@everyone \\<\\@123\\> \\[click\\]\\(https\\://evil\\.example\\) \\# heading \\`code\\` \\:skull\\:",
            rendered,
        )
        assertEquals("\\\\n", DiscordMarkdown.escape("\\n"))
        assertEquals("\\-\\# small", DiscordMarkdown.escape("-# small"))
    }

    @Test
    fun `built markdown is inserted as built and a placeholder without a value stays as written`() {
        val mention = DiscordMarkdown.user(Snowflake(42))
        assertEquals("<@42> won <prize>", DiscordMarkdown.render("<who> won <prize>", "who" to mention).source)
        assertEquals("a  b", DiscordMarkdown.render("a <gone> b", "gone" to null).source)
        assertThrows<IllegalArgumentException> { DiscordMarkdown.render("<Name>", "Name" to "x") }
        assertThrows<IllegalArgumentException> { DiscordMarkdown.render("<a>", "a" to "x", "a" to "y") }
    }

    @Test
    fun `a link with an unsafe target renders its escaped label alone`() {
        assertEquals(
            "[the \\*store\\*](<https://example.com/a%28b%29>)",
            DiscordMarkdown.link("the *store*", "https://example.com/a(b)").source,
        )
        assertEquals("click", DiscordMarkdown.link("click", "javascript:alert(1)").source)
        assertEquals("`aˋb`", DiscordMarkdown.code("a`b").source)
    }

    @Test
    fun `validation reports every problem with its path rather than the first`() {
        val tooLong = "x".repeat(4001)
        val message = ComponentsMessage(
            listOf(
                Container(
                    listOf(
                        TextDisplay(tooLong),
                        Section(List(4) { TextDisplay("t") }, Thumbnail(MediaItem("ftp://example.com/a.png"))),
                        ActionRow(List(6) { InteractiveButton("b$it", "B") }),
                        MediaGallery(emptyList()),
                    ),
                    accentColor = 0x1000000,
                ),
            ),
        )
        val found = problems(message)
        assertTrue(found.any { "accent colour" in it }, found.toString())
        assertTrue(found.any { "components[0].children[0] (text) is 4001 characters" in it }, found.toString())
        assertTrue(found.any { "(section) has 4 texts" in it }, found.toString())
        assertTrue(found.any { "URL is not http, https or attachment://" in it }, found.toString())
        assertTrue(found.any { "has 6 buttons, at most 5" in it }, found.toString())
        assertTrue(found.any { "(gallery) has 0 items" in it }, found.toString())
        assertTrue(found.any { "text displays hold" in it }, found.toString())
    }

    @Test
    fun `a message of more than forty components is refused`() {
        val rows = List(9) { row -> ActionRow(List(5) { InteractiveButton("r$row-b$it", "B") }) }
        assertTrue(problems(ComponentsMessage(rows)).any { "components, at most 40" in it })
        assertTrue(problems(ComponentsMessage(rows.take(6))).isEmpty())
    }

    @Test
    fun `custom ids and component ids must be unique within a message`() {
        val message = ComponentsMessage(
            listOf(
                ActionRow(listOf(InteractiveButton("same", "A", id = 7), InteractiveButton("same", "B", id = 7))),
            ),
        )
        val found = problems(message)
        assertTrue(found.any { "custom id 'same' is used twice" in it }, found.toString())
        assertTrue(found.any { "id 7 is used twice" in it }, found.toString())
    }

    @Test
    fun `a select fills its row and its choices fit its options`() {
        val select = StringSelect("pick", listOf(SelectOption("One", "1")), maxValues = 2)
        val found = problems(ComponentsMessage(listOf(ActionRow(listOf(select, InteractiveButton("x", "X"))))))
        assertTrue(found.any { "a select fills its row" in it }, found.toString())
        assertTrue(found.any { "allows 2 choices of 1 options" in it }, found.toString())
    }

    @Test
    fun `a file component must name a file attached to the message`() {
        val missing = ComponentsMessage(listOf(FileDisplay("report.txt")))
        assertTrue(problems(missing).any { "'report.txt', which is not attached" in it })
        val attached =
            ComponentsMessage(listOf(FileDisplay("report.txt")), attachments = listOf(DiscordAttachment("report.txt", byteArrayOf(1))))
        assertTrue(problems(attached).isEmpty())
        val attachments = DiscordJson.encode(attached)["attachments"]
        assertEquals("""[{"id":0,"filename":"report.txt"}]""", attachments.toString())
    }

    @Test
    fun `classic messages check content and embed limits including the six thousand total`() {
        val fields = List(25) { EmbedField("n$it", "v".repeat(1024)) }
        val message = ClassicMessage(content = "c".repeat(2001), embeds = listOf(Embed(title = "t", fields = fields)))
        val found = problems(message)
        assertTrue(found.any { "content is 2001 characters, at most 2000" in it }, found.toString())
        assertTrue(found.any { "embeds hold" in it && "at most 6000" in it }, found.toString())
        assertTrue(problems(ClassicMessage()).any { "no content" in it })
    }

    @Test
    fun `nobody is pinged unless the message says who may be`() {
        val json = DiscordJson.encode(ClassicMessage(content = "<@1> hi"))
        assertEquals("""{"parse":[]}""", json["allowed_mentions"].toString())
        val only = DiscordJson.encode(ClassicMessage("hi", allowedMentions = AllowedMentions.only(users = setOf(Snowflake(1)))))
        assertEquals("""{"parse":[],"users":["1"]}""", only["allowed_mentions"].toString())
    }

    @Test
    fun `a modal with radio and checkbox groups serialises to labels around each input`() {
        val modal = Modal(
            "report",
            "Report a player",
            listOf(
                Label("Who", TextInput("who", maxLength = 16)),
                Label("Reason", RadioGroup("reason", listOf(ChoiceOption("grief", "Griefing"), ChoiceOption("chat", "Chat abuse")))),
                Label(
                    "Evidence",
                    CheckboxGroup(
                        "evidence",
                        listOf(ChoiceOption("video", "Video"), ChoiceOption("logs", "Logs")),
                        minValues = 0,
                        required = false,
                    ),
                ),
                Label("Urgent", Checkbox("urgent")),
            ),
        )
        assertInstanceOf(SculkResult.Success::class.java, modal.validate())
        val json = DiscordJson.encode(modal).toString()
        assertEquals(
            """{"custom_id":"report","title":"Report a player","components":[""" +
                """{"type":18,"label":"Who","component":{"type":4,"custom_id":"who","style":1,"max_length":16,"required":true}},""" +
                """{"type":18,"label":"Reason","component":{"type":21,"custom_id":"reason",""" +
                """"options":[{"value":"grief","label":"Griefing"},""" +
                """{"value":"chat","label":"Chat abuse"}],"required":true}},""" +
                """{"type":18,"label":"Evidence","component":{"type":22,"custom_id":"evidence",""" +
                """"options":[{"value":"video","label":"Video"},""" +
                """{"value":"logs","label":"Logs"}],"min_values":0,"required":false}},""" +
                """{"type":18,"label":"Urgent","component":{"type":23,"custom_id":"urgent"}}]}""",
            json,
        )
    }

    @Test
    fun `a modal refuses a one-option radio group a required empty checkbox group and a long title`() {
        val modal = Modal(
            "m",
            "t".repeat(46),
            listOf(
                Label("A", RadioGroup("a", listOf(ChoiceOption("x", "X")))),
                Label("B", CheckboxGroup("b", listOf(ChoiceOption("x", "X")), minValues = 0)),
            ),
        )
        val found = (modal.validate().failureOrNull() as DiscordFailure.Invalid).problems
        assertTrue(found.any { "modal title is 46 characters" in it }, found.toString())
        assertTrue(found.any { "has 1 options, 2 to 10 allowed" in it }, found.toString())
        assertTrue(found.any { "is required but allows no choice" in it }, found.toString())
    }

    @Test
    fun `snowflakes print unsigned and parse only decimal ids`() {
        assertEquals("18446744073709551615", Snowflake(-1).toString())
        assertEquals(Snowflake(-1), Snowflake.parseOrNull("18446744073709551615"))
        assertEquals(null, Snowflake.parseOrNull("12a"))
        assertEquals(null, Snowflake.parseOrNull("-1"))
    }
}
