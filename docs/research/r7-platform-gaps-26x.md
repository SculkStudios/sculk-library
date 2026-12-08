# R7: Platform gaps for Paper 26.x, Folia and Velocity (2026-12-08)

Last sweep before 6.0 for Minecraft, Paper, Folia, Velocity and Adventure features that plugin authors use and Sculk
does not cover yet, with Paper 26.4 (`26.4-rc-2.build.48-alpha`) and Velocity 4.3.2 (`4.3.2-SNAPSHOT`) in focus.
Evidence is read from `dev` at `08e5ed98`. It does not repeat `o1`-`o7`, `p-feature-gap-plan.md` or the `h`/`i`/`j`
docs; where those already own a row it says so.

## Method and confidence

- **API diff (primary, exact).** The `-sources.jar` of `paper-api` `26.3.build.273-stable` (the pin in
  `COMPATIBILITY.md`) was unpacked next to `26.4-rc-2.build.48-alpha` and diffed file by file (142 files differ, 18 added,
  1 removed). The same was done for `velocity-api` `4.3.1` against `4.3.2-20261207.221608-9`. Every "Paper 26.4" claim
  below comes from that diff, not from release notes, so it describes rc-2 and may still move before 26.4 final.
- **Gameplay and data pack changes (secondary).** `minecraft.wiki/w/Java_Edition_26.4`, read only up to character
  100000 of 302926; the tail (including any mannequin changes) was not read. Treat those rows as UNVERIFIED against
  Mojang's notes.
- **Paper intent.** `PaperMC/Paper` issue #14304 (config merge) and the `dev/26.4` commit log. Velocity: commit log of
  `PaperMC/Velocity` (PR #1913 "Minecraft 26.4", PR #1928 native encryption).
- **Sculk coverage.** Read from module sources by grep under `sculk-*/src/{main,adapters}`; "missing" means no hit
  there. A missing typed wrapper is not the same as unreachable: `sculk-events` can listen to any Bukkit event, and
  plugins can call Paper directly.
- Not researched: Folia beyond its commit log (no 26.4 build exists), Canvas, ViaVersion. Adventure is unchanged: 5.2.0
  (2026-06-27) is still the latest release and the pin.

Versions: Minecraft 26.4 "Deep Freeze" is dated 2026-12-08 on the wiki; Paper has no stable 26.4 artifact (rc-1 on
2026-12-06, rc-2 on 2026-12-07), Folia and Canvas have none, Velocity 4.3.2 is a snapshot. Pack format is 104.0, data pack
129.0 (wiki).

## Paper 26.4 / Velocity 4.3.2 changes that touch existing Sculk modules

### A. Breaks or warnings in code that exists today

Sculk builds with warnings as errors, so a deprecation-for-removal counts as a break the day an anchor compiles against
26.4. All rows below are from the source diff.

| # | Change in Paper 26.4-rc-2 | Sculk code affected | Required work |
| --- | --- | --- | --- |
| 1 | **Registry events rebuilt.** Every `RegistryEvents.<REGISTRY>` constant (and `RegistryEventProvider`, with `compose()`/`entryAdd()`) is `@Deprecated(forRemoval, since "26.4")`. Replacements: `RegistryEvents.entryAdd(RegistryKey)` and `RegistryEvents.compose(RegistryKey)`, generic over the new `RegistryElement.Modifiable<API, E, B>`. `RegistryComposeEvent` and `RegistryEntryAddEvent` gain `factory(): RegistryFactory`. | `sculk-registry`: `ComposeEventAdapter.kt:21` (`provider.compose().newHandler`), `ModernContentAdapter.kt:33,45,59,65`, `RegistryContent.kt:43,63,120,129`, the probe at `RegistryBootstrap.kt:41`, the KDoc at `RegistryBootstrap.kt:64`. `sculk-dialogs`: `PaperDialogAdapter.kt:79`. Test plugin `integration-tests/registry/.../RegistryCheckPlugin.kt:100,112`. **Public ABI:** `composeRegistry(RegistryEventProvider<T, B>)` in `RegistryBootstrap.kt` exposes the deprecated type in a `@SculkStable` signature. | Add a `RegistryKey`-based overload and a second compose adapter chosen by probing `RegistryEvents.compose(RegistryKey)`; keep the provider overload for 1.21.4-26.3 and mark it deprecated in Sculk's own terms. Decide before 6.0 whether the provider overload is public API at all. |
| 2 | **`TypedKey<T>` no longer extends `Key`.** It still has `key()`; `Key`'s `namespace()`, `value()`, `asString()` are gone. | Every Sculk use of `TypedKey`: `Registries.kt:83`, `Tags.kt:25,32`, `ModernContentAdapter.kt:32-65`, `RegistryBootstrap.kt:84`, `PaperDialogAdapter.kt:73`. Kotlin adapters compiled against 26.3 that call a `Key` method on a `TypedKey` get `NoSuchMethodError` on 26.4. | Scan adapter bytecode (the `scanPaperApi` member probe list already compares `RegistryKey`; add `TypedKey`) and fix by calling `.key()`. UNVERIFIED which call sites, if any, rely on the old supertype. |
| 3 | **Sounds in data components are `org.bukkit.Sound`, not `Key`.** `Consumable.sound`, `Equippable.equipSound/shearSound`, `BlocksAttacks.blockSound/disableSound`, `KineticWeapon.sound/hitSound`, `PiercingWeapon.sound/hitSound`, `ConsumeEffect.PlaySound.sound`, `DataComponentTypes.BREAK_SOUND` (now `Valued<Sound>`). The `Key` builder overloads are removed. `Sound` is now `RegistryElement.Inlineable` with `Sound.create(Key, Float?)` for a custom event. Wiki: `consumable.sound` and `equippable.equip_sound`/`shearing_sound` become optional. | `sculk-items`: `ComponentWriter.kt:163` (`.sound(consumable.sound)`), `:179` (`playSoundConsumeEffect`), `:192` (`equipSound`), `ItemComponents.kt:64,81,171`, `CombatComponentAdapter.kt:85-86,139-140,153-154`, `NewerApi.kt:37,68,76` (reflective `shearSound(Key)`), spec fields `Combat.kt:50-52,266,304`. | A 26.4 adapter that maps `Key` to a `Sound` (registered sound by key, `Sound.create` for a pack sound) selected by a method probe; the public specs can stay `Key`. Without this every sound-bearing `ItemSpec` fails on 26.4. |
| 4 | `Registry.getTagValues`, `Tag.resolve(Registry)`, `RegistryKeySet.resolve(Registry)` deprecated for `resolve()`; `RegistrySet.keySet(TypedKey, TypedKey...)` varargs deprecated (the `keySet(RegistryKey, Collection)` form Sculk uses at `ComponentWriter.kt:172,196`, `CombatComponentAdapter.kt:96` is not). | grep found no `resolve(` use in `sculk-registry`/`sculk-items`. | None now; keep out of new code. |
| 5 | `RegistryValueSetBuilder`, `DialogRegistryEntry.Builder.registryValueSet()` deprecated for `RegistryFactory` plus the new `RegistryHolderSet`/`RegistryHolderSetBuilder` (`RegistrySet.holderSetBuilder`). | No use found. | Needed only if `sculk-registry` adds enchantment/dialog tag-holder content. |
| 6 | `InlinedRegistryBuilderProvider` replaced by `RegistryBuilderProvider.instance().create(RegistryKey, ...)`. Inline `TrimMaterial`, `TrimPattern`, `MusicInstrument`, `Dialog`, `Sound` are `RegistryElement.Inlineable`. | Static factories `TrimMaterial.create`, `MusicInstrument.create`, `Dialog.create` keep their signatures. No direct use found. | None. |
| 7 | `Server`: `getSpawnLimit`, `getTicksPerSpawns`, `reloadPermissions` deprecated for removal; `Server.Spigot#getConfig/getBukkitConfig/getSpigotConfig/getPaperConfig` **removed** (deprecated since 1.21.4). | No use in `sculk-*`. | None. |
| 8 | `Fluid.FLOWING_WATER` and `FLOWING_LAVA` removed (fluids use `level` and `source`); `Particle.ITEM_SNOWBALL` removed; `Particle.CURRENT_DOWN` and `BUBBLE_COLUMN_UP` now take a `Float`; `Sound.INTENTIONALLY_EMPTY` removed; tags `ENTITY_TYPES_FREEZE_IMMUNE_ENTITY_TYPES` and `ENTITY_TYPES_IGNORES_POISON_AND_REGEN` removed; `com.destroystokyo.paper.block.BlockSoundGroup` removed. | None referenced. `ParticleSpec.kt:191` documents "any other Paper particle data, such as a `Float`", which now covers the two new particles. | None; add the two particles to the `sculk-effects` particle docs/tests. |
| 9 | `ServerListPingEvent` and `PaperServerListPingEvent` gain a nullable `contact` (`getContact`/`setContact`) and the public constructors change (extra `contact` parameter). Minecraft 26.4 adds the `status-contact-details` server property. | `sculk-connection-paper`: `PaperConnections.kt:160,436` (ping handler); the neutral `Ping.kt`; any fake that constructs the event. | Add `contact` to the neutral ping model as nullable and write it where present; re-check test code that constructs `PaperServerListPingEvent`. |
| 10 | `AsyncPlayerSendCommandsEvent<S extends CommandSourceStack>` becomes `<S>`; new `Commands.hasPermission(String): Predicate<CommandSourceStack>`. | No use of the event found. `sculk-commands-paper` builds its own permission predicate. | NICE: use `Commands.hasPermission` where a probe finds it. |
| 11 | `MenuType.JUKEBOX` and `JukeboxView` added; `Jukebox` block data gains `isPlaylistMode`/`setPlaylistMode`; `JukeboxInventory` unchanged. | `sculk-inventory` has no jukebox view. | See matrix row "Jukebox view". |
| 12 | `Dialog`, `WorldClock`, `Timeline`, `GameRule`, `Attribute`, `Biome`, `ItemType`, `MenuType` and most registry types now implement `RegistryElement` (`is(TypedKey)`, `is(Key)`, `is(TagKey)`). New `*SoundVariantRegistryEntry` for cat, chicken, cow, pig, wolf (these variants become `Modifiable`). | Source-compatible. `sculk-entity` `Variants.kt` selects variants by key. | None required; enables rows in the matrix. |
| 13 | New content constants: `EntityType.FROSTBITE`, `ICE_BALL` (`Frostbite`, `IceBall` interfaces; `Iceball` renamed `IceBall` during rc), `PotionEffectType.FREEZING`, `PotionType.FREEZING` and `LONG_FREEZING`, `Biome.ICE_CAVES`, `JukeboxSong.FLURRY`, `SulfurCube.Archetype.COLD`, block data `Icicle` and `IceCrystal`, about 14 new `Material`/`ItemType` entries, 16 new `Effect` sounds, 22 new block tags and the item tags `frostbite_preferred_weapons`, `jukebox_containers`, `VanillaGoal` entries for the ranged zombie. | Sculk enumerates registries by key and keeps no per-version content list. | Add to `sculk-testkit` fixtures only if a test lists vanilla keys. |

### B. Behaviour changes in the rc-2 commit log worth a test

| Change | Why it matters to Sculk |
| --- | --- |
| "Dragging items into an armor slot equips them" | `sculk-inventory` interaction policy and the exploit suite (`o7`): a menu with an armour-slot-shaped slot must still refuse drag-equips. |
| `Block#breakNaturally` plays the break sound again; SoundGroup getters default to stone | `sculk-world` block batches that break blocks. |
| "Replace outdated entity tracker desync fix with teleport sync", "Bells re-resonate", "Dispensers keep the item when equipping fails", "Update sleep status when the last sleeper wakes" | Entity scenes and NPCs (`sculk-scenes`, `sculk-npcs`) move entities; re-run their suites on 26.4. |
| "Keep world config fallbacks working after /paper reload", "Fix empty fallback configuration reference" | Config merge follow-ups, see C. |
| Folia: scheduler task state read volatile (`Paper #14495`, Folia "thread-safe random sources", "make several static handoff fields thread-local") | `sculk-coroutines` cancel registry reads `ScheduledTask#getExecutionState` and tolerates stale `RUNNING` (confirm). |

### C. Server configuration merge (Paper issue #14304, "will go into 26.4")

`bukkit.yml` and `spigot.yml` are merged into `paper-global.yml`, `paper-world-defaults.yml` and `paper-world.yml`.
Spawn limits and spawn intervals become per world options `entities.spawning.spawn-limits.*` and
`entities.spawning.ticks-per-spawn.*` (names `monster`, `creature`, `water_creature`, `water_ambient`,
`underground_water_creature`, `axolotls`, `ambient`); `settings.connection-throttle` becomes `misc.connection-throttle`;
`messages.kick.*` become MiniMessage with `%s` instead of `{0}`; `commands.tab-completion` is a boolean; removed:
`settings.warn-on-overload`, `item-validation.*`, `world-settings.*.max-tick-time`.

| Sculk place | Effect |
| --- | --- |
| `build-logic/.../ServerMatrix.kt:213-240` writes `bukkit.yml` (`spawn-limits` zero, `connection-throttle: -1`) | On 26.4 the server stops reading it (a one-time migration may run; UNVERIFIED). Test servers would spawn mobs and throttle joins. Write `config/paper-world-defaults.yml` (`entities.spawning.spawn-limits.*: 0`) and `config/paper-global.yml` (`misc.connection-throttle: -1`) for 26.4, keep `bukkit.yml` for older anchors. |
| `ServerMatrix.kt:327` writes `config/paper-global.yml` `threaded-regions.grid-exponent` | The merge keeps `paper-global.yml`; confirm the key path survives. `PaperPlatform.kt:66` assumes the default when it cannot read it. |
| `integration-tests/velocity/build.gradle.kts:127` writes `paper-global.yml` `proxies.velocity.*` | Key kept in the merge table as `proxies.*` (bungee moves to `proxies.bungee-cord.enabled`); confirm Velocity forwarding still boots. |
| `integration-tests/macro/build.gradle.kts:45` relies on the bukkit join throttle being off | Same as the first row. |
| `sculk-doctor` | Any check that names `bukkit.yml`, `spigot.yml` or `paper-global.yml` paths needs the 26.4 names. UNVERIFIED whether a check does. |

### D. Velocity 4.3.2 (`velocity-api` diff 4.3.1 to 4.3.2-SNAPSHOT)

The public API diff is two files:

- `ProtocolVersion.MINECRAFT_26_4(778, "26.4")` is added. `sculk-core` `MinecraftVersion` already orders `26.x`
  (`MinecraftVersion.kt`); check its table of known protocol numbers.
- `LoginEvent.getServerIdHash()` keeps its signature, but the value is a base32hex HMAC digest from 26.4 on instead of a
  signed SHA-1 hex digest; Velocity says to treat it as opaque. `sculk-connection-velocity` does not read it (no hit).

Behaviour (commits, PR #1913 and #1928): the login handshake is reworked (explicit `apply_options`/`options_applied`,
X25519 key exchange, native encryption for 26.4+ clients), `transfer` carries a `properties` map, the intention host takes
`key=value` parameters (1024 characters; `_o` and `_id` reserved), `mod_list` payload, renumbered argument types. None of
it adds API. A Velocity 4.3.1 proxy cannot proxy a 26.4 client; `COMPATIBILITY.md` pins 4.3.1 and must move to 4.3.2 when
released. `Transfers.kt:66` and `PaperConnections.kt:371` transfer by host and port only; neither Paper
(`Player#transfer(String, int)`, `PlayerCommonConnection#transfer`) nor Velocity exposes the new `properties`, so there is
nothing to add yet.

### E. Anchor and pack work already identified (kept here for completeness)

Re-pin Paper 26.4 and Velocity 4.3.2 when stable; run `scanPaperApi` (add `TypedKey`, `RegistryEvents`,
`RegistryFactory`, `Sound`, `Consumable`, `Equippable`, `BlocksAttacks` to the member probe list); resource pack 104.0 (OIT
shader renames, `screentriangle.vsh`, reserved `menu.custom_options*` lang keys, `minecraft:intentionally_empty` removed)
and data pack 129.0 (`fluid` types removed, `noise_settings.default_block` removed, density function `interpolated`
renamed `upscale`, new `dispense_behavior` and `block_sound_set` registries) are covered by `o6` section 2 and 3; PacketEvents
26.4 support is still an open PR (`k-m5-upstreams.md`).

## Coverage matrix

Importance: 5 = blocks a 6.0 promise or a supported anchor, 4 = most plugin authors hit it, 3 = common, 2 = niche,
1 = ignore. "Sculk" gives the owning file where something exists, "missing" where grep found nothing, "partial" where only
part is covered. Rows already decided in `o1`-`o7`/`p` are marked (p) and not re-argued.

### Registries and the bootstrap lifecycle

| Feature | Since | Paper API | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- | --- |
| Registry event types by key (`entryAdd`, `compose`, `RegistryFactory`) | 26.4 | `RegistryEvents.compose(RegistryKey)` | missing; old path at `ComposeEventAdapter.kt:21` | 5 | `RegistryBootstrap.composeRegistry(key: RegistryKey<T>, action)` beside the provider overload |
| Enchantment, damage type, jukebox song, instrument, trim, banner pattern, painting content | 1.21 to 26.2 | registry builders | `RegistryContent.kt:41-127` (p, ADR-0057) | 4 | done |
| Mob variants and sound variants (wolf, cat, pig, cow, chicken, frog, zombie nautilus) as data | 1.21.5 to 1.21.11, sound variants modifiable 26.4 | `*VariantRegistryEntry`, `*SoundVariantRegistryEntry` | missing: ADR-0057 says "mob variants get no spec"; selection only at `Variants.kt` | 4 | `registerWolfVariant(key, WolfVariantSpec(texture, biomes))`, `registerPigSoundVariant` |
| Decorated pot pattern, game event, sulfur cube archetype content | 1.21.11 to 26.4 | `DecoratedPotPatternRegistryEntry`, `GameEventRegistryEntry`, `SulfurCubeArchetypeRegistryEntry` | missing (game events are read at `sculk-world` `GameEvents.kt`) | 2 | specs like the others |
| World clock and timeline content | 26.3 | `WorldClockRegistryEntry`, `TimelineRegistryEntry` | partial: reads and sets clocks (`Clocks.kt`, `WorldTime.kt:51`, ADR-0034); no registration | 3 | `registerWorldClock`, `registerTimeline` |
| Inline sounds (`Sound.create`, `SoundEventRegistryEntry`) | 26.4 | `Sound.create(Key, Float?)` | missing; `SoundEventRef.Registered` only (`ContentSpecs.kt:169`) | 3 | `SoundEventRef.custom(key, range)` mapped on 26.4, key-only before |
| Dialog registration | 1.21.7 | `Dialog.create`, `RegistryEvents.DIALOG` | `PaperDialogAdapter.kt:79` | 5 | needs the compose migration above |
| Tag registration | 1.21 | `LifecycleEvents.TAGS` | `Tags.kt:25` | 4 | done; add holder sets later |
| Datapack discovery and bootstrap datapacks | 1.21.4 | `LifecycleEvents.DATAPACK_DISCOVERY` | `sculk-registry` discovery, `sculk-advancements` `AdvancementPack.kt` (p) | 4 | done |
| Worldgen datapack generation (biomes, noise settings, structures, density functions) | all; density `interpolated` to `upscale`, `corner_constraint`, `crevasse` in 26.4 | none (data only) | missing: no typed generator | 2 | datapack DSL; only if plugins ship terrain |
| Dispense behavior registry and `dispense_behavior` component | 26.4 | none in rc-2 (`DataComponentTypes` has no such constant) | missing | 2 | watch; revisit when Paper adds API |
| Block sound set registry | 26.4 | none (no API found) | missing | 1 | skip |

### Items, components and equipment

| Feature | Since | Paper API | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- | --- |
| Item components (consumable, food, tool, equippable, attribute modifiers, blocks attacks, weapon, kinetic, piercing, use effects, attack range) | 1.21.3 to 26.3 | `DataComponentTypes` | `ComponentWriter.kt`, `CombatComponentAdapter.kt:58-65` (ADR-0053) | 5 | done; sound types change in 26.4 |
| Sound-typed fields on those components | 26.4 | `org.bukkit.Sound` | breaks at `ComponentWriter.kt:163,179,192`, `CombatComponentAdapter.kt:85-154` | 5 | see A.3 |
| `item_model` | 1.21.4 | `DataComponentTypes.ITEM_MODEL` | `ItemCompiler.kt:176` | 4 | done |
| `tooltip_display` hide parts, `split_lines`, hide by `RegistryKeySet` | 1.21.5; split 26.4 | `TooltipDisplay.splitLines`, `Builder.hiddenComponents(RegistryKeySet)` | partial: parts only (`ModernItemAdapter.kt:22-33`) | 3 | `tooltip { splitLines = false; hide(DataComponents.X) }` |
| Equippable with asset id, camera overlay, shear sound | 1.21.2 to 26.1 | `Equippable` | `ItemComponents.kt:78-90`, `NewerApi.kt:37-77` | 4 | done; shear sound is a `Sound` on 26.4 |
| Map colour component | 1.21.3 to 26.2 | removed 26.3 | handled (`COMPATIBILITY.md`) | 1 | done |
| Jukebox playable and jukebox playlist mode | 1.21 / 26.4 | `JukeboxPlayableComponent`, `Jukebox#setPlaylistMode`, `MenuType.JUKEBOX`, `JukeboxView` | missing | 2 | `JukeboxView` helper in `sculk-inventory` |
| Brewing | 26.3 | `BrewingRecipe`; `PotionBrewer` deprecated | `Recipes.kt:76` (`PotionMix` fallback, emulated per COMPATIBILITY) | 4 | done |
| Custom item providers (Nexo, ItemsAdder, Oraxen, CraftEngine) | n/a | n/a | their modules | 4 | done |
| Trim materials and patterns, banners | 1.21.4, 26.2 | registry builders | `RegistryContent.kt:101-118` | 3 | done |

### Interface: dialogs, chat, text, scoreboards

| Feature | Since | Paper API | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- | --- |
| Dialogs (notice, confirmation, multi action, list, server links) and inputs (text, boolean, number, single option) | 1.21.7 | `Dialog`, `DialogRegistryEntry` | `PaperDialogAdapter.kt:65,94`, `DialogSpec.kt` (p) | 5 | done |
| Dialog click callbacks | 1.21.7 | `PlayerCustomClickEvent` | `PaperDialogAdapter.kt:107`, `PaperCustomClicks.kt:22` | 5 | done |
| Signed chat, renderers, deletion | 1.19.1+ | `AsyncChatEvent`, `Server#deleteMessage` | `PaperChat.kt:123` (p) | 4 | done |
| Scoreboard number formats (blank, fixed, styled) | 1.20.3 | `NumberFormat` | `Huds.kt:411,601`; packet path `ProtocolLibBackend.kt:476` | 3 | done |
| Boss bars, titles, action bar, tab list | all | Adventure | `sculk-presentation` (p) | 4 | done |
| Vanilla-style command feedback (`sendSuccess`, `sendFailure`) | 26.3 | `CommandSourceStack#sendSuccess(ComponentLike[, boolean])` | missing; commands reply through `sculk-text` messages | 3 | `CommandContext.success(component, informAdmins)` on Paper so operators see vanilla-style admin feedback |
| Brigadier `pattern` argument (regex) | 26.4 | no `ArgumentTypes` constant found in rc-2 | missing | 2 | neutral `Argument.pattern(regex)`; the proxy side validates on its own |
| `Commands.hasPermission(String)` | 26.4 | `Commands.hasPermission` | missing | 2 | use in `PaperTreeCompiler` when present |
| Adventure `Color` as `ARGBLike`, click payload validation | 26.3, Adventure 5.1 | `Color implements ARGBLike` | `sculk-text` themes use Adventure colours | 1 | skip |

### Connection, proxy, packs

| Feature | Since | Paper / Velocity API | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- | --- |
| Configuration-phase API, cookies | 1.21.7 | `AsyncPlayerConnectionConfigureEvent`, `retrieveCookie`/`storeCookie` | `PaperAdapters.kt:34-63`, `PaperConnections.kt:299-360` (ADR-0055) | 5 | done |
| Server links | 1.21.6 | `ServerLinks`, `PlayerLinksSendEvent` | `ServerLinks.kt:61,139-148`, `PaperConnections.kt:390` | 4 | done |
| Transfer | 1.20.5 | `Player#transfer(host, port)` | `Transfers.kt:66`, `PaperConnections.kt:371` | 4 | done; `properties` has no API on either platform |
| Server list ping with `contact` | 26.4 | `ServerListPingEvent#getContact` | `PaperConnections.kt:436` handles ping without it | 3 | `Ping.contact` |
| Velocity login, routing, kicks | 4.x | `LoginEvent`, `PlayerChooseInitialServerEvent` | `sculk-connection-velocity` (p) | 5 | done; re-pin to 4.3.2 |
| Resource pack API (stacked packs, ids, hosting) | 1.20.3 | `Player#sendResourcePacks` | `sculk-resourcepack` (p, ADR-0043) | 4 | done |
| Resource pack builder and validator | all | none | `sculk-resourcepack-model` `PackBuilder.kt` (p, ADR-0059) | 4 | done; add 104.0 rules |
| `mod_list` payload, `add_entity_motion` packet | 26.4 | none | none | 2 | PacketEvents-dependent |

### Entities and gameplay

| Feature | Since | Paper API | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- | --- |
| Mannequins | 1.21.9 | `Mannequin` | `sculk-npcs` `MannequinAdapter.kt:12`, `Npcs.kt:103` (ADR-0047) | 4 | done |
| Display entities and interaction boxes | 1.19.4 | `TextDisplay`, `Interaction` | `sculk-scenes` `DisplayWriter.kt:32,68` | 4 | done |
| Waypoints and locator bar | 1.21.6 | attributes, packets | `sculk-effects` `PaperWaypointAdapter.kt:28` (ADR-0046) | 3 | done |
| Attributes by key, transient modifiers | 1.21.3 | `Attribute` as an interface | `Attributes.kt:97-100` | 4 | done |
| Entity variants (cat, wolf, pig, cow, chicken, frog) | 1.21.5 | `Variant` registries | `Variants.kt` (nine hits) | 3 | done |
| Riding, seats, passengers, teleport | all | `RETAIN_PASSENGERS` no-op since 1.21.10 | `Riding.kt` (p; `Teleport.kt` emulation) | 4 | done |
| **Player input** (`PlayerInputEvent`, `Input`: forward, jump, sneak) | 1.21.2 | `PlayerInputEvent`, `Player#getCurrentInput` | missing | 4 | `Seats`/`Vehicles` input flow: `entity.input().collect { ... }`, cancelable steering for custom rideables, ride-controlled NPCs |
| **Mob goals and pathfinding** (`Mob#getPathfinder`, `MobGoals`, `VanillaGoal`) | 1.16 | `com.destroystokyo.paper.entity.ai` | missing | 3 | scope-owned goals: `mob.goals { add(priority, GoalSpec) }`, removed with the scope; Folia needs entity-context calls |
| Persistent mob API, temporary invulnerability, `EntityLandEvent` | 26.3 | `Mob` persistence, `EntityLandEvent` | `PaperEntities.kt:187` uses `isPersistent`; the rest missing | 2 | fields on `EntitySpec` |
| Frostbite, ice ball, freezing effect, icicles | 26.4 | `Frostbite`, `IceBall`, `PotionEffectType.FREEZING` | none needed: generic entity and effect paths | 1 | n/a |
| Sulfur cube | 26.3 | `SulfurCube`, `EntityPotentSulfurLaunchEvent` | missing | 2 | spawn spec variant |
| Merchant trades | all | `MerchantRecipe`, `MerchantView#updateRecipes` | `NativeViews.kt:180-198` (trade menus) | 3 | done |
| Villager professions, `Raid`, fishing (`FishHook`, max hook distance 26.3), statistics, weather, explosions, fireworks | all | various | missing (grep: no hit in any module) | 2-3 | `sculk-world` `Weather`, `Explosions` with batched, region-safe execution; the rest by plugin demand |
| Maps (`MapView`, `MapRenderer`, map holder tracking reworked in 26.3) | 1.x | `org.bukkit.map` | missing | 4 | `Maps.render(image)`; item frame wall of per-viewer maps (image plugins) |
| Per-player view and simulation distance, client options | 1.21 | `Player#setViewDistance`, `getClientOption` | missing | 3 | `Players.viewDistance(player) { }` |
| Advancement revoke events | 26.3 | `PlayerAdvancementRevokeEvent`, `PlayerAdvancementCriterionRevokeEvent` | `sculk-advancements` does not use them (COMPATIBILITY note) | 2 | optional hooks on `Advancements` |
| Sign operator features, virtual sign editor | 1.21.x, 26.3 | `Sign#isOperatorFeaturesAllowed`, `openVirtualSign` | `PaperSignAdapter.kt:30`, `SignPrompts.kt:128` | 2 | done |
| Game rules by key | 1.21.11 | `GameRule` registry | `GameRuleEngine.kt`, `GameRuleKey.kt` | 4 | done |
| World borders, creating worlds, chunk generators, biome providers | all | `WorldCreator` | `Borders.kt`, `Worlds.kt:211-212` | 4 | done |
| Structures (`locateNearestStructure`, `generateStructure`) | all | `World` | missing | 2 | `Worlds.locate(structure)` async |
| Block entity edits in batches, ray traces, async chunk loads | all | `Block`, `World` | `sculk-world` `BatchRun.kt`, `RayTraces.kt:213-224`, `PaperWorlds.kt:52,205` | 4 | done |
| Post effects | 26.3 | `Player#sendPostEffect` | `PostEffects.kt` | 2 | done |

### Platforms

| Feature | Since | API | Sculk | Imp | Note |
| --- | --- | --- | --- | --- | --- |
| Folia schedulers, regionised data | all | `RegionScheduler` etc. | `sculk-coroutines` (`ExecutionContext.kt:70`) | 5 | done; no Folia 26.4 build yet |
| Canvas | 26.x | `canvas-api` | `sculk-canvas` | 3 | done |
| Version scheme | 26.1 | `ServerBuildInfo.minecraftVersionId()` | `MinecraftVersion.kt` | 5 | done (`COMPATIBILITY.md`) |
| Unobfuscated server, Java 25 | 26.1 | n/a | JDK 25 toolchain, 21 bytecode | 5 | done |

## What changed in 26.1 to 26.3 that mattered (one line each, details in `b`, `o2`, `o3`, `o4`)

26.1: new year-based version scheme and first Java 25 line, level storage moved to `world/dimensions/...`
(`WorldStorage` handles it), `GameRule` registry. 26.2: removal reasons, trim registries, client brand, code of
conduct event, de-experimentalised commands, dialogs and registries (backport at b100/b109). 26.3: world clock and
timeline, data-driven brewing, post effects, decorated pot patterns, `MapItemColor` removed, `PlayerAnimationEvent`
renamed, vanilla command feedback helpers, `PlayerAdvancementRevokeEvent`. The compatibility rows for all of these are in
`COMPATIBILITY.md`; none of them is a gap beyond the rows above.

## Top 15 gaps, ranked

1. **Registry event migration (`RegistryEvents.compose(RegistryKey)`)** and the `composeRegistry(RegistryEventProvider)`
   public signature. Importance 5. Blocks `sculk-registry` and `sculk-dialogs` on 26.4 and puts a deprecated-for-removal
   Paper type in a stable Sculk ABI. Rows A.1 and A.2.
2. **Sound-typed data components on 26.4** (`Key` to `Sound`). Importance 5. Every `ItemSpec` with a consume, equip, shear,
   block, hit or break sound fails on 26.4 (A.3).
3. **Test and example servers on the merged Paper config.** Importance 5. `ServerMatrix.kt:238` and the Velocity and macro
   suites rely on `bukkit.yml`; on 26.4 mobs spawn and the join throttle returns (C).
4. **Velocity 4.3.2 re-pin and 26.4 login verification.** Importance 5. 4.3.1 cannot proxy a 26.4 client (D).
5. **`TypedKey` no longer a `Key`: bytecode scan for `NoSuchMethodError`.** Importance 5 (small effort, silent runtime
   failure). Row A.2.
6. **Mob variant and sound-variant content specs** (wolf, cat, pig, cow, chicken, frog, zombie nautilus), plus decorated
   pots and archetypes. Importance 4. Sculk selects variants but cannot define them; Paper 26.4 makes the five sound
   variants modifiable.
7. **Player input** (`PlayerInputEvent`, `Input`) for custom rideables, seats and ride-controlled NPCs. Importance 4;
   `sculk-entity` has riding but nothing consumes steering.
8. **Maps** (renderers, per-viewer image maps, item frame walls). Importance 4; a staple of image, shop and lobby plugins,
   and Paper reworked map tracking in 26.3.
9. **World clock and timeline registration** (not only reading and setting). Importance 3. Completes ADR-0034 for custom
   day lengths and dimension clocks.
10. **Inline and custom sounds** (`Sound.create`, `SoundEventRegistryEntry`): one `SoundEventRef.custom` that works on
    every anchor. Importance 3; part of fixing gap 2 properly.
11. **Mob goals and pathfinding** with scope-owned goals and Folia-safe calls. Importance 3.
12. **Tooltip completion**: `split_lines`, hide by `RegistryKeySet`, fully typed `tooltip_display`. Importance 3.
13. **Vanilla-style command feedback and `Commands.hasPermission`** in `sculk-commands-paper` so Sculk commands show up in
    operator feedback the way vanilla ones do. Importance 3.
14. **Server list ping `contact`** and the matching Velocity ping model. Importance 3; one nullable field.
15. **Per-player view and simulation distance, weather, explosions, fishing, statistics** as small `sculk-world` and
    `sculk-entity` services. Importance 2-3 each; ordered last because every one is reachable through Paper directly.

Rows deliberately left out: dispense behaviors and block sound sets (no Paper API in rc-2), worldgen datapack DSL
(data-only, rated 2), frostbite and ice content (generic paths cover it), Bedrock forms (`p` defers them).

## Unverified

- Everything under "Paper 26.4" is rc-2; names such as `RegistryFactory` or `IceBall` were still changing in the last two
  days of commits and can move before 26.4 final.
- Wiki-sourced 26.4 gameplay rows (only the first 100000 of 302926 characters were read, so the end of the Tags section
  and any mannequin or entity-data changes are missing).
- Whether `bukkit.yml` is migrated once or ignored on 26.4, and which `paper-global.yml` keys the Doctor or tests read.
- Whether any Sculk Kotlin call site invokes a `Key` method on a `TypedKey` (A.2).
- Folia: no 26.4 build, so none of the above was run on Folia.

## Sources

- `paper-api-26.3.build.273-stable-sources.jar` and `paper-api-26.4-rc-2.build.48-alpha-sources.jar` from
  `repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/`; `velocity-api-4.3.1-sources.jar` and
  `velocity-api-4.3.2-20261207.221608-9-sources.jar` from `.../com/velocitypowered/velocity-api/`.
- https://github.com/PaperMC/Paper/issues/14304 (config merge), https://github.com/PaperMC/Paper/commits/dev/26.4
- https://github.com/PaperMC/Velocity/commits (PR #1913, #1928), https://github.com/PaperMC/Folia/commits,
  https://github.com/PaperMC/adventure/releases
- https://minecraft.wiki/w/Java_Edition_26.4 (partial read)
- Repo: `COMPATIBILITY.md`, `MODULES.md`, `docs/research/o1`-`o7`, `p-feature-gap-plan.md`, `docs/adr/0057-registry-content.md`
