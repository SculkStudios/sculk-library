package studio.sculk.item

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.attribute.AttributeModifier
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.EquipmentSlotGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The use, wear, tool, attribute and content components are data: compared and bounded without a
 * server. The test classpath carries the 1.21.4 floor API, so the probes answer as that server would.
 */
@OptIn(SculkExperimental::class)
class ComponentsTest {
    private val speed = Key.key("minecraft:speed")
    private val ding = Key.key("minecraft:block.note_block.bell")
    private val stone = item(Material.STONE)

    private fun <T : Any> assertEveryFieldCounts(base: T, again: T, variants: List<T>) {
        assertEquals(base, again)
        assertEquals(base.hashCode(), again.hashCode())
        variants.forEach { assertNotEquals(base, it, "$it") }
    }

    @Test
    fun `every field of a status effect and the consume effects takes part in their equality`() {
        val haste = StatusEffect(speed, 30.seconds, 1)
        assertEveryFieldCounts(
            haste,
            StatusEffect(speed, 30.seconds, 1, ambient = false, particles = true, icon = true),
            listOf(
                StatusEffect(Key.key("minecraft:haste"), 30.seconds, 1),
                StatusEffect(speed, 31.seconds, 1),
                StatusEffect(speed, 30.seconds, 2),
                StatusEffect(speed, 30.seconds, 1, ambient = true),
                StatusEffect(speed, 30.seconds, 1, particles = false),
                StatusEffect(speed, 30.seconds, 1, icon = false),
            ),
        )
        assertEveryFieldCounts(
            ConsumeEffect.ApplyEffects(listOf(haste), 0.5f),
            ConsumeEffect.ApplyEffects(listOf(haste), 0.5f),
            listOf(ConsumeEffect.ApplyEffects(listOf(haste)), ConsumeEffect.ApplyEffects(emptyList(), 0.5f)),
        )
        assertEveryFieldCounts(
            ConsumeEffect.RemoveEffects(setOf(speed)),
            ConsumeEffect.RemoveEffects(setOf(speed)),
            listOf(ConsumeEffect.RemoveEffects(emptySet()), ConsumeEffect.ClearEffects),
        )
        assertEveryFieldCounts(
            ConsumeEffect.TeleportRandomly(8f),
            ConsumeEffect.TeleportRandomly(8f),
            listOf(ConsumeEffect.TeleportRandomly()),
        )
        assertEveryFieldCounts(ConsumeEffect.PlaySound(ding), ConsumeEffect.PlaySound(ding), listOf(ConsumeEffect.PlaySound(speed)))
    }

    @Test
    fun `a status effect counts in ticks, with infinite as minus one`() {
        assertEquals(600, StatusEffect(speed, 30.seconds).ticks)
        assertEquals(1, StatusEffect(speed, 50.milliseconds).ticks)
        assertEquals(-1, StatusEffect(speed, Duration.INFINITE).ticks)
    }

    @Test
    fun `every field of a consumable, food, cooldown and death protection takes part in their equality`() {
        val apply = ConsumeEffect.ApplyEffects(listOf(StatusEffect(speed, 10.seconds)))
        val potion = Consumable(2.seconds, UseAnimation.DRINK, ding, particles = false, effects = listOf(apply))
        assertEveryFieldCounts(
            potion,
            Consumable(2.seconds, UseAnimation.DRINK, ding, false, listOf(apply)),
            listOf(
                Consumable(3.seconds, UseAnimation.DRINK, ding, false, listOf(apply)),
                Consumable(2.seconds, UseAnimation.EAT, ding, false, listOf(apply)),
                Consumable(2.seconds, UseAnimation.DRINK, speed, false, listOf(apply)),
                Consumable(2.seconds, UseAnimation.DRINK, ding, true, listOf(apply)),
                Consumable(2.seconds, UseAnimation.DRINK, ding, false, emptyList()),
            ),
        )
        assertEveryFieldCounts(Food(4, 2.5f), Food(4, 2.5f, false), listOf(Food(5, 2.5f), Food(4, 3f), Food(4, 2.5f, true)))
        assertEveryFieldCounts(
            UseCooldown(5.seconds, ding),
            UseCooldown(5.seconds, ding),
            listOf(UseCooldown(6.seconds, ding), UseCooldown(5.seconds)),
        )
        assertEveryFieldCounts(DeathProtection(listOf(apply)), DeathProtection(listOf(apply)), listOf(DeathProtection()))
    }

    @Test
    fun `every field of an equippable, a tool and an attribute modifier takes part in their equality`() {
        val helmet = Equippable(EquipmentSlot.HEAD)
        assertEveryFieldCounts(
            helmet,
            Equippable(EquipmentSlot.HEAD),
            listOf(
                Equippable(EquipmentSlot.CHEST),
                Equippable(EquipmentSlot.HEAD, equipSound = ding),
                Equippable(EquipmentSlot.HEAD, assetId = Equippable.DIAMOND),
                Equippable(EquipmentSlot.HEAD, cameraOverlay = Equippable.PUMPKIN_OVERLAY),
                Equippable(EquipmentSlot.HEAD, allowedEntities = setOf(Key.key("minecraft:zombie"))),
                Equippable(EquipmentSlot.HEAD, dispensable = false),
                Equippable(EquipmentSlot.HEAD, swappable = false),
                Equippable(EquipmentSlot.HEAD, damageOnHurt = false),
                Equippable(EquipmentSlot.HEAD, equipOnInteract = true),
                Equippable(EquipmentSlot.HEAD, canBeSheared = true),
                Equippable(EquipmentSlot.HEAD, shearSound = ding),
            ),
        )
        val pickaxe = KeySet.tag(Key.key("minecraft:mineable/pickaxe"))
        val rule = Tool.Rule(pickaxe, 8f, true)
        assertEveryFieldCounts(
            rule,
            Tool.Rule(KeySet.tag(Key.key("minecraft:mineable/pickaxe")), 8f, true),
            listOf(Tool.Rule(KeySet.of(Key.key("minecraft:stone")), 8f, true), Tool.Rule(pickaxe, 9f, true), Tool.Rule(pickaxe, 8f)),
        )
        assertEveryFieldCounts(
            Tool(listOf(rule)),
            Tool(listOf(rule), 1f, 1, true),
            listOf(
                Tool(),
                Tool(listOf(rule), 2f),
                Tool(listOf(rule), damagePerBlock = 2),
                Tool(listOf(rule), canDestroyBlocksInCreative = false),
            ),
        )
        val luck = Key.key("minecraft:luck")
        val modifier = ItemAttribute(luck, 1.0)
        assertEveryFieldCounts(
            modifier,
            ItemAttribute(luck, 1.0, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY),
            listOf(
                ItemAttribute(Key.key("minecraft:armor"), 1.0),
                ItemAttribute(luck, 2.0),
                ItemAttribute(luck, 1.0, AttributeModifier.Operation.MULTIPLY_SCALAR_1),
                ItemAttribute(luck, 1.0, slot = EquipmentSlotGroup.HEAD),
                ItemAttribute(luck, 1.0, id = Key.key("shop:luck")),
            ),
        )
    }

    @Test
    fun `every field of a profile, a potion and the books takes part in their equality`() {
        val id = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5")
        assertEveryFieldCounts(
            Profile("Notch", id, "dGV4dHVyZQ==", "c2ln"),
            Profile("Notch", id, "dGV4dHVyZQ==", "c2ln"),
            listOf(
                Profile("jeb_", id, "dGV4dHVyZQ==", "c2ln"),
                Profile("Notch", UUID.randomUUID(), "dGV4dHVyZQ==", "c2ln"),
                Profile("Notch", id, "b3RoZXI=", "c2ln"),
                Profile("Notch", id, "dGV4dHVyZQ=="),
            ),
        )
        val effect = StatusEffect(speed, 10.seconds)
        assertEveryFieldCounts(
            Potion(Key.key("minecraft:healing"), Color.RED, listOf(effect), "shop_tonic"),
            Potion(Key.key("minecraft:healing"), Color.RED, listOf(effect), "shop_tonic"),
            listOf(
                Potion(null, Color.RED, listOf(effect), "shop_tonic"),
                Potion(Key.key("minecraft:healing"), Color.BLUE, listOf(effect), "shop_tonic"),
                Potion(Key.key("minecraft:healing"), Color.RED, emptyList(), "shop_tonic"),
                Potion(Key.key("minecraft:healing"), Color.RED, listOf(effect)),
            ),
        )
        val page = Component.text("Be kind")
        assertEveryFieldCounts(
            WrittenBook("Rules", "Server", listOf(page), 1),
            WrittenBook("Rules", "Server", listOf(Component.text("Be kind")), 1),
            listOf(
                WrittenBook("Laws", "Server", listOf(page), 1),
                WrittenBook("Rules", "Admin", listOf(page), 1),
                WrittenBook("Rules", "Server", listOf(page, page), 1),
                WrittenBook("Rules", "Server", listOf(page)),
            ),
        )
        assertEveryFieldCounts(
            WritableBook(listOf("a")),
            WritableBook(listOf("a")),
            listOf(WritableBook(listOf("b")), WritableBook(emptyList())),
        )
    }

    @Test
    fun `values Minecraft would refuse or that are not numbers fail where they are built`() {
        assertThrows<IllegalArgumentException> { StatusEffect(speed, 10.milliseconds) }
        assertThrows<IllegalArgumentException> { StatusEffect(speed, (-1).seconds) }
        assertThrows<IllegalArgumentException> { StatusEffect(speed, 1.seconds, amplifier = 256) }
        assertThrows<IllegalArgumentException> { StatusEffect(speed, 1.seconds, amplifier = -1) }
        assertThrows<IllegalArgumentException> { ConsumeEffect.ApplyEffects(emptyList(), 1.5f) }
        assertThrows<IllegalArgumentException> { ConsumeEffect.ApplyEffects(emptyList(), Float.NaN) }
        assertThrows<IllegalArgumentException> { ConsumeEffect.TeleportRandomly(0f) }
        assertThrows<IllegalArgumentException> { ConsumeEffect.TeleportRandomly(Float.NaN) }
        assertThrows<IllegalArgumentException> { Consumable(duration = (-1).seconds) }
        assertThrows<IllegalArgumentException> { Consumable(duration = Duration.INFINITE) }
        assertThrows<IllegalArgumentException> { Food(-1, 0f) }
        assertThrows<IllegalArgumentException> { Food(1, Float.NaN) }
        assertThrows<IllegalArgumentException> { Food(1, -1f) }
        assertThrows<IllegalArgumentException> { UseCooldown(Duration.ZERO) }
        assertThrows<IllegalArgumentException> { Tool(defaultMiningSpeed = Float.POSITIVE_INFINITY) }
        assertThrows<IllegalArgumentException> { Tool(defaultMiningSpeed = -1f) }
        assertThrows<IllegalArgumentException> { Tool(damagePerBlock = -1) }
        assertThrows<IllegalArgumentException> { Tool.Rule(KeySet.of(Key.key("minecraft:stone")), speed = 0f) }
        assertThrows<IllegalArgumentException> { KeySet.of(emptySet()) }
        assertThrows<IllegalArgumentException> { ItemAttribute(Key.key("minecraft:luck"), Double.NaN) }
        assertThrows<IllegalArgumentException> { ItemAttribute(Key.key("minecraft:luck"), Double.NEGATIVE_INFINITY) }
        assertThrows<IllegalArgumentException> { Profile() }
        assertThrows<IllegalArgumentException> { Profile(name = "has space") }
        assertThrows<IllegalArgumentException> { Profile(name = "SeventeenLetters1") }
        assertThrows<IllegalArgumentException> { Profile(name = "") }
        assertThrows<IllegalArgumentException> { Profile(uuid = UUID.randomUUID(), signature = "c2ln") }
        assertThrows<IllegalArgumentException> { Profile(texture = "x".repeat(Profile.MAX_TEXTURE + 1)) }
        assertThrows<IllegalArgumentException> { Potion(customName = " ") }
    }

    @Test
    fun `a book a client would refuse fails where it is built`() {
        val page = Component.text("page")
        assertThrows<IllegalArgumentException> { WrittenBook("x".repeat(WrittenBook.MAX_TITLE + 1), "Server", listOf(page)) }
        assertThrows<IllegalArgumentException> { WrittenBook("Rules", "Server", List(WrittenBook.MAX_PAGES + 1) { page }) }
        assertThrows<IllegalArgumentException> { WrittenBook("Rules", "Server", listOf(page), generation = 4) }
        assertThrows<IllegalArgumentException> {
            WrittenBook("Rules", "Server", listOf(Component.text("x".repeat(WrittenBook.MAX_PAGE_JSON))))
        }
        // Each page is under the page limit; together they pass the book's.
        val large = Component.text("x".repeat(30_000))
        assertThrows<IllegalArgumentException> { WrittenBook("Rules", "Server", List(10) { large }) }
        assertEquals(WrittenBook.MAX_PAGES, WrittenBook("Rules", "Server", List(WrittenBook.MAX_PAGES) { page }).pages.size)
        assertThrows<IllegalArgumentException> { WritableBook(listOf("x".repeat(WritableBook.MAX_PAGE + 1))) }
        assertThrows<IllegalArgumentException> { WritableBook(List(WrittenBook.MAX_PAGES + 1) { "" }) }
    }

    @Test
    fun `an item that would carry too much, or text longer than Minecraft allows, fails where it is built`() {
        assertThrows<IllegalArgumentException> { item(Material.SHULKER_BOX) { container(*Array(ItemSpec.MAX_CONTAINER + 1) { stone }) } }
        assertThrows<IllegalArgumentException> { item(Material.BUNDLE) { bundle(*Array(ItemSpec.MAX_BUNDLE + 1) { stone }) } }
        assertThrows<IllegalArgumentException> { item(Material.CROSSBOW) { chargedProjectiles(*Array(4) { item(Material.ARROW) }) } }
        val box = item(Material.SHULKER_BOX) { container(*Array(ItemSpec.MAX_CONTAINER) { stone }) }
        assertThrows<IllegalArgumentException> { item(Material.SHULKER_BOX) { container(*Array(4) { box }) } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { name = "x".repeat(ItemSpec.MAX_TEXT + 1) } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { lore("x".repeat(ItemSpec.MAX_TEXT + 1)) } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { value("long", "x".repeat(ItemSpec.MAX_TEXT + 1)) } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { customName = " " } }
        assertThrows<IllegalArgumentException> { item(Material.STONE) { enchantable = 0 } }
        assertThrows<IllegalArgumentException> {
            item(Material.STONE) {
                attribute(Key.key("minecraft:luck"), 1.0)
                attribute(Key.key("minecraft:luck"), 2.0)
            }
        }
        val two = item(Material.STONE) {
            attribute(Key.key("minecraft:luck"), 1.0)
            attribute(Key.key("minecraft:luck"), 2.0, id = Key.key("shop:more_luck"))
            attribute(Key.key("minecraft:luck"), 3.0, slot = EquipmentSlotGroup.HEAD)
        }
        assertEquals(3, two.attributes.map { it.id }.distinct().size)
    }

    @Test
    fun `a default modifier id is the same on every build and differs by attribute and slot`() {
        val luck = Key.key("minecraft:luck")
        assertEquals(Key.key("sculk:item/minecraft/luck/any"), ItemAttribute(luck, 1.0).id)
        assertEquals(ItemAttribute(luck, 1.0).id, ItemAttribute(luck, 5.0, AttributeModifier.Operation.ADD_SCALAR).id)
        assertNotEquals(ItemAttribute(luck, 1.0).id, ItemAttribute(luck, 1.0, slot = EquipmentSlotGroup.HEAD).id)
        assertNotEquals(ItemAttribute(luck, 1.0).id, ItemAttribute(Key.key("minecraft:armor"), 1.0).id)
    }

    @Test
    fun `a copy keeps every new component and a raw one set again replaces the earlier`() {
        val raw = FakeComponentType.valued<String>("shop:raw")
        val glide = FakeComponentType.flag("shop:flag")
        val full = item(Material.PLAYER_HEAD) {
            customName = "<primary>Head"
            consumable = Consumable(effects = listOf(ConsumeEffect.ClearEffects))
            food = Food(2, 1f, canAlwaysEat = true)
            useCooldown = UseCooldown(3.seconds)
            useRemainder = item(Material.BOWL)
            equippable = Equippable(EquipmentSlot.HEAD, assetId = Equippable.DIAMOND)
            glider = true
            tool = Tool(listOf(Tool.Rule(KeySet.tag(Key.key("minecraft:mineable/axe")), 4f)))
            attribute(Key.key("minecraft:armor"), 2.0, slot = EquipmentSlotGroup.HEAD)
            deathProtection = DeathProtection(listOf(ConsumeEffect.ClearEffects))
            damageResistant = Key.key("minecraft:is_fire")
            repairable = KeySet.of(Key.key("minecraft:diamond"))
            enchantable = 15
            profile = Profile(name = "Daisy")
            potion = Potion(color = Color.AQUA)
            writtenBook = WrittenBook("Rules", "Server", listOf(Component.text("Be kind")))
            writableBook = WritableBook(listOf("draft"))
            container(stone)
            bundle(stone)
            chargedProjectiles(item(Material.ARROW))
            tooltipStyle = Key.key("shop:gold")
            hide(Key.key("minecraft:container"))
            mapColor = Color.PURPLE
            component(raw, "first")
            component(glide)
        }
        assertEquals(full, full.with { })
        assertEquals(full.hashCode(), full.with { }.hashCode())
        val replaced = full.with { component(raw, "second") }
        assertEquals(listOf(RawComponent.Valued(raw, "second"), RawComponent.Flag(glide)), replaced.components)
        val removed = replaced.with { remove(raw) }
        assertEquals(listOf(RawComponent.Removed(raw), RawComponent.Flag(glide)), removed.components)
    }

    @Test
    fun `on the floor API the newer equippable and tool fields and the spear animation are unsupported, the defaults are not`() {
        assertNull(ItemCompiler.unsupported(item(Material.STONE) { equippable = Equippable(EquipmentSlot.HEAD) }))
        assertNull(ItemCompiler.unsupported(item(Material.STONE) { tool = Tool() }))
        assertNull(ItemCompiler.unsupported(item(Material.STONE) { consumable = Consumable(animation = UseAnimation.TRIDENT) }))
        listOf<ItemSpecBuilder.() -> Unit>(
            { equippable = Equippable(EquipmentSlot.HEAD, equipOnInteract = true) },
            { equippable = Equippable(EquipmentSlot.HEAD, canBeSheared = true) },
            { equippable = Equippable(EquipmentSlot.HEAD, shearSound = ding) },
            { tool = Tool(canDestroyBlocksInCreative = false) },
            { consumable = Consumable(animation = UseAnimation.SPEAR) },
        ).forEach { change ->
            val failure = ItemCompiler.unsupported(item(Material.STONE, change))
            assertTrue(failure != null && "1.21.11" in failure.reason, "$failure")
        }
    }

    @Test
    fun `on the floor API the trident animation goes by its old name and reads back as the trident`() {
        assertEquals("SPEAR", NewerApi.animation(UseAnimation.TRIDENT).name)
        assertEquals(UseAnimation.TRIDENT, NewerApi.animation(NewerApi.animation(UseAnimation.TRIDENT)))
        assertEquals(UseAnimation.DRINK, NewerApi.animation(NewerApi.animation(UseAnimation.DRINK)))
    }

    @Test
    fun `only a server with tooltip line splitting accepts a spec that sets it`() {
        assertFalse(NewerApi.hasSplitLines)
        val failure = ItemCompiler.unsupported(item(Material.PAPER) { splitLines = false })
        assertTrue(failure?.capability?.contains("split_lines") == true, "$failure")
        assertNull(ItemCompiler.unsupported(item(Material.PAPER) { hide(TooltipPart.ENCHANTMENTS) }))
    }

    @Test
    fun `the floor API has a map colour, and an item inside another that the server lacks makes the whole item unsupported`() {
        assertTrue(NewerApi.hasMapColor)
        assertNull(ItemCompiler.unsupported(item(Material.FILLED_MAP) { mapColor = Color.RED }))
        val sword = item(Material.IRON_SWORD) { weapon = Weapon() }
        assertTrue(ItemCompiler.unsupported(item(Material.SHULKER_BOX) { container(sword) }) != null)
        assertTrue(ItemCompiler.unsupported(item(Material.SUSPICIOUS_STEW) { useRemainder = sword }) != null)
    }
}
