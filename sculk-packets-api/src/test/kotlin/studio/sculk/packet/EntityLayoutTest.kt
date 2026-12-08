package studio.sculk.packet

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.getOrThrow
import studio.sculk.packet.spi.EntityLayout
import studio.sculk.packet.spi.WireEntry
import studio.sculk.packet.spi.WireKind
import studio.sculk.version.MinecraftVersion

class EntityLayoutTest {
    private val current = MinecraftVersion.parse("26.3").getOrThrow()

    @Test
    fun `flag fields fold into one byte with the ones left out cleared`() {
        val encoded = EntityLayout.encode(EntityValues.of { set(EntityField.GLOWING, true) }, current)
        assertEquals(listOf("0:BYTE=64"), encoded.map(WireEntry::toString))
    }

    @Test
    fun `a decoded flag byte sets every flag field, so a rewrite keeps the flags it did not touch`() {
        val decoded = EntityLayout.decode(listOf(WireEntry(0, WireKind.BYTE, 0x22.toByte())))
        assertEquals(true, decoded.value(EntityField.SNEAKING))
        assertEquals(true, decoded.value(EntityField.INVISIBLE))
        assertEquals(false, decoded.value(EntityField.GLOWING))
        val glowing = decoded.with(EntityField.GLOWING, true)
        assertEquals((0x22 or 0x40).toByte(), EntityLayout.encode(glowing, current).single().value)
    }

    @Test
    fun `display fields sit after the display entity's own fields and are never decoded from an unknown entity`() {
        val values = EntityValues.of {
            set(EntityField.TEXT, Component.text("hi"))
            set(EntityField.BILLBOARD, Billboard.CENTER)
            set(EntityField.CUSTOM_NAME, null)
        }
        val encoded = EntityLayout.encode(values, current)
        assertEquals(listOf(2, 15, 23), encoded.map { it.index })
        val decoded = EntityLayout.decode(encoded)
        assertEquals(listOf(EntityField.CUSTOM_NAME), decoded.fields)
        assertFalse(decoded.has(EntityField.TEXT))
    }

    @Test
    fun `player fields move into the avatar from 1_21_9, main hand first and as an arm`() {
        val values = EntityValues.of {
            set(EntityField.POSE, EntityPose.CROUCHING)
            set(EntityField.SKIN_PARTS, SkinParts.ALL)
            set(EntityField.MAIN_HAND, Arm.LEFT)
        }
        val floor = MinecraftVersion.parse("1.21.4").getOrThrow()
        assertEquals(listOf("6:POSE=CROUCHING", "17:BYTE=127", "18:BYTE=0"), EntityLayout.encode(values, floor).map(WireEntry::toString))
        assertEquals(
            listOf("6:POSE=CROUCHING", "16:BYTE=127", "15:ARM=LEFT"),
            EntityLayout.encode(values, current).map(WireEntry::toString),
        )
        val avatar = MinecraftVersion.parse("1.21.9").getOrThrow()
        assertEquals(16, EntityLayout.encode(values, avatar)[1].index)
    }

    @Test
    fun `player fields are refused on an entity that is not player-shaped`() {
        val store = assertThrows<IllegalArgumentException> {
            EntityStore.checkFields("minecraft:zombie", EntityValues.of { set(EntityField.SKIN_PARTS, SkinParts.HAT) })
        }
        assertTrue(store.message.orEmpty().contains("zombie"))
        EntityStore.checkFields("minecraft:player", EntityValues.of { set(EntityField.MAIN_HAND, Arm.LEFT) })
    }

    @Test
    fun `display indices are refused below the floor`() {
        val old = MinecraftVersion.parse("1.21.1").getOrThrow()
        assertThrows<IllegalArgumentException> { EntityLayout.encode(EntityValues.of { set(EntityField.BILLBOARD, Billboard.FIXED) }, old) }
    }
}
