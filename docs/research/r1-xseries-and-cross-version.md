# R1. XSeries and the cross-version helper libraries: what Sculk must cover

Date: 2026-12-08. Base: `dev` at 08e5ed98. Read-only research; no code changed.

Goal: make Sculk the library a Paper 1.21.4 to 26.x plugin author reaches for instead of XSeries,
NBT-API, helper and the Folia scheduler shims. Legacy (1.8 to 1.20) support is out of scope. What is
in scope is everything that still matters on 1.21.4 and later: turning text from a config into a
registry entry, writing items to and reading them from YAML, sounds, particles, heads, and
scheduling that is correct on Folia.

Method and confidence. Sculk side: read `MODULES.md`, `COMPATIBILITY.md`, the sources and `api/*.api`
dumps of `sculk-registry`, `sculk-items`, `sculk-effects`, `sculk-text`, `sculk-world`,
`sculk-entity`, `sculk-config`, `sculk-coroutines`, `sculk-presentation`, `sculk-paper`. Every
"Sculk today" cell cites a file, or says "missing" after a grep of all `sculk-*/src/main`. XSeries
side: the GitHub README, releases page, issue list and the wiki XItemStack page were fetched on
2026-12-08; the earlier survey in `e1-commands-coroutines-compat.md` (C.1 to C.4) was reused. Where a
XSeries detail comes from my own knowledge of its API and was not re-read this session it is marked
(K). Web search found no SpigotMC review or forum thread about XSeries on 1.21+, so "what users love
and complain about" rests on the GitHub issues and release notes only; treat the sentiment claims as
thin.

## 1. What XSeries is today

v14.0.0 (2026-10-09, "Updated for v26.3.0"); 13.7.1 (2026-06-24, 26.2); 13.7.0 (26). MIT, Maven
Central, about 855 KB, Java 8 source, needs `api-version: 1.13` and must be shaded. 533 stars.
Modules: commons, core, new-bukkit, old-bukkit, paper-util. Since 13.x the registry classes are
`XModule`/`XRegistry` wrappers, not enums, because `Sound`, `Pattern` and `Art` became interfaces.

| Class | What it gives a plugin author |
| --- | --- |
| `XMaterial` | Name to material with legacy names, `matchXMaterial("diamond sword")` style lenient parsing, `parseItem`, `isSupported`. The thing most people shade XSeries for. |
| `XSound` | Name matching across versions, `Record` parsed from `"sound, volume, pitch"` text and played in one call (K). |
| `XPotion` | Effect-type name matching with legacy names (`INCREASE_DAMAGE`), `parseEffect("SPEED, 2, 30")` style text to an effect (K), effect builders. |
| `XEnchantment` | Fuzzy names (`sharp`, `FIRE`), legacy `DAMAGE_ALL` names, level helpers (K). |
| `XEntityType`, `XBiome`, `XAttribute`, `XPatternType`, `XItemFlag`, `XGameRule`, `XWorldBorder` | The same lookup idea for each Bukkit type; `XEntity` can modify an entity before it spawns (13.5.0). |
| `XBlock` | Cross-version block state: `isSimilar(Block, XMaterial)`, crop age, colour, waterlogging, `getType()` (13.4.0 made it experimental and deprecated most `is...()`). |
| `XTag` | Hand-curated material sets (SWORDS, PICKAXES, AXES, SHOVELS, HOES added 13.4.0; INVENTORY_NOT_DISPLAYABLE fixes in 13.5.0). 3,204 lines. |
| `XItemStack` | YAML to item and item to YAML (documented keys below), `giveOrDrop`, edit helpers (a request, #337, still open). |
| `XSkull` | Heads from a name, UUID, `textures.minecraft.net` URL or Base64, with a Mojang client, cache and rate limiter; 13.5.0 broke its API (own `MojangGameProfile`), 14.0.0 fixed `usercache.json` corruption on Velocity/Bungee backends. |
| `XParticle`, `ParticleDisplay`, `Particles` | Particle name matching, a serialisable `ParticleDisplay` description, about 50 shape generators (circle, sphere, helix, DNA, heart, vortex, tesseract, image rendering, lightning, rotateAround). |
| `ActionBar`, `Titles`, `MessageComponents` | Pre-Adventure senders. Dead weight on Paper. |
| `NoteBlockMusic` | Plays NBS note-block files to players (K). |
| `XReflection` family | `MethodHandle` wrappers, ASM proxies, `MinecraftMapping`, `NMSExtras` (split into `MinecraftCapability` in 14.0.0). Irrelevant for an API-only framework. |

XItemStack YAML, as documented on the wiki page fetched today: `material` (only required key), `name`
(legacy `&` colours), `lore` (string or list, `\n` allowed), `amount`, `damage`, `unbreakable`, `glow`
(fakes glow with Unbreaking I plus `HIDE_ENCHANTS`), `skull` (player name, UUID, URL or Base64, tried
in the order Base64, URL, UUID, name), `custom-model-data` (number, string, colour, bool or a
component with strings, floats, colours, flags), `item-model`, `enchants` (name to level),
`stored-enchants`, `flags`, `attributes` (a list with `AttributeName`, `name`, `amount`, `operation`,
`slot`), and material-specific keys: banner `patterns`, `color` for leather armour and potions, axolotl
and tropical fish bucket variants, shulker `contents`, `spawner`, crossbow `projectiles`, stew
`effects`, written-book `author`/`title`/`pages`/`generation`, map `scaling`/`location`/`color`,
compass `tracked`/`lodestone`, firework `power` and a `firework` section. The page does not document
`potion` or `nbt`.

Observed pain points (GitHub issues and releases): no unit tests (#149); enum versus static class on
modded hybrids (#239); `XItemStack` has no edit API (#337); lossy item round trip, a saved item does
not equal the original (#229); a YAML tag with a Java stream class name leaked into serialised
`effects` (#297, closed); `giveOrDrop` NoSuchMethodError on old servers (#303, closed); a breaking
`GameProfile` change in a minor line (13.5.0); a class-init crash in `ProfilesCore` on a 1.8.8 fork
(#423, 2026-11-18); 855 KB to shade and per-class static initialisation cost (from e1). None of the
open issues mention 26.x trouble, so the library is current; it is not stale.

## 2. Similar libraries, and what Sculk already answers

| Library | What people use it for | Sculk answer |
| --- | --- | --- |
| Item-NBT-API (tr7zw, 687 stars) | Read and write item and entity NBT; 1.20.5+ component helpers. | Data components via `ItemSpec` plus typed PDC (`sculk-items`); the remaining use is arbitrary `custom_data` interop, see gap 14. |
| lucko/helper | Item and menu builders, scheduler sugar, Gson-serialisable Bukkit objects, metadata. Maintainer: "no longer actively working on further API additions". | `ItemSpec`, `sculk-inventory`, `sculk-coroutines`, `sculk-config`. The serialisable Bukkit objects part is gap 3. |
| MorePaperLib (LGPL-3.0), FoliaLib (MIT), UniversalScheduler | One scheduler API over Bukkit and Folia. | `ExecutionContext` plus `SculkScope` tasks; `OwnerTasks.onEntity` for callbacks. Better, see section 5. |
| ProtocolLib wrappers | Packet access. | `sculk-packets-api`, typed, two backends. |
| Adventure platform | Adventure on Spigot. | Not needed on Paper. |

## 3. Parity matrix

Importance: 5 = authors will not switch without it; 1 = nobody on 1.21.4+ needs it.
"Sculk today" cites the file checked. All paths are under the repo root.

| Feature | XSeries / other | Sculk today | Imp. | Proposed API sketch |
| --- | --- | --- | --- | --- |
| Name to registry entry, lenient (`sharp`, `diamond sword`, `DIAMOND_SWORD`) | `XMaterial`, `XEnchantment`, `XPotion`, `XEntityType`, `XBiome`, `XSound`, `XAttribute`, `XPatternType` | Strict keys only: `Registries.get(registry, Key)` (`sculk-registry/src/main/kotlin/studio/sculk/registry/Registries.kt:26`). `ItemRef.parse` does not lowercase and rejects `DIAMOND_SWORD` (`sculk-items/.../ItemRef.kt:34`). `ParticleSpec.parse` lowercases but does not map `REDSTONE` (`sculk-effects/.../ParticleSpec.kt:324`). `AttributeKey.parse` strips the pre-1.21.2 `generic.` prefix but not `GENERIC_MAX_HEALTH` (`sculk-entity/.../Attributes.kt:52`). | 5 | `Registries.parse(RegistryKey.ENCHANTMENT, "sharp"): SculkResult<Enchantment>`; one resolver that tries key, then enum-style constant names from a generated table, then separators and case, then a unique prefix. |
| Old-name aliases across the supported range | Hand-written arrays in each enum | `aliases.txt`, 21 lines, only cross-version vanilla renames such as `chain -> iron_chain`; the boot suite fails on an untabled removal (`sculk-registry/src/main/resources/studio/sculk/registry/aliases.txt`, `RegistryAliases.kt:25`). Generated and checked, which is better than XSeries. Does not hold the pre-1.21 constant names configs still use. | 5 | Extend the same generated table with a `legacy-names` section per registry (constant name to key), checked by the same boot suite. |
| "Did you mean" and tab-complete lists | `matchXMaterial` friendly fuzzy match (K) | Missing. Failure messages name the registry and say whether the key was removed or split (`Registries.kt:30-60`) but offer no suggestion. | 4 | `Registries.suggest(registry, text, limit = 5): List<Key>`; fold the result into `SculkFailure.InvalidInput.hint`. |
| Per-key availability ("does this server have it, and since when") | `@XInfo(since = "26.1")` on constants, `isSupported()` | Missing. Capabilities cover APIs, not registry entries (`COMPATIBILITY.md`, Capabilities). `ItemSpec.check()` reports unknown entries only for the running server. | 4 | Generated `since`/`until` per key: `Registries.availability(registry, key)`; `check()` hints "needs Paper 1.21.11 or later". |
| Item to YAML and back | `XItemStack.serialize/deserialize` | Missing. `ItemSpec` has no serializer and `sculk-config` has no item type (`sculk-config/.../ConfigSerializers.kt:41-61` lists Duration, UUID, Locale, Path, Key only; no `ItemSpec` reference outside `sculk-items` and docs). `ItemSpec.from(stack)` keeps every component but is not text (`ItemSpec.kt:461`). | 5 | `ItemSpec` as a `ConfigSerializers` contextual serializer; `ItemSpec.toConfig(): Map<String, Any?>`, `ItemSpec.fromConfig(map): SculkResult<ItemSpec>`; key names a superset of XItemStack's so existing configs load. |
| Read XItemStack-format and `ItemStack.serialize()` YAML | Same | Missing. | 4 | `ItemSpecs.migrateLegacy(map)`: maps `material`, `enchants`, `flags`, `glow`, `custom-model-data`, `skull`, `attributes`, `potion`, banner and firework keys; reports each key it dropped. |
| Lossless raw component fallback in config | `nbt` key (K) | `RawComponent` (code only, no text form) (`RawComponent.kt:11`). | 3 | `components:` map of `minecraft:key: <SNBT>` in the item section, applied through `ItemSpecBuilder.component`. |
| Material and block state parse | `XMaterial.parseItem`, `XBlock` | `Material.matchMaterial(ref.key.asString())` only (`CustomItems.kt:98`). Block data is parsed by `Bukkit.createBlockData(state)` (`ParticleSpec.kt:78`, `Block.of`). | 4 | `Blocks.parse(text): SculkResult<BlockData>` accepting `oak_stairs[facing=north]`, legacy names, a unique suggestion on failure. |
| Block helpers (crop age, waterlogged, colour, similar) | `XBlock` | Missing. `sculk-world` has batch edits, tickets, rays, borders (`BlockEdits.kt`), not state helpers. | 3 | `Block.ageOrNull`, `Block.isRipe`, `Block.isWaterlogged` extensions in `sculk-world`, result-typed setters. |
| Material and item groups | `XTag` | `Registries.tag`, `isTagged`, `registerTags` over real datapack tags (`Registries.kt:62-85`, `Tags.kt:52`); `RegistryEntrySet` `#tag` and `!` selectors (`RegistryEntrySet.kt`). No ready-made "is this a sword" or "can this be placed". | 3 | `Items.isSword(stack)`, `isTool`, `isArmor`, `isPlaceable` defined by components (`Tool`, `Equippable`, `Weapon`) and vanilla tags, not curated lists. |
| Sound parse and play | `XSound` + `Record` | `SoundCue` and `SoundStep` over Adventure `Sound`, built in code only (`SoundCue.kt:51-114`); `Effects.play(cue, player)` (`Effects.kt:42`). No text form. | 4 | `SoundCue.parse("entity.experience_orb.pickup 1.0 1.2 master")`, a `sounds:` config shape, legacy names through gap 1. |
| Potion effect spec: parse, apply | `XPotion.parseEffect` | Effects only inside the potion item component (`ComponentWriter.kt`, `ItemComponents.kt`). No effect spec to apply to a player or entity from config. | 4 | `EffectSpec.parse("speed 2 30s ambient=false")`, `LivingEntity.apply(spec)`, reused by `ItemSpec` potions. |
| Enchantment helpers | `XEnchantment` | `ItemSpecBuilder.enchant(Key or Enchantment, level)` with a level cap check (`ItemSpec.kt:662-668`); level text only via gap 1. `stored-enchants` for books was noted missing in `o3` (line 38); re-check. | 3 | Gap 1 plus `stored-enchants` in the item config. |
| Heads and profiles | `XSkull` | `Profile(name, uuid, texture, signature)` with no lookup by design (`Contents.kt:15-46`); component written in `ComponentWriter.kt:227`. NPC skins: `Skin.player/textures/parse` (`sculk-npcs/.../Skin.kt:52-83`). No URL or "name or UUID or Base64" resolver, no cache. | 4 | `Heads.parse("eyJ0ZXh0...")` / URL / UUID / name returning a `Profile` (URL to Base64 is pure); `Heads.resolve(uuid)` suspend via Paper `PlayerProfile.update`, cached, never on a tick thread. Config key `head:`. |
| Particle names and config | `XParticle`, `ParticleDisplay` (serialisable) | `ParticleSpec.parse` for data-less particles only; data particles built in code (`ParticleSpec.kt:324-345`; `dust`, `block`, `item` at 285-316). `Particle.entries.firstOrNull` on every call. | 4 | `ParticleSpec.parse("dust #ff0000 1.5")`, `"block stone"`, `"item diamond"`; legacy names via gap 1; cached name map. |
| Particle shapes | `Particles` (about 50) | `Shape`: line, circle, arc, polygon, sphere, helix, cuboid, cube plus transforms and `plus` (`Shape.kt:55-159`). The rest (heart, cone, spiral, DNA, vortex, star, text, image) missing. Better: pure data, transforms, per-player visual budget (`VisualBudget.kt`). | 3 | `Shape.heart/star/spiral/cone/torus`, `Shape.text(string)`, `Shape.image(pixels)`. e1 already recommends porting the MIT maths. |
| Titles, action bar, messages | `Titles`, `ActionBar` | `Huds.title(player, title, subtitle, values, times)` and the action bar HUD surface (`Huds.kt:141,150`; `HudLayout.kt:167`), MiniMessage templates with unparsed values. A one-shot title needs a `Huds` instance. | 2 | A free `Text.title(player, ...)` one-liner in `sculk-text`. |
| Legacy `&a`, `&#rrggbb`, `§` text from old configs | XItemStack names use `&` | Missing. MiniMessage only; the only legacy serializer is inside `sculk-placeholderapi` (`Bridging.kt:121`). | 4 | `LegacyText.toTemplate("&aHello &#ff8800there"): String` (MiniMessage text, escapes `<`), plus `Text.legacy(...)` for trusted config. |
| Give, drop, count, take | `XItemStack.giveOrDrop` | Missing (only a doc example `player.inventory.addItem` in `ItemSpec.kt:840`). | 3 | `Inventories.give(player, stack): Leftover` (drops at feet on the entity's thread), `count(inv, ItemRef)`, `take(inv, ref, n): Boolean`. |
| Item matching by id, ignoring amount and damage | `XMaterial.isSimilar` | `CustomItems.ref(stack)`, `matches(stack, ref)` (`CustomItems.kt:107-114`); not for arbitrary specs. | 3 | `ItemSpec.matches(stack, ignore = AMOUNT, DAMAGE)`. |
| Entity type parse and pre-spawn edit | `XEntityType`, `XEntity` | Spawn specs applied before the entity enters the world (`EntitySpec.kt`, ADR-0038). Type text parse falls under gap 1. | 2 | Gap 1 only. |
| Game rules by name on every version | `XGameRule` | `GameRuleKey.parse`, 1.21.4 names translated (`GameRuleKey.kt:136`, `GameRuleNames.kt`). Done. | 1 | none |
| World border per player | `XWorldBorder` | `Borders` world and per-player (`Borders.kt:72-94`). Done. | 1 | none |
| Scheduling on Folia | MorePaperLib, FoliaLib, UniversalScheduler | `SculkScope.repeating/delayed/cron/batches`, `Debouncer`, `Throttler` (`sculk-coroutines/.../task/Tasks.kt:30-190`); `OwnerTasks.onEntity` (`sculk-paper/.../OwnerTasks.kt:51`). Kotlin-first; no plain-lambda scheduler for a Java plugin. | 3 | `Sculk.tasks.runAtEntity(entity) { }` returning a `SculkHandle` for Java callers (an `OwnerTasks` facade, no coroutines). |
| NBT read and write | Item-NBT-API | Components and typed PDC (`PdcCodec.kt`, `PdcKey.kt`). No view of `custom_data` written by other plugins or NBT-API. `ItemSpec.from(stack)` keeps it but is opaque. | 3 | `ItemData.read(stack): CustomDataView` (typed getters by path), writes via `ItemSpecBuilder.value`. Verify what Paper API exposes for `custom_data` first (UNVERIFIED). |
| Note block music | `NoteBlockMusic` (NBS) | Nothing; `SoundCue` could carry it (`SoundCue.kt`, `MAX_STEPS`). | 2 | `SoundCue.fromNbs(InputStream)`. |
| Reflection, NMS | `XReflection` | None, by rule (`CLAUDE.md`: no `kotlin-reflect`, no `net.minecraft` outside internals). | 1 | none |
| Packets | ProtocolLib wrappers | `sculk-packets-api` typed model, two backends, `canSend` (`MODULES.md`, Packets). | 1 | none |

## 4. Top 15 gaps to build, ranked

Ranked by how many adopters hit the gap, then by how cheaply it removes a reason to shade XSeries.
Gaps 1 to 5 are the parity floor: without them an author who already has XSeries in a project
cannot drop it.

1. **One lenient name resolver for every registry** (`Registries.parse`). Case, spaces, namespace,
   Bukkit constant names (`INCREASE_DAMAGE`, `GENERIC_MAX_HEALTH`, `ENTITY_EXPERIENCE_ORB_PICKUP`,
   `REDSTONE`, `SMOKE_NORMAL`), `SculkResult` with hints. This is XSeries' core value and the biggest
   hole: a `DIAMOND_SWORD` in an existing config fails today.
2. **Legacy-name table, generated and checked.** Extend `aliases.txt` (21 lines, cross-version
   renames only) with the constant-name to key mapping per registry, produced from the paper-api
   jars the compatibility tooling already scans and verified by the existing boot suite. XSeries
   maintains this by hand and it is where it is weakest. Feeds gap 1.
3. **`ItemSpec` to and from config**, with XItemStack's key names as a subset, a `ConfigSerializers`
   entry and a documented schema. Component coverage already exists in the spec; only the text form
   is missing.
4. **XItemStack and `ItemStack.serialize()` YAML importer** with a report of dropped keys, so a
   plugin that used XItemStack can read its users' existing files unchanged.
5. **Legacy colour text bridge** (`&a`, `&#rrggbb`, `§` to a MiniMessage template, escaping markup in
   the input). Every old item config starts with `name: "&2Cool Sword"`. The trusted-template rule in
   `CLAUDE.md` stays intact because the output is a template from config, never a value.
6. **Heads: `Heads.parse` and `Heads.resolve`.** Name, UUID, `textures.minecraft.net` URL, Base64,
   one `head:` key; URL and Base64 are pure, name and UUID go through a cached, off-thread Paper
   `PlayerProfile` lookup. `Profile` and the NPC `Skin` already hold the data.
7. **Sound config form** (`SoundCue.parse`, a `sounds:` shape with volume, pitch, source) plus the
   legacy names from gap 2. Sculk has the better engine (timed cues, budget); it lacks the one-line
   text.
8. **Potion effect spec** (`EffectSpec.parse`, apply to players and entities, reuse in `ItemSpec`).
   Effects are only reachable through the potion item component today.
9. **Particle config with data** (`dust #ff0000 1.5`, `block stone`, `item diamond`) and a cached
   name map, plus legacy names from gap 2.
10. **Per-key availability metadata** (`Registries.availability`), generated, surfaced in
    `ItemSpec.check()` and `RegistryEntrySet.resolve()` hints. Answers "does 26.x have this and
    since when" without version checks in author code, which `COMPATIBILITY.md` forbids.
11. **"Did you mean" suggestions** on every `InvalidInput` that names a registry entry, and a
    `suggest` call for tab completion. Cheap and very visible.
12. **`Blocks.parse` and block state helpers** (crop age, ripe, waterlogged) in `sculk-world`.
13. **Inventory helpers**: `give` with leftover drop on the owning thread, `count`, `take`, and
    `ItemSpec.matches` with ignore flags.
14. **`custom_data` interop view** so plugins can read what NBT-API or other plugins wrote. Check
    what Paper API exposes for the component before designing this (UNVERIFIED).
15. **Shape library to parity plus text and image shapes** (port the MIT shape maths as pure
    functions), then an optional NBS importer for `SoundCue`. Lowest importance, highest demo value.

Also worth a ticket, not in the 15: a plain-lambda task facade for Java plugin authors, and a free
`Text.title(...)` one-liner.

## 5. What Sculk already does better

- **Registry-based, not enum-based.** `Registries.get(RegistryKey, Key)` follows Paper's registries,
  so `Sound` becoming an interface, `Attribute` losing its prefix, or `chain` becoming `iron_chain`
  needs no library release. XSeries rewrote `XSound` for the 1.21.3 change and broke `XSkull`'s API
  in 13.5.0 for the `GameProfile` change.
- **The alias table is checked by the build.** The boot suite reads every anchor's real registries
  and fails when a key vanishes without a line in `aliases.txt` (`RegistryAliases.kt` header
  comment). XSeries' tables are typed by hand.
- **Typed failures with a reason.** `SculkResult` and `SculkFailure.InvalidInput` name the registry
  and say "split", "removed" or "added by a plugin from a bootstrap" (`Registries.kt:30-60`).
- **Tags that are real.** `RegistryEntrySet` (`#minecraft:logs`, `!` exclusion, unknown names are an
  error at load) and `registerTags` through Paper's lifecycle, against XTag's 3,204 lines of curated
  lists that need a release for every Minecraft version.
- **Items on data components with a spec you can compare.** One immutable `ItemSpec`, checked limits
  that would disconnect a client, `check()` per server, `from(stack)` that keeps unmodelled and
  other-plugin components (`ItemSpec.kt:461`), typed PDC codecs, and custom-item sources (`nexo:`,
  `oraxen:`, ItemsAdder, CraftEngine) behind `ItemRef`. XItemStack targets `ItemMeta` and cannot
  carry components it does not know.
- **Tooltip handling per version.** `LegacyItemAdapter` for 1.21.4 versus `TooltipDisplay` above,
  invisible to the author.
- **Folia-correct by construction.** Execution contexts (Global, Region, Entity, Async) with owner
  checks instead of a wrapper that picks a scheduler (`THREADING.md`, `PaperExecutor.kt:199`);
  `batches` bounds block work per tick; FoliaLib has no Canvas detection (e1), Sculk has a Canvas
  capability provider.
- **Effects with a budget.** `SoundCue` timed in ticks, `Shape` as pure data with transforms,
  `VisualBudget` per player, `Waypoints` and post effects behind adapters; `ParticleDisplay` has
  none of that and needed thread-safety fixes in 13.4.0.
- **No reflection and no NMS.** XSeries 14.0.0 spent a major release restructuring `NMSExtras`; Sculk
  has nothing to restructure.
- **Packets.** A typed model with `canSend` instead of ProtocolLib wrapper classes per version.
- **Testing.** Fakes for every consumer-facing interface in `sculk-testkit`; XSeries issue #149 (no
  unit tests) has been open since 2021.
- **Size and licence.** Modules are separate and small; nothing is bundled under GPL or LGPL
  (MorePaperLib is LGPL-3.0, a sellability risk when shaded into a premium jar).

## 6. Decisions this suggests

- Keep the line from `e1` (C.4): no enum-backed registries, no NMS, no 1.8 tables. The gap is not
  legacy support; it is the text that old configs and users still type. Gap 2 solves it as data
  checked by the build, not as an enum.
- Put the resolver in `sculk-registry` and the text forms next to the types they build
  (`sculk-items`, `sculk-effects`, `sculk-entity`), so no new module is needed. `sculk-config` is
  platform-neutral (`MODULES.md`), so the `ItemSpec` serializer must live in `sculk-items` or a small
  bridge module, not in `sculk-config`.
- All new parse entry points return `SculkResult` and start `@SculkExperimental`, matching `ItemRef`.

## Sources

- https://github.com/CryptoMorin/XSeries (README, fetched 2026-12-08)
- https://github.com/CryptoMorin/XSeries/releases (v13.4.0 to v14.0.0)
- https://github.com/CryptoMorin/XSeries/issues (#149, #239, #337, #364, #423)
- https://github.com/CryptoMorin/XSeries/wiki/XItemStack
- https://github.com/CryptoMorin/XSeries/issues/229 (item round trip; found by search, not fetched)
- https://github.com/tr7zw/Item-NBT-API (wiki home; component API pages not read)
- https://github.com/lucko/helper (README)
- `docs/research/e1-commands-coroutines-compat.md` sections C.1 to C.4; `docs/research/o5-developer-demand.md`; `docs/research/o3-items-components-registries.md`
