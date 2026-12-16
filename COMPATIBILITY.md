# Compatibility

How Sculk 6 supports Paper 1.21.4 through 26.3 (and 26.4 from Paper's alpha channel), Folia, Canvas and Velocity 4 without version
checks in application code. Evidence: `docs/research/b-paper-capability-map.md` (jar scans of
six anchors, Fill build lists), `docs/research/d-velocity.md`, `docs/research/f-build-distribution.md`.

## Targets

| Tier | Target | Pinned artifact | Java | Adventure |
| --- | --- | --- | --- | --- |
| Preview | Paper 26.4 (alpha channel) | `26.4.build.67-alpha` (build 67, 2026-12-13; the first 26.4 release build was build 50, 2026-12-08; still on Fill's alpha channel; protocol 778, pack format 104.0). No stable build yet; see Paper 26.4 on the alpha channel below | 25 | 5.2.0 |
| Current | Paper 26.3 | `26.3.build.277-stable` (first stable was b175, 2026-10-11; ≥ b159 for post-effect `update`) | 25 | 5.2.0 |
| Compatible | Paper 26.2 | `26.2.build.135-stable` (≥ b109: removal reasons, de-experimentalised API) | 25 | 5.2.0 |
| Compatible | Paper 26.1.2 | `26.1.2.build.74-stable` | 25 | 4.26.1 |
| Compatible | Paper 1.21.11 | `1.21.11-R0.1-20260511.115010-91` | 21 | 4.26.1 |
| Floor | Paper 1.21.4 | `1.21.4-R0.1-20250925.065901-231` | 21 | 4.20.0 |
| Platform | Folia | obtainable builds only: 26.3 (first stable build 8, 2026-11-15; the pull-request anchor), 26.2 (beta builds only), 26.1.2, 1.21.11, 1.21.8, 1.21.6, 1.21.5, 1.21.4. No 26.4 build exists yet. The canary reports a newer stable Folia version; making it the anchor is a deliberate change to `gradle/servers.json`. | as Paper | as Paper |
| Platform | Canvas | 26.3 stable (first stable builds 976–978, 2026-10-11; build 1063 pinned; no 26.4 build yet), 26.2, 26.1.2, 1.21.11, 1.21.8; pinned download from the Canvas builds API (not on Fill); `io.canvasmc.canvas:canvas-api` from `maven.canvasmc.io` | 25 | as Paper |
| Proxy | Velocity 4.4.0 | build 1 (Fill's stable channel, 2026-12-13), which proxies 26.4 clients as 4.3.2-SNAPSHOT did; plugins compile against `com.velocitypowered:velocity-api:4.3.1`, the floor, so they also load on Velocity 4.3 | 25 | 5.2.0 |
| Canary | newest stable Paper, Folia, Canvas and Velocity builds of the pinned versions | booted by the canary workflow with `-Psculk.servers=latest`; see Integration test matrix | — | — |
| Packets | PacketEvents 2.15.0 or newer: compiled against 2.15.0 (the first with 26.4 support, released 2026-12-08), tested with 2.15.1 on every Paper anchor, Folia and Canvas; ProtocolLib best effort: 5.4.0 tested on 1.21.4, Jenkins build 778 (5.5.0-SNAPSHOT-adafe05, pinned by SHA-256) on 26.3; packet-drawn HUD boards (`sculk-presentation-packets`), per-viewer scene text (`sculk-scenes-packets`) and positional waypoints (`sculk-effects-packets`) checked in the same runs; packet NPCs (`sculk-npcs-packets`) over PacketEvents on Paper 1.21.4, 26.3 and 26.4, Folia and Canvas and over ProtocolLib 5.4.0 on 1.21.4 | `compileOnly` | as server | — |

Builds are pinned, not versions. Backports land mid-line: 26.2 build 100 removed `@Experimental`
from data components, menus, commands, dialogs and registries, and build 109 added removal reasons.
A version threshold would be wrong on either side of those builds. `maven-metadata.xml` for
`paper-api` has listed a stray `26.3-pre-2.build.0-alpha` as latest; nothing resolves `latest`.

### Paper 26.4 on the alpha channel

Paper published its first 26.4 release build, build 50, on 2026-12-08, still on Fill's alpha channel:
PaperMC keeps 26.4 there until it is sure the build runs without issues. Build 50 is pinned as the
pre-release anchor, the newest entry of `paper` in `gradle/servers.json` with `"channel": "alpha"`;
Fill's SHA-256 for `paper-26.4-50.jar` is `c877126718929c3b9c8246e3ffefd8abbccd1187caf1b70165c7f98f49e64ab4`,
and run-task checks every download against it. It is not the Current tier: adapters still compile
against 26.3, and only the newest Paper anchor may be a pre-release. `updateServerMatrix` moves it to
the newest 26.4 build, and to the stable channel once Fill has a stable build. The `paper-api`
artifact of build 50, `26.4.build.50-alpha`, is identical to `26.4-rc-2.build.48-alpha` class for
class (only `apiVersioning.json` differs), and `scanPaperApi` reports no change. The test client joins
26.4 as a preview build of the bot, compiled against MCProtocolLib `26.4-20261206.225329-10` (a
timestamped snapshot, the only 26.4 MCProtocolLib) and speaking the release protocol, 778, from
`client.preview` in `gradle/servers.json`; ViaVersion is not involved.

Run on 26.4 build 50 on 2026-12-08, one server at a time:

| Suite | Result |
| --- | --- |
| boot (with the registry alias check; the registry tables are unchanged from rc-2) | 3/3 |
| threading | 10/10, 2 Folia and Canvas scenarios skipped |
| commands | 25/25 |
| items | 57/57 |
| registry | 23/23 |
| menus, including the exploit clicks and drags | 32/32 |
| hud | 16/16 |
| dialogs | 16/16, 1 skipped (the server has dialogs) |
| world | 31/31 |
| resourcepacks (pack format 104.0 from the server jar) | 12/12 |
| connection (with the ping contact) | 15/15 |
| client, chat, config-admin, doctor | 3/3, 8/8, 2/2, 6/6 |
| effects, entity, scenes, npcs, recipes, examples | 16/16, 23/23, 14/14, 5/5, 11/11, 14/14 |
| packets over PacketEvents 2.15.0 | 27/27 |
| packet NPCs over PacketEvents 2.15.0 | 10/10 |
| integrations | not run on 26.4; see below |

Known issues on 26.4, none of them in Sculk:

| Issue | Effect | Upstream |
| --- | --- | --- |
| No ViaVersion release since 26.4 shipped; the newest is 5.12.3 (2026-11-24) | `clientVersions()` may name the server protocol `Unknown` | [releases](https://github.com/ViaVersion/ViaVersion/releases) |
| CraftEngine 26.11 and Floodgate 2.2.5 failed in their own initialisers on 26.4-rc-2; not rerun on build 50 | Their Sculk integrations report `MissingIntegration`; the integrations suite leaves 26.4 out | upstream trackers not searched |
| Folia and Canvas have no 26.4 build | Region-threaded 26.4 is untested | [Folia](https://github.com/PaperMC/Folia), [Canvas](https://github.com/CraftCanvasMC/Canvas) |
| Paper parses an argument with Minecraft's `ParseContext` as its source, not the `CommandSourceStack` | Fixed in Sculk: `sculk-commands-paper` takes the sender from `ParseContext.legacyCommandSourceStack()`; another plugin's `CustomArgumentType.Converted` that casts the source breaks | no PaperMC/Paper issue found on 2026-12-08 |
| Vanilla logs `No key layers in MapLike[{}]` creating a flat world with the default preset | None; the world generates | — |

### Not targets

| Version | Reason |
| --- | --- |
| 1.21, 1.21.1, 1.21.3 | Each lacks some of the APIs the floor relies on (data components, `TAGS` lifecycle, `editPersistentDataContainer`, `Attribute` as an interface; see below); EOL since March 2025. No fallback code exists for them and nothing is promised. |
| 1.21.2, 26.1 | Paper never shipped them. |
| 1.21.5, 1.21.9, 26.1.1 | Never had a stable Paper build. |

The floor is 1.21.4 because it is the hard-fork line Paper told plugins to compile against, the
first version with data components, `editPersistentDataContainer`, datapack discovery and
`RegistryBuilderFactory`, and the oldest 1.21 Folia build.

## Version model

One `MinecraftVersion` value type in `sculk-core`, parsed from `ServerBuildInfo.minecraftVersionId()`
on Paper and `ProtocolVersion` on Velocity, never from `Bukkit.getVersion()`. It understands both
`1.21.11` and `26.1.2`, orders them correctly across the format change, carries the Paper build
number where known, and is the only place a version string is ever parsed. It is formally tested
against every version in the table above and the non-targets.

## Capabilities

Application modules never compare versions. They ask the runtime for a capability and receive one
of four states:

| State | Meaning | Caller behaviour |
| --- | --- | --- |
| `Native` | Paper or Velocity provides it directly. | Use it. |
| `Emulated` | Sculk reproduces the behaviour with other APIs at equal fidelity. | Use it; a note in the diagnostic dump says how. |
| `Degraded` | Sculk reproduces part of it and documents what is missing. | Use it knowingly; the capability describes the gap. |
| `Unavailable` | Nothing reasonable exists on this server. | Branch, or let the operation return `UnsupportedCapability`. |

Detection runs once at startup by probing class and method presence with `MethodHandles.lookup()`,
caching the handles that the chosen adapter needs. No reflective lookup happens after boot. The
state of every capability appears in the runtime diagnostic dump.

Seed table from the jar scans (native since; states on older anchors). Only versions from the
1.21.4 floor up are listed: no fallback is built for anything below it.

| Capability | Native since | Below that, within the supported range |
| --- | --- | --- |
| Data components on `ItemStack` | 1.21.3, so every anchor (experimental until 26.2 b100) | — ; per-component-type probes because types churn (`ShownInTooltip` → `TooltipDisplay` at 1.21.5, `MapItemColor` removed 26.3) |
| Item use, wear, tool and content components (`consumable`, `food`, `use_cooldown`, `use_remainder`, `equippable`, `glider`, `tool`, `attribute_modifiers`, `death_protection`, `damage_resistant`, `repairable`, `enchantable`, `profile`, `potion_contents`, book contents, `container`, `bundle_contents`, `charged_projectiles`, `tooltip_style`, `custom_name`) | every anchor | — ; per-member probes: `Equippable` `equipOnInteract`/`canBeSheared`/`shearSound` and `Tool.canDestroyBlocksInCreative` 1.21.11 (Unavailable on 1.21.4: `ItemSpec.check` returns UnsupportedCapability when set); `ItemUseAnimation.SPEAR` is the trident on 1.21.4 and the spear from 1.21.11 (Emulated: Sculk maps `TRIDENT`); `DamageResistant` takes a `TagKey` to 1.21.11 and a `RegistryKeySet` from 26.1 (Emulated); arbitrary hidden components Degraded on 1.21.4 (own flag or `hide_additional_tooltip`) |
| `map_color` item component | 1.21.3 to 26.2 | Unavailable on 26.3, which removed it: `ItemSpec.check` returns UnsupportedCapability |
| `editPersistentDataContainer` on `ItemStack` | 1.21.4 | — |
| `MenuType` typed view builders | 1.21.1 (builders verified in 1.21.4 jar) | — |
| Keyed custom clicks (`ClickEvent.custom`, `PlayerCustomClickEvent`) | 1.21.7 | Emulated on 1.21.4: `PaperClickCallbacks` falls back to Adventure's `ClickCallback` (a `/paper:callback` command Paper keeps until the callback's lifetime passes, at most 60 minutes) with the same per-press checks; Paper makes such a callback live at its next tick |
| Chat renderer per viewer, signed message deletion | every anchor | — ; deletion needs a signature, so offline-mode servers and unsigned clients get UnsupportedCapability from `Chat.delete` |
| Dialogs | 1.21.7 | Unavailable; fallback is a developer decision per dialog |
| Dialog lists, server links, item bodies, base fields and static actions | 1.21.7, with dialogs | Unavailable with dialogs: a list or links dialog shows its fallback, like any dialog |
| Player-list name, order and per-viewer listing | 1.21.4, so every anchor | — ; per-viewer names need a packet backend (PacketEvents), refused over ProtocolLib |
| Opening a book (`openBook`) | 1.21.4, so every anchor | — |
| Client-only sign editor (`openVirtualSign`, `UncheckedSignChangeEvent`) | after 1.21.4 (present on 1.21.11; the exact Paper release was not checked) | Unavailable on 1.21.4: `Menus.sign` returns UnsupportedCapability, the anvil prompt remains |
| Toasts | no Paper API on any anchor | Emulated through a packet backend (ADR-0056); Unavailable without one or over ProtocolLib |
| Registry modification | per registry: enchantments and game events 1.21; damage types, banners, paintings 1.21.4; dialogs, jukebox songs, instruments, animal variants 1.21.11; trim materials and patterns 26.2; decorated pot patterns 26.3 | Unavailable per registry; `RegistryFreezeEvent` gone by 1.21.11, use `compose()` |
| Datapack discovery | 1.21.4 (still experimental in 26.3) | — |
| Typed registry content (`sculk-registry` `register*`) | per registry, as Registry modification; instrument `durabilityDamage` 26.3 | UnsupportedCapability where the registry or field is missing; bootstrap only, so `paper-plugin.yml` plugins only (ADR-0057) |
| Tag registration (`LifecycleEvents.TAGS` pre-flatten) | 1.21, so every anchor | UnsupportedCapability for a registry Paper's tag event does not cover |
| Loot changes on `LootGenerateEvent` | every anchor | — ; containers only: mob drops and fishing do not fire it; no writable loot table registry on any anchor, so new tables are datapacks |
| Custom advancements as a bootstrap datapack | every anchor; root backgrounds are texture paths on 1.21.4 and asset ids from 1.21.5 | — ; `PlayerAdvancementRevokeEvent` exists only on 26.3 and Sculk does not rely on it |
| Data-driven brewing recipes (`BrewingRecipe`) | 26.3 | Emulated through `PotionMix` on older anchors, chosen by a constructor probe; on 26.1 and 26.2, whose `PotionBrewing.mix` returns an input without a potion type before trying plugin mixes, `Recipes` sets the result on `BrewEvent` |
| Brigadier command API | 1.21, so every anchor (experimental until 26.2 b100) | — ; individual `ArgumentTypes` factories are newer, see Experimental API |
| Connection and configuration-phase API | 1.21.7 | Degraded through login and join events |
| Client brand on the connection | 26.2 | Degraded through `Player.getClientBrandName` |
| Code of conduct event | 26.2 | Degraded: static server property only |
| Post-processing effects | 26.3 b35 (`update` b159) | Unavailable: `sculk-effects` probes the API, not the version, and returns UnsupportedCapability |
| Waypoint style and colour | 1.21.11 | Emulated hide-only through attributes on 1.21.6 to 1.21.10; Unavailable on 1.21.4 and 1.21.5, which have no waypoints; `sculk-effects` returns UnsupportedCapability on 1.21.4, and on Folia 26.3, whose waypoint manager tracks nothing (Canvas restores it) |
| Sidebar, nametag and below-name scoreboards | 1.21.4 on Paper and Canvas; none on Folia, which throws on scoreboard writes | Emulated on Folia (and anywhere a plugin opts in) by `sculk-presentation-packets` with objective, score and team packets through the installed packet backend; without one, UnsupportedCapability (ADR-0023, ADR-0039) |
| Per-viewer entity text | none: Paper sends one entity's metadata to every viewer | Emulated by `sculk-scenes-packets`, which rewrites a shared display's text per viewer through the installed packet backend, on every anchor, Folia and Canvas; without one, per-viewer scene text is limited to chosen viewers, one entity each (ADR-0046) |
| Waypoints at a place | 1.21.6 (a packet only; Paper has no API) | `sculk-effects-packets` sends them over PacketEvents, and over ProtocolLib's 26.x development build; UnsupportedCapability on 1.21.4 and over ProtocolLib 5.4.0. Folia's empty waypoint manager does not stop them, as nothing goes through it; the client still shows the bar only where the `locatorBar` game rule allows (ADR-0046) |
| Mannequins | 1.21.9 (first pinned: 1.21.11) | On 1.21.4 `sculk-npcs` returns UnsupportedCapability unless `sculk-npcs-packets` draws player NPCs with packets through the installed backend (ADR-0047) |
| Entity removal reason | 26.2 b109 | Degraded through `EntityRemoveEvent.getCause`, which `sculk-entity` handles use on every anchor |
| Entity attributes by registry key | per attribute: the `AttributeKey.EVERY_VERSION` set on every anchor; waypoint ranges and camera distance from the 1.21.11 anchor; air drag, friction, bounciness and name distances from 26.2 | `sculk-entity` returns UnsupportedCapability for an attribute the server's registry lacks |
| Pig, cow and chicken variants | 1.21.5 (first pinned: 1.21.11) | `sculk-entity`'s `setVariant` returns UnsupportedCapability on 1.21.4; cat, wolf and frog variants, poses, leashes, damage sources and transient attribute modifiers work on every anchor |
| Passengers through a teleport | every anchor, but Folia ignores `RETAIN_PASSENGERS` | Emulated: `sculk-entity` takes the riders off, teleports the vehicle and each rider, and remounts them on the owning thread at the destination, across regions and worlds; on Folia a vehicle that changes region gets a new entity id |
| `PlayerRespawnEvent`, `PlayerChangedWorldEvent` | every Paper anchor; Folia and Canvas fire neither (read in Folia 1.21.4, 26.1.2 and 26.3 and Canvas 26.3) | Sculk's own modules read both from the player leaving one world and entering the next, on every platform with Folia's regions: regions, boss bars, HUD rules, chat, permissions, waypoints, packet NPCs and per-viewer texts. A plugin's own listener for either event still hears nothing there |
| Display shadow and glow colour, typed sculk particles, game events and block entities | every anchor | — ; `sculk-scenes` shadow and glow, `sculk-effects` trail, vibration, shriek and sculk charge data, `sculk-world` game events, vibrations and sign, container, head and spawner edits in batches |
| `GameRules` registry | 1.21.11 | Legacy `GameRule` names |
| Display entities, async teleport, chunk tickets, Folia schedulers, resource-pack stacking | 1.21, so every anchor | — |
| Level storage in one folder (`world/dimensions/<namespace>/<path>`, `world/players`) | 26.1 (`Server.getLevelDirectory` 26.1.2) | Per-world folders (`world_nether/DIM-1`, `world/playerdata`); `sculk-world`'s `WorldStorage` gives the right paths for either, found by probing `getLevelDirectory` |
| Creating and unloading worlds while running | Paper and Canvas, on the global region; Canvas unloads only through `unloadWorldAsync` | Unavailable on Folia, which throws on both: `sculk-world` returns UnsupportedCapability |
| Border warning time in ticks, `changeSize` | 26.3 | Seconds on every anchor; `sculk-world` borders use seconds |

## Compatibility generator

Today `./gradlew :tooling:compatibility:scanPaperApi` downloads each pinned anchor `paper-api` jar,
scans it with ASM and writes `paper-api.json`: every public class whose presence, class kind or
class-level `ApiStatus` marking differs between anchors (`ApiStatus` and `Deprecated` have class
retention, so bytecode is the only place to read them; class kind is what caught `Attribute`
turning from enum to interface and will catch `ItemStack` becoming an interface).

Since M3 the generator also compares, member by member, the public methods and fields of a probe
list (`ArgumentTypes`, `RegistryKey`, `RegistryEvents`, `DataComponentTypes`, `MenuType`,
`LifecycleEvents`), with method-level `ApiStatus` and deprecation, under `members` in its output.
Each anchor also lists the Adventure, Brigadier and JSpecify versions its `paper-api` depends on,
read from the published metadata; the scan fails if the floor's Adventure is not the catalog's
`adventure-floor`. Today that is Adventure 4.20.0 (1.21.4), 4.26.1 (1.21.11, 26.1.2) and 5.2.0
(26.2, 26.3); Brigadier 1.3.10 everywhere except 1.3.11 on 26.3; JSpecify 1.0.0 everywhere.
It also writes `paper-api-index.tsv`: for every class, each public member whose presence differs from
its class's or that is experimental on an anchor, and each class not on every anchor. `sculk-tooling-core`
embeds it, and the Gradle plugin's `sculkCompatibility` and Doctor checks SD007 and SD008 check a plugin's
compiled references against it from its `api-version` to the newest anchor, offline (ADR-0051). Planned
extensions: runtime probe lists and the documentation badges. The generator does not prove behaviour; real
servers do.

## Adventure

Paper 1.21.x bundles Adventure 4.20 to 4.26 and Paper 26.2+ and Velocity 4 bundle Adventure 5.2.
Adventure 5 removed `TranslationRegistry`, `PlainComponentSerializer`, `MessageType` and the
deprecated `ClickEvent` and `HoverEvent` API, and made `ClickEvent.Action` a non-enum. Shared
modules (`sculk-text`, `sculk-placeholders`, `sculk-presentation`, `sculk-dialogs`) compile once,
against the floor Adventure of the lowest anchor they support. Their test suite then runs a second
time with the Adventure 5.2.0 jars in place of the floor jars, on Java 25 (`testAdventureLatest` in
`sculk-text` and `sculk-placeholders` today), so the same bytecode is proven on both lines. No `when` over an Adventure type
that changed kind. MiniMessage fixtures run on both lines because 5.x tag behaviour is not yet
verified. Translation builds on `TranslationStore`, `MiniMessageTranslationStore` and
`GlobalTranslator`, which exist from Adventure 4.20.0 and survive unchanged into 5.2.0, never on
`TranslationRegistry` (ADR-0024).

## Kotlin

Sculk is compiled with Kotlin 2.5.0 and sets no `-language-version`, so its jars carry 2.5 metadata. A
compiler reads metadata one version ahead, which makes **Kotlin 2.4 the oldest a plugin can compile
against Sculk with**. `verifyConsumers` proves it: a consumer on Kotlin 2.4.21 with warnings as errors
compiles against the published artifacts, calling inline and reified Sculk functions and matching
exhaustively over `SculkResult`. The floor moves up by one each time Sculk's compiler does. The modules
Gradle loads (`sculk-gradle-plugin`, `sculk-tooling-core`, `sculk-resourcepack-model`) are compiled at
language and API level 2.3 for Gradle 9.7's embedded Kotlin (ADR-0049).

## Java

Every published artifact is JVM 21 bytecode. Paper 1.21.x runs on Java 21; Paper 26.x and
Velocity 4 run on Java 25. The build uses a JDK 25 toolchain with `-Xjdk-release=21` for Kotlin and
`--release 21` for Java, plus a class-file-version gate on every jar. The test suite runs twice,
on Java 21 and Java 25 launchers. Detail in `docs/research/f-build-distribution.md` §2.

## Embedded web

`sculk-web` is platform-neutral and runs wherever its engine does. `sculk-web-ktor` compiles against
Ktor 3.6.2 (`ktor-server-core`, `ktor-server-cio`) and is tested over a real loopback socket on Java 21
and 25. Ktor is never bundled: a Paper plugin lists `io.ktor:ktor-server-cio:3.6.2` under `libraries`,
and a Velocity plugin, with no library loader, shades it relocated together with its kotlinx
dependencies (ADR-0042). Loading through Paper's `libraries` is the mechanism Lettuce already uses and
is not separately proved on a server.

## Resource packs

| Server | Join packs | Proved |
| --- | --- | --- |
| Paper 1.21.4 | On join; a waiting pack holds the player in place | Real client, `integration-tests/resourcepacks` |
| Paper 1.21.7 and later, Folia, Canvas | In the configuration phase, through `AsyncPlayerConnectionConfigureEvent`, found by probing | Paper 26.3 and 26.4 with a real client; Folia and Canvas not yet run |
| Velocity 4.3 | Proxy packs through `sculk-resourcepack-velocity`, offered by the plugin (no join-pack policies); a declined required pack kicks | Real client through the proxy with two Paper 26.3 backends, `integration-tests/velocity`: load, decline, removal, a backend pack beside it, a server switch |

Bukkit's `PlayerResourcePackStatusEvent` does not fire for a pack answered in the configuration
phase (Paper 26.3 build 273); Sculk follows the Adventure request callback instead, which fires on
both paths. The pack format comes from the running server's `version.json`: 46 on 1.21.4, 97.1 on
26.3 and 104.0 on 26.4, as read on those servers (ADR-0043).

Off-server, the build and `PackRules` use `PackFormatTable`, generated from
`sculk-resourcepack-model/src/data/pack-formats.tsv`; a test fails when `gradle/servers.json` pins an anchor the
table lacks (ADR-0059).

| Minecraft | Pack format | Anchored | Source |
| --- | --- | --- | --- |
| 1.21.4 | 46 | yes | server jar `version.json` |
| 1.21.5 | 55 | no | minecraft.wiki |
| 1.21.6 | 63 | no | minecraft.wiki |
| 1.21.7, 1.21.8 | 64 | no | minecraft.wiki |
| 1.21.9, 1.21.10 | 69.0 | no | minecraft.wiki |
| 1.21.11 | 75.0 | yes | server jar `version.json` |
| 26.1, 26.1.2 | 84.0 | 26.1.2 | server jar `version.json` |
| 26.2 | 88.0 | yes | server jar `version.json` |
| 26.3 | 97.1 | yes | server jar `version.json` |
| 26.4 | 104.0 | yes | server jar `version.json` (build 50, alpha channel) |

`PackRules` keys its version rules on these rows: special models `bed`, `standing_sign` and `hanging_sign`
removed in 26.2, the `map_color` tint removed in 26.3, the `component` property from 1.21.5, `oversized_in_gui`
from 1.21.6, `on_shelf` from 1.21.9, `swap_animation_scale` and `mipmap_strategy` from 1.21.11,
`transformation` from 26.1, palettes moved in 26.3, and `intentionally_empty` and the reserved
`menu.custom_options` and `menu.custom_screen_info` keys in 26.4. The rules come from minecraft.wiki; only
the 1.21.4 and 26.3 rows are exercised on a server, where the test client downloads a built pack and reports it
loaded; that client checks the SHA-1, not the assets, so no rule is proved against a rendering client.

## Connections

| Server | Login gates | Configuration steps | Cookies at login | Spawn hook | Proved |
| --- | --- | --- | --- | --- | --- |
| Paper 1.21.4 | `AsyncPlayerPreLoginEvent` | Right after join (`StepPhase.JOIN`) | `UnsupportedCapability` | `PlayerSpawnLocationEvent`, main thread | Real client, `integration-tests/connection` |
| Paper 1.21.7 and later, Folia, Canvas | `AsyncPlayerPreLoginEvent` | Configuration phase, `AsyncPlayerConnectionConfigureEvent` | Through the login connection | `AsyncPlayerSpawnLocationEvent` from 1.21.9 | Paper 26.3 and 26.4 with a real client; Folia and Canvas not yet run |
| Velocity 4.3 | `LoginEvent` | First `PlayerConfigurationEvent` | `UnsupportedCapability` | — | Real client through the proxy, `integration-tests/velocity` |

Cookies after login, transfers, server links, client information and pings work on every version above.
Transfer properties of Minecraft 26.4 are not built yet (ADR-0055).

## Discord

`sculk-discord` is platform-neutral and needs only the JDK's HTTP client for webhooks. It targets
Discord API v10 with Components V2; its limits were read from Discord's developer documentation on
2026-12-07 and live in `DiscordLimits`. `sculk-discord-jda` compiles against JDA 6.7.0, the first
release that delivers interaction channels as snapshots under channel obfuscation, and is tested by
mapping offline, without a gateway. JDA is never bundled: a Paper plugin lists `net.dv8tion:JDA:6.7.0`
under `libraries`, and a Velocity plugin shades it (ADR-0044). No call to Discord is made in CI.

## Experimental API

Paper still marks `ItemType`, `PluginBootstrap`, `LifecycleEvents.TAGS`, `DATAPACK_DISCOVERY`,
`DatapackRegistrar` and `BasicCommand` experimental in 26.3, and marked data components, menus,
commands, dialogs and registries experimental until 26.2 b100. Opt-ins are declared per adapter
source set, never globally, so a new experimental symbol is a visible build change.

Some experimental markers sit on single methods of an otherwise stable class. In 26.3
(`26.3.build.175-stable` and again `26.3.build.253-stable`, read from the jar bytecode) `ArgumentTypes.angle()`, `axes()`,
`columnBlockPosition()`, `columnFinePosition()` (both overloads) and `blockInWorldPredicate()`
carry method-level `@ApiStatus.Experimental`, and none of them exists in the 1.21.4 jar.
`sculk-commands-paper` therefore opts in per method, never per class, and probes each factory at
startup like any other capability.

## Behavioural shims

Differences the capability engine must paper over, with the version they appear in:

| Version | Difference | Sculk response |
| --- | --- | --- |
| 1.21.5 | Tooltip components reworked: `showInTooltip` flags and `HIDE_TOOLTIP` give way to `TooltipDisplay`; `UNBREAKABLE` loses its value | `ItemSpec` hides tooltip parts through the flags on 1.21.4 and through `TooltipDisplay` from 1.21.5, chosen by a class probe (ADR-0028); `integration-tests/items` checks both on every anchor |
| 1.21.6 → 1.21.11 | `RegistryFreezeEvent` → `RegistryComposeEvent` | Registry adapter per anchor |
| 1.21.7 | `PlayerLoginEvent` deprecated for connection events | Connection lifecycle adapter |
| 1.21.10 | Teleport keeps vanilla passenger semantics; `TeleportFlag.EntityState` is a no-op | `teleportThen` never uses the flag: it dismounts, teleports and remounts on every anchor, Folia included |
| 1.21.11 | Gamerules keyed by registry | Key-based gamerule access |
| 1.21.11 | `ItemUseAnimation.SPEAR` renamed `TRIDENT`, a new `SPEAR` added; `Equippable` and `Tool` gain fields | `ItemSpec` writes `TRIDENT` by whichever name the server has and refuses the spear and the new fields where they are absent (ADR-0053); `integration-tests/items` checks each anchor |
| 26.1 | World identity by key; `WorldInfo.getName` obsolete; storage layout moved | Keys in persistence; name migration helper |
| 26.1 | `DamageResistant` takes a registered tag instead of a `TagKey` | `ItemSpec.damageResistant` stays a tag key; Sculk picks the factory the server has |
| 26.1, 26.2 | Paper's `PotionBrewing.mix` returns an input without a potion type (a plain `POTION`, any non-potion item) unchanged before trying plugin potion mixes; the stand still brews and spends the ingredient | `Recipes` listens to `BrewEvent` while it holds potion mixes and sets its mix's result in each slot Paper left unchanged; a no-op on 1.21.x, where Paper tries plugin mixes first, and unused on 26.3, where brewing is a `BrewingRecipe` |
| 26.2 | Adventure 5; beds lose block entities and PDC | Tests run on both Adventure lines; documented data loss event |
| 26.3 | `PlayerAnimationEvent` → `PlayerArmSwingEvent`; `PotionBrewer` deprecated | Event adapter; data-driven brewing recipes |
| 26.3 | `SWING_ANIMATION` → `ATTACK_ANIMATION`; `MAP_COLOR` removed | `ItemSpec.swingAnimation` writes whichever exists; `ItemSpec.mapColor` is refused on 26.3 |
| 26.4 | Registry events by key, `RegistryEvents.compose(RegistryKey)`; `RegistryEventProvider` and the per-registry constants deprecated for removal | `composeRegistry` and `modifyEntries` take a `RegistryKey`; the by-key event is found by probe, the provider used before 26.4; `isWritableRegistry` reports which registries can be composed |
| 26.4 | Sound members of `Consumable`, `Equippable`, `BlocksAttacks`, `KineticWeapon`, `PiercingWeapon` and `ConsumeEffect.PlaySound` take and return `org.bukkit.Sound`, not `Key`; the consumable sound is optional | `ItemSpec` keeps keys; each member is found by its parameter type and a key becomes the registered sound event, or `Sound.create` for a sound only a pack defines |
| 26.4 | `TypedKey` no longer extends `Key` | A bytecode scan of every module against the 26.4 API found no `Key` member called on a `TypedKey` |
| 26.4 | `ServerListPingEvent` gains a contact | `PingResponse.contact`, set only where the event has it |
| 26.4 | `getMinecraftVersion()` returns a release candidate's display name, `26.4 Release Candidate 2` | Sculk reads `ServerBuildInfo.minecraftVersionId()` (`26.4-rc-2` on a release candidate, `26.4` on the release), which `MinecraftVersion` parses |
| 26.4 | `bukkit.yml` and `spigot.yml` folded into `paper-global.yml` and `paper-world-defaults.yml`; spawn limits per world, the join throttle at `misc.connection-throttle` | No Sculk API reads either file; the test servers write the Paper files from 26.4 and `bukkit.yml` before it |

## Disabling a plugin

`integration-tests/leaks` disables a plugin built on most of Sculk under a real client and requires
its class loader to be collected. Sculk releases everything it registered when its runtime closes;
what follows is outside its reach, and the suite does for it what `/reload` or a busy server does.

| Where | What stays | Why Sculk cannot release it |
| --- | --- | --- |
| Paper and Folia | A disabled plugin stays in the plugin manager (`plugins`, `lookupNames`) and so does its loader | Paper unloads plugins only through `/reload`; the suite removes the plugin as `/reload` does |
| Paper (CraftScheduler) | The task `cancelTasks` queues names the plugin and stays the scheduler queue's head until any plugin schedules the next task | Internal to CraftBukkit; the suite schedules one task after the disable, which any active server does within a tick |
| Paper and Folia | kotlinx keeps an event loop in a thread local of every thread on which a coroutine resumed without a dispatch, and its class belongs to the copy of kotlinx the plugin brings | Sculk removes it from the thread that closes the runtime (the main thread on Paper); another thread's thread locals cannot be reached. Loading kotlinx from a copy the server or another plugin shares avoids it |
| Folia | A disabled plugin can no longer schedule onto the regions that own its players, so inventories and bars it showed are not taken down until those players' next change | Folia refuses tasks from a disabled plugin. Folia has no `/reload` and cannot unload a plugin, so the suite does not run on Folia |

## Platform limits in 6.2

What the 6.2 modules, and the surfaces they draw on, cannot do on a platform, or have only been
tested without a server. A limit that refuses a call is reported as a failure, never a thrown exception.

| Module | Platform | Limit |
| --- | --- | --- |
| `sculk-games-paper` | Folia | `Arenas.copies` needs world creation, which Folia refuses while running: it fails with `UnsupportedCapability`. Paper and Canvas copy arenas; fixed arenas in loaded worlds work everywhere |
| `sculk-games-paper` | all | Unit-tested with a proxy player and temporary folders; not yet run on a live server |
| `sculk-votifier-paper` | Folia, Canvas | The NuVotifier bridge (`votes(runtime)`) needs a Votifier that runs on Folia: NuVotifier 2.7 schedules through the Bukkit scheduler and does not, so use a fork that declares Folia support, or the embedded receiver, which runs on threads of its own on every platform |
| `sculk-votifier` | all | The embedded receiver is unit-tested over real loopback sockets; the bridge with `FakeVotes` only |
| `sculk-votifier-velocity` | Velocity | A vote's `uniqueId` is the connected player of that name; a proxy keeps no record of anyone else |
| `sculk-playerdata-paper`, `-velocity` | all | Uses the same login preloads as `sculk-connection`; not yet run on a server |
| `sculk-profiles-paper` | Velocity | No server player cache: `Profiles.open` asks Mojang directly |
| `sculk-regions` | Folia, Canvas | Crossings are decided on the player's own thread; reading a shape's blocks across regions needs each region's own thread. `teleportAsync` fires no `PlayerTeleportEvent` there, so a teleport cannot be refused: into another world it is reported as `WORLD_CHANGE` one tick after arriving, within a world at the player's next step into another block |
| `sculk-presentation` | Folia, Canvas | The sidebar, below-name and nametag teams report `Unavailable` without `sculk-presentation-packets` and a packet backend (ADR-0023). Boss bars, action bars and titles work everywhere |
| `sculk-leaderboards-valkey`, `sculk-valkey` | all | Need a reachable Valkey server; the Valkey suite runs the commands and locks against a real one |

## Integration test matrix

Every server a suite runs on is pinned in `gradle/servers.json`, by Fill build number for Paper,
Folia and Velocity (run-task checks each download against Fill's SHA-256) and by build and SHA-256
for Canvas, which is not on Fill. `./gradlew updateServerMatrix` moves every pin to the newest
stable build of its version and the version catalog with it; `checkServerMatrix`, part of `check`,
fails when the catalog or this document disagrees with the pins.

| When | Servers |
| --- | --- |
| Every pull request, every push to `main`, and nightly on `dev` | Boot on every Paper anchor (1.21.4, 1.21.11, 26.1.2, 26.2, 26.3, 26.4), each on the Java its line requires · threading on Paper 1.21.4, 26.3 and 26.4, Folia 26.3 at grid-exponent 4 and 5, and Canvas 26.3 · commands on Paper 1.21.4, 26.3, 26.4 and Folia 26.3 · the economy, HUD, shop and staff examples on every server in the matrix · Velocity 4.4.0 with the network example and a Paper 26.3 backend exchanging signed messages and requests over plugin messaging |
| Canary | `updateServerMatrix --report-only` lists newer builds and newer stable Minecraft versions; boot, threading and Velocity run again on the newest stable build of every pinned version. Failures open an issue and never block a release |
| Planned | Intermediate 1.21.x lines (1.21.8) and Folia beta builds; PacketEvents snapshots; a ProtocolLib 26.x release or Jenkins build in place of the rolling development asset |

### Third-party plugins

The `integrations` suite installs the plugins the integration modules adapt beside its test plugin
on Paper 1.21.4, Paper 26.3 and Folia 26.3, each jar pinned by URL and SHA-256 in the `plugins`
section of `gradle/servers.json` (ViaVersion reuses the client's pin). Every one declares
`folia-supported: true`, LuckPerms included, except FastAsyncWorldEdit, which runs only on Paper.

| Plugin | Version under test | Notes |
| --- | --- | --- |
| LuckPerms | 5.5.93 | Compiled against `net.luckperms:api` 5.5 |
| VaultUnlocked | 2.20.1 | Compiled against `VaultUnlockedAPI` 2.20; it does not bridge legacy Vault providers to the VaultUnlocked service or back, so `sculk-vault` reads both |
| PlaceholderAPI | 2.12.3 | Read through the string API: `PAPIComponents` in 2.12.3 inserts an expansion's `§` codes as literal text |
| MiniPlaceholders | 3.2.0 on Java 25 servers, 3.1.0 on Java 21 | 3.2.0 is built for Java 25 only; Sculk compiles against the 3.1.0 API, which is the same |
| Floodgate | 2.2.5 build 141 | Boots standalone, without Geyser; no Bedrock client joins, so Bedrock players are covered by unit tests |
| ViaVersion | 5.12.2 | Compiled against `viaversion-api` 5.12.3 |
| spark | bundled with Paper | Folia's default configuration disables its bundled spark, so the spark check is skipped there |
| CraftEngine | 26.11 (free Modrinth build) | Compiled against `craft-engine-core` and `craft-engine-bukkit` 26.11; checks items, blocks and furniture from its default pack |
| WorldEdit | 7.4.6 on Paper 26.3 and Folia 26.3 | Built for Java 25, so not installable on the Java 21 server; on Folia an edit spanning regions is checked to be refused |
| FastAsyncWorldEdit | 2.16.3 on Paper 1.21.4 | Same API as WorldEdit 7.4.6 for what `sculk-worldedit` calls; has no Folia support |
| Nexo, Oraxen, ItemsAdder | 1.30.2, 1.221.0, API 4.0.18-beta-10 | Paid plugins, never downloaded: compiled against their APIs and unit-tested with `FakeCustomItemSource` only |

GitHub schedules workflows only from the default branch, which carries 5.x until 6.0 ships, so
until then the canary runs whenever `dev` changes a pin and when started by hand.

Unit-level MockBukkit lags Paper by weeks (`mockbukkit-v26.2` exists, no 26.3 artifact yet), so the
unit matrix may trail the integration matrix by one Minecraft version.

## Open questions that need a live server

Twelve items are listed in `docs/research/b-paper-capability-map.md` §6, including
configuration-phase audience behaviour for resource packs and dialogs, dialog callback lifetime
on Folia, teleport flag behaviour after 1.21.10 and MiniMessage 5 tag parity. Each becomes an
integration test in M2 or M3 before the dependent capability is marked `Native`.
