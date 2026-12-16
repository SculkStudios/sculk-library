package studio.sculk.itest.items

import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.MapId
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.ApplyStatusEffects
import io.papermc.paper.inventory.tooltip.TooltipContext
import io.papermc.paper.registry.tag.Tag
import io.papermc.paper.registry.tag.TagKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import net.kyori.adventure.util.TriState
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.ItemFlag
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.failureOrNull
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.item.ConsumeEffect
import studio.sculk.item.Consumable
import studio.sculk.item.DeathProtection
import studio.sculk.item.Equippable
import studio.sculk.item.Food
import studio.sculk.item.ItemComponents
import studio.sculk.item.TooltipPart
import studio.sculk.item.ItemSpec
import studio.sculk.item.KeySet
import studio.sculk.item.Potion
import studio.sculk.item.Profile
import studio.sculk.item.StatusEffect
import studio.sculk.item.Tool
import studio.sculk.item.UseAnimation
import studio.sculk.item.UseCooldown
import studio.sculk.item.WritableBook
import studio.sculk.item.WrittenBook
import studio.sculk.item.item
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * The use, wear, tool, attribute, content and tooltip components, each read back from the real
 * stack through Paper's own API (by reflection where a member is newer than the 1.21.4 floor this
 * plugin compiles against), plus the raw hatch, the read side and the stack round trip.
 */
@OptIn(SculkExperimental::class)
internal class ComponentChecks(private val server: Server, private val verdict: (String, () -> Pair<Boolean, String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()
    private val version = server.minecraftVersion
    private val mapColourRemoved = version.substringBefore('.') == "26" && version.removePrefix("26.").takeWhile(Char::isDigit).toInt() >= 3
    private val floor = version == "1.21.4"
    private val bell = Key.key("minecraft:block.note_block.bell")
    private val speed = Key.key("minecraft:speed")

    // tooltip_display.split_lines arrived in 26.4; the API decides, not the version.
    private val splits = runCatching {
        Class.forName("io.papermc.paper.datacomponent.item.TooltipDisplay").getMethod("splitLines")
    }.isSuccess

    private fun tooltip(stack: ItemStack, creative: Boolean = false): List<String> =
        stack.computeTooltipLines(TooltipContext.create(false, creative), null).map(plain::serialize).filter { it.isNotBlank() }

    // A refusal on the floor: check() names the gap as unsupported and create() throws.
    private fun refused(spec: ItemSpec, mention: String): Pair<Boolean, String> {
        val failure = spec.check().failureOrNull()
        val thrown = runCatching { spec.create() }.exceptionOrNull()
        return (failure is SculkFailure.UnsupportedCapability && mention in failure.capability && thrown is IllegalArgumentException) to
            "check gave $failure, create threw $thrown"
    }

    fun run() {
        useComponents()
        wearComponents()
        toolAndAttributes()
        contentComponents()
        tooltipAndNames()
        versionTraps()
        rawAndReadSide()
    }

    private fun useComponents() {
        val tonic = item(Material.PAPER) {
            consumable = Consumable(
                duration = 2.seconds,
                animation = UseAnimation.DRINK,
                sound = Key.key("minecraft:entity.generic.drink"),
                particles = false,
                effects = listOf(
                    ConsumeEffect.ApplyEffects(listOf(StatusEffect(speed, 30.seconds, amplifier = 1)), probability = 0.5f),
                    ConsumeEffect.RemoveEffects(setOf(Key.key("minecraft:poison"))),
                    ConsumeEffect.ClearEffects,
                    ConsumeEffect.TeleportRandomly(8f),
                    ConsumeEffect.PlaySound(bell),
                ),
            )
            food = Food(6, 7.5f, canAlwaysEat = true)
        }
        verdict("consumable-and-food") {
            val stack = tonic.create()
            val consumable = stack.getData(DataComponentTypes.CONSUMABLE)
            val food = stack.getData(DataComponentTypes.FOOD)
            val apply = consumable?.consumeEffects()?.firstOrNull() as? ApplyStatusEffects
            val effect = apply?.effects()?.singleOrNull()
            val read = ItemComponents.of(stack)
            val ok = consumable?.consumeSeconds() == 2f && consumable.animation().name == "DRINK" &&
                soundKey(consumable.property("Consumable", "sound")) == Key.key("minecraft:entity.generic.drink") && !consumable.hasConsumeParticles() &&
                consumable.consumeEffects().size == 5 && apply?.probability() == 0.5f &&
                effect?.type?.key == speed && effect.duration == 600 && effect.amplifier == 1 &&
                food?.nutrition() == 6 && food.saturation() == 7.5f && food.canAlwaysEat() &&
                read.consumable == tonic.consumable && read.food == tonic.food
            ok to "consumable ${consumable?.consumeSeconds()} ${consumable?.animation()} ${consumable?.consumeEffects()}, " +
                "effect $effect, food ${food?.nutrition()} ${food?.saturation()}, read ${read.consumable} ${read.food}"
        }
        verdict("use-cooldown-and-remainder") {
            val spec = item(Material.PAPER) {
                useCooldown = UseCooldown(3.seconds, Key.key("sculk-itest:wands"))
                useRemainder = item(Material.BOWL) { name = "<primary>Empty" }
            }
            val stack = spec.create()
            val cooldown = stack.getData(DataComponentTypes.USE_COOLDOWN)
            val remainder = stack.getData(DataComponentTypes.USE_REMAINDER)?.transformInto()
            val remainderName = remainder?.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize)
            val ok = cooldown?.seconds() == 3f && cooldown.cooldownGroup() == Key.key("sculk-itest:wands") &&
                remainder?.type == Material.BOWL && remainderName == "Empty" && ItemComponents.of(stack).useCooldown == spec.useCooldown
            ok to "cooldown ${cooldown?.seconds()} ${cooldown?.cooldownGroup()}, remainder ${remainder?.type} '$remainderName'"
        }
        verdict("death-protection") {
            val totem = item(Material.STICK) {
                deathProtection = DeathProtection(listOf(ConsumeEffect.ClearEffects, ConsumeEffect.ApplyEffects(listOf(StatusEffect(speed, 5.seconds)))))
            }
            val stack = totem.create()
            val effects = stack.getData(DataComponentTypes.DEATH_PROTECTION)?.deathEffects().orEmpty()
            (effects.size == 2 && ItemComponents.of(stack).deathProtection == totem.deathProtection) to "death effects $effects"
        }
    }

    private fun wearComponents() {
        val crown = Equippable(
            slot = EquipmentSlot.HEAD,
            equipSound = bell,
            assetId = Equippable.DIAMOND,
            cameraOverlay = Equippable.PUMPKIN_OVERLAY,
            allowedEntities = setOf(Key.key("minecraft:player"), Key.key("minecraft:zombie")),
            dispensable = false,
            swappable = false,
            damageOnHurt = false,
        )
        verdict("equippable-with-a-vanilla-model") {
            val spec = item(Material.STICK) { equippable = crown }
            val stack = spec.create()
            val worn = stack.getData(DataComponentTypes.EQUIPPABLE)
            val entities = worn?.allowedEntities()?.values()?.map { it.key() }?.toSet()
            // The read side reports the server's default shear sound where the spec left it unset.
            val read = ItemComponents.of(stack).equippable?.let {
                Equippable(it.slot, it.equipSound, it.assetId, it.cameraOverlay, it.allowedEntities, it.dispensable, it.swappable, it.damageOnHurt)
            }
            val ok = worn?.slot() == EquipmentSlot.HEAD && soundKey(worn.property("Equippable", "equipSound")) == bell && worn.assetId() == Key.key("minecraft:diamond") &&
                worn.cameraOverlay() == Key.key("minecraft:misc/pumpkinblur") &&
                entities == setOf(Key.key("minecraft:player"), Key.key("minecraft:zombie")) &&
                !worn.dispensable() && !worn.swappable() && !worn.damageOnHurt() && read == crown
            ok to "slot ${worn?.slot()}, asset ${worn?.assetId()}, overlay ${worn?.cameraOverlay()}, entities $entities, " +
                "read ${ItemComponents.of(stack).equippable}"
        }
        val shearable = item(Material.STICK) {
            equippable = Equippable(EquipmentSlot.BODY, equipOnInteract = true, canBeSheared = true, shearSound = bell)
        }
        verdict("equippable-newer-fields") {
            if (floor) {
                refused(shearable, "equippable")
            } else {
                val worn = shearable.create().getData(DataComponentTypes.EQUIPPABLE)
                val interact = worn?.property("Equippable", "equipOnInteract")
                val sheared = worn?.property("Equippable", "canBeSheared")
                val sound = soundKey(worn?.property("Equippable", "shearSound"))
                (interact == true && sheared == true && sound == bell) to "equipOnInteract $interact, canBeSheared $sheared, shearSound $sound"
            }
        }
        verdict("glider") {
            val stack = item(Material.LEATHER_CHESTPLATE) {
                glider = true
                equippable = Equippable(EquipmentSlot.CHEST, assetId = Equippable.ELYTRA)
            }.create()
            stack.hasData(DataComponentTypes.GLIDER) to "glider ${stack.hasData(DataComponentTypes.GLIDER)}"
        }
    }

    private fun toolAndAttributes() {
        val hammer = Tool(
            rules = listOf(
                Tool.Rule(KeySet.tag(Key.key("minecraft:mineable/pickaxe")), speed = 12f, correctForDrops = true),
                Tool.Rule(KeySet.of(Key.key("minecraft:stone"), Key.key("minecraft:dirt")), speed = 2f, correctForDrops = false),
            ),
            defaultMiningSpeed = 0.5f,
            damagePerBlock = 2,
        )
        verdict("tool-rules") {
            val spec = item(Material.STICK) { tool = hammer }
            val stack = spec.create()
            val tool = stack.getData(DataComponentTypes.TOOL)
            val first = tool?.rules()?.getOrNull(0)
            val second = tool?.rules()?.getOrNull(1)
            val tag = (first?.blocks() as? Tag<*>)?.tagKey()?.key()
            val blocks = second?.blocks()?.values()?.map { it.key() }?.toSet()
            val ok = tool?.defaultMiningSpeed() == 0.5f && tool.damagePerBlock() == 2 &&
                tag == Key.key("minecraft:mineable/pickaxe") && first.speed() == 12f && first.correctForDrops() == TriState.TRUE &&
                blocks == setOf(Key.key("minecraft:stone"), Key.key("minecraft:dirt")) && second.correctForDrops() == TriState.FALSE &&
                ItemComponents.of(stack).tool == hammer
            ok to "speed ${tool?.defaultMiningSpeed()}, damage ${tool?.damagePerBlock()}, tag $tag ${first?.speed()} " +
                "${first?.correctForDrops()}, blocks $blocks ${second?.correctForDrops()}, read ${ItemComponents.of(stack).tool}"
        }
        val creativeSafe = item(Material.STICK) { tool = Tool(canDestroyBlocksInCreative = false) }
        verdict("tool-creative-breaking") {
            if (floor) {
                refused(creativeSafe, "tool")
            } else {
                val value = creativeSafe.create().getData(DataComponentTypes.TOOL)?.property("Tool", "canDestroyBlocksInCreative")
                (value == false) to "canDestroyBlocksInCreative $value"
            }
        }
        verdict("attribute-modifiers") {
            val spec = item(Material.IRON_SWORD) {
                attribute(Key.key("minecraft:attack_damage"), 10.0, slot = EquipmentSlotGroup.MAINHAND, id = Key.key("sculk-itest:damage"))
                attribute(Key.key("minecraft:armor"), 0.5, AttributeModifier.Operation.MULTIPLY_SCALAR_1, EquipmentSlotGroup.HEAD)
            }
            val stack = spec.create()
            val entries = stack.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS)?.modifiers().orEmpty()
            val damage = entries.singleOrNull { it.attribute() == Attribute.ATTACK_DAMAGE }
            val armor = entries.singleOrNull { it.attribute() == Attribute.ARMOR }
            val ok = entries.size == 2 && damage?.modifier()?.amount == 10.0 && damage.group == EquipmentSlotGroup.MAINHAND &&
                damage.modifier().key.asString() == "sculk-itest:damage" &&
                armor?.modifier()?.operation == AttributeModifier.Operation.MULTIPLY_SCALAR_1 && armor.group == EquipmentSlotGroup.HEAD &&
                armor.modifier().key.asString() == "sculk:item/minecraft/armor/head" && ItemComponents.of(stack).attributes == spec.attributes
            ok to "modifiers ${entries.map { "${it.attribute().key} ${it.modifier()} ${it.group}" }}"
        }
        verdict("damage-resistant-repairable-enchantable") {
            val spec = item(Material.DIAMOND_SWORD) {
                damageResistant = Key.key("minecraft:is_fire")
                repairable = KeySet.tag(Key.key("minecraft:planks"))
                enchantable = 15
            }
            val stack = spec.create()
            // 1.21.4 and 1.21.11 hand the tag back as a TagKey, 26.1 and later as a Tag.
            val resistant = when (val types = stack.getData(DataComponentTypes.DAMAGE_RESISTANT)?.property("DamageResistant", "types")) {
                is TagKey<*> -> types.key()
                is Tag<*> -> types.tagKey().key()
                else -> types
            }
            val repair = (stack.getData(DataComponentTypes.REPAIRABLE)?.types() as? Tag<*>)?.tagKey()?.key()
            val enchant = stack.getData(DataComponentTypes.ENCHANTABLE)?.value()
            val read = ItemComponents.of(stack)
            val ok = resistant == Key.key("minecraft:is_fire") && repair == Key.key("minecraft:planks") && enchant == 15 &&
                read.damageResistant == spec.damageResistant && read.repairable == spec.repairable && read.enchantable == 15
            ok to "damage resistant $resistant, repairable $repair, enchantable $enchant"
        }
        verdict("repairable-by-items") {
            val stack = item(Material.WOODEN_SWORD) { repairable = KeySet.of(Key.key("minecraft:diamond")) }.create()
            val items = stack.getData(DataComponentTypes.REPAIRABLE)?.types()?.values()?.map { it.key() }
            (items == listOf(Key.key("minecraft:diamond"))) to "repairable $items"
        }
    }

    private fun contentComponents() {
        // A made-up skin texture: the component carries any value, and nothing is looked up.
        val texture = "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvc2N1bGsifX19"
        val id = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5")
        verdict("profile-heads") {
            val textured = item(Material.PLAYER_HEAD) { profile = Profile(name = "Sculk", uuid = id, texture = texture) }
            val started = System.nanoTime()
            val stack = textured.create()
            val named = item(Material.PLAYER_HEAD) { profile = Profile(name = "Notch") }.create()
            val millis = (System.nanoTime() - started) / 1_000_000
            val read = stack.getData(DataComponentTypes.PROFILE)
            val value = read?.properties()?.firstOrNull { it.name == "textures" }?.value
            val name = named.getData(DataComponentTypes.PROFILE)?.name()
            val ok = read?.name() == "Sculk" && read.uuid() == id && value == texture && name == "Notch" &&
                ItemComponents.of(stack).profile == textured.profile && millis < 1000
            ok to "name ${read?.name()}, uuid ${read?.uuid()}, texture ${value?.take(12)}, named $name, built in $millis ms"
        }
        verdict("potion-contents") {
            val spec = item(Material.POTION) {
                potion = Potion(
                    base = Key.key("minecraft:strong_healing"),
                    color = Color.fromRGB(0x7f5af0),
                    effects = listOf(StatusEffect(speed, 45.seconds, amplifier = 2, ambient = true, icon = false)),
                    customName = "sculk_tonic",
                )
            }
            val stack = spec.create()
            val contents = stack.getData(DataComponentTypes.POTION_CONTENTS)
            val effect = contents?.customEffects()?.singleOrNull()
            val ok = contents?.potion()?.key == Key.key("minecraft:strong_healing") && contents.customColor() == Color.fromRGB(0x7f5af0) &&
                contents.customName() == "sculk_tonic" && effect?.type?.key == speed && effect.duration == 900 && effect.amplifier == 2 &&
                effect.isAmbient && !effect.hasIcon() && ItemComponents.of(stack).potion == spec.potion
            ok to "potion ${contents?.potion()}, colour ${contents?.customColor()}, name ${contents?.customName()}, effect $effect"
        }
        verdict("written-and-writable-books") {
            val rules = WrittenBook("Rules", "Server", listOf(Component.text("Be kind"), Component.text("No griefing")), generation = 1)
            val written = item(Material.WRITTEN_BOOK) { writtenBook = rules }.create()
            val content = written.getData(DataComponentTypes.WRITTEN_BOOK_CONTENT)
            val draft = item(Material.WRITABLE_BOOK) { writableBook = WritableBook(listOf("first", "second")) }.create()
            val pages = draft.getData(DataComponentTypes.WRITABLE_BOOK_CONTENT)?.pages()?.map { it.raw() }
            val ok = content?.title()?.raw() == "Rules" && content.author() == "Server" && content.generation() == 1 && content.resolved() &&
                content.pages().map { plain.serialize(it.raw()) } == listOf("Be kind", "No griefing") &&
                pages == listOf("first", "second") && ItemComponents.of(written).writtenBook == rules
            ok to "title ${content?.title()?.raw()}, author ${content?.author()}, resolved ${content?.resolved()}, " +
                "pages ${content?.pages()?.size}, draft $pages"
        }
        verdict("container-bundle-and-crossbow") {
            val kit = item(Material.SHULKER_BOX) { container(item(Material.STONE) { amount = 16 }, item(Material.DIAMOND)) }.create()
            val bag = item(Material.BUNDLE) { bundle(item(Material.ARROW) { amount = 8 }) }.create()
            val crossbow = item(Material.CROSSBOW) { chargedProjectiles(item(Material.ARROW)) }.create()
            val inside = kit.getData(DataComponentTypes.CONTAINER)?.contents()?.map { "${it.type}x${it.amount}" }
            val carried = bag.getData(DataComponentTypes.BUNDLE_CONTENTS)?.contents()?.map { "${it.type}x${it.amount}" }
            val loaded = crossbow.getData(DataComponentTypes.CHARGED_PROJECTILES)?.projectiles()?.map { it.type }
            val ok = inside == listOf("STONEx16", "DIAMONDx1") && carried == listOf("ARROWx8") && loaded == listOf(Material.ARROW)
            ok to "container $inside, bundle $carried, crossbow $loaded"
        }
    }

    private fun tooltipAndNames() {
        verdict("custom-name-and-item-name") {
            val stack = item(Material.DIAMOND) {
                name = "<primary>Gem"
                customName = "<primary>Renamed Gem"
            }.create()
            val custom = stack.getData(DataComponentTypes.CUSTOM_NAME)
            val own = stack.getData(DataComponentTypes.ITEM_NAME)?.let(plain::serialize)
            val ok = custom?.let(plain::serialize) == "Renamed Gem" && custom.decoration(TextDecoration.ITALIC) == TextDecoration.State.FALSE &&
                own == "Gem"
            ok to "custom ${custom?.let(plain::serialize)} italic ${custom?.decoration(TextDecoration.ITALIC)}, item name $own"
        }
        verdict("tooltip-style") {
            val style = item(Material.DIAMOND) { tooltipStyle = Key.key("sculk-itest:gold") }.create().getData(DataComponentTypes.TOOLTIP_STYLE)
            (style == Key.key("sculk-itest:gold")) to "tooltip style $style"
        }
        verdict("hidden-components") {
            val stack = item(Material.POTION) {
                potion = Potion(base = Key.key("minecraft:healing"))
                attribute(Key.key("minecraft:luck"), 1.0)
                hide(Key.key("minecraft:potion_contents"), Key.key("minecraft:attribute_modifiers"))
            }.create()
            if (floor) {
                // 1.21.4: attribute modifiers hide through their own flag, potion contents only through the catch-all.
                val additional = stack.hasData(DataComponentTypes.HIDE_ADDITIONAL_TOOLTIP)
                val attributes = stack.itemMeta.hasItemFlag(ItemFlag.HIDE_ATTRIBUTES)
                (additional && attributes) to "hide_additional_tooltip $additional, attributes flag $attributes"
            } else {
                // TooltipDisplay.hiddenComponents is a Set<DataComponentType>; reflection loses the type argument.
                @Suppress("UNCHECKED_CAST")
                val hidden = (stack.component("TOOLTIP_DISPLAY")?.property("TooltipDisplay", "hiddenComponents") as? Set<DataComponentType>)
                    ?.map { it.key() }?.toSet()
                (hidden == setOf(Key.key("minecraft:potion_contents"), Key.key("minecraft:attribute_modifiers"))) to "hidden $hidden"
            }
        }
    }

    private fun versionTraps() {
        verdict("trident-and-spear-animations") {
            val trident = item(Material.STICK) { consumable = Consumable(animation = UseAnimation.TRIDENT) }
            val spear = item(Material.STICK) { consumable = Consumable(animation = UseAnimation.SPEAR) }
            val written = trident.create().getData(DataComponentTypes.CONSUMABLE)?.animation()?.name
            val readBack = ItemComponents.of(trident.create()).consumable?.animation
            if (floor) {
                // 1.21.4 calls the trident's animation SPEAR and has no spear.
                val (refusedSpear, detail) = refused(spear, "SPEAR")
                (written == "SPEAR" && readBack == UseAnimation.TRIDENT && refusedSpear) to "trident wrote $written, read $readBack; $detail"
            } else {
                val spearWritten = spear.create().getData(DataComponentTypes.CONSUMABLE)?.animation()?.name
                (written == "TRIDENT" && readBack == UseAnimation.TRIDENT && spearWritten == "SPEAR") to
                    "trident wrote $written, read $readBack, spear wrote $spearWritten"
            }
        }
        verdict("map-colour") {
            val map = item(Material.FILLED_MAP) { mapColor = Color.fromRGB(0x2cb67d) }
            if (mapColourRemoved) {
                val failure = map.check().failureOrNull()
                (failure is SculkFailure.UnsupportedCapability && "map_color" in failure.capability) to "check gave $failure"
            } else {
                val colour = map.create().component("MAP_COLOR")?.property("MapItemColor", "color")
                (colour == Color.fromRGB(0x2cb67d) && ItemComponents.of(map.create()).mapColor == colour) to "map colour $colour"
            }
        }
        verdict("tooltip-lines-split-or-unsupported") {
            val whole = item(Material.PAPER) {
                lore("<muted>A line long enough that the client would wrap it on a narrow screen")
                hide(TooltipPart.ENCHANTMENTS)
                splitLines = false
            }
            if (!splits) {
                val failure = whole.check().failureOrNull()
                (failure is SculkFailure.UnsupportedCapability && "split_lines" in failure.capability) to "check gave $failure"
            } else {
                val read = ItemComponents.of(whole.create())
                val wraps = ItemComponents.of(item(Material.PAPER) { splitLines = true }.create()).splitLines
                (read.splitLines == false && wraps == true) to "split lines ${read.splitLines}, and $wraps when asked"
            }
        }
        verdict("vanilla-lines-hide-and-lore-stays") {
            val line = "Click to equip"
            val types = listOf(
                Material.DIAMOND_SWORD,
                Material.POTION,
                Material.SPAWNER,
                Material.MUSIC_DISC_CAT,
                Material.BUNDLE,
                Material.PAINTING,
            )
            val shown = types.map { type ->
                val spec = item(type) {
                    name = "Kit"
                    lore(line)
                    hideVanillaLines = true
                    if (type == Material.DIAMOND_SWORD) {
                        enchant(Key.key("minecraft:sharpness"), 3)
                        unbreakable = true
                    }
                    if (type == Material.POTION) potion = Potion(base = Key.key("minecraft:healing"))
                }
                type to tooltip(spec.create()) + tooltip(spec.create(), creative = true)
            }
            shown.all { (_, lines) -> lines == listOf("Kit", line, "Kit", line) } to "tooltips $shown"
        }
        verdict("vanilla-lines-hide-and-a-copied-stack-shows-its-text-again") {
            val hidden = item(Material.DIAMOND_SWORD) {
                name = "Old"
                hideTooltip = true
            }.create()
            val loreless = item(Material.DIAMOND_SWORD) {
                name = "Old"
                lore("Old line")
                hide(Key.key("minecraft:lore"))
                if (splits) splitLines = false
            }.create()
            val copies = listOf(hidden, loreless).map { old ->
                val before = old.clone()
                val spec = ItemSpec.from(old).getOrThrow().with {
                    name = "Kit"
                    lore("Click to equip")
                    hideVanillaLines = true
                }
                Triple(tooltip(spec.create()), tooltip(spec.with { hideTooltip = true }.create()), old == before)
            }
            val split = ItemComponents.of(ItemSpec.from(loreless).getOrThrow().with { hideVanillaLines = true }.create()).splitLines
            val shown = copies.all { (lines, silent, kept) -> lines == listOf("Kit", "Click to equip") && silent.isEmpty() && kept }
            (shown && split == (if (splits) false else null)) to "tooltips $copies, split lines $split"
        }
        verdict("vanilla-lines-hide-on-a-copied-map") {
            val numbered = item(Material.FILLED_MAP) {
                component(DataComponentTypes.MAP_ID, MapId.mapId(7))
                lore("Spawn")
            }
            val nameless = numbered.create().apply { unsetData(DataComponentTypes.ITEM_NAME) }
            val titled = numbered.with { writtenBook = WrittenBook("Atlas", "Sculk", listOf(Component.text("page"))) }.create()
            val copies = listOf(numbered.create(), nameless, titled).map { map ->
                val copy = ItemSpec.from(map).getOrThrow().with { hideVanillaLines = true }.create()
                val name = plain.serialize(map.effectiveName())
                Triple(name, tooltip(copy), copy.getData(DataComponentTypes.MAP_ID)?.id())
            }
            val kept = copies.all { (name, lines, id) -> lines == listOf(name, "Spawn").filter { it.isNotBlank() } && id == 7 }
            (kept && copies.last().first == "Atlas") to "name, tooltip and map $copies"
        }
        verdict("what-still-shows-of-a-hidden-tooltip") {
            val kit = item(Material.PAPER) {
                name = "Kit"
                lore("Click to equip")
                hideVanillaLines = true
            }
            val silent = kit.with { hideTooltip = true }.create()
            val loreless = kit.with { hide(Key.key("minecraft:lore")) }.create()
            val both = listOf("Kit", "Click to equip")
            val expected = listOf(emptyList(), if (floor) both else listOf("Kit"), if (floor) both else listOf("Kit"))
            val shown = listOf(tooltip(silent), tooltip(silent, creative = true), tooltip(loreless))
            (shown == expected) to "hidden, in creative and without lore $shown"
        }
        verdict("a-neutral-material-with-a-model-shows-only-its-text") {
            val shown = listOf("netherite_upgrade_smithing_template", "disc_fragment_5", "ominous_bottle").map { look ->
                val icon = item(Material.PAPER) {
                    name = "Kit"
                    lore("Click to equip")
                    model = Key.key("minecraft", look)
                    hideVanillaLines = true
                }.create()
                Triple(look, icon.getData(DataComponentTypes.ITEM_MODEL), tooltip(icon))
            }
            shown.all { (look, model, lines) -> model == Key.key("minecraft", look) && lines == listOf("Kit", "Click to equip") } to
                "icons $shown"
        }
        verdict("unbreakable-reads-the-same-everywhere") {
            val stack = item(Material.IRON_SWORD) { unbreakable = true }.create()
            ItemComponents.of(stack).unbreakable to "unbreakable ${ItemComponents.of(stack).unbreakable}"
        }
    }

    private fun rawAndReadSide() {
        verdict("raw-components") {
            val spec = item(Material.IRON_SWORD) {
                component(DataComponentTypes.REPAIR_COST, 7)
                component(DataComponentTypes.INTANGIBLE_PROJECTILE)
                remove(DataComponentTypes.ATTRIBUTE_MODIFIERS)
            }
            val stack = spec.create()
            val cost = stack.getData(DataComponentTypes.REPAIR_COST)
            val flag = stack.hasData(DataComponentTypes.INTANGIBLE_PROJECTILE)
            val modifiers = stack.hasData(DataComponentTypes.ATTRIBUTE_MODIFIERS)
            (cost == 7 && flag && !modifiers) to "repair cost $cost, intangible $flag, attribute modifiers left $modifiers"
        }
        verdict("registry-entries-are-checked") {
            val nope = Key.key("sculk-itest:nope")
            val failures = listOf(
                item(Material.STICK) { attribute(nope, 1.0) },
                item(Material.STICK) { consumable = Consumable(effects = listOf(ConsumeEffect.RemoveEffects(setOf(nope)))) },
                item(Material.STICK) { tool = Tool(listOf(Tool.Rule(KeySet.tag(nope), 2f))) },
                item(Material.STICK) { repairable = KeySet.of(nope) },
                item(Material.STICK) { damageResistant = nope },
                item(Material.STICK) { equippable = Equippable(EquipmentSlot.HEAD, allowedEntities = setOf(nope)) },
                item(Material.POTION) { potion = Potion(base = nope) },
                item(Material.STICK) { hide(nope) },
                item(Material.SHULKER_BOX) { container(item(Material.STICK) { attribute(nope, 1.0) }) },
            ).map { it.check().failureOrNull() }
            failures.all { it is SculkFailure.InvalidInput } to "failures $failures"
        }
        val everything = item(Material.PLAYER_HEAD) {
            name = "<primary>Everything"
            customName = "<primary>Renamed"
            lore("<muted>Holds every component")
            consumable = Consumable(effects = listOf(ConsumeEffect.ClearEffects))
            food = Food(2, 1f)
            useCooldown = UseCooldown(1.seconds)
            useRemainder = item(Material.BOWL)
            equippable = Equippable(EquipmentSlot.HEAD, assetId = Equippable.GOLD)
            glider = true
            tool = Tool(listOf(Tool.Rule(KeySet.of(Key.key("minecraft:stone")), 4f)))
            attribute(Key.key("minecraft:luck"), 2.0)
            deathProtection = DeathProtection()
            damageResistant = Key.key("minecraft:is_explosion")
            repairable = KeySet.of(Key.key("minecraft:gold_ingot"))
            enchantable = 22
            profile = Profile(name = "Sculk")
            potion = Potion(color = Color.TEAL)
            writtenBook = WrittenBook("Everything", "Sculk", listOf(Component.text("page")))
            tooltipStyle = Key.key("sculk-itest:gold")
            unbreakable = true
            hide(Key.key("minecraft:potion_contents"))
            component(DataComponentTypes.REPAIR_COST, 3)
            id = Key.key("sculk-itest:everything")
        }
        verdict("round-trip-keeps-every-component") {
            val stack = everything.create()
            val again = ItemSpec.from(stack).getOrThrow().create()
            val changed = ItemSpec.from(stack).getOrThrow().with { name = "<primary>Changed" }.create()
            // A new name is written over the stack's custom name too, or the old one would still show.
            val keptUnderChange =
                changed.matchesWithoutData(stack, setOf(DataComponentTypes.ITEM_NAME, DataComponentTypes.CUSTOM_NAME))
            val renamed = plain.serialize(changed.effectiveName())
            (again == stack && keptUnderChange && renamed == "Changed") to
                "equal ${again == stack}, kept under a change $keptUnderChange, renamed $renamed"
        }
        verdict("round-trip-keeps-what-paper-does-not-expose") {
            // custom_data outside Bukkit's persistent data, as ItemsAdder stores its ids.
            val foreign = server.itemFactory.createItemStack("minecraft:emerald[minecraft:custom_data={itemsadder:{id:\"ruby\"}}]")
            val again = ItemSpec.from(foreign).getOrThrow().create()
            val more = ItemSpec.from(foreign).getOrThrow().with { lore("<muted>Shop item") }.create()
            val kept = more.matchesWithoutData(foreign, setOf(DataComponentTypes.LORE))
            val carried = !foreign.isSimilar(ItemStack.of(Material.EMERALD))
            (carried && again == foreign && kept) to "carries custom data $carried, equal ${again == foreign}, kept under a change $kept"
        }
        verdict("from-refuses-empty-stacks") {
            val empty = ItemSpec.from(ItemStack.empty()).failureOrNull()
            (empty is SculkFailure.InvalidInput) to "empty gave $empty"
        }
        verdict("read-side-matches-the-spec") {
            val read = ItemComponents.of(everything.create())
            val ok = read.food == everything.food && read.useCooldown == everything.useCooldown && read.tool == everything.tool &&
                read.attributes == everything.attributes && read.deathProtection == everything.deathProtection &&
                read.damageResistant == everything.damageResistant && read.repairable == everything.repairable &&
                read.enchantable == 22 && read.profile == everything.profile && read.potion == everything.potion &&
                read.writtenBook == everything.writtenBook && read.tooltipStyle == everything.tooltipStyle && read.glider &&
                read.unbreakable && read.useRemainder?.type == Material.BOWL &&
                read.customName?.let(plain::serialize) == "Renamed" && read.lore.map(plain::serialize) == listOf("Holds every component") &&
                read.find(DataComponentTypes.REPAIR_COST) == 3 && read.isOverridden(DataComponentTypes.FOOD)
            ok to "food ${read.food}, tool ${read.tool}, attributes ${read.attributes}, profile ${read.profile}, potion ${read.potion}"
        }
        verdict("spec-from-configuration-with-a-newer-field") {
            val made = item(Material.STICK) { tool = Tool(canDestroyBlocksInCreative = false) }.check()
            (if (floor) made is SculkFailure.UnsupportedCapability else made.getOrNull() != null) to "on $version check gave $made"
        }
    }

    /** The value of the first of the components [fields] Paper declares, found by name as this plugin compiles against 1.21.4. */
    private fun ItemStack.component(vararg fields: String): Any? {
        val types = DataComponentTypes::class.java
        val field = fields.firstNotNullOfOrNull { name -> runCatching { types.getField(name) }.getOrNull() } ?: return null

        // Read back through the same component type, so the value type is the field's own.
        @Suppress("UNCHECKED_CAST")
        val type = field.get(null) as DataComponentType.Valued<Any>
        return getData(type)
    }

    /** Calls the accessor [name] of the Paper component interface [type], named relative to `datacomponent.item`, on this value. */
    private fun Any.property(type: String, name: String): Any? =
        Class.forName("io.papermc.paper.datacomponent.item.$type").getMethod(name).invoke(this)
}
