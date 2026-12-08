package studio.sculk.chat

import com.code_intelligence.jazzer.junit.FuzzTest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.chat.testing.FakeChat
import studio.sculk.chat.testing.FakeChatPlayer
import studio.sculk.fuzz.text
import studio.sculk.fuzz.withinBudget
import studio.sculk.permission.Permission
import java.util.UUID

class ChatMessageFuzzTest {
    private val plain = PlainTextComponentSerializer.plainText()
    private val styled = FakeChatPlayer(UUID(0, 1), "Styled", permissions = setOf("chat.format"))
    private val reader = FakeChatPlayer(UUID(0, 2), "Reader")

    // Every tag a server owner may allow players, so the fuzzer reaches the most player markup can do.
    private val chat = FakeChat(settings = ChatSettings(formatting = Permission("chat.format"), allowedTags = PlayerTag.entries.toSet()))
        .also {
            it.connect(styled)
            it.connect(reader)
        }

    @FuzzTest
    fun `styled player chat renders only text, never actions`(input: ByteArray) {
        val message = text(input)
        val delivery = withinBudget { chat.chat(styled.id, message) }
        for ((viewer, seen) in delivery.seen) {
            val printed = plain.serialize(seen)
            check('§' !in printed) { "A section sign reached $viewer in '$printed'." }
            for (part in seen.flatten()) {
                check(part.clickEvent() == null && part.hoverEvent() == null && part.insertion() == null) {
                    "Player text made an action for $viewer: $part"
                }
                check(part is TextComponent) { "Player text made a ${part.javaClass.simpleName} for $viewer: $part" }
            }
        }
    }

    @FuzzTest
    fun `plain player chat prints as sent, less unsafe characters`(input: ByteArray) {
        val message = text(input)
        val delivery = withinBudget { chat.chat(reader.id, message) }
        val seen = delivery.seen[styled.id] ?: return
        val expected = message.filter { !it.isISOControl() && it != '§' && !it.isSurrogate() }
        val printed = plain.serialize(seen).removePrefix("Reader: ")
        if (message.none { it.isSurrogate() }) check(printed == expected) { "Printed '$printed' for '$expected'." }
        check(seen.flatten().all { it.clickEvent() == null && it.hoverEvent() == null && it.insertion() == null })
    }

    private fun Component.flatten(): List<Component> = listOf(this) + children().flatMap { it.flatten() }
}
