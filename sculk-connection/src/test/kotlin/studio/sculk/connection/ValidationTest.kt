package studio.sculk.connection

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class ValidationTest {
    private val plain = PlainTextComponentSerializer.plainText()

    @Test
    fun `host names, IPv4 and IPv6 literals are valid transfer targets`() {
        assertEquals("play.example.net:25565", TransferTarget.of("play.example.net").getOrThrow().toString())
        assertEquals("127.0.0.1:25566", TransferTarget.of("127.0.0.1", 25566).getOrThrow().toString())
        assertEquals("[::1]:25565", TransferTarget.of("[::1]").getOrThrow().toString())
    }

    @Test
    fun `a malformed host or an out of range port is refused`() {
        listOf("", "bad host", "evil.com/path", "-leading.example", "a\u0000b", "x".repeat(300)).forEach { host ->
            assertInstanceOf(SculkFailure.InvalidInput::class.java, TransferTarget.of(host), host)
        }
        assertInstanceOf(SculkFailure.InvalidInput::class.java, TransferTarget.of("example.net", 0))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, TransferTarget.of("example.net", 65_536))
    }

    @Test
    fun `links accept only absolute http and https URLs`() {
        val built = ServerLinks.builder()
            .link(LinkType.WEBSITE, "https://sculk.studio")
            .link(Component.text("Store"), "http://store.example.net/shop")
            .build().getOrThrow()
        assertEquals(2, built.links.size)
        listOf("file:///etc/passwd", "javascript:alert(1)", "minecraft://x", "/relative", "https://", "not a url").forEach { url ->
            assertInstanceOf(SculkFailure.InvalidInput::class.java, ServerLinks.builder().link(LinkType.NEWS, url).build(), url)
        }
    }

    @Test
    fun `a MOTD line prints a value's tags instead of obeying them`() {
        val motd = Motd().render(listOf("<gold>Welcome, <name>", "<gray><count> online"), mapOf("name" to "<red>evil</red>", "count" to 3))
        assertEquals("Welcome, <red>evil</red>\n3 online", plain.serialize(motd))
    }

    @Test
    fun `a centred MOTD line is padded towards the middle of the list`() {
        val motd = Motd().render(listOf("Sculk"), centred = true)
        val text = plain.serialize(motd)
        assertTrue(text.startsWith("    ") && text.trimStart() == "Sculk", "'$text'")
    }

    @Test
    fun `a MOTD has at most two lines`() {
        assertThrows<IllegalArgumentException> { Motd().render(listOf("a", "b", "c")) }
    }

    @Test
    fun `a 64 pixel PNG is a favicon and anything else is refused`() {
        val icon = Favicon.png(png(64, 64)).getOrThrow()
        assertTrue(icon.dataUri.startsWith("data:image/png;base64,"))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, Favicon.png(png(32, 32)))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, Favicon.png("not a png at all, really".toByteArray()))
    }

    private fun png(width: Int, height: Int): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()
}
