package studio.sculk.advancement

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.advancement.testing.FakeAdvancements
import studio.sculk.getOrThrow
import studio.sculk.item.item
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The datapack an advancement compiles to, and the fake, without a server. */
class AdvancementPackTest {
    private val text: (Component) -> JsonPrimitive = { JsonPrimitive((it as TextComponent).content()) }
    private val root = AdvancementSpec(
        Key.key("shop:root"),
        Component.text("Shop"),
        Component.text("Buy things"),
        item(Material.EMERALD) {
            model = Key.key("shop:coin")
            glint = true
        },
        background = Key.key("minecraft:gui/advancements/backgrounds/stone"),
        announce = false,
    )
    private val firstBuy = AdvancementSpec(
        Key.key("shop:first_buy"),
        Component.text("First buy"),
        Component.text("Buy anything"),
        item(Material.GOLD_INGOT) { name = "Not part of an icon" },
        AdvancementFrame.GOAL,
        parent = Key.key("shop:root"),
    )

    @Test
    fun `an advancement completes only by a grant of its impossible criterion`() {
        val json = AdvancementPack.json(firstBuy, texturePaths = false, text)
        assertEquals("minecraft:impossible", json["criteria"].asJsonObject["granted"].asJsonObject["trigger"].asString)
        assertEquals("granted", json["requirements"].asJsonArray[0].asJsonArray[0].asString)
        assertEquals("shop:root", json["parent"].asString)
        val display = json["display"].asJsonObject
        assertEquals("goal", display["frame"].asString)
        assertEquals("First buy", display["title"].asString)
        assertTrue(display["show_toast"].asBoolean)
        assertTrue(display["announce_to_chat"].asBoolean)
        assertFalse(display["hidden"].asBoolean)
    }

    @Test
    fun `an icon carries the item model and nothing an icon does not draw`() {
        val icon = AdvancementPack.json(root, texturePaths = false, text)["display"].asJsonObject["icon"].asJsonObject
        assertEquals("minecraft:emerald", icon["id"].asString)
        assertEquals("shop:coin", icon["components"].asJsonObject["minecraft:item_model"].asString)
        assertTrue(icon["components"].asJsonObject["minecraft:enchantment_glint_override"].asBoolean)
        val plain = AdvancementPack.json(firstBuy, texturePaths = false, text)["display"].asJsonObject["icon"].asJsonObject
        assertNull(plain["components"])
    }

    @Test
    fun `a background is an asset id, or a texture path on servers that read one`() {
        val asset = Key.key("minecraft:gui/advancements/backgrounds/stone")
        assertEquals("minecraft:gui/advancements/backgrounds/stone", AdvancementPack.background(asset, texturePaths = false))
        assertEquals("minecraft:textures/gui/advancements/backgrounds/stone.png", AdvancementPack.background(asset, texturePaths = true))
    }

    @Test
    fun `a pack with a repeated key or a missing parent of its own namespace is refused`() {
        assertInstanceOf(SculkFailure.InvalidInput::class.java, AdvancementPack.check(listOf(root, root)))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, AdvancementPack.check(listOf(firstBuy)))
        assertNull(AdvancementPack.check(listOf(root, firstBuy)))
        val story =
            AdvancementSpec(
                Key.key("shop:story"),
                Component.text("S"),
                Component.text("S"),
                item(Material.STONE),
                parent = Key.key("minecraft:story/root"),
            )
        assertNull(AdvancementPack.check(listOf(story)))
    }

    @Test
    fun `specs refuse the minecraft namespace and a background below the root`() {
        assertThrows<IllegalArgumentException> {
            AdvancementSpec(Key.key("minecraft:x"), Component.empty(), Component.empty(), item(Material.STONE))
        }
        assertThrows<IllegalArgumentException> {
            AdvancementSpec(
                Key.key("shop:x"),
                Component.empty(),
                Component.empty(),
                item(Material.STONE),
                parent = Key.key("shop:root"),
                background = Key.key("minecraft:gui/advancements/backgrounds/stone"),
            )
        }
    }

    @Test
    fun `writing the pack replaces what an earlier start wrote`(@TempDir folder: Path) {
        val stale = folder.resolve("data/shop/advancement/gone.json")
        Files.createDirectories(stale.parent)
        stale.writeText("{}")
        AdvancementPack.write(folder, listOf(root, firstBuy), texturePaths = false, text)
        assertFalse(Files.exists(stale))
        assertTrue(folder.resolve("pack.mcmeta").readText().contains("\"min_format\":61"))
        val written = JsonParser.parseString(folder.resolve("data/shop/advancement/first_buy.json").readText()).asJsonObject
        assertEquals("shop:root", written["parent"].asString)
    }

    @Test
    fun `the fake grants once, revokes and refuses unknown advancements and offline players`() {
        val player = UUID.randomUUID()
        val advancements = FakeAdvancements(listOf(root), setOf(player))
        assertTrue(advancements.grant(player, root.key).getOrThrow())
        assertFalse(advancements.grant(player, root.key).getOrThrow())
        assertTrue(advancements.isDone(player, root.key).getOrThrow())
        assertTrue(advancements.revoke(player, root.key).getOrThrow())
        assertTrue(advancements.granted.isEmpty())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, advancements.grant(player, firstBuy.key))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, advancements.grant(UUID.randomUUID(), root.key))
    }
}
