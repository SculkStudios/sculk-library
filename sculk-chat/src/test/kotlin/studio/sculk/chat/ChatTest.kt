package studio.sculk.chat

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.chat.testing.FakeChat
import studio.sculk.chat.testing.FakeChatPlayer
import studio.sculk.isSuccess
import studio.sculk.permission.Permission
import studio.sculk.testkit.FakeClock
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class ChatTest {
    private val plain = PlainTextComponentSerializer.plainText()
    private val alex = FakeChatPlayer(UUID(0, 1), "Alex")
    private val sam = FakeChatPlayer(UUID(0, 2), "Sam")
    private val staffer = FakeChatPlayer(UUID(0, 3), "Mod", permissions = setOf("chat.staff"))
    private val staff = Permission("chat.staff")

    private fun Component.flatten(): List<Component> = listOf(this) + children().flatMap { it.flatten() }

    private fun chatWith(vararg players: FakeChatPlayer, chat: FakeChat = FakeChat()): FakeChat = chat.also { players.forEach(it::connect) }

    @Test
    fun `each viewer sees the message in the template chosen for them`() {
        val format = ChatFormat { _, viewer ->
            if (viewer?.hasPermission("chat.staff") ==
                true
            ) {
                "[S] <sender_name>: <message>"
            } else {
                "<sender_name>: <message>"
            }
        }
        val chat = chatWith(alex, sam, staffer, chat = FakeChat(ChatChannel("global", format)))
        val delivery = chat.chat(alex.id, "hello")
        assertEquals("Alex: hello", plain.serialize(delivery.seen.getValue(sam.id)))
        assertEquals("[S] Alex: hello", plain.serialize(delivery.seen.getValue(staffer.id)))
        assertEquals("Alex: hello", plain.serialize(delivery.seen.getValue(null)))
    }

    @Test
    fun `a score change before or after a viewer reads it cannot put a different score under that cache key`() {
        for (updateFirst in listOf(true, false)) {
            val paused = CountDownLatch(1)
            val resume = CountDownLatch(1)
            var score = 5
            val formats = mutableListOf<UUID?>()
            val reads = mutableListOf<UUID?>()
            val format = ChatFormat { _, viewer ->
                formats += viewer?.id
                "<points> <message>"
            }
            val channel = ChatChannel(
                "global",
                format,
                values = ChatValues { _, viewer ->
                    reads += viewer?.id
                    val before = score
                    if (viewer === alex) {
                        paused.countDown()
                        check(resume.await(5, TimeUnit.SECONDS))
                        mapOf("points" to if (updateFirst) score else before)
                    } else {
                        mapOf("points" to 5)
                    }
                },
            )
            val chat = chatWith(alex, sam, chat = FakeChat(channel))
            val delivery = CompletableFuture.supplyAsync { chat.chat(alex.id, "hi") }
            try {
                assertTrue(paused.await(5, TimeUnit.SECONDS))
                score = 6
            } finally {
                resume.countDown()
            }
            val seen = delivery.get(5, TimeUnit.SECONDS).seen
            assertEquals(if (updateFirst) "6 hi" else "5 hi", plain.serialize(seen.getValue(alex.id)))
            assertEquals("5 hi", plain.serialize(seen.getValue(sam.id)))
            assertEquals("5 hi", plain.serialize(seen.getValue(null)))
            assertEquals(seen.keys.toList(), formats)
            assertEquals(seen.keys.toList(), reads)
        }
    }

    @Test
    fun `a channel with a read permission reaches only its readers`() {
        val chat = chatWith(alex, staffer, chat = FakeChat(channels = listOf(ChatChannel("staff", read = staff, speak = staff))))
        assertTrue(chat.join(alex.id, "staff") is SculkFailure.InvalidInput)
        assertTrue(chat.focus(staffer.id, "staff").isSuccess)
        val delivery = chat.chat(staffer.id, "secret")
        assertEquals(setOf(staffer.id, null), delivery.seen.keys)
        assertEquals("You are not in staff.", chat.speak(alex.id, "hi", "staff").let { (it as SculkFailure.InvalidInput).received })
    }

    @Test
    fun `a player's markup is printed and never obeyed`() {
        val chat = chatWith(alex, sam)
        val attempts = listOf(
            "<click:run_command:/op Alex>free diamonds</click>",
            "<hover:show_text:'hi'>x</hover>",
            "<insert:/op>x",
            "<selector:@a>",
            "<nbt:block:'0 0 0':Items>",
            "<score:Alex:kills>",
            "<red>red</red> &cand &lcodes",
            "<newline>two",
        )
        for (attempt in attempts) {
            val seen = chat.chat(alex.id, attempt).seen.getValue(sam.id)
            assertEquals("Alex: $attempt", plain.serialize(seen), attempt)
            assertTrue(seen.flatten().all { it.clickEvent() == null && it.hoverEvent() == null && it.insertion() == null }, attempt)
            assertTrue(seen.flatten().none { it.color() == NamedTextColor.RED }, attempt)
        }
    }

    @Test
    fun `section signs control characters and lone surrogates are removed before anything sees the text`() {
        val chat = chatWith(alex, sam)
        val seen = chat.chat(alex.id, "§chi\u0000\u0007 there\uD800").seen.getValue(sam.id)
        assertEquals("Alex: chi there", plain.serialize(seen))
    }

    @Test
    fun `players with the formatting permission get the safe tags only`() {
        val styled = FakeChatPlayer(UUID(0, 9), "Styled", permissions = setOf("chat.format"))
        val chat = chatWith(styled, sam, chat = FakeChat(settings = ChatSettings(formatting = Permission("chat.format"))))
        val seen = chat.chat(styled.id, "<red>red</red> <click:run_command:/op me>click</click>").seen.getValue(sam.id)
        assertTrue(seen.flatten().any { it.color() == NamedTextColor.RED })
        assertTrue(seen.flatten().all { it.clickEvent() == null })
        assertTrue(plain.serialize(seen).endsWith("red <click:run_command:/op me>click</click>"), plain.serialize(seen))
    }

    @Test
    fun `a message longer than the limit is blocked whatever fired the event`() {
        val chat = chatWith(alex, sam)
        assertNotNull(chat.chat(alex.id, "a".repeat(257)).blocked)
        assertNull(chat.chat(alex.id, "a".repeat(256)).blocked)
        assertNotNull(chat.chat(alex.id, "   ").blocked)
    }

    @Test
    fun `a mention is highlighted for the mentioned player alone`() {
        val chat = chatWith(alex, sam, staffer)
        val delivery = chat.chat(alex.id, "hey @sam, look")
        assertEquals(setOf(sam.id), delivery.mentioned)
        val forSam = delivery.seen.getValue(sam.id)
        assertTrue(forSam.flatten().any { it.color() == NamedTextColor.YELLOW && plain.serialize(it) == "@sam" }, "$forSam")
        assertTrue(delivery.seen.getValue(staffer.id).flatten().none { it.color() == NamedTextColor.YELLOW })
        assertEquals("Alex: hey @sam, look", plain.serialize(forSam))
    }

    @Test
    fun `a player vanished from the sender cannot be mentioned`() {
        val hidden = FakeChatPlayer(UUID(0, 7), "Ghost", hiddenFrom = setOf(alex.id))
        val chat = chatWith(alex, hidden)
        assertTrue(chat.chat(alex.id, "@Ghost are you there").mentioned.isEmpty())
    }

    @Test
    fun `mentions are bounded per message and per sender`() {
        val others = (10L..20L).map { FakeChatPlayer(UUID(0, it), "P$it") }
        val chat =
            chatWith(
                alex,
                *others.toTypedArray(),
                chat = FakeChat(settings = ChatSettings(mentions = MentionSettings(maxPerMessage = 2, perSender = 3))),
            )
        assertEquals(2, chat.chat(alex.id, others.joinToString(" ") { "@${it.name}" }).mentioned.size)
        assertEquals(1, chat.chat(alex.id, "@P15 @P16 again").mentioned.size)
        assertTrue(chat.chat(alex.id, "@P17 once more").mentioned.isEmpty())
    }

    @Test
    fun `a blocking filter stops the message and later filters never run`() {
        val chat = chatWith(alex, sam)
        var later = 0
        chat.filter({ input -> if ("badword" in input.text) FilterResult.Block("Watch your language.") else FilterResult.Allow }, order = 0)
        chat.filter({
            later++
            FilterResult.Allow
        }, order = 1)
        assertEquals("Watch your language.", chat.chat(alex.id, "a badword here").blocked)
        assertEquals(0, later)
        assertNull(chat.chat(alex.id, "fine").blocked)
        assertEquals(1, later)
    }

    @Test
    fun `a rewrite reaches every viewer and a flag reaches the moderation hook`() {
        val chat = chatWith(alex, sam)
        val flagged = mutableListOf<FlaggedMessage>()
        chat.onFlag { flagged += it }
        chat.filter({ input -> FilterResult.Rewrite(ChatFilters.mask(input.text, listOf(0..3)), "mask") })
        chat.filter({ FilterResult.Flag("suspicious") })
        val delivery = chat.chat(alex.id, "darn it")
        assertTrue(delivery.rewritten)
        assertEquals("Alex: **** it", plain.serialize(delivery.seen.getValue(sam.id)))
        assertEquals(listOf("suspicious"), flagged.single().reasons)
        assertTrue(flagged.single().delivered)
    }

    @Test
    fun `a filter that throws fails closed and is reported`() {
        val chat = chatWith(alex, sam)
        chat.filter({ error("broken") })
        assertNotNull(chat.chat(alex.id, "hi").blocked)
        assertTrue(chat.warnings.any { "broken" in it })
    }

    @Test
    fun `a muted player is told why and nobody sees the message`() {
        val chat = chatWith(alex, sam)
        chat.mute { player -> if (player.id == alex.id) "You are muted for 5 minutes." else null }
        assertEquals("You are muted for 5 minutes.", chat.chat(alex.id, "hi").blocked)
        assertNull(chat.chat(sam.id, "hi").blocked)
        chat.mute { error("database down") }
        assertEquals("Your message could not be checked.", chat.chat(sam.id, "hi").blocked)
        assertEquals("You are muted.", plain.serialize(chat.blockedNotice("You are muted.")))
    }

    @Test
    fun `anti spam blocks bursts and repeats and calms shouting and floods`() {
        val clock = FakeClock()
        val chat = chatWith(alex, sam)
        chat.filter(ChatFilters.antiSpam(AntiSpam(messages = 3, repeats = 1), clock))
        assertNull(chat.chat(alex.id, "one").blocked)
        assertEquals("You already said that.", chat.chat(alex.id, "ONE").blocked)
        assertEquals("Alex: this is very loud", plain.serialize(chat.chat(alex.id, "THIS IS VERY LOUD").seen.getValue(sam.id)))
        assertEquals("Alex: noooo", plain.serialize(chat.chat(alex.id, "noooooooooooo").seen.getValue(sam.id)))
        assertNotNull(chat.chat(alex.id, "four").blocked)
        clock.advance(6.seconds)
        assertNull(chat.chat(alex.id, "five").blocked)
    }

    @Test
    fun `links and addresses are masked unless allowed`() {
        val chat = chatWith(alex, sam)
        chat.filter(ChatFilters.links(allowed = setOf("sculk.studio")))
        val seen = { text: String -> plain.serialize(chat.chat(alex.id, text).seen.getValue(sam.id)).removePrefix("Alex: ") }
        assertEquals("join ************ now", seen("join evil.example now"))
        assertEquals("ip " + "*".repeat(15), seen("ip 127.0.0.1:25565"))
        assertEquals("see (" + "*".repeat(18) + ")", seen("see (https://x.io/a?b=c)"))
        assertEquals("docs at https://docs.sculk.studio/x", seen("docs at https://docs.sculk.studio/x"))
        assertEquals("e.g. a sentence. Fine", seen("e.g. a sentence. Fine"))
        assertEquals("*".repeat(34), seen("https://sculk.studio@evil.example/"))
        assertEquals("*".repeat(25), seen("sculk.studio@evil.example"))
        assertEquals("*".repeat(15), seen("go:evil.example"))
        assertEquals("*".repeat(17), seen("evil.example:join"))
        assertEquals("*".repeat(25), seen("evil.example:sculk.studio"))
        assertEquals("sculk.studio:25565 note:this", seen("sculk.studio:25565 note:this"))
        assertEquals("mail steve@evil.example at 12:30", seen("mail steve@evil.example at 12:30"))
        assertEquals("https://steve@sculk.studio:443/x", seen("https://steve@sculk.studio:443/x"))
    }

    @Test
    fun `the link filter can block instead`() {
        val chat = chatWith(alex, sam)
        chat.filter(ChatFilters.links(block = true))
        assertNotNull(chat.chat(alex.id, "go to www.example.com").blocked)
    }

    @Test
    fun `filters stay fast on the longest and most hostile messages`() {
        val chat = chatWith(alex, sam, chat = FakeChat(settings = ChatSettings(maxLength = ChatSettings.MAX_LENGTH)))
        chat.filter(ChatFilters.antiSpam(AntiSpam(messages = 1000, repeats = 0)))
        chat.filter(ChatFilters.links())
        val hostile = listOf(
            "á̂̃".repeat(1024),
            "@".repeat(4096),
            "<".repeat(4096),
            "a.".repeat(2048),
            "😀".repeat(2048),
        )
        val started = System.nanoTime()
        hostile.forEach { chat.chat(alex.id, it) }
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue(millis < 2_000, "took $millis ms")
    }

    @Test
    fun `range recipients reach only nearby players in the same world`() {
        val near = FakeChatPlayer(UUID(0, 4), "Near", position = ChatPosition("world", 10.0, 64.0, 0.0))
        val far = FakeChatPlayer(UUID(0, 5), "Far", position = ChatPosition("world", 500.0, 64.0, 0.0))
        val nether = FakeChatPlayer(UUID(0, 6), "Nether", position = ChatPosition("nether", 0.0, 64.0, 0.0))
        val chat = chatWith(alex, near, far, nether, chat = FakeChat(ChatChannel("local", recipients = Recipients.range(50.0))))
        assertEquals(setOf(alex.id, near.id, null), chat.chat(alex.id, "hi").seen.keys)
    }

    @Test
    fun `cached values fill the format without blocking`() {
        val chat = chatWith(alex, sam, chat = FakeChat(ChatChannel("global", ChatFormat.of("[<rank>] <sender_name>: <message>"))))
        chat.values.set(alex.id, "rank", "<red>Admin")
        assertEquals("[<red>Admin] Alex: hi", plain.serialize(chat.chat(alex.id, "hi").seen.getValue(sam.id)))
    }

    @Test
    fun `an unsigned message cannot be deleted from clients`() {
        val chat = chatWith(alex, sam)
        chat.chat(alex.id, "hi")
        val record = chat.recent().single()
        assertFalse(record.signed)
        assertTrue(chat.delete(record) is SculkFailure.UnsupportedCapability)
        assertEquals(0, chat.deleteRecent(alex.id))
    }

    @Test
    fun `cross server channels relay what was said and show what arrives`() {
        val chat = chatWith(alex, sam, chat = FakeChat(ChatChannel("global", crossServer = true)))
        val relayed = mutableListOf<RelayedChat>()
        chat.relay { relayed += it }
        chat.chat(alex.id, "hello network")
        assertEquals("hello network", relayed.single().text)
        assertTrue(chat.receive(RelayedChat("global", UUID(1, 1), "Remote", "hi§c back")).isSuccess)
        assertTrue(chat.receive(RelayedChat("nope", UUID(1, 1), "Remote", "x")) is SculkFailure.InvalidInput)
    }

    @Test
    fun `leaving a channel returns the focus to the default`() {
        val chat = chatWith(alex, chat = FakeChat(channels = listOf(ChatChannel("trade"))))
        chat.focus(alex.id, "trade")
        assertEquals("trade", chat.focused(alex.id).name)
        chat.leave(alex.id, "trade")
        assertEquals("global", chat.focused(alex.id).name)
        assertEquals(setOf("global"), chat.memberships(alex.id))
    }
}
