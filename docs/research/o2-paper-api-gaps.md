# O2 — Paper API gaps: 1.21.4 → 26.3 (and what is visible of 26.4)

Date: 2026-12-08. Scope: the Paper API itself. Method: Paper's own announcement posts for 1.21.7,
1.21.9/10, 1.21.11, 26.1, 26.2, 26.3, the 26.3 javadoc deprecated list, the docs roadmap and lifecycle
pages, plus the prior jar scans in `b-paper-capability-map.md`. Sculk coverage was read from the
`sculk-*/src/main` code by grep (symbol presence, then spot reads), not by running anything.

Evidence labels: **(P)** read on a primary Paper source this session; **(B)** taken from
`b-paper-capability-map.md` (jar scans, earlier session); **UNVERIFIED** = inferred from memory or
usage reasoning, not checked against a source. Popularity ratings are my judgement from the shape of
common Paper plugins (chat, join/quit, GUIs, economy, kits, claims, custom items, commands); I could
not run GitHub code search or reach Discord, so no rating below rests on counted usage.

Limits: the 1.21.5, 1.21.6 and 1.21.8 news posts returned 404 (URL guessed); 1.21.4 hard-fork
material is from (B). No Paper 26.4 changelog exists yet: the only primary statement is that a config
merge (Bukkit, Spigot, Paper files into one) is planned for 26.4 (P, 26.3 post). Merged-PR labels were
not enumerated (GitHub list not fetched), so small API additions between posts are not covered.

Ratings: **MUST** nearly every serious plugin hits it and Sculk has nothing; **SHOULD** common and
the raw API is awkward or version-fragile; **NICE** niche or raw API is already fine; **SKIP** not worth
owning.

## 1. Coverage table

"Covered generically" = `sculk-events` `listen<E>()` accepts any event class, so a new event needs no
Sculk code, but nothing models its version drift.

### 1a. Connection, join flow, player

| API | Paper | Sculk today | Rating, reason |
| --- | --- | --- | --- |
| `PlayerConnectionValidateLoginEvent`, `PlayerServerFullCheckEvent` (replace deprecated `PlayerLoginEvent`) | 1.21.7 (P) | none | MUST: whitelist, ban, queue, maintenance, full-server bypass all live here; the old event is deprecated and unstable |
| `PlayerConnectionInitialConfigureEvent`, `AsyncPlayerConnectionConfigureEvent`, `PlayerConnectionReconfigureEvent`, `reenterConfiguration`, `completeReconfiguration` | 1.21.7 (P) | probe only (`PaperPlatform` CONFIGURATION_PHASE; `sculk-resourcepack` Adapters) | MUST: one typed "configuration step" hook (packs, dialogs, code of conduct, data prefetch) shared by every Sculk module |
| `AsyncPlayerSpawnLocationEvent` (replaces `PlayerSpawnLocationEvent`, deprecated 1.21.9) | 1.21.7+ (P: deprecation text) | none | SHOULD: custom spawn/lobby routing is common |
| `PlayerCommonConnection`: `transfer`, `sendLinks`, `getClientOption`, `getClientBrandName` (26.2), cookies (`Readable/WritablePlayerCookieConnection`) | 1.21.7 (P: brand; B: rest) | none (grep: 0 hits for cookie, ServerLinks, ClientOption) | SHOULD: transfer + cookies are the only proxy-less hop/login-token path; links are tiny but free; brand/locale/view distance feed Floodgate-style UX decisions |
| Server links (`ServerLinks`, `PlayerLinksSendEvent`) | 1.21 (B) | none | NICE: a 10-line wrapper, keep in the connection module |
| `PlayerCodeOfConductSendEvent` | 26.2/26.3 (P) | none | NICE: per-player code of conduct is rare; capability row exists in `COMPATIBILITY.md` |
| Client info: `Player#getClientOption` (locale, view distance, chat visibility, main hand, skin parts) | 1.21 (B/UNVERIFIED exact set) | locale only via `sculk-text` | SHOULD: locale-driven translations need `PlayerLocaleChangeEvent` plus the initial value |
| `Player#postEffects` | 26.3 (P) | `sculk-effects` | covered |
| `Player#openVirtualSign`, `UncheckedSignChangeEvent` | 1.21.7 (P) | none | NICE: sign prompts are the classic text-input fallback; dialogs and anvil prompts already exist |
| `HumanEntity#setCooldown(Key, ticks)` grouped cooldowns | 1.21.7 (P) | `Cooldown` hits in `sculk-commands`/`sculk-items` are command-level; no item cooldown | NICE |
| `PlayerClientLoadedWorldEvent`, `ClientTickEndEvent` | 1.21.7 (P) | generic | NICE: "client ready" gate for teleport-in effects |
| `PlayerPickBlockEvent`, `PlayerPickEntityEvent`, `Entity#getPickItemStack` | 1.21.7 (P) | generic | SKIP |
| `PlayerInputEvent` / `Input` | before 1.21.4 (UNVERIFIED) | generic | NICE |
| `PlayerGameModeChangeEvent.Cause.GAMEMODE_SWITCHER` | 1.21.9 (P) | none | NICE: behavioural shim (see 3) |
| Chat: `AsyncChatEvent`, `ChatRenderer`, `SignedMessage`, `ChatType`, `AsyncChatDecorateEvent` | all (UNVERIFIED for decorate) | none in main code | MUST: chat formatting/channels/mentions is the most common plugin domain; `sculk-text` renders but nothing owns the pipeline |
| Player profiles, heads (`PlayerProfile`, `ResolvableProfile`, `DataComponentTypes.PROFILE`) | all; component 1.21.4+ | `Skin` in `sculk-npcs` only | MUST: heads in menus are everywhere, `ItemSpec` has no head |
| Scoreboard / teams / sidebar | all | `sculk-presentation` (+packets for Folia) | covered |
| Boss bars, titles, action bar (Adventure) | all | `sculk-presentation` | covered |
| Resource packs | all | `sculk-resourcepack` | covered |
| Conversation API (deprecated for removal 1.21.9), Metadata API (deprecated 1.21.9) | (P) | none; correct | SKIP |

### 1b. Items and data components

| API | Paper | Sculk today | Rating, reason |
| --- | --- | --- | --- |
| Data components on `ItemStack` (get/set/unset) | 1.21.3, stable-ish 26.2 b100 (P) | `ItemSpec` (name, lore, enchants, glint, unbreakable, tooltip hiding, item model, custom model data, stack size, durability, rarity, dye, attribute modifiers, weapon, blocks attacks, attack range, swing, use effects, piercing, kinetic, min attack charge; ADR-0028) | partly covered; gaps below |
| `CONSUMABLE`, `FOOD`, `USE_REMAINDER`, `USE_COOLDOWN` | 1.21.3+ | none | MUST: custom foods, potions-like items, cooldown items are the commonest custom-item feature |
| `EQUIPPABLE` (slot, model, sounds, dispensable, swappable, cameraOverlay), `GLIDER` | 1.21.3+ | none | MUST: custom armour, hats, cosmetics; needs the pack asset link |
| `TOOL` (rules, damage per block), `DAMAGE_RESISTANT`, `ENCHANTABLE`, `REPAIRABLE`, `DEATH_PROTECTION` | 1.21.3+ | none | SHOULD |
| `PROFILE` (heads) | 1.21.4+ | none | MUST (see 1a) |
| `CONTAINER`, `BUNDLE_CONTENTS`, `CHARGED_PROJECTILES` | 1.21.3+ | none | SHOULD: kits, shulker previews, backpacks |
| `POTION_CONTENTS`, `CUSTOM_NAME`, `TOOLTIP_STYLE`, `JUKEBOX_PLAYABLE`, `TRIM`, `LODESTONE_TRACKER`, `FIREWORKS`, `WRITTEN_BOOK_CONTENT`, `MAP_*`, `BANNER_PATTERNS`, `INSTRUMENT` | 1.21.3+ | none | SHOULD for POTION_CONTENTS, CUSTOM_NAME, TOOLTIP_STYLE, WRITTEN_BOOK_CONTENT; NICE rest |
| Raw component escape hatch (`ItemSpec.component(type, value)`) | n/a | none | MUST: lets authors use any of the 120 types before Sculk models it, while staying in the spec's validation and ABI story |
| `ItemStack.of`, `editPersistentDataContainer` | 1.21 / 1.21.4 | `sculk-items` | covered |
| `ItemType` / `BlockType` typed registries | pre-1.21, still experimental in 26.3 (B) | `Material` used | NICE: `Material` is stable; revisit when `ItemType` loses its marker |
| Item serialization `serializeAsBytes`/SNBT config form (ItemMeta serialization unsupported since 1.21.7, P) | 1.21.7 | `ItemSpec` is the config form | NICE: bytes round-trip for storage is missing (grep 0 hits for `serializeAsBytes`); needed by kit/backpack plugins |
| Item predicates / `ItemPredicate`-style matching, `RecipeChoice.ItemTypeChoice` (26.1, P) | 26.1 | `RecipeChoice` in `sculk-recipes` | NICE |
| Recipes incl. data-driven `BrewingRecipe`, `PotionMix` removal | 26.3 (P) | `sculk-recipes` uses `PotionMix` + `potionBrewer` | risk, see 3 |
| Custom items from other plugins | n/a | `CustomItemSources` + Nexo/Oraxen/ItemsAdder/CraftEngine | covered |

### 1c. Registries, lifecycle, datapacks

| API | Paper | Sculk today | Rating, reason |
| --- | --- | --- | --- |
| `PluginBootstrap`, `BootstrapContext`, `PluginLoader` / `PluginClasspathBuilder` | 1.20.5+, still experimental (B) | `sculk-paper`, `sculk-tooling-core` generated loader | covered |
| `LifecycleEvents.COMMANDS` | all | `sculk-commands-paper` | covered |
| `LifecycleEvents.DATAPACK_DISCOVERY` / `DatapackRegistrar` | 1.21.4, experimental (B) | `discoverDatapack` in `sculk-registry` | covered |
| `LifecycleEvents.TAGS` (`TagRegistrar`, post-flatten tags) | 1.21.4, experimental (B) | read-only tag lookups in `Registries.kt`; no registration | SHOULD: custom block/item tags are how plugins extend recipe choices, enchant targets and mob spawns |
| Registry compose/entry-add (generic) | 1.21.6/1.21.11 (P: `compose`) | `composeRegistry`, `modifyEntries`, freeze adapter | covered (generic, untyped) |
| Typed builders for enchantments | 1.21 | `RegistryEvents.ENCHANTMENT` use | partial: confirm a typed spec exists; no per-registry specs elsewhere |
| Custom paintings, banner patterns, damage types, wolf/cat/frog/chicken/cow/pig variants, instruments, jukebox songs | 1.21.4 to 1.21.11 (P: 1.21.7 post lists variants, damage types, paintings) | generic only, no specs; `DAMAGE_TYPE` read for item specs | SHOULD for jukebox songs, damage types, enchantments; NICE for variants, paintings |
| Trim materials/patterns, decorated pot patterns, sulfur cube archetypes | 26.2 / 26.3 (P: trim; B: pots) | `RegistryKey.TRIM_PATTERN` read | NICE |
| Dialog registry (`RegistryEvents.DIALOG`) | 1.21.11 (B) | `sculk-dialogs` RegisteredDialogs | covered |
| `RegistryAccess.getRegistry(RegistryKey)`; legacy `getRegistry(Class)` for removal (P) | all | key form used | covered |
| Datapack custom content (functions, advancements, loot tables, structures) | all | none for advancements and loot (grep 0 hits) | SHOULD: `Advancement` grant/progress and `LootTable` generation are standard quest/reward fare; owning module new (see 2) |

### 1d. Commands

| API | Paper | Sculk today | Rating, reason |
| --- | --- | --- | --- |
| `Commands`, `BasicCommand`, `CommandSourceStack`, flags | all | `sculk-commands-paper` | covered |
| Argument types: players, entities, positions, key, resource, time, uuid, world, game mode, color, component, item stack, block state, profiles | all/1.21 | 17 factories used (see `sculk-commands-paper`) | covered |
| Missing: `itemPredicate`, `blockPredicate`, `signedMessage`, `scoreboardDisplaySlot`, `objectiveCriteria`, `heightMap`, `entityAnchor`, `template*`, `integerRange`/`doubleRange`, `style`, `angle`, `axes`, `blockInWorldPredicate` | 1.21 to 26.3 (names UNVERIFIED against the jar) | none | NICE: do a probe pass against `paper-api.json` `members` and add what exists |
| `MessageComponentSerializer` for `LiteralMessage` | all | used by compile (UNVERIFIED) | covered |
| `PaperBrigadier`, `BukkitBrigadierCommand` (for removal, P) | 26.3 | not used | SKIP (good) |

### 1e. World, entity, chunks

| API | Paper | Sculk today | Rating, reason |
| --- | --- | --- | --- |
| Game rules registry (`GameRules`) | 1.21.11 (P) | `sculk-world` | covered |
| World keys, clocks, storage layout, create/unload | 26.1+ (P) | `sculk-world` | covered |
| Chunk tickets, async load, ray trace, borders, block batches | all | `sculk-world` | covered |
| `World#locateNearestPoi`, `locateAllPoiInRange`, `WorldCreator#forcedSpawnPosition` | 26.1 (P) | none | NICE: "find nearest village/structure" for RTP/spawn |
| Structures / `StructureManager`, `locateNearestStructure` | all | `Structure` hits in 7 files are mostly `sculk-worldedit` | NICE |
| Biome providers, `ChunkGenerator`, custom world gen | all | none | SKIP for 6.0: niche, huge surface |
| `Mannequin`, display entities, `Interaction` | 1.21.11 / 1.20 | `sculk-npcs`, `sculk-scenes` | covered |
| Entity spawn, goals, attributes, teleport, removal reason | all/26.2 | `sculk-entity` | covered |
| `EntityBreakEvent`, `EntityConstructEvent`, `EntityCollideWithEntityEvent`, `SulfurCubeSwallowItemEvent`, `EntityLungeEvent` etc. | 26.1 to 26.3 (P) | generic | NICE |
| Loot: `LootTable`, `LootContext`, `Lootable` | all | none | SHOULD (with advancements) |
| Spawner / trial spawner config | all | none (grep 0 hits) | NICE |
| `Vault`, `VaultChangeStateEvent`, `DecoratedPot#startWobble` | 1.21.7 / 1.21.11 (P) | none | SKIP |
| Server tick manager (`ServerTickManager`, `isPaused`) | 1.20.4 / 1.21.3 | `sculk-canvas` tick manager only | NICE |

### 1f. Build and platform surface

| API | Paper | Sculk today | Rating, reason |
| --- | --- | --- | --- |
| `paper-plugin.yml`, bootstrap/server dependencies, `join-classpath` | 1.20+ | `sculk-tooling-core`, Gradle and Maven plugins | covered |
| Library loader (`libraries:`) | all | used (Lettuce, Ktor, JDA) | covered |
| `ServerBuildInfo` brand and version | 1.21.4+ | `MinecraftVersion` | covered |
| Folia flag `folia-supported`, schedulers | all | `sculk-coroutines`, `sculk-paper` | covered |
| Paper config merge into one file | planned 26.4 (P) | none | watch: server-config reads (`paper-world.yml` paths) in `sculk-world` storage code may move; mark UNVERIFIED until the 26.4 post |
| Update checker (Modrinth/Hangar) | n/a | none | NICE: not a Paper API, but every premium plugin ships one; fits `sculk-web`+`sculk-config` |
| bStats / metrics | n/a | 3 files mention it | covered or planned (not checked) |

## 2. API sketches for MUST and SHOULD items

All sketches follow Sculk's rules: explicit, no operator DSLs, `SculkResult` for fallible I/O, a stated
execution context, one stability marker per declaration (omitted here for brevity), a fake in
`sculk-testkit` for every interface a consumer calls.

### 2.1 Join flow and connection: new module `sculk-connection` (Paper, depends on `sculk-paper`)

One typed pipeline over three Paper generations (`PlayerLoginEvent`, 1.21.7 connection events,
`AsyncPlayerSpawnLocationEvent`), selected by probe. Context: stages run on the connection's thread
(not a region) until `Joined`, where they hop to the entity context.

```kotlin
public interface JoinFlow {
    /** Runs off every region; may suspend. Context: Async. */
    public fun gate(priority: Int = 0, check: suspend (LoginAttempt) -> LoginVerdict): SculkHandle
    /** Configuration phase; use for packs, dialogs, code of conduct. Context: Async. Degraded on 1.21.4. */
    public fun configure(priority: Int = 0, step: suspend (ConfigurationSession) -> Unit): SculkHandle
    /** Chooses the first location. Context: Async. Capability: SpawnLocation, Unavailable below 1.21.7. */
    public fun spawn(step: suspend (SpawnRequest) -> SculkResult<Location>): SculkHandle
}
public sealed interface LoginVerdict { object Allow; data class Deny(val reason: Component) ; data class Queue(val position: Int) }
public class LoginAttempt(val profile: PlayerProfile, val address: InetAddress, val fullServer: Boolean, val clientBrand: String?)

public interface PlayerLink { // Context: Entity (the player)
    public fun transfer(host: String, port: Int): SculkResult<Unit>        // UnsupportedCapability on 1.21.4 only if probe fails
    public suspend fun readCookie(key: Key): SculkResult<ByteArray?>
    public fun storeCookie(key: Key, value: ByteArray): SculkResult<Unit>  // 5 KiB protocol limit: InvalidInput above
    public fun links(): ServerLinkSet                                      // edit via PlayerLinksSendEvent
    public val client: ClientInfo                                          // locale, viewDistance, chatVisibility, brand (26.2, else Degraded)
}
```

Fake: `FakeJoinFlow` that drives attempts through registered gates in priority order.

### 2.2 Chat: new module `sculk-chat` (Paper)

A renderer pipeline over `AsyncChatEvent` and `ChatRenderer`; every stage a pure function over
`ChatMessage` so it is testable without a server. Context: Async (Paper fires chat async; Folia too).

```kotlin
public interface Chat {
    public fun format(priority: Int = 0, formatter: ChatFormatter): SculkHandle
    public fun channel(key: Key, audience: (Player) -> Boolean): ChatChannel
    public fun filter(stage: suspend (ChatMessage) -> ChatDecision): SculkHandle   // Allow, Edit(Component), Deny(reason)
}
public fun interface ChatFormatter { public fun render(message: ChatMessage, viewer: Audience): Component }
public class ChatMessage(val sender: Player, val text: Component, val signed: SignedMessage?)
```

Trusted-template rule applies: the player's text enters MiniMessage only as an unparsed placeholder.
Signed-message handling: deleting or editing a signed message changes the client's chat state; the
docs on `SignedMessage` and `deleteMessage` were not read, so mark the exact semantics UNVERIFIED and
test with a real client before shipping.

### 2.3 `ItemSpec` components: extend `sculk-items`

```kotlin
public class ItemSpecBuilder {
    public fun consumable(seconds: Float = 1.6f, animation: ConsumeAnimation = ConsumeAnimation.EAT,
                          sound: Key? = null, effects: List<ConsumeEffect> = emptyList())
    public fun food(nutrition: Int, saturation: Float, alwaysEdible: Boolean = false)
    public fun useCooldown(seconds: Float, group: Key? = null)
    public fun useRemainder(item: ItemSpec)
    public fun equippable(slot: EquipmentSlot, model: Key? = null, sound: Key? = null,
                          dispensable: Boolean = true, swappable: Boolean = true, cameraOverlay: Key? = null)
    public fun tool(rules: List<ToolRule>, defaultSpeed: Float = 1f, damagePerBlock: Int = 1)
    public fun head(skin: Skin)                    // reuses sculk-npcs Skin or a neutral move of it into sculk-items
    public fun container(items: List<ItemSpec>)
    public fun potion(type: Key?, color: Color? = null, effects: List<PotionEffectSpec> = emptyList())
    /** Escape hatch for any component Sculk has not modelled. Fails in `check()` if the server lacks the type. */
    public fun <T : Any> component(type: ComponentKey<T>, value: T)
}
```

`check()` already returns `SculkResult<ItemSpec>`; new components report `UnsupportedCapability` per
type through the existing per-component probe (ADR-0028). Fakes: `FakeItems` extends to the new
fields. Item bytes: `ItemCodec.toBytes(ItemStack): ByteArray` / `fromBytes(ByteArray): SculkResult<ItemStack>`
over `ItemStack#serializeAsBytes`, with data-version stamped (Context: any).

### 2.4 Tags and typed registry specs: extend `sculk-registry`

```kotlin
public fun BootstrapContext.registerTags(block: TagPlan.() -> Unit)  // Context: bootstrap; Unavailable below 1.21.4
public class TagPlan {
    public fun items(tag: Key, vararg entries: Key, appendTo: Boolean = true)
    public fun blocks(tag: Key, vararg entries: Key, appendTo: Boolean = true)
}
public fun BootstrapContext.jukeboxSong(key: Key, spec: JukeboxSongSpec): SculkResult<Unit>   // 1.21.11+
public fun BootstrapContext.damageType(key: Key, spec: DamageTypeSpec): SculkResult<Unit>     // 1.21.4+
public fun BootstrapContext.enchantment(key: Key, spec: EnchantmentSpec): SculkResult<Unit>   // 1.21+
```

Each returns `UnsupportedCapability` where the provider is absent (per-registry rule in
`COMPATIBILITY.md`). A bootstrap exception shuts the server down, so builders validate before touching
Paper and return a failure instead of throwing.

### 2.5 Advancements and loot: new module `sculk-quests` (name open) or inside `sculk-world`

```kotlin
public interface Advancements { // Context: Entity for the player
    public fun grant(player: Player, key: Key): SculkResult<Unit>
    public fun progress(player: Player, key: Key): SculkResult<AdvancementProgress>
    public fun revoke(player: Player, key: Key): SculkResult<Unit>
}
public interface LootTables { // Context: Region owning the origin
    public fun roll(table: Key, origin: Location, looter: Player? = null, luck: Float = 0f): SculkResult<List<ItemStack>>
}
```

Custom advancement trees need datapack JSON; pair with `discoverDatapack`. Rating SHOULD because the
read/grant API is old and stable, the gap is only a typed, scope-aware wrapper.

### 2.6 Event shims: extend `sculk-paper` (`PaperEvents.kt`)

Version-stable facades for events Paper replaced, so application code never names a deprecated one.

```kotlin
public object PlayerEvents {
    public val armSwing: EventSource<ArmSwing>   // PlayerArmSwingEvent on 26.3+, PlayerAnimationEvent below
    public val spawn: EventSource<SpawnChoice>   // AsyncPlayerSpawnLocationEvent, else PlayerSpawnLocationEvent
}
```

## 3. Things Sculk wraps that Paper has changed or deprecated (risk list)

| Sculk code | Paper change | Risk and action |
| --- | --- | --- |
| `sculk-recipes/Recipes.kt:66-125` `PotionMix`, `server.potionBrewer.addPotionMix/removePotionMix` | `PotionMix` replaced by `BrewingRecipe`; `Bukkit.getPotionBrewer()` deprecated for removal in 26.3 (P deprecated list, 26.3 post) | HIGH: the brewing recipe DSL works only while the API remains; the removal lands in a major version. Add a `BrewingRecipe` path chosen by probe (26.3+), keep `PotionMix` below. Datapack-driven brewing means a runtime-registered brewing recipe may need the datapack route UNVERIFIED |
| `sculk-entity/Teleport.kt:71` `TeleportFlag.EntityState.RETAIN_PASSENGERS` | no effect since 1.21.10; `EntityState` flags are default behaviour; `Relative` flags replaced by `VELOCITY_*` and flagged for removal (P) | MEDIUM: documented as a shim in `COMPATIBILITY.md`; confirm the `eject()`/`closeInventory()` path is tested on 26.3 and delete the flag use when 1.21.4-1.21.9 leave the matrix |
| `sculk-world/WorldRules.kt:41` `GameRule.values()` | `GameRules` registry from 1.21.11, `GameRule` keeps old names (P) | LOW: already translated by `engine.naming`; `GameRule` is a class not an enum on newer jars (UNVERIFIED) |
| `sculk-items` `ItemSpec` hide/unbreakable | `ShownInTooltip` and `Unbreakable` removed 1.21.5 (B) | handled (ADR-0028) |
| `sculk-registry/FreezeEventAdapter` | `RegistryFreezeEvent` gone by 1.21.11 (B) | handled |
| `sculk-npcs` skins using `PlayerProfile` | `PlayerProfile.setId/setName` deprecated; `LookupProfileEvent` property writes ignored, use `FillProfileEvent` (P, for removal) | LOW: confirm `Skin.of(profile)` builds a new profile via `Server.createProfile` rather than mutating |
| `sculk-resourcepack` | `Player.getResourcePackHash()` always null (P); `PlayerResourcePackStatusEvent` does not fire for configuration-phase packs (`COMPATIBILITY.md`) | handled; keep the Adventure callback path |
| `sculk-paper` events: `PlayerCommandPreprocessEvent`, `PlayerRespawnEvent`, `PlayerInteractEvent` bridging | `PlayerLoginEvent` deprecated 1.21.7; bed events rewritten 1.21.11 (`BedEnterAction`) (P) | LOW now; becomes real when `sculk-connection` exists |
| Any `GameMode` gate checking `Cause.COMMAND` | gamemode switcher now `GAMEMODE_SWITCHER` (P) | LOW: none found in Sculk main; document in the shim list |
| `Biome`, `Art`, `Attribute`, `Villager.Type`, `PatternType` enum calls | `valueOf`/`values()` for removal, objects are registry-backed (P) | none found in Sculk main (grep `.values()` hit only `GameRule`); keep an architecture rule banning enum-style use of these types |
| `RegistryAccess.getRegistry(Class)` | for removal (P) | none; Sculk uses the `RegistryKey` form |
| Brigadier entrypoints `PaperBrigadier`, `BukkitBrigadierCommand` | for removal (P) | none; Sculk uses `Commands` |
| Adventure 5 `ClickEvent.Action` non-enum, `MessageType` removal | 26.2 (B) | handled by two-line test matrix |
| Bed PDC | beds lose block entities in 26.2; use `AsyncServerDataFixerRemoveBlockEntityEvent` (P) | LOW: Sculk exposes PDC codecs for "every holder"; check `sculk-items` PDC holder list does not advertise beds on 26.2+ |
| Spigot `DataPackManager`, `Metadatable`, Conversation API | gone or deprecated by 1.21.11 (B, P) | none in Sculk; fine |
| `Server#reload`, `/bukkit:reload` | deprecated 1.21.7; lifecycle handlers disable it (P) | LOW: tell consumers not to promise `/reload` support |
| `ItemStack` becomes an interface (roadmap) | planned, not in 26.3 (P) | MEDIUM when it lands: `ItemSpec.create()` and fakes must never `new ItemStack`; the scanner already catches class kind changes |
| `ItemType`, `PluginBootstrap`, `LifecycleEvents.TAGS`, `DatapackRegistrar` still experimental | 26.3 (B) | opt-ins stay per adapter source set |
| World storage and `paper-world.yml` location | moved 26.1; a config merge is planned for 26.4 (P) | MEDIUM for anything reading Paper config files; `sculk-world` `WorldStorage` should not read config files and the canary should check after 26.4 ships |

## 4. Recommended order of work

1. `sculk-items` components (consumable, food, equippable, head, container, escape hatch): smallest
   change, biggest author-visible win; extends a module that already has the probe machinery.
2. `sculk-connection` (join flow, cookies, transfer, client info): replaces the most-deprecated Bukkit
   surface and gives `sculk-resourcepack` and `sculk-dialogs` a shared configuration hook.
3. `sculk-chat`: new module; large audience; needs a real client for signed-message behaviour.
4. Brewing migration in `sculk-recipes` before 26.4 or the next Paper major removes `PotionMix`.
5. Tags registration and three typed registry specs (enchantment, jukebox song, damage type).
6. Advancements and loot wrapper; then NICE items in table order.

## 5. Sources

Primary (read this session):
- https://papermc.io/news/26-3 (EntityBreakEvent, post effects, RemovalReason, deprecations, 26.4 config merge)
- https://papermc.io/news/26-2 (Adventure 5, bed PDC, client brand, trim registries, deprecations)
- https://papermc.io/news/26-1 (versioning, world keys, ClockTimeSkipEvent, POI API, new events, no obfuscation)
- https://papermc.io/news/1-21-11 (GameRules registry, waypoint style, WorldBorder ticks, bed events)
- https://papermc.io/news/1-21-9-and-10 (teleport semantics, GAMEMODE_SWITCHER, Spawn event, Conversation and Metadata deprecation)
- https://papermc.io/news/1-21-7 (connection and configuration events, dialogs, variant/damage-type/painting registries, new events and cooldown API)
- https://jd.papermc.io/paper/26.3/deprecated-list.html (first 100k characters only of 678k; Scoreboard and Material sections not read)
- https://docs.papermc.io/paper/dev/roadmap/ (ItemStack to interface)
- https://docs.papermc.io/paper/dev/lifecycle/ (COMMANDS, handler priority, reload restriction)

Secondary (earlier session, `docs/research/b-paper-capability-map.md`): jar scans of six anchors,
Fill build lists, https://papermc.io/news/1-21, /1-21-3, /the-future-of-paper-hard-fork,
https://docs.papermc.io/paper/dev/registries/, /data-component-api/, /dialogs/, /pdc/,
/menu-type-api/, /folia-support/.

Not reached: 1.21.5, 1.21.6, 1.21.8 news posts (404 on guessed URLs); GitHub merged-PR lists and code
search; Paper Discord and forum; docs.papermc.io pages for Brigadier argument types and the scoreboard
API; any Paper 26.4 changelog (none exists as of this date).
