package studio.sculk.miniplaceholders

import io.github.miniplaceholders.api.Expansion
import io.github.miniplaceholders.api.MiniPlaceholders
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.miniplaceholders.testing.FakeMiniPlaceholders
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.testkit.FakeExecutor
import studio.sculk.text.Text
import java.util.UUID

class MiniPlaceholdersTest {
    private val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }
    private val registry = PlaceholderRegistry(scope)
    private val bridge = miniPlaceholders().getOrThrow()
    private val text = Text.DEFAULT
    private val mini = MiniMessage.miniMessage()
    private val steve = Named("Steve")
    private val alex = Named("Alex")
    private val cleanup = mutableListOf<() -> Unit>()

    @AfterEach
    fun unregister() {
        cleanup.forEach { it() }
    }

    @Test
    fun `an exported placeholder resolves through MiniPlaceholders as the same tag`() {
        registry.global("shop:open") { "yes" }
        registry.audience("shop:owner") { (audience as Named).name }
        export("shop")

        assertEquals("Open: yes", mini.deserialize("Open: <shop_open>", MiniPlaceholders.globalPlaceholders()).plain())
        assertEquals("Owner: Steve", mini.deserialize("Owner: <shop_owner>", steve, MiniPlaceholders.audiencePlaceholders()).plain())
    }

    @Test
    fun `an exported relational placeholder sees the audience as viewer and the relational audience as target`() {
        registry.relational("team:pair") { "${(viewer as Named).name}->${(target as Named).name}" }
        export("team")

        val pair = io.github.miniplaceholders.api.types.RelationalAudience(steve, alex)
        assertEquals("Steve->Alex", mini.deserialize("<team_rel_pair>", pair, MiniPlaceholders.relationalPlaceholders()).plain())
    }

    @Test
    fun `an exported value a player wrote stays text`() {
        registry.audience("chat:nick") { "<red>evil" }
        export("chat")
        assertEquals("<red>evil", mini.deserialize("<chat_nick>", steve, MiniPlaceholders.audiencePlaceholders()).plain())
    }

    @Test
    fun `another expansion's placeholders render in Sculk templates for the audience given`() {
        val expansion = Expansion.builder("people")
            .globalPlaceholder("count") { _, _ -> Tag.selfClosingInserting(Component.text(2)) }
            .audiencePlaceholder("name") { audience, _, _ -> Tag.selfClosingInserting(Component.text((audience as Named).name)) }
            .relationalPlaceholder("between") { one, other, _, _ ->
                Tag.selfClosingInserting(Component.text("${(one as Named).name}/${(other as Named).name}"))
            }
            .build()
        expansion.register()
        cleanup += expansion::unregister

        assertEquals("2", text.render("<people_count>", bridge.resolver()).plain())
        assertEquals("Steve", text.render("<people_name>", bridge.resolver(steve)).plain())
        assertEquals("Steve/Alex", text.render("<people_rel_between>", bridge.resolver(steve, alex)).plain())
        assertEquals("<people_name>", text.render("<people_name>", bridge.resolver()).plain())
    }

    @Test
    fun `an imported nickname carrying a click tag renders as literal text with no click event`() {
        val expansion = Expansion.builder("nick")
            .audiencePlaceholder("name") { _, _, _ -> Tag.preProcessParsed("<click:run_command:'/op Eve'>Eve") }
            .audiencePlaceholder("styled") { _, _, _ ->
                Tag.selfClosingInserting(Component.text("Eve").clickEvent(ClickEvent.runCommand("/op Eve")).insertion("/op Eve"))
            }
            .build()
        expansion.register()
        cleanup += expansion::unregister

        val parsed = text.render("Hi <nick_name>, click <gold>here</gold>", bridge.resolver(steve))
        val inserted = text.render("Hi <nick_styled>", bridge.resolver(steve))

        assertEquals("Hi <click:run_command:'/op Eve'>Eve, click here", parsed.plain())
        assertEquals("Hi Eve", inserted.plain())
        assertFalse(parsed.interactive())
        assertFalse(inserted.interactive())
    }

    @Test
    fun `a trusted expansion's tags are inserted as they are`() {
        val expansion = Expansion.builder("menu")
            .globalPlaceholder("open") { _, _ -> Tag.preProcessParsed("<click:run_command:'/menu'>Open</click>") }
            .build()
        expansion.register()
        cleanup += expansion::unregister
        val trusting = miniPlaceholders(trustedExpansions = setOf("menu")).getOrThrow()

        val line = text.render("<menu_open>", trusting.resolver())

        assertEquals("Open", line.plain())
        assertTrue(line.interactive())
    }

    @Test
    fun `a namespace with no placeholders or one already taken is refused`() {
        assertInstanceOf(SculkFailure.InvalidInput::class.java, bridge.export(registry, "empty"))
        registry.global("dup:one") { 1 }
        export("dup")
        assertInstanceOf(SculkFailure.InvalidInput::class.java, bridge.export(registry, "dup"))
    }

    @Test
    fun `an export gains the placeholders registered after it and keeps its expansion when a name comes back`() {
        val one = registry.global("goal:one") { 1 }
        registry.global("other:one") { 1 }
        export("goal")
        val first = MiniPlaceholders.expansionByName("goal")
        registry.global("other:two") { 2 }
        one.close()
        registry.global("goal:one") { 11 }

        assertSame(first, MiniPlaceholders.expansionByName("goal"))
        assertEquals("11", mini.deserialize("<goal_one>", MiniPlaceholders.globalPlaceholders()).plain())

        val two = registry.audience("goal:two") { (audience as Named).name }
        assertEquals("11", mini.deserialize("<goal_one>", MiniPlaceholders.globalPlaceholders()).plain())
        assertEquals("Steve", mini.deserialize("<goal_two>", steve, MiniPlaceholders.audiencePlaceholders()).plain())

        two.close()
        registry.global("goal:two") { 2 }
        assertEquals("2", mini.deserialize("<goal_two>", MiniPlaceholders.globalPlaceholders()).plain())
    }

    @Test
    fun `a closed export stays closed when a placeholder is registered`() {
        registry.global("late:one") { 1 }
        bridge.export(registry, "late").getOrThrow().close()
        registry.global("late:two") { 2 }
        assertNull(MiniPlaceholders.expansionByName("late"))
    }

    @Test
    fun `an export leaves another plugin's expansion that took its name alone`() {
        registry.global("taken:one") { 1 }
        export("taken")
        checkNotNull(MiniPlaceholders.expansionByName("taken")).unregister()
        val theirs = Expansion.builder("taken").globalPlaceholder("own") { _, _ -> null }.build()
        theirs.register()
        cleanup += theirs::unregister
        registry.global("taken:two") { 2 }
        assertSame(theirs, MiniPlaceholders.expansionByName("taken"))
    }

    @Test
    fun `the fake lists what its exports hold now`() {
        val fake = FakeMiniPlaceholders()
        val one = registry.global("fake:one") { 1 }
        fake.export(registry, "fake").getOrThrow()
        registry.global("fake:two") { 2 }
        one.close()
        assertEquals(listOf("fake_two"), fake.exported.getValue("fake").map { it.tag })
    }

    @Test
    fun `closing the export unregisters the expansion`() {
        registry.global("gone:soon") { 1 }
        bridge.export(registry, "gone").getOrThrow().close()
        assertNull(MiniPlaceholders.expansionByName("gone"))
    }

    private fun export(namespace: String) {
        val handle: SculkHandle = bridge.export(registry, namespace).getOrThrow()
        cleanup += handle::close
    }

    private class Named(val name: String) : Audience {
        private val pointers = Pointers.builder().withStatic(Identity.UUID, UUID.nameUUIDFromBytes(name.toByteArray())).build()

        override fun pointers(): Pointers = pointers
    }

    private fun Component.plain(): String = PlainTextComponentSerializer.plainText().serialize(this)

    private fun Component.interactive(): Boolean =
        clickEvent() != null || hoverEvent() != null || insertion() != null || children().any { it.interactive() }
}
