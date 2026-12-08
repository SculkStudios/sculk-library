# O3 — Items, data components, custom content and data-driven registries

Research date: 2026-12-08. Scope: what Sculk 6 (`dev`) covers in `sculk-items`, `sculk-recipes`,
`sculk-registry`, `sculk-inventory`, and what is missing. Verified = read in this repo or in
`tooling/compatibility/build/compatibility/paper-api.json` (ASM scan of the pinned anchors 1.21.4,
1.21.11, 26.1.2, 26.2, 26.3). Everything else is UNVERIFIED unless a source is cited in section 4.

Sculk today (verified by grep of `sculk-*/src/main` and `sculk-items/src/adapters`):

- `ItemSpec` writes 14 data components: `item_name`, `lore`, `enchantments`,
  `enchantment_glint_override`, `unbreakable`, `tooltip_display`/`hide_tooltip` (via adapter),
  `attribute_modifiers` (only to hide), `item_model`, `custom_model_data` (floats, flags, strings,
  colors), `max_stack_size`, `max_damage`, `damage`, `rarity`, `dyed_color`, plus the 1.21.11 combat
  set (`weapon`, `blocks_attacks`, `attack_range`, `swing_animation`/`attack_animation`,
  `use_effects`, `piercing_weapon`, `kinetic_weapon`, `minimum_attack_charge`).
- No raw `component(type, value)` escape hatch, no read side (stack to spec), no `custom_name`,
  no attribute modifiers, nothing for food and consumables, equippables, tools, trims, profiles.
- `CustomItems`, `CustomItemSource` (Nexo/Oraxen/ItemsAdder-style provider SPI with load readiness,
  blocks, furniture) and `ItemRef` exist, so interop with custom-item plugins is structurally there.
- `sculk-registry`: `composeRegistry`, `modifyEntries`, `discoverDatapack`, read-only `Registries.get`
  and `tag`, `RegistryEntrySet`, aliases. Generic over Paper's builders: no typed builders per registry.
- `sculk-recipes`: shaped, shapeless, cooking (4 cookers), stonecutting, smithing transform and trim,
  transmute, brewing. No crafter handling, no predicate/exact-component choice beyond `Ingredient.Exact`,
  no recipe book/unlock helpers, no `RecipeChoice.PredicateChoice`.

## 1. Coverage table

Ratings: MUST (most plugins hit it, hand-rolled today), SHOULD (common in premium plugins), NICE,
SKIP. "Since" is the Minecraft/Paper version the component or API exists (from the anchor scan where
possible; else UNVERIFIED).

### 1a. Data components

| Feature | Since | Sculk coverage | Rating and reason |
| --- | --- | --- | --- |
| `custom_name` (anvil-renamable name) | 1.20.5 | none (only `item_name`) | SHOULD: GUI/preview items want non-italic names; plugins mixing both confuse players |
| `item_name`, `lore` | 1.20.5 | `ItemCompiler` | done |
| `enchantments`, glint override | 1.20.5 | `ItemSpec.enchantments`, `glint` | done; `stored_enchantments` (books) missing: SHOULD |
| `attribute_modifiers` (add/remove, slot, operation, display) | 1.21 (display field 1.21.5, `AttributeModifierDisplay` in 1.21.11 jar) | hide only (adapter) | MUST: custom weapons/armour stats are the commonest item feature |
| `unbreakable`, `max_damage`, `damage`, `max_stack_size`, `rarity` | 1.20.5/1.21.4 | `ItemSpec` | done |
| `item_model` | 1.21.2 | `ItemSpec.model` | done; MUST keep, see 1c for no-pack tricks |
| `custom_model_data` floats/flags/strings/colors | 1.21.4 | `CustomModel` | done |
| `tooltip_display` (hide_tooltip + hidden_components) | 1.21.5 | `hideTooltip`, `TooltipPart` (4 parts) | SHOULD: only 4 of the hideable components exposed; no arbitrary `hide(componentKey)` |
| `tooltip_style` | 1.21.2 | none (no Paper `DataComponentTypes` entry in the scan diff; present in all anchors so not listed) | SHOULD: key for "no resource pack" colored tooltips; needs pack for art but vanilla styles exist |
| `consumable` (time, animation, sound, particles, effects) | 1.21.2 | none | MUST: custom foods, potions, "right-click to use" items |
| `food` (nutrition, saturation, can_always_eat) | 1.20.5, restructured 1.21.2 | none | MUST (pairs with consumable) |
| `use_remainder` | 1.21.2 | none | SHOULD: bottle/bowl returns |
| `use_cooldown` (seconds, group) | 1.21.2 | none | MUST: ability items with visible cooldown overlay, replaces manual cooldown maps |
| `equippable` (slot, model, camera overlay, allowed_entities, dispensable, swappable, damage_on_hurt, equip_on_interact, can_be_sheared) | 1.21.2, grew in 1.21.5/1.21.6 | none | MUST: custom armour, cosmetic hats, pumpkin-style head items |
| `glider` | 1.21.2 | none | NICE: elytra-like items; trivial flag |
| `damage_resistant` (tag of damage types) | 1.21.2 | none | SHOULD: fire/explosion-proof gear |
| `enchantable` | 1.21.2 | none | NICE |
| `repairable` | 1.21.2 | none | SHOULD: custom repair materials |
| `tool` (rules, default speed, damage per block, `can_destroy_blocks_in_creative` 1.21.5) | 1.20.5/1.21.5 | none | MUST: veinminer/hammer/tool-tiers plugins; rules built from block tags |
| `weapon`, `blocks_attacks`, `attack_range`, `piercing_weapon`, `kinetic_weapon`, `swing_animation`, `use_effects`, `minimum_attack_charge` | 1.21.11 jar (the 26.x line, e.g. spear) | `Combat.kt` + `CombatComponentAdapter` | done. Note `SWING_ANIMATION` key exists 1.21.11 to 26.2, `ATTACK_ANIMATION` only in the 26.3 jar; Sculk already lists both |
| `death_protection` (totem-like, with consume effects) | 1.21.2 | none | SHOULD: custom totems are popular |
| `jukebox_playable` | 1.21 | none | NICE: pairs with custom `JUKEBOX_SONG` registry (1.21.11) |
| `provides_trim_material`, `provides_banner_patterns` | 1.21.5/1.21.11 jar | none | NICE |
| `provides_pottery_pattern` | 26.3 jar only | none | SKIP |
| `potion_contents` (potion, custom color, custom effects, custom name) | 1.20.5 | none | MUST: custom potions/arrows in every RPG plugin |
| `potion_duration_scale` | 1.21.11 jar | none | NICE |
| `suspicious_stew_effects`, `ominous_bottle_amplifier` | 1.20.5/1.21 | none | NICE |
| `charged_projectiles`, `bundle_contents` | 1.20.5 | none | SHOULD: crossbow presets, preloaded bundles in shops |
| `container` (`ItemContainerContents`), `container_loot` (`SeededContainerLoot`) | 1.20.5 | none | SHOULD: preset shulker kits, loot-filled crates |
| `lodestone_tracker` | 1.20.5 | none | NICE: compass-to-location items (quest compass) |
| `profile` (`ResolvableProfile`, skin patch since 1.21.11) | 1.20.5 | none | MUST: player heads and textured heads are everywhere in GUIs |
| `banner_patterns`, `base_color`, `pot_decorations` | 1.20.5 | none | NICE |
| `firework_explosion`, `fireworks` | 1.20.5 | none | NICE |
| `instrument` (goat horn) | 1.21.2 jar; `INSTRUMENT` registry writable 1.21.11 | none | NICE |
| `map_id`, `map_decorations`, `map_color` | 1.20.5 | none | NICE. `MAP_COLOR` removed in the 26.3 jar (scan) |
| `writable_book_content`, `written_book_content` | 1.20.5 | none | SHOULD: guide/rules books handed to players |
| `trim` (`ItemArmorTrim`) | 1.20 | none | NICE |
| `break_sound` | 1.21.11 jar | none | NICE |
| `can_place_on`, `can_break` (`ItemAdventurePredicate`) | 1.20.5 | none | NICE: adventure maps/lobbies |
| `custom_data` (NBT) | 1.20.5 | none directly; PDC codecs in `studio.sculk.pdc` | SHOULD: read/write needed to interop with Nexo/ItemsAdder/MythicMC ids; Paper maps PDC under `custom_data` |
| `entity_data`, `bucket_entity_data`, `block_entity_data`, `block_state` | 1.20.5 | none | NICE (spawn eggs with preset mobs: SHOULD) |
| `creative_slot_lock`, `intangible_projectile`, `repair_cost`, `recipes` (knowledge book) | various | none | SKIP, except `repair_cost` NICE |
| Entity variant components (`cat/wolf/pig/cow/chicken/frog/...`, `sheep_color`, `shulker_color`, `tropical_fish_*`, `salmon_size`, `axolotl_variant`, `parrot_variant`, `llama_variant`, `rabbit_variant`, `horse_variant`, `villager_variant`, `mooshroom_variant`, `fox_variant`, `painting_variant`) | 1.21.5 to 1.21.11 jar | none | SKIP/NICE: used for cosmetic spawn eggs and pets; one generic `component()` covers them |
| `*_sound_variant` (cat, chicken, cow, pig, wolf) | 1.21.11 (wolf) / 26.1.2 (rest) jar | none | SKIP |
| `dye`, `cushion_color`, `waxed`, `sign_text_front/back`, `villager_food`, `mob_visibility`, `interact_animation`, `sulfur_cube_content`, `damage_type` | 26.1 to 26.3 jars | none | SKIP; version-gated, reachable through the generic hatch |

### 1b. Registries, tags, recipes, loot

| Feature | Since | Sculk coverage | Rating and reason |
| --- | --- | --- | --- |
| Custom enchantments via `RegistryEvents.ENCHANTMENT` | 1.21 | `composeRegistry` generic, no enchantment helper | MUST: biggest premium use case; the Paper builder is verbose (effects, exclusive set, supported items tag, anvil cost); no effect DSL |
| `RegistryEvents.DAMAGE_TYPE` | 1.21.4 | generic only | SHOULD: custom damage for bleed/poison attribution, `blocks_attacks` links |
| `BANNER_PATTERN`, `PAINTING_VARIANT`, `GAME_EVENT` | 1.21.4 | generic only | NICE |
| `JUKEBOX_SONG`, `INSTRUMENT` | 1.21.11 | generic only | NICE: needs a sound event; custom music discs |
| `DIALOG` (dialogs registered at bootstrap) | 1.21.11 | `sculk-dialogs` | done |
| `TRIM_MATERIAL`, `TRIM_PATTERN` | 26.2 | generic only | NICE; Unavailable before 26.2 (scan) |
| Entity variant registries (cat, wolf, pig, cow, chicken, frog, zombie nautilus) | 1.21.11 | generic only | SKIP |
| `SULFUR_CUBE_ARCHETYPE`, `TIMELINE`, `WORLD_CLOCK`, `DECORATED_POT_PATTERN` | 26.2/26.3 | timelines and clocks in `sculk-world` | SKIP here |
| Tag mutation (`LifecycleEvents.TAGS`, `PostFlattenTagRegistrar`) | 1.21.4 | none (read-only `Registries.tag`) | SHOULD: add custom items/blocks to `#minecraft:*` tags (e.g. pickaxe-mineable, enchant-supported); only the enchantment `getOrCreateTag` path is reachable today |
| Datapack discovery | 1.21.4 | `discoverDatapack` | done; `Configurer` (required/optional, title) unused |
| Registry alias for renames | all | `RegistryAliases` | done |
| Recipes: shaped, shapeless, cooking, stonecutting, smithing transform/trim, transmute, brewing | 1.21.4 | `RecipeSpec` | done; brewing is data-driven in 26.3 (`PotionBrewer` deprecated, `BrewingRecipe`): verify `Recipes` uses it |
| Recipe choices by component (`ExactChoice`, `RecipeChoice.PredicateChoice` 26.2+, `ItemTypeChoice` 1.21.11+) | 26.2 for predicate | `Ingredient.Exact(specs)` | SHOULD: Exact matches whole stack, but custom-item recipes need "has custom id" matching; predicate on 26.2+, fallback to listener below |
| Crafting-table custom result logic (`PrepareItemCraftEvent`, `CraftItemEvent`, crafter `CrafterCraftEvent`) | 1.21 | none | SHOULD: recipe results with dynamic NBT (repair, dye-blend) and crafter automation guards (stop custom ingredients being auto-crafted into vanilla) |
| Recipe book unlock/discovery helpers | all | none | SHOULD: `discoverRecipe` on join / on obtaining an ingredient |
| Loot tables: custom tables via datapack (`discoverDatapack`), `LootTable` API, `LootContext`, `LootTableEvent`/`PlayerLootTable`; loot predicates | 1.15 API, datapack since 1.21.4 | datapack discovery only | SHOULD: generating loot from an `ItemSpec`-based DSL and writing it to a generated datapack is what crate/mob-drop plugins want; no runtime registry (loot tables are not in `RegistryEvents`) |
| Predicates / advancements as data | datapack | via datapack only | NICE |
| Chat types | 1.19 | none (`RegistryEvents` has no CHAT_TYPE entry in the scan) | SKIP: Paper `ChatRenderer` covers it |
| Creative inventory tabs | n/a | none | SKIP (not server-controllable) |

### 1c. Item models, packs and interop

| Feature | Sculk coverage | Rating and reason |
| --- | --- | --- |
| Item model definitions in the pack (`items/<id>.json`: `model`, `composite`, `condition`, `select`, `range_dispatch`, `special`, `empty`, `bundle/selected_item`) | `sculk-resourcepack` ships packs, no item-model writer | SHOULD: a typed `ItemModelDef` writer (JSON, validated) into `sculk-resourcepack` lets plugins emit a model that reads `custom_model_data` strings/floats/flags/colors; it is read side only for players, so the spec is plain JSON. See sketch in 2.7 |
| Properties plugins drive: `custom_model_data` (floats for `range_dispatch`, strings for `select`, flags for `condition`, colors for tint), `component` (1.21.5), `has_component`, `damage`, `count`, `cooldown`, `use_duration`, `local_time`, `display_context`, `context_dimension`, `context_entity_type`, `trim_material`, `block_state` | `CustomModel` yes; components via `ItemSpec` only | SHOULD: document the mapping, add `ModelDriver` helpers (typed flags) |
| No-resource-pack tricks: `item_model = minecraft:<other item>` (re-skin a base item as another vanilla model), `tooltip_style` vanilla keys, `equippable` with a vanilla asset id (`minecraft:diamond`) to show vanilla armour on any base item, `glider` + `equippable` hats, `use_remainder`/`consumable` to change behaviour of any item, `custom_model_data` tints on `dyed_color` leather items | `ItemSpec.model` only | MUST: single biggest lever for "premium items with no pack"; needs `equippable` and `tooltip_style` first |
| Interop with Nexo, ItemsAdder, Oraxen, CraftEngine, MMOItems, ExecutableItems | `CustomItemSource`, `ItemRef`, `ItemLoadSignal`, `CustomItems.ref(stack)` | done structurally. Gap: no concrete adapters in the table of modules (UNVERIFIED whether they are planned; `k-m5-upstreams.md` names Nexo/Oraxen/ItemsAdder/CraftEngine as M5 upstreams). Model facts in section 3 |

## 2. API sketches (Kotlin, Sculk style)

Existing style: `item(Material) { ... }` builds an immutable `ItemSpec`; `check()` is the
server-aware validation returning `SculkResult`; new-version-only components return
`UnsupportedCapability` through `check()` and throw in `create()`. All sketches keep that, are
`@SculkExperimental` until proven on the anchors, and extend `ItemSpecBuilder` in `sculk-items`
unless another module is named. Each needs a fake or a pure-data form in `sculk-testkit` and ABI dumps.

### 2.1 Generic component hatch and read side (`sculk-items`) — MUST

```kotlin
// The one-line answer to every long-tail component. Typed so the value matches the key.
public fun <T : Any> ItemSpecBuilder.component(type: DataComponentType.Valued<T>, value: T)
public fun ItemSpecBuilder.component(type: DataComponentType.NonValued)           // glider etc.
public fun ItemSpecBuilder.unset(type: DataComponentType)                         // remove a prototype default

// Read side: what is on this stack, as a spec (used by menus, diffs, tests, config export).
public fun ItemSpec.Companion.read(stack: ItemStack): ItemSpec                     // lossy for unmodelled components, keeps them as raw
public fun ItemStack.edit(change: ItemSpecBuilder.() -> Unit): ItemStack           // apply on top, off-thread safe copy
```

Rule: unknown components are carried as raw `DataComponentType` + value so a spec built from a
Nexo item survives a round trip without being dropped.

### 2.2 Use and wear components (`sculk-items`) — MUST

```kotlin
public class Consumable(
    val duration: Duration = 1.6.seconds, val animation: UseAnimation = UseAnimation.EAT,
    val sound: Key? = null, val particles: Boolean = true, val effects: List<ConsumeEffect> = emptyList(),
)
public sealed interface ConsumeEffect {
    class ApplyEffects(val effects: List<PotionEffectSpec>, val probability: Float = 1f) : ConsumeEffect
    class RemoveEffects(val types: Set<Key>) : ConsumeEffect
    object ClearEffects : ConsumeEffect
    class TeleportRandomly(val diameter: Float = 16f) : ConsumeEffect
    class PlaySound(val sound: Key) : ConsumeEffect
}
public class Food(val nutrition: Int, val saturation: Float, val canAlwaysEat: Boolean = false)
public class Cooldown(val duration: Duration, val group: Key? = null)             // use_cooldown
public class Equippable(
    val slot: EquipmentSlot, val model: Key? = null, val cameraOverlay: Key? = null,
    val equipSound: Key? = null, val dispensable: Boolean = true, val swappable: Boolean = true,
    val damageOnHurt: Boolean = true, val allowedEntities: Set<Key>? = null,
)

val totemOfHaste = item(Material.TOTEM_OF_UNDYING) {
    name = "<gradient:#7f5af0:#2cb67d>Totem of Haste"
    consumable = Consumable(duration = 2.seconds, effects = listOf(ApplyEffects(listOf(haste(30.seconds, 2)))))
    cooldown = Cooldown(60.seconds, group = Key.key("shop:totems"))
    useRemainder = item(Material.STICK)
    equippable = Equippable(EquipmentSlot.HEAD, model = Key.key("minecraft:diamond"))   // vanilla art, no pack
}
```

`SculkResult` failures: a `ConsumeEffect.PlaySound` key not in the sound registry is `InvalidInput`
from `check()`. Equippable `model` keys are not registry-checked (they are pack assets), say so in KDoc.

### 2.3 Tools and attributes (`sculk-items`) — MUST

```kotlin
public class ToolRule(val blocks: RegistryEntrySet<BlockType>, val speed: Float? = null, val correctForDrops: Boolean? = null)
public class ToolSpec(val rules: List<ToolRule>, val defaultSpeed: Float = 1f, val damagePerBlock: Int = 1)
public fun ItemSpecBuilder.attribute(attr: Key, amount: Double, op: Operation = ADD_VALUE, slot: EquipmentSlotGroup = ANY, id: Key? = null)
// Modifier ids are Keys (1.21+); id defaults to a hash of (item id, attribute, slot) so reapplying is idempotent.
public fun ItemSpecBuilder.attributeDisplay(attr: Key, display: ModifierDisplay)  // 1.21.11 jar; Unsupported on 1.21.4 via check()
```

Attribute keys go through `sculk-entity`'s `AttributeKey` (probed per anchor), so
`generic.attack_damage` (pre-1.21.2) versus `attack_damage` is translated once, in one place.

### 2.4 Heads, potions, books, containers (`sculk-items`) — MUST/SHOULD

```kotlin
public sealed interface HeadSource { class Player(uuid: UUID); class Name(name: String); class Texture(base64Url: String) }
public var ItemSpecBuilder.head: HeadSource?              // profile; resolves off-thread, never blocks (returns pending spec)
public class PotionSpec(val base: Key?, val color: Color? = null, val effects: List<PotionEffectSpec> = emptyList(), val name: String? = null)
public fun ItemSpecBuilder.book(title: String, author: String, pages: List<String>)   // pages are MiniMessage templates, same rules as name
public fun ItemSpecBuilder.contents(items: List<ItemSpec>)                            // container; bundle via bundle(items)
```

Heads: the profile resolution can block on Mojang; the API returns a `SculkResult` future-like
`HeadHandle` completed on `Async`, and the menu shows a placeholder (`sculk-inventory` already has
diff rendering, so the swap is one slot write).

### 2.5 Enchantments (`sculk-registry`, new package `studio.sculk.registry.content`) — MUST

```kotlin
// Runs inside the PluginBootstrap; wraps composeRegistry(RegistryEvents.ENCHANTMENT).
context.enchantments {
    enchantment("shop:lifesteal") {
        description = "<red>Lifesteal"
        supportedItems = tag("minecraft:enchantable/sword")       // RegistryEntrySet, checked at compose
        primaryItems = null
        maxLevel = 3
        weight = 2
        minimumCost(base = 10, perLevel = 8); maximumCost(base = 40, perLevel = 8)
        anvilCost = 4
        slots(EquipmentSlotGroup.MAINHAND)
        exclusiveWith(tag("minecraft:exclusive_set/damage"))
    }
}
```

Runtime behaviour (effects) is not in the registry for plugins: Paper's builder does not expose
effect components (UNVERIFIED for 26.3), so the module ships a companion `EnchantEffects` listener
registry in `sculk-events` terms: `onHit(enchant) { attacker, victim, level -> }` with the right
execution context documented in `THREADING.md`. Name lookups reuse `Registries.get`.

Same builder pattern for `damageTypes {}` (1.21.4+), `jukeboxSongs {}`, `instruments {}`
(1.21.11+), `trims {}` (26.2+, `UnsupportedCapability` below).

### 2.6 Tags and loot (`sculk-registry`, `sculk-items`) — SHOULD

```kotlin
context.tags(RegistryKey.ITEM) {                         // LifecycleEvents.TAGS, PostFlattenTagRegistrar
    add("minecraft:swords", Key.key("shop:blade"))        // custom ids only meaningful for items/blocks the server knows
    create("shop:hammers", ref("minecraft:iron_pickaxe"))
}

public fun lootTable(key: Key, build: LootTableBuilder.() -> Unit): LootTableSpec
// Written as JSON into a generated datapack folder inside the plugin data dir, discovered with
// discoverDatapack; items come from ItemSpec so a drop is the same spec as the shop item.
val crate = lootTable("shop:crate") {
    pool(rolls = 2) { entry(blade, weight = 3); entry(totemOfHaste, weight = 1); condition(randomChance(0.5)) }
}
```

Loot tables are not a writable registry, so this is datapack generation; the spec compiles to the
vanilla JSON format and is validated by loading it back. `ItemSpec` must be serialisable to the item
stack JSON/SNBT form for this (see 2.1 read side).

### 2.7 Item model definitions (`sculk-resourcepack`) — SHOULD

```kotlin
public sealed interface ItemModelNode {
    class Model(val path: Key, val tints: List<Tint> = emptyList()) : ItemModelNode
    class Select(val property: SelectProperty, val cases: Map<String, ItemModelNode>, val fallback: ItemModelNode?) : ItemModelNode
    class Condition(val property: ConditionProperty, val onTrue: ItemModelNode, val onFalse: ItemModelNode) : ItemModelNode
    class Range(val property: RangeProperty, val scale: Float, val thresholds: List<Threshold>, val fallback: ItemModelNode?) : ItemModelNode
    class Composite(val models: List<ItemModelNode>) : ItemModelNode
    object Empty : ItemModelNode
}
// custom_model_data property helpers keep the item and the pack in step:
val ability = itemModel("shop:blade") { select(CustomModelData.string(0)) { case("fire", model("shop:item/blade_fire")); fallback(model("shop:item/blade")) } }
item(Material.DIAMOND_SWORD) { model = ability.key; customModel = CustomModel(strings = listOf("fire")) }
```

`ItemModelDef.check()` flags property names unknown to the target pack format (`pack.mcmeta`
range is already read from `version.json`).

### 2.8 Recipes additions (`sculk-recipes`) — SHOULD

```kotlin
public fun Ingredient.Companion.custom(ref: ItemRef): Ingredient   // matches by CustomItems id; PredicateChoice on 26.2+, craft listener below
public fun Recipes.guard(scope: ResourceScope, block: CraftGuard)  // cancels vanilla recipes that include custom ingredients (crafter too)
public fun Recipes.discoverOn(scope: ResourceScope, trigger: DiscoverTrigger, vararg recipes: NamespacedKey)
```

### 2.9 Custom-item adapters (`sculk-items-nexo`, `-itemsadder`, `-oraxen`, `-craftengine`) — SHOULD

One module each, `CustomItemSource` implementations (`compileOnly`, shaded, load readiness from
their load events, as `k-m5-upstreams.md` already records). Licence note, per the owner's rules:
Nexo is proprietary, Oraxen has its own licence, CraftEngine repository is GPL-3.0 (API artifact
unchecked), ItemsAdder API has no published licence: only `compileOnly` and flag in `LICENSING.md`.
MMOItems and ExecutableItems: NICE, through a PDC/NBT reader keyed to their stored ids (3.4).

## 3. 1.21.4 fallbacks and renames that bite

1. **Tooltip hiding**. 1.21.4 uses `HIDE_TOOLTIP` and `HIDE_ADDITIONAL_TOOLTIP` plus
   `ShownInTooltip` (verified: those classes and keys exist only in the 1.21.4 jar). 1.21.5+ replaces
   them with `TooltipDisplay` (`hideTooltip` plus a set of hidden component types). `Unbreakable`
   (class) also exists only in 1.21.4; later it is a non-valued component (`unbreakable` empty value
   in 26.x, per the anchor scan the class is absent). `ItemCompiler` already splits this with
   `TOOLTIP_DISPLAY` presence probing; every new component that has a `show_in_tooltip` flag on
   1.21.4 (attribute_modifiers, enchantments, dyed_color, unbreakable, can_break, can_place_on,
   trim, jukebox_playable, stored_enchantments) must go through the same adapter, so new builders
   must not expose `showInTooltip`.
2. **`SWING_ANIMATION` versus `ATTACK_ANIMATION`**: only 1.21.11 to 26.2 has `SWING_ANIMATION`;
   26.3 has `ATTACK_ANIMATION` (verified). Sculk lists both. 26.3 also adds `INTERACT_ANIMATION`.
3. **`MAP_COLOR`** exists 1.21.4 to 26.2 and is gone in 26.3 (verified; `MapItemColor` class too).
   Do not model it.
4. **Variant and colour components appear in waves**: wolf/cat/pig/cow/chicken/frog/variants
   at 1.21.11 jar; sound variants (cat, chicken, cow, pig) at 26.1.2, wolf sound variant at 1.21.11;
   `DYE` 26.1.2; sulfur cube 26.2; sign text, waxed, villager food, mob visibility, cushion colour,
   pottery pattern 26.3 (all verified from the scan). Anything above floor must be a probed
   capability, never a version compare, per `COMPATIBILITY.md`.
5. **1.21.4 has no combat set**: `weapon`, `blocks_attacks`, `attack_range`, `piercing_weapon`,
   `kinetic_weapon`, `use_effects`, `minimum_attack_charge`, `tooltip_display`, `potion_duration_scale`,
   `break_sound`, `provides_*`, `ResolvableProfile.SkinPatch` and `DataComponentHolder` all start at the
   1.21.11 jar. Sculk handles this via `check()`; same pattern for new ones.
6. **Registry writability by version** (verified): 1.21.4 has enchantment, damage type, banner
   pattern, painting variant, game event; 1.21.11 adds dialogs, jukebox songs, instruments and animal
   variants; 26.2 adds trim material/pattern and sulfur cube archetypes; 26.3 adds decorated pot
   pattern, timeline, world clock. `RegistryFreezeEvent` is gone in 1.21.11 (compose replaces it);
   `sculk-registry` already hides this.
7. **Experimental markers**: the scan shows `RegistryKey.ITEM` and `tagKey` `@Experimental` on 1.21.4
   only. Treat experimental API on the floor as the whole data-component surface (see
   `COMPATIBILITY.md`); the opt-in set is open question 5 in `b-paper-capability-map.md`.
8. **Component ordering/legacy `ItemMeta`**: after `setData`, a call into `ItemMeta` (`setDisplayName`,
   `setCustomModelData` int) may rewrite components (UNVERIFIED for Paper 26.3). Sculk's policy
   should be "components only", and the PDC codecs go through `editPersistentDataContainer`.
9. **Custom model data**: 1.21.4 changed from a single int to the four lists (floats, flags,
   strings, colors); the old `ItemMeta.setCustomModelData(int)` maps to float index 0 (UNVERIFIED).
   Packs written for 1.21.3 predicates (`overrides`) break on 1.21.4+, which is why `item_model` and
   item model definitions are the migration target.
10. **Item model definition renames** (wiki, see sources): `holder_type` became `context_entity_type`
    in 1.21.4-pre1; `component` property for select/condition came in 1.21.5; `display_context`
    `on_shelf` 1.21.9; `bed`/`standing_sign`/`hanging_sign` special models were removed in 26.2;
    26.1 added special models `end_cube`, `bell`, `book` and a `transformation` field. A typed
    `ItemModelDef` must carry per-property version ranges.
11. **Adventure**: `ItemLore` and `item_name` take `Component`; on 26.2+ the Adventure 5 changes in
    `COMPATIBILITY.md` apply (no deprecated click/hover API in book pages).

### 3.4 How custom-item plugins model items (UNVERIFIED unless noted)

- **Nexo / Oraxen / ItemsAdder / CraftEngine**: an item is a namespaced id from YAML plus a resource
  pack; the stack carries the id in PDC or `custom_data` (Nexo and Oraxen: PDC key; ItemsAdder: NBT
  `itemsadder` compound; CraftEngine: `craftengine:id`-style key). All build on `item_model` (1.21.2+)
  or `custom_model_data` on a vanilla base material; most now also set `equippable.model` for armour
  and `tooltip_style`. Items load asynchronously (verified in `k-m5-upstreams.md`), so adapters wait
  for their load events. Furniture and custom blocks use display or item-frame/interaction entities
  and note-block/tripwire/mushroom block states. `CustomItemSource.blocks` and `furniture` already
  model this.
- **MMOItems / ExecutableItems**: stats and abilities are NBT/PDC data on a vanilla stack; identity
  is `MMOITEMS_ITEM_ID` and an EI id in the tag (UNVERIFIED key names). They are rarely "registered
  items" and need a read-only `CustomItemProvider.identify` reader, no `create` from Sculk side.
- Consequence for Sculk: `ItemRef` (`namespace:id`) plus `identify(stack)` is the right interop key;
  what is missing is round-tripping unknown components (2.1) so Sculk never strips components a
  foreign plugin set.

## Top gaps in priority order

1. Generic `component()` hatch and `ItemSpec.read(stack)` (both missing).
2. Consumable, food, use_cooldown, use_remainder, equippable (no coverage; enables no-pack items).
3. Tool rules and attribute modifier writing (hide-only today).
4. Profile heads, potion contents, books, container/bundle contents.
5. Custom enchantment (and damage type, jukebox song, trim) builders over `composeRegistry`.
6. Tag mutation (`LifecycleEvents.TAGS`) and loot-table generation from `ItemSpec`.
7. Item model definition writer in `sculk-resourcepack` plus typed `custom_model_data` drivers.
8. Recipe custom-ingredient matching, craft guards (including crafter), recipe discovery.
9. Concrete Nexo/ItemsAdder/Oraxen/CraftEngine adapters (SPI exists).
10. `custom_name`, `stored_enchantments`, `tooltip_style`, wider `TooltipDisplay` hiding.

## 4. Sources

Verified in this repo:
- `tooling/compatibility/build/compatibility/paper-api.json` (anchor scan, generated by `scanPaperApi`)
- `sculk-items/src/main/kotlin/studio/sculk/item/*.kt`, `sculk-items/src/adapters`
- `sculk-recipes/.../RecipeSpec.kt`, `sculk-registry/.../RegistryBootstrap.kt`
- `COMPATIBILITY.md`, `MODULES.md`, `docs/research/b-paper-capability-map.md`, `k-m5-upstreams.md`

Fetched 2026-12-08 (partial; page text truncated by the fetch tool):
- https://docs.papermc.io/paper/dev/data-component-api (get/set/unset/reset, valued vs non-valued, no backwards-compat promise)
- https://docs.papermc.io/paper/dev/registries (compose, entryAdd, bootstrap only, Paper plugins only, experimental)
- https://minecraft.wiki/w/Items_model_definition (types, properties, version notes in item 10)
- https://minecraft.wiki/w/Data_component_format (only removed `map_color`, `swing_animation` and 26.4 sound additions were readable; the History section was not read)

Not fetched (UNVERIFIED, recommended next reading):
- https://minecraft.wiki/w/Equipment (equippable model asset format)
- https://minecraft.wiki/w/Item_modifier and https://minecraft.wiki/w/Loot_table
- https://jd.papermc.io/paper/26.3/io/papermc/paper/datacomponent/DataComponentTypes.html
- https://jd.papermc.io/paper/26.3/io/papermc/paper/registry/event/RegistryEvents.html
- https://docs.nexomc.com, https://docs.oraxen.com, https://itemsadder.devs.beer, https://github.com/Xiao-MoMi/craft-engine (item identity keys)
- https://www.minecraft.net/en-us/article/minecraft-java-edition-1-21-5 and the per-version changelog pages 1.21.9, 1.21.11, 26.1 to 26.3
