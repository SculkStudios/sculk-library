package studio.sculk.text

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import java.util.Locale

@OptIn(SculkExperimental::class)
class MessagesTest {
    private val plain = PlainTextComponentSerializer.plainText()

    @Test
    fun `mm renders a template with its values`() {
        assertEquals("Balance: 12", plain.serialize("<primary>Balance: <balance>".mm("balance" to 12)))
    }

    @Test
    fun `mm prints markup in a value instead of obeying it`() {
        assertEquals("Hi <red>Admin", plain.serialize("Hi <name>".mm("name" to "<red>Admin")))
    }

    @Test
    fun `send delivers the rendered template to the audience`() {
        val received = mutableListOf<Component>()
        val audience =
            object : Audience {
                override fun sendMessage(message: Component) {
                    received += message
                }
            }
        audience.send("<muted>Welcome back, visit <visits>.", "visits" to 3)
        assertEquals(listOf("Welcome back, visit 3."), received.map(plain::serialize))
    }

    // A resolver that is not a plain map of placeholders, as a placeholder registry's is.
    private val balance = object : TagResolver {
        override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? =
            if (name == "balance") Tag.selfClosingInserting(Component.text("<bold>12")) else null

        override fun has(name: String): Boolean = name == "balance"
    }

    @Test
    fun `send fills a template from a tag resolver`() {
        val received = Recipient(null)
        received.send("<primary>Balance: <balance>", balance)
        assertEquals(listOf("Balance: <bold>12"), received.received)
    }

    @Test
    fun `send with a tag resolver still prints markup in a value instead of obeying it`() {
        val received = Recipient(null)
        received.send("<balance> for <name>", balance, "name" to "<red>Admin")
        assertEquals(listOf("<bold>12 for <red>Admin"), received.received)
    }

    @Test
    fun `a value wins over a tag of the same name from the resolver`() {
        val placeholders = TagResolver.resolver(balance, Placeholder.unparsed("name", "resolver"))
        assertEquals("1 value", plain.serialize("<balance> <name>".mm(placeholders, "balance" to 1, "name" to "value")))
    }

    @Test
    fun `a resolver tag named like a theme style takes that name for the render`() {
        val value = Placeholder.unparsed("value", "42")
        assertEquals("42", plain.serialize("<value>".mm(value)))
    }

    private val messages = Translations.of(
        Locale.ENGLISH,
        mapOf(
            Locale.ENGLISH to mapOf(
                "shop.bought" to "<primary>You bought <item>.",
                "shop.coins.one" to "<count> coin",
                "shop.coins.other" to "<count> coins",
            ),
            Locale.of("nl") to mapOf(
                "shop.bought" to "<primary>Je kocht <item>.",
                "shop.coins.one" to "<count> munt",
                "shop.coins.other" to "<count> munten",
            ),
        ),
    )

    private class Recipient(private val locale: Locale?) : Audience {
        val received = mutableListOf<String>()

        override fun sendMessage(message: Component) {
            received += PlainTextComponentSerializer.plainText().serialize(message)
        }

        override fun pointers(): Pointers = Pointers.builder().apply { locale?.let { withStatic(Identity.LOCALE, it) } }.build()
    }

    @Test
    fun `sendKey renders the key in the recipient's own locale`() {
        val dutch = Recipient(Locale.of("nl", "BE"))
        dutch.sendKey(messages, "shop.bought", "item" to "Ruby")
        assertEquals(listOf("Je kocht Ruby."), dutch.received)
    }

    @Test
    fun `sendKey renders each member of a forwarding audience in their own locale`() {
        val english = Recipient(Locale.UK)
        val dutch = Recipient(Locale.of("nl"))
        val console = Recipient(null)
        Audience.audience(english, Audience.audience(dutch, console)).sendKey(messages, "shop.bought", "item" to "Ruby")
        assertEquals(listOf("You bought Ruby."), english.received)
        assertEquals(listOf("Je kocht Ruby."), dutch.received)
        assertEquals(listOf("You bought Ruby."), console.received)
    }

    @Test
    fun `sendKey prints markup in a value instead of obeying it`() {
        val english = Recipient(Locale.ENGLISH)
        english.sendKey(messages, "shop.bought", "item" to "<red>Ruby")
        assertEquals(listOf("You bought <red>Ruby."), english.received)
    }

    @Test
    fun `sendKey sends a key no bundle has as its own name`() {
        val english = Recipient(Locale.ENGLISH)
        english.sendKey(messages, "shop.<bold>missing")
        assertEquals(listOf("shop.<bold>missing"), english.received)
    }

    @Test
    fun `sendPlural picks each recipient's form for the count`() {
        val english = Recipient(Locale.ENGLISH)
        val dutch = Recipient(Locale.of("nl"))
        val both = Audience.audience(english, dutch)
        both.sendPlural(messages, "shop.coins", 1)
        both.sendPlural(messages, "shop.coins", 5)
        assertEquals(listOf("1 coin", "5 coins"), english.received)
        assertEquals(listOf("1 munt", "5 munten"), dutch.received)
    }
}
