# Modules

One module, one capability. A module depends only on what it uses. Platform-neutral modules
never reach Bukkit, Paper or Velocity; the architecture check enforces every rule in the last
section.

Names follow one rule. A module is named for what it holds, in the plural where it holds many
(`sculk-items`, `sculk-dialogs`); its package is the singular area, `studio.sculk.item`,
`studio.sculk.dialog`. A platform or companion module extends its parent's package
(`sculk-commands-paper` is `studio.sculk.command.paper`, `sculk-config-admin` is
`studio.sculk.config.admin`), and a module with two areas has one package each (`sculk-items` also
holds `studio.sculk.pdc`).

Every module marked done ships in 6.0. The Status column says where the implementation stands on
`dev`: **done** (exists, tested, ABI dumped), **in progress** (exists, incomplete), **planned**
(designed, no code yet). `done: experimental` means the module's API is `@SculkExperimental`.
**planned after 6.0** marks a designed module with no code that is not part of 6.0: it has no artifact,
the BOM and catalog do not name it, and it may ship in a later 6.x minor. The notes under each table
hold the detail and the test evidence.

6.2 adds these families, all `@SculkExperimental`:

| Family | Modules | Section |
| --- | --- | --- |
| Player data | `sculk-playerdata`, `-paper`, `-velocity` | Data and network |
| Regions | `sculk-regions` | World |
| Minigames | `sculk-games`, `sculk-games-paper` | Author experience |
| Leaderboards | `sculk-leaderboards`, `sculk-leaderboards-valkey` | Data and network |
| Names, UUIDs and skins | `sculk-profiles`, `sculk-profiles-paper` | Data and network |
| Votes | `sculk-votifier`, `-paper`, `-velocity`, with an embedded Votifier receiver | Integrations |

Existing modules gained warmups, countdowns, shared boss bars and action bars (`sculk-presentation`),
Valkey keys and locks (`sculk-valkey`), declared indexes (`sculk-data`), config transforms and
`assumeVersion` (`sculk-config`), weighted tables with published odds (`sculk-core`), purchases over any
balance (`sculk-coroutines`), Doctor checks for a plugin's own state, JSON update sources and
fireworks.

## Foundation

| Module | Capability | Depends on | External | Neutral | Status |
| --- | --- | --- | --- | --- | --- |
| `sculk-core` | `SculkResult` and typed failures, `SculkHandle`, `ResourceScope`, lifecycle phases, capabilities, `Clock`, services, the integration loader, cooldowns, metadata, weighted tables, the diagnostics model, stability annotations | — | — | yes | done |
| `sculk-coroutines` | Execution contexts (`Global`, `Region`, `Entity`, `Async`, `Proxy`), dispatchers, scope hierarchy, tasks, the development thread checker, balances and purchases | core | kotlinx-coroutines-core | yes | done |
| `sculk-platform-api` | The runtime contract each platform implements: audiences, permissions, scheduling, capabilities, lifecycle, inspection, plugin messaging, failure reporting | core, coroutines | — | yes | done |
| `sculk-testkit` | Fakes for core, coroutines and platform-api, and for web, Discord, network, connection and packets; a fake ownership runtime, clock and scheduler; leak audits | core, coroutines, platform-api | kotlinx-coroutines-test | yes | done |
| `sculk-testkit-paper` | Fakes for the Paper interfaces Sculk's Paper modules use | testkit | — (paper-api compileOnly) | yes | done |

- `sculk-core`: `MinecraftVersion`; the service registry; the integration loader every integration
  module goes through, so a changed upstream is `IncompatibleIntegration`, never a thrown
  `LinkageError`; `Cooldowns` and volatile `Metadata` (`studio.sculk.state`); live snapshots of scopes,
  tasks and handlers; the report and the Doctor's `Severity`, `Finding`, `DoctorCheck` and id scheme
  (ADR-0052). Since 6.2, `WeightedTable` (`studio.sculk.random`, experimental): one of several items by
  weight, with its odds and an optional pity rule; pure, so the plugin keeps any pity count. Since 6.3,
  `AtomicFiles` (`studio.sculk.io`, experimental): the whole-file replace configs and the Doctor write
  with, public over the internal `DurableFiles`, so there is one implementation.
- `sculk-coroutines`: tasks are repeating, delayed, cron, debounce, throttle and batch, in ticks or
  durations, and loops bound to one entity; the thread checker is `ThreadChecker`. Since 6.2,
  `studio.sculk.economy` (experimental) holds `Balance`, anything players spend, and `purchase`, which takes
  the price, delivers in the holder's context and refunds what was not delivered. It lives here because
  the flow is execution ownership and needs nothing else, so a plugin's own points never bring Vault;
  `sculk-vault` adapts `Economy` to it with `toBalance`. `FakeBalance` is in `sculk-testkit`.
- `sculk-platform-api`: live inspection is `inspect()`; plugin messaging is `studio.sculk.messaging`;
  failure reporting with dedup, rate limits and redaction is `studio.sculk.failure`. Since 6.3,
  `QuietLog` (once per key, once per window, a reloadable debug switch) and `Outage` (a warning when
  something goes down and a line when it is back, nothing between) sit beside `SculkLog`, experimental.
- `sculk-testkit`: other modules ship their fakes in their own `testing` package. The fake runtime
  asserts the required against the actual context; `assertClean()` audits leaks and
  `RecordingFailureSink` captures failures.
- `sculk-testkit-paper`: a persistent data container.

## Platforms

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-paper` | `Sculk.attach`, `SculkPaperPlugin`, the Paper and Folia runtime, capability adapters per anchor, the event bridge and permission backend | platform-api, events, permissions, text | paper-api (compileOnly) | done |
| `sculk-canvas` | Canvas capability provider: regionized data, bounding-box and movement ownership checks, async world unload, tick manager | paper | canvas-api (compileOnly) | done |
| `sculk-velocity` | Velocity runtime: lifecycle over Guice construction, proxy dispatcher, events, permission backend | platform-api, events, permissions | velocity-api (compileOnly) | done |
| `sculk-velocity-runtime` | Optional provider plugin `sculk` carrying Kotlin, kotlinx and Sculk once for every Velocity plugin on a proxy (ADR-0063) | velocity and every proxy-side module | velocity-api (compileOnly) | done |

- `sculk-paper`: also the bootstrap hook, `ClickCallbacks` for the neutral contract in `sculk-text`,
  per-player scopes and event nodes, self-clearing `EntityMeta`, loops per online player
  (`everyPlayer`), console dispatch returning a result, and `publishService` through the
  `ServicesManager`. Folia needs no module of its own: Paper exposes the same region schedulers and
  ownership checks.
- `sculk-velocity-runtime`: Velocity's class loaders share classes across plugins, so one copy serves
  them all (`LICENSING.md`, Consumers). The `plugin` jar carries, unrelocated, every Sculk library whose
  only `compileOnly` externals are Velocity and Adventure, with its Sculk dependencies, plus Kotlin,
  kotlinx-coroutines, kotlinx-serialization, snakeyaml-engine, Caffeine and HikariCP; SLF4J, test kits,
  integrations and packet backends stay out. It starts no runtime of its own: each dependent still gets
  its own `VelocityRuntime`. It logs dependents that need a newer Sculk. Its version is the Sculk
  version, in `velocity-plugin.json`. Plugins opt in with the Gradle plugin's `VELOCITY_RUNTIME`
  packaging; shading and relocating stays the default.

## Author experience

| Module | Capability | Depends on | External | Neutral | Status |
| --- | --- | --- | --- | --- | --- |
| `sculk-text` | Themes, semantic styles, trusted-template rendering, translations and plurals, glyph metrics, wrapping, centring | core | adventure, minimessage, plain serializer (compileOnly) | yes | done |
| `sculk-placeholders` | Typed placeholders as `TagResolver`s with refresh policy and change signals; global, audience, relational, contextual | text, coroutines, platform-api | — | yes | done |
| `sculk-config` | Typed YAML that keeps comments and unknown keys, with migrations, validation, transactional reload, environment placeholders and secrets | core, coroutines | kotlinx-serialization-core, snakeyaml-engine | yes | done |
| `sculk-commands` | Immutable `CommandSpec`, DSL, neutral argument model, middleware, cooldowns, confirmation, flags, help and a server-free test runner (ADR-0022) | text, coroutines, permissions | — (no Brigadier) | yes | done |
| `sculk-commands-paper` | Compiles a spec through Paper's Brigadier API, with Paper's argument catalogue | commands, paper | paper-api (compileOnly; brings Brigadier) | no | done |
| `sculk-commands-velocity` | Compiles a spec into a `BrigadierCommand`, with the proxy catalogue | commands, velocity | velocity-api (compileOnly; brings velocity-brigadier) | no | done |
| `sculk-events` | `listen` (immediate), `observe` (suspending), `next` (one-shot, suspending), filters, expiry, event nodes bound to a scope | coroutines, platform-api | — | yes | done |
| `sculk-permissions` | Permission descriptors grouped per plugin, registered on each platform's native system, context-aware checks, command requirements (ADR-0027) | core | — | yes | done |
| `sculk-doctor` | Runtime Doctor: checks SD101–SD110 over facts read from the live server, `/sculk doctor`, `doctor.json`, support bundles, a startup summary (ADR-0052) | commands, platform-api | snakeyaml-engine | yes | done |
| `sculk-doctor-paper` | Fact source and `PaperRuntime.doctor()` for Paper, Folia and Canvas | doctor, paper | paper-api (compileOnly) | no | done |
| `sculk-doctor-velocity` | Fact source and `VelocityRuntime.doctor()` | doctor, velocity | velocity-api (compileOnly) | no | done |
| `sculk-licensing` | Licence checks at startup, offline leases, automatic renewal and Doctor diagnostics (ADR-0065) | platform-api, config | kotlinx-serialization-json | yes | done: experimental |
| `sculk-updates` | Opt-in update checks against Modrinth, Hangar or GitHub, logged once per version and offered to permitted players (ADR-0060) | text, permissions, platform-api | kotlinx-serialization-json | yes | done: experimental |
| `sculk-updates-paper` | `UpdateNotices.greetOnJoin(runtime)`: permitted players hear about an update as they join, once per version | updates, paper | paper-api (compileOnly) | no | done: experimental |
| `sculk-games` | Minigames as typed states: per-state scopes, countdowns with a minimum-player rule, joins and refusals, rejoin policies, teams, pools of concurrent games fed by a queue, `GameTester` on a fake clock | coroutines, events, testkit (compileOnly) | adventure-api (compileOnly) | yes | done: experimental |
| `sculk-games-paper` | `PaperGames`: player snapshots restored on leave, countdowns as boss bars, titles and sounds, team chat, friendly fire, arenas in loaded or template-copied worlds | games, paper, world, presentation | paper-api (compileOnly) | no | done: experimental |
| `sculk-connection` | Login gates and preloads, configuration steps, signed cookies, transfers, server links, client information, MOTD and favicons, proxy routing (ADR-0055) | text, platform-api | — | yes | done |
| `sculk-connection-paper` | `PaperConnections`: the connection pipelines on Paper | connection, paper | paper-api (compileOnly) | no | done |
| `sculk-connection-velocity` | `VelocityConnections`: the connection pipelines on Velocity | connection, velocity | velocity-api (compileOnly) | no | done |

- `sculk-text`: translations run on Adventure's `GlobalTranslator`, with jar defaults, operator
  overrides and reload, and CLDR 49 plural rules for every locale (ADR-0024).
- `sculk-placeholders`: since 6.3 it reaches `sculk-platform-api` for `Outage`, so a failing async load is
  logged once per outage, and `audienceSnapshot` shares one load per player between placeholders.
- `sculk-config`: new keys are added with their comments; migrations have a dry-run plan; a file
  watcher is owned by a scope.
- `sculk-commands`: the argument model covers primitive types and validators; usage is generated
  with help; the test runner interprets the spec without a server.
- `sculk-commands-paper`: compiles through `io.papermc.paper.command.brigadier` (`Commands`,
  `ArgumentTypes`, `LifecycleEvents.COMMANDS`); the catalogue covers players, entity selectors,
  positions and registry resources.
- `sculk-commands-velocity`: the catalogue covers players and servers. Velocity supports no custom
  argument types, so backend-only types are sent as strings and validated on the proxy.
- `sculk-permissions`: the Bukkit registry on Paper, a per-plugin resolver on Velocity.
- `sculk-doctor`: the facts are Java, the server version against the tested anchors, Folia support,
  other plugins' unrelocated Sculk and Kotlin, module versions, the packet backend, integrations,
  unloaded jars, logged API warnings and the plugin's command trees. It uses the finding model in
  `sculk-core` that the build-time Doctor shares; `FakeFactSource` is in its `testing` package. Since 6.3 its
  `Redactor` masks what leaves the server (`doctor.json`, support bundles) without reading `sculk-config`: a
  plugin passes its secret field paths. It masks YAML at the positions snakeyaml-engine reports, and line by line,
  hiding more, where a file is not valid YAML.
- `sculk-doctor-paper`: `/sculk doctor` is run on Paper 1.21.4, 26.3, Folia 26.3 and Canvas 26.3.
- `sculk-updates`: `UpdateChecker.http` reads Modrinth (by type and loader), Hangar (latest release or
  a channel) or GitHub (latest release) without blocking a thread, with a timeout and a cached answer.
  `Updates.open` checks after startup and every few hours in the scope it is opened in, logs each new
  version once and lets a join handler `greet` permitted players through a template with unparsed
  values. `UpdateSettings` belongs in the plugin's config; `-Dsculk.updates=false` turns checks off for
  the whole server. `FakeUpdateChecker` is in its `testing` package. Tested against a loopback HTTP
  server and the fake runtime.
  Since 6.3 `open` also takes the settings as a function, read again before each check, so a reload
  switches checks off or on, and `greet` tells each player about a version once.
- `sculk-games`: a game changes under its own lock and runs its handlers to completion one at a time;
  a transition or end asked for inside a handler happens after it returns. Everything a state starts
  belongs to the state's scope and ends when the game leaves it. `GameHost` is what a platform
  implements; `RecordingGameHost`, `FakeVenues` and `GameTester` are in its `testing` package, the
  tester needing `sculk-testkit` on the test classpath. Tested on the fake executor.
- `sculk-games-paper`: saving and restoring run on the player's thread; the return location is kept in
  the player's data until they are back. Template-copied arenas need world creation, so they refuse on
  Folia; fixed arenas work everywhere. The countdown bar is a `sculk-presentation` `SharedBossBar`
  shown to the game's connected participants, so its changes are serialised on Folia like every other
  shared bar, and its titles go through `Huds`. The countdown itself is not `Countdowns.countdown`:
  `sculk-games` owns its timing, which pauses for the minimum player count and is driven from the game's
  lock, and `CountdownDisplay` only draws the frames it is given. Unit-tested with a proxy player and
  temporary folders; not yet run on a live server.
- `sculk-connection`: gates and preloads have timeouts that fail closed and release what they loaded.
  Cookies are typed per plugin, capped at 5 KiB, signed by an HMAC `CookieSigner` and expire. Transfer
  targets are validated; server links are http or https only; MOTDs render unparsed values and centre.
  Preloads are held per admission, so a duplicate login's older connection closing cannot release what
  the newer one loaded.
  The pipelines are shared by both platforms; the fakes are in `sculk-testkit`.
- `sculk-connection-paper`: gates on `AsyncPlayerPreLoginEvent`, steps in the configuration phase
  (1.21.7+) or after join (1.21.4), login cookies (1.21.7+), spawn location, links, ping and client
  options; newer hooks are in the adapters source set. Tested with real clients on Paper 1.21.4 and 26.3.
- `sculk-connection-velocity`: gates on `LoginEvent`, steps on the first configuration, initial and
  kick routing with fallback chains, cookies, links, transfers and ping. Tested with a real client on
  Velocity 4.3.1.

## Content

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-items` | `ItemSpec` compiled to data components, typed PDC, custom-item sources, item specs in configuration, map screens | text, paper, registry, config | kotlinx-serialization-cbor | done |
| `sculk-registry` | Registry keys, tags, key and value sets, bootstrap mutation and content, aliases from generated mappings, datapack discovery | core | — | done |
| `sculk-recipes` | Recipe DSL for every vanilla type including brewing and transmute | items, paper | — | done |
| `sculk-loot` | Loot rules on `LootGenerateEvent`: add or replace a container's loot by table, luck and looter (ADR-0057) | items, paper | — | done: experimental |
| `sculk-advancements` | Custom advancements registered as a bootstrap datapack, granted and revoked (ADR-0057) | items, paper | — | done: experimental |

- `sculk-items`: data components are native on every anchor; tooltip hiding and `unbreakable` go
  through an adapter (ADR-0028). PDC codecs cover every holder, including `@Serializable` values as
  bounded CBOR, item stacks and locations. The custom-item provider SPI, plugin item sources with load
  readiness, blocks and furniture, and `ItemRef` for configuration are ADR-0040; `CustomItems(runtime)`
  is one per plugin. `ItemConfig` reads specs from configuration with lenient registry names, and imports `XItemStack` and
  `ItemStack.serialize` sections. Heads come from names, UUIDs, skin URLs or textures. Items can be given,
  counted and taken, and stacks matched to specs. `MapScreens`
  draws a picture for everyone or per viewer, with `FakeMapScreens`.
- `sculk-registry`: lookups, tags, entry sets from configuration, bootstrap compose and entry changes
  (freeze on 1.21.4, compose from 1.21.11, ADR-0028), datapack discovery, and aliases for renamed and
  removed keys, checked against the real registries of every supported version. Typed content specs
  for enchantments, damage types, jukebox songs, instruments, trims, banner patterns, paintings, mob
  variants, world clocks and timelines (26.3) and sound variants (26.4), and tag registration at
  bootstrap (ADR-0057).
- `sculk-recipes`: brewing is a data-driven `BrewingRecipe` on 26.3 and a potion mix before it. Exact
  ingredients a player could forge are refused.
- `sculk-loot`: rules work on copies; `FakeLoot` is in its `testing` package.
- `sculk-advancements`: an impossible criterion, an icon from an `ItemSpec`, frame, toast and announce;
  `FakeAdvancements` is in its `testing` package.

## Interface

| Module | Capability | Depends on | Status |
| --- | --- | --- | --- |
| `sculk-inventory` | State-driven menus with diff rendering, prompts, trade menus, pagination, entity-owned sessions | items, text, placeholders, paper | done |
| `sculk-dialogs` | `DialogSpec`, typed responses, registered and dynamic dialogs, explicit fallback | text, registry, items, paper | done |
| `sculk-presentation` | Render graph with update policies over every native HUD surface, with conditions, animated text, rules, toggles and scoreboard leases | text, placeholders, items, paper | done |
| `sculk-presentation-packets` | Opt-in packet-drawn sidebar, below-name and nametag teams for Folia, through whichever packet backend is installed | presentation, packets-api | done |
| `sculk-chat` | Chat over Paper's `AsyncChatEvent` and `ChatRenderer` with signatures kept: formats, channels, filters, mentions, questions in chat (ADR-0054) | text, paper | done |
| `sculk-prompts` | Asks for text, a yes or no, or a choice on the best surface the player has, with one answer type and one validation rule | dialogs, inventory, chat, paper | done: experimental |
| `sculk-config-admin` | Opt-in operator editor generated from a config schema: a paged chest menu operators can restyle, or a dialog, on the surfaces the plugin lists | config, dialogs, inventory, prompts, permissions, paper | done |

- `sculk-inventory`: chest, hopper and dispenser menus with the locked interaction policy; tab menus
  and scroll menus over live lists; player-owned sessions; anvil text prompts, sign prompts (not on
  1.21.4) and trade menus; input slots; back and forward navigation; confirm, pick-one and amount
  presets; menus described by a `MenuConfig` with actions bound in code; ticking and animated menus
  that redraw when a placeholder they show changes; vanilla workstations opened without their block.
  Tested with a real client. There is no crafter view: its only difference from a 3×3 menu is slot
  toggles, which no menu needs.
- `sculk-dialogs`: dynamic dialogs with text, toggle, number and choice inputs; typed answers checked
  on the player's thread; the explicit fallback; dialogs registered at bootstrap and offered on the
  pause screen or the quick actions key; dialog lists, server links, item bodies, base fields, link,
  copy and command buttons, and a per-player back-stack. Tested with a real client.
- `sculk-presentation`: action bar, boss bars, tab header and footer, sidebar, nametags, below-name
  lines and titles, with recorded placeholder dependencies, diffed output and scoreboard leases, tested
  with a real client (ADR-0030). Rules choose a layout by world, permission or condition; per-player
  toggles are kept in player data; modules share a sidebar through prioritised sections. Tab list
  entries (name, order, per-viewer listing), books and the `Toasts` interface have fakes. Warmups and
  countdowns (`Countdowns`) have `FakeCountdowns`. The
  `HudBoards` seam lets other modules draw scoreboards. There is no packet dependency: on Folia,
  sidebar, below-name and nametag teams report `Unavailable` without `sculk-presentation-packets`
  (ADR-0023). Per-viewer text is `sculk-presentation-packets`.
- `sculk-presentation-packets`: `PacketBoards` behind `Huds` draws all three surfaces per viewer with
  names unique to each instance, yields like the native surfaces and cleans up on quit and scope end;
  `UnsupportedCapability` without a backend. Nametag and below-name text per viewer through relational
  placeholders. A server-free constructor for tests over `FakePackets` (ADR-0039 amendment).
  `PacketToasts` and per-viewer tab list names (ADR-0056). Tested with two real clients over
  PacketEvents on Paper 1.21.4, 26.3 and Folia 26.3, and over ProtocolLib on 1.21.4 and 26.3.
- `sculk-chat`: per-viewer formats; channels with read and speak permissions; recipient filters and
  focus; mentions; an ordered filter pipeline with anti-spam and link filters; mute and flag hooks;
  signed-message deletion; a cross-server relay hook; questions answered in chat (`ChatInputs`).
  `FakeChat` is in its `testing` package. Tested with two real clients on Paper 1.21.4, 26.3 and
  Folia 26.3.
- `sculk-prompts`: `Prompts.text`, `confirm` and `choose` use the first surface the server has: a
  Bedrock form with `sculk-prompts-floodgate`, then a dialog, anvil, sign, menu or chat. `FakePrompts`
  is in its `testing` package. Checked with a real client through dialogs on the newer anchors and the
  anvil, menu and chat fallbacks on 1.21.4.
- `sculk-config-admin`: an editor built from `ConfigFile.fields`, on an ordered list of surfaces
  (`ConfigAdminSurface.MENU`, `DIALOG`). The chest menu pages settings and nested sections, stages
  edits checked by `ConfigFile.check`, asks for text through `Prompts` or an anvil, and saves them at
  once; its look is a `ConfigAdminMenuConfig` of `MenuItemConfig`s. Both surfaces save through
  `ConfigFile.update`. The dialog and the 6.1 menu fallback were tested with a real client; the 6.2
  chest editor is unit-tested through `FakeMenu` and `FakePrompts`.

## Visuals and assets

| Module | Capability | Depends on | Status |
| --- | --- | --- | --- |
| `sculk-npcs` | Player-shaped NPCs on Paper's Mannequin entity (1.21.9+): skins, names, poses, equipment, clicks and click actions (ADR-0033, ADR-0047) | items, paper | done |
| `sculk-npcs-packets` | Opt-in `PacketNpcs`: player NPCs drawn with packets where mannequins are missing, and per-viewer names (ADR-0047) | npcs, packets-api | done |
| `sculk-scenes` | Scenes over display entities: text, item, block and click-box nodes, diffed updates, animation, clicks and per-viewer text, and scenes placed in game and kept in a configuration file (ADR-0032, ADR-0046) | items, placeholders, effects, config, paper | done |
| `sculk-effects` | Animation engine, particle shapes and emitters, sound cues, post effects and entity waypoints (ADR-0035) | paper, registry | done |
| `sculk-scenes-packets` | Opt-in per-viewer scene text for everyone from one shared display (ADR-0046) | scenes, packets-api | done |
| `sculk-effects-packets` | Opt-in waypoints at a place on chosen players' locator bars (1.21.6+) (ADR-0046) | effects, packets-api | done |
| `sculk-resourcepack-model` | The pack model, platform-neutral so the Gradle plugin and a server share it, with builder, merger and rules (ADR-0059) | core | done |
| `sculk-resourcepack` | Pack descriptors and per-player stacks, hosting SPI, configuration-phase sending, glyph metrics, the pack model bridge (ADR-0043) | text, paper, resourcepack-model | done |
| `sculk-resourcepack-ktor` | Embedded pack host | resourcepack, web-ktor | done |
| `sculk-resourcepack-velocity` | Proxy-level packs with ids distinct from the backends' | resourcepack, velocity | done |

- `sculk-npcs`: skins by UUID or textures; click handlers on the player's thread; click action lists
  (messages, commands, sounds, delays, transfers, permission and item requirements) built in code or
  parsed from configuration; look-at on the NPC's own region; removal with a `ResourceScope`;
  `UnsupportedCapability` on 1.21.4 without drawings; the `NpcDrawings` seam and per-viewer names
  (`nameFor`). Tested with a real client on every anchor from 1.21.11, Folia and Canvas.
- `sculk-npcs-packets`: draws where mannequins are missing, or everywhere by choice, through whichever
  packet backend is installed; `UnsupportedCapability` without one. Tested with two real clients over
  PacketEvents on Paper 1.21.4, 26.3, Folia 26.3 and Canvas 26.3, and over ProtocolLib on 1.21.4.
- `sculk-scenes`: nodes are immutable specs; updates use client interpolation; animation by
  `sculk-effects` tracks writes once per linear segment; clicks arrive on the player's thread; anchors
  are fixed or following; viewers are everyone or chosen players. Per-viewer text is one entity per
  chosen viewer or, with a `ViewerTexts`, one shared entity for everyone. Scenes and their nodes can be
  bound from configuration files, with stacked lines, pages and refreshing one node.
- `sculk-effects`: keyframes, easing and tracks; particles under a per-player visual budget; Adventure
  sound cues with a fixed range; post effects (26.3) and entity waypoints (1.21.11+) behind adapters;
  hearts, spirals, text, bitmaps and images drawn in particles; sounds and particles parsed from
  configuration text. Positional waypoints are `sculk-effects-packets`.
- `sculk-scenes-packets`: each client receives the shared display's text rendered for it, through
  whichever packet backend is installed; `UnsupportedCapability` without one; a server-free
  constructor for tests over `FakePackets`. Tested with two real clients over PacketEvents on Paper
  1.21.4, 26.3, Folia and Canvas 26.3, and over ProtocolLib on 1.21.4 and 26.3.
- `sculk-effects-packets`: sent per viewer within range and world, through whichever packet backend can
  send them (ProtocolLib only from its 26.x development build); `UnsupportedCapability` on 1.21.4.
  Tested with a real client over PacketEvents on Paper 26.3, Folia and Canvas 26.3, and over
  ProtocolLib's development build on 26.3.
- `sculk-resourcepack-model`: typed item model definitions, model files, textures, atlases, fonts,
  glyphs and the shift font, equipment models, sounds and language files, written through a JSON
  serializer at checked resource-id paths. `PackBuilder` with size caps, `PackMerger` with conflict
  reports, `PackRules` (PR001 to PR014, 1.21.4 to 26.4) and the generated `PackFormatTable`. Compiled at
  Kotlin language level 2.3, the newest Gradle 9.7 reads. Golden-JSON tests cover every generator and
  rule; a built pack is served, downloaded with a matching SHA-1 and reported loaded by the test client
  on Paper 1.21.4 and 26.3 (`integration-tests/resourcepacks`; the client does not render assets).
- `sculk-resourcepack`: per-player stacks with an explicit state machine and a suspend `await`; Allow,
  Hold and Kick policies; join packs in the configuration phase where the API has it (probed) and on
  join with a hold on 1.21.4; `pack.mcmeta` ranges from the server's `version.json`; reproducible zips;
  `PackHost` with an external host; bitmap and space fonts scanned into `GlyphWidths`. The bridge turns
  built and merged packs into `PackFiles`, checks them with `PackFiles.check` and feeds bundled glyphs to
  `Glyphs`. Fakes are in its `testing` package. Tested with a real client on Paper 1.21.4 and 26.3.
- `sculk-resourcepack-ktor`: `EmbeddedPackHost` serves content-addressed paths with a SHA-1 `ETag` and
  304, a rate limit and a public URL for reverse proxies, and 404 for anything else. Tested over a real
  socket and on Paper 1.21.4 and 26.3.
- `sculk-resourcepack-velocity`: `VelocityPacks`, run on Velocity 4.3.1 with a real client and two Paper
  26.3 backends. A required proxy pack offered on first connect walks offered, accepted, downloaded,
  loaded. A backend pack loads beside it with no id clash, and a backend's id is refused.
  The proxy pack stays applied across a server switch, and a repeat offer sends nothing. Removal pops a
  loaded pack, and an unanswered one once the client answers. A declined required pack kicks
  (Velocity's rule); a declined optional one does not. A pending pack ends `DISCONNECTED` when the
  player leaves.

## World

| Module | Capability | Depends on | Status |
| --- | --- | --- | --- |
| `sculk-world` | Game rules, world clocks and timelines, block batches, chunk tickets, worlds by key, borders, weather, explosions, per-player views, ray tracing, world creation, block states (ADR-0034, ADR-0045) | coroutines, paper, registry | done |
| `sculk-entity` | Spawn specs, lifecycle handles, teleports, pathing and goals, attributes, equipment, seats and steering (ADR-0038) | items, paper | done |
| `sculk-regions` | Cuboids, spheres, cylinders and polygon prisms on block coordinates (contains, intersects, bounds, volume, lazy block and column visits, chunk cover, config form); named regions with priority and typed flags in a chunk-bucketed `RegionIndex`, saved to and loaded from YAML; `RegionEntered` and `RegionLeft` for moves, teleports, vehicles, joins, respawns, world changes and quits, entry and exit cancellable on moves and teleports; a selection wand with a particle outline; `FakeRegions` and `FakeSelections` in its `testing` package | config, effects, items, paper, world | done: unit-tested on the fake runtime; experimental |

- `sculk-world`: game rules by registry key on every version (1.21.4 names translated) with change
  events; world clocks and timelines on 26.3. Block batches are partitioned by region and bounded per
  tick; chunk tickets are reference-counted and owned by a scope. Worlds are found by key, with the
  pre-26 names and both storage layouts. World and per-player borders; world weather; explosions on
  their region; a player's own weather and view and simulation distance, owned by a scope. Block and
  entity ray tracing on the owning region. World creation and unloading, with Folia's refusal and
  Canvas's async unload typed. Block states parsed from configuration text, with crop, waterlog and
  facing helpers.
- `sculk-entity`: spawn specs are applied before the entity enters the world; handles follow an entity
  across chunk reloads and end with its scope; teleports continue on the entity's owner at the
  destination; `walkTo` and Paper Goal API wrappers, including a goal on any mob that its scope
  removes; attributes by registry key; seats and rideables steered with the keys a player holds.
- `sculk-regions`: every shape is a set of whole blocks, and a point is inside when its block is, so
  cuboid corners are both included. The index keeps an immutable snapshot that readers take without a
  lock, so `at` is safe from any thread. Crossings are worked out only when a player changes block, on
  the player's own thread, and observers start only after the move is committed. `Cuboid` is the one
  `sculk-worldedit` uses.

## Data and network

| Module | Capability | Depends on | External | Neutral | Status |
| --- | --- | --- | --- | --- | --- |
| `sculk-data` | Suspend repositories, query DSL, transactions, migrations with history and checksums, dialects (ADR-0036) | core, coroutines, config | kotlinx-serialization-core, HikariCP | yes | done |
| `sculk-data-sqlite` / `-mysql` / `-mariadb` / `-postgres` | Driver binding and dialect | data | driver (compileOnly) | yes | done |
| `sculk-cache` | Cache contract, TTL, negative caching, stampede protection, invalidation (ADR-0037) | core, coroutines | — | yes | done |
| `sculk-cache-caffeine` | Local backend | cache | Caffeine | yes | done |
| `sculk-valkey` | One Valkey client a plugin configures once, shared by the cache and network modules; atomic key commands, claims and cross-server locks | coroutines | Lettuce (compileOnly) | yes | done |
| `sculk-cache-valkey` | Shared backend with pub/sub invalidation (ADR-0041) | cache, valkey | Lettuce (compileOnly) | yes | done |
| `sculk-network` | Typed messages, RPC, frame security, transport SPI, and the plugin-messaging transport (ADR-0041) | core, coroutines, platform-api | kotlinx-serialization-cbor | yes | done |
| `sculk-network-valkey` | Valkey pub/sub transport, which reaches servers with no players online, and player presence | network, valkey | Lettuce (compileOnly) | yes | done |
| `sculk-playerdata` | One typed profile per player: `PlayerData` with a live copy while online, `update`, offline `load` and `edit`, autosave, save on quit and close with serialised writes per player; `PlayerStore.sql` (JSON per row), `rows` (mapped columns) and `files`; `PlayerCounter` increments in the database; `PlayerHandoff` leases for backends sharing a database; `FakePlayerData` and `FakePlayerStore` in its `testing` package | core, coroutines, data, network | kotlinx-serialization-json | yes | done: experimental |
| `sculk-playerdata-paper` / `-velocity` | `PlayerData.open` for a server or a proxy: profiles loaded by the login preloads, held from join to quit, and loaded for players already online | playerdata, connection-paper / connection-velocity | paper-api / velocity-api (compileOnly) | no | done: experimental |
| `sculk-profiles` | Mojang profiles: name to UUID, UUID to name and signed skin textures, batch lookups, cached, with rate-limit backoff | cache | kotlinx-serialization-json | yes | done: experimental |
| `sculk-profiles-paper` | `Profiles(runtime)`: answers from the server's own player cache before asking Mojang | profiles, paper | paper-api (compileOnly) | no | done: experimental |
| `sculk-leaderboards` | Named boards ranked by score, daily, weekly and monthly periods, snapshots and placeholders, in memory or SQL | data, placeholders | — | yes | done: experimental |
| `sculk-leaderboards-valkey` | Leaderboard store on Valkey sorted sets, shared by every server | leaderboards, valkey | Lettuce (compileOnly) | yes | done: experimental |

- `sculk-data`: the pool and bounded dispatcher, repositories from descriptors, generated keys, the
  query DSL compiled to prepared statements, declared unique and plain indexes, transactions, additive
  migration, and versioned scripts with history, checksums and an engine lock. `FakeDatabase` models all
  of it but script SQL.
- `sculk-data-*`: dialects for repositories, generated keys, queries, limits, text order, transactions
  and both migrations, run against real SQLite, MySQL 8.4, MariaDB 11.8 and PostgreSQL 18 and compared
  with the fake by `verifyDatabases`.
- `sculk-cache`: `Cache.open` in memory; loads are shared per key and owned by the cache's scope;
  expiry after write and access on a `SculkClock`; remembered absences; invalidation keeps a running
  load's result out.
- `sculk-cache-caffeine`: `Cache.openCaffeine` passes the same contract tests as `Cache.open`.
- `sculk-valkey`: `ValkeySettings` (password as a `Secret`, TLS, database, timeouts, queue limit) and
  `ValkeyConnection.open`; `ValkeyKeys` (find, set, set-if-absent, compare-and-delete, expire, increment
  under a plugin prefix), `ValkeyClaims` (won, held by, or unavailable, with lost answers recognised) and
  `ValkeyLocks` (leased, renewed, token-checked release) over it, connection `status` and `onReconnect`, with
  `FakeValkey` in its `testing` package. No Lettuce type is in its API but the internal `client`. Unit
  tests use the fake on virtual time; the Valkey suite runs the commands and locks on a real Valkey.
- `sculk-cache-valkey`: `ValkeyCaches.open` and `cache(name, ...)` keep a copy per server, replicated
  through Valkey with pub/sub invalidation and a bootstrap for late servers. Passes the shared contract
  tests against a real Valkey.
- `sculk-network`: `Network.open` with typed `MessageType` and `RequestType`; HMAC-signed versioned
  frames with size, age and replay checks; `PluginMessagingTransport` over `PaperRuntime.messaging` and
  `VelocityRuntime.messaging` with a proxy relay. Plugin messaging needs a connected player on the
  target server: with none, the transport reports no carrier as a capability and a send fails with
  `NoCarrier` rather than queueing silently. `FakeNetwork` and `FakePluginNetwork` are in the test kit.
  Proved between real Paper and Velocity servers.
- `sculk-network-valkey`: `ValkeyTransport`, tested against a real Valkey; `NetworkPresence` (which server a player
  is on, `sendToPlayer`), tested with `FakeValkey` and `FakeNetwork`.
- `sculk-playerdata`: a login whose profile does not load in time is refused, so nobody plays on a
  default that would overwrite their saved profile; a profile stays in memory while a login, a session
  or an offline edit holds it and for `unloadAfter` after its last save, so a rejoin during a quit save
  gets the newest copy; saves of one player run one at a time and are never abandoned mid-write, so an
  older value never lands after a newer one. With `PlayerHandoff`, one server owns a profile at a time
  through a lease in `sculk_player_leases`: the next server waits for the last one's quit save, and a
  save is fenced on owner and generation in its own transaction, so a stale server fails with
  `ProfileOwnedElsewhere` instead of overwriting. Counters are saved as deltas under a row lock, so
  increments from other servers survive. Tested with the fake store under virtual time and against real
  SQLite and files, two servers on one database file; not yet run on MySQL, MariaDB or PostgreSQL.
- `sculk-playerdata-paper`, `-velocity`: identity-keyed join and quit pairs, so a second login of the
  same player cannot release the first one's session. Not yet run on a server.
- `sculk-profiles`: `Profiles.open` over the JDK HTTP client against Mojang's public API and session
  server: lookups suspend, time out after `ProfileSettings.requestTimeout`, back off on 429 (honouring
  `Retry-After`) and fail fast with `ProfileLookupFailed` rather than wait past `maxRateLimitWait`.
  Found profiles and absences are cached; a `ProfileIndex` is asked first. `SkinTextures` carries the
  value and signature a head or NPC skin needs. `FakeProfiles` is in its `testing` package. Tested
  against a loopback HTTP server.
- `sculk-profiles-paper`: the index is the server's own user cache (`getOfflinePlayerIfCached`, online
  players' signed textures), read on the async context. Not yet run on a real server.
- `sculk-leaderboards`: `Leaderboard.open` over a `LeaderboardStore`: `memory()`, `sql(database)` (one
  table with a `(board, period, score, tie, member)` index, migrated through `Database.migrate`, so a rank
  is one indexed count for every `TieOrder`) or `query(database, ...)`, read-only over a plugin's own
  table. Ties rank by key, earliest or latest change; the tie is stored oriented to the board's order so
  one ascending index serves all of them. Periods roll over by a `SculkClock` and clear the ones older
  than `keepPeriods`. Snapshots refresh on the async context for `LeaderboardPlaceholders`
  (`<top_kills_1_name>`) and hologram lines. `FakeLeaderboard` is in its `testing` package; the store
  contract is a test fixture. Tested on memory and real SQLite; the SQL and query stores run the
  contract on MySQL, MariaDB and PostgreSQL in `verifyDatabases`.
- `sculk-leaderboards-valkey`: `LeaderboardStore.valkey(scope, connection)`, one sorted set per board
  period, ranked by Valkey; any Valkey, or Redis 6.2 and later for `ZADD GT/LT`. Ties rank by key only;
  a board asking for a time tie order refuses to open. Runs the store contract in `verifyValkey`.

## Packets

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-packets-api` | Send, observe and guard a typed packet model; client blocks and virtual entities per viewer, owned by scopes (ADR-0039) | platform-api | — | done |
| `sculk-packets-paper` | The Paper side both backends share: players, worlds, entity ids, real blocks, chunk sends. Not API | packets-api, paper | — | done |
| `sculk-packets-packetevents` | Primary backend; decodes every modelled packet | packets-api, paper | PacketEvents 2.15.0 (compileOnly, GPL-3.0) | done |
| `sculk-packets-protocollib` | Best-effort backend; decodes all but teleports, so virtual entities move by spawning again | packets-api, paper | ProtocolLib 5.4.0 (compileOnly, GPL-2.0-or-later, read from source headers) | done |

- `sculk-packets-api`: the model covers block, entity, command and interaction packets, and sends
  scoreboard objective, score and team packets, player-list entries, equipment, head rotations and
  tracked waypoints. `canSend` says which types the server and backend can send. The backend is found
  by name, with `UnsupportedCapability` without one. `FakePackets` is in the test kit. Neutral: no
  platform types.

## Integrations

Each is a thin adapter with handles resolved once at startup. All upstream dependencies are
`compileOnly`. An adapter activates only when its plugin's classes are present and the plugin is
enabled; otherwise its entry point returns `SculkFailure.MissingIntegration`. Consumers shade these
modules, because the Paper library loader cannot see other plugins' classes (ADR-0040). Each ships
its fake in its own `testing` package, so `sculk-testkit` stays free of plugin APIs.

| Module | Upstream | Neutral | Status |
| --- | --- | --- | --- |
| `sculk-luckperms` | LuckPerms: live contexts, query options per context, offline users loaded without blocking a tick, node values, meta, prefix, suffix and groups, each user a `sculk-permissions` subject | yes | done |
| `sculk-vault` | Economy through VaultUnlocked, with the legacy Vault `Economy` service as fallback; Folia-safe | no (Paper) | done |
| `sculk-placeholderapi` | PlaceholderAPI both ways: Sculk placeholders as an expansion, and `%placeholders%` as inserted (never parsed) `<papi>` and `<papi_rel>` tags | no (Paper) | done |
| `sculk-miniplaceholders` | MiniPlaceholders both ways, as tag resolvers | yes | done |
| `sculk-floodgate` | Bedrock detection and context (device, input mode, UI profile, linked account) for UX adaptation | yes | done |
| `sculk-prompts-floodgate` | `sculk-prompts` questions as Bedrock forms (Cumulus, through Floodgate): text, confirm and choose | no (Paper) | done: experimental |
| `sculk-nexo` | Nexo 1.30.2 items, blocks and furniture as a `CustomItemSource` (`nexo:` ids) | no (Paper) | done |
| `sculk-oraxen` | Oraxen 1.221.0 items, blocks and furniture as a `CustomItemSource` (`oraxen:` ids) | no (Paper) | done |
| `sculk-itemsadder` | ItemsAdder items, blocks and furniture as a `CustomItemSource` under ItemsAdder's own namespaces | no (Paper) | done |
| `sculk-craftengine` | CraftEngine 26.11 items, blocks and furniture as a `CustomItemSource` under CraftEngine's own namespaces | no (Paper) | done |
| `sculk-spark` | TPS, tick durations and CPU usage through `spark-api` | yes | done |
| `sculk-worldedit` | WorldEdit 7.4.6 and FastAsyncWorldEdit 2.16.3: selections, schematics, copy, paste with turns, fill | no (Paper) | done |
| `sculk-viaversion` | Client protocol version through `viaversion-api` | yes | done |
| `sculk-votifier` | Votes from server lists: the typed `Vote`, handlers owned by a scope, an embedded Votifier v1/v2 receiver (`VoteReceiver.open`), `FakeVotes`, `FakeVoteReceiver`, `VotifierTester` | yes | done: experimental |
| `sculk-votifier-paper` | NuVotifier, or a fork keeping its API, on Paper: `votes(runtime)`; the embedded receiver: `voteReceiver(runtime, settings)` | no (Paper) | done: experimental |
| `sculk-votifier-velocity` | NuVotifier on a Velocity proxy: `votes(runtime)`; the embedded receiver: `voteReceiver(runtime, settings)` | no (Velocity) | done: experimental |

- `sculk-vault`: VaultUnlocked is UUID-based, uses `BigDecimal`, supports several currencies and is
  async where the provider offers it. Blocking providers run on the global context, which keeps it
  Folia-safe. `toBalance` makes it a `Balance` (`sculk-coroutines`), and `purchase` is that one flow.
- `sculk-prompts-floodgate`: `Prompts` finds it when it is shaded. Forms are built and answered in unit
  tests over Cumulus 1.1.2 and built against the installed Floodgate in `verifyIntegrations`; they have
  not been shown to a real Bedrock client.
- `sculk-nexo`, `sculk-oraxen`, `sculk-itemsadder`: loaded on `NexoItemsLoadedEvent`,
  `OraxenItemsLoadedEvent` and `ItemsAdderLoadDataEvent`. The plugins are paid, so these are compiled
  and unit-tested only; ItemsAdder compiles against the MIT API stub on Central.
- `sculk-craftengine`: loaded on `CraftEngineReloadEvent`, against `craft-engine-core` and
  `craft-engine-bukkit` (GPL-3.0, compileOnly).
- `sculk-worldedit`: through the API both share. Edits run on `Async` under FastAsyncWorldEdit and on
  the owning region under WorldEdit; a Folia edit across regions is refused. Selections, copies and
  fills are `sculk-regions` cuboids.
- `sculk-votifier`, `-paper`, `-velocity`: since 6.2. The neutral module holds the vote and the handlers; each
  platform module listens for NuVotifier's own event through the runtime's events, so `listen` and `observe` keep
  `sculk-events`' threading. The voter's UUID comes from connected players and, on Paper, the user cache. Delivery
  only: queuing for offline players, cooldowns and rewards belong to the vote plugin. Compiled against NuVotifier
  2.7.2 (GPL-3.0, from JitPack) and unit-tested with `FakeVotes`; no test server runs NuVotifier yet.
  The embedded receiver is plain JDK sockets and crypto on virtual threads, with no dependency:
  protocol v1 (RSA-2048, NuVotifier's `rsa/` key files) and v2 (HMAC-SHA256 tokens, challenge, `0x733A`
  framing), unit-tested over loopback sockets.

## Standalone

Never reach Bukkit, Paper or Velocity. A bot or web service uses them directly.

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-discord` | Backend-neutral Discord: message tree, Components V2, slash specs, typed interactions, collectors, webhooks (ADR-0044) | core, coroutines | kotlinx-serialization-json | done |
| `sculk-discord-jda` | JDA backend | discord | JDA (compileOnly) | done |
| `sculk-web` | Routes as data, lifecycle, auth helpers, health (ADR-0042) | core, coroutines | — | done |
| `sculk-web-ktor` | Ktor CIO backend | web | Ktor 3.6.2 (compileOnly) | done |

- `sculk-discord`: a sealed Components V2 and classic message tree with the `componentsMessage { }`
  builder; limits validated to `SculkResult`; Markdown escaping; `IS_COMPONENTS_V2` JSON; webhooks over
  the JDK client with 429 and bucket handling; slash and context menu specs; typed interactions with
  modal radio and checkbox groups; button and modal collectors. `FakeDiscord` is in the test kit.
- `sculk-discord-jda`: `JdaBackend` (a light client with no intents by default, which reports
  obfuscated channels as hidden) and `JdaMapping`, checked against `DiscordJson` offline.
- `sculk-web`: `WebServer.open` owned by a scope; typed path parameters; body, time and target limits;
  rate limits; bearer, shared-secret and HMAC webhook auth; `FileRoot` serving that cannot leave its
  root; SHA-1 entity tags with 304; a health endpoint; loopback by default. `FakeWebEngine` is in the
  test kit.
- `sculk-web-ktor`: `KtorWebEngine`, tested over a real loopback socket.

## Internals

Experimental in their entirety. Each exists only with an ADR and a benchmark that justify it
(ADR-0007); 6.0 may ship with none, and that is a decision, not a deferral.

| Module | Status |
| --- | --- |
| `sculk-internals-api`, `sculk-internals-paper`, `sculk-internals-canvas` | planned, only where a benchmark justifies them |

## Build tooling

| Module | Capability | Status |
| --- | --- | --- |
| `sculk-bom` | Version alignment, generated from the module list (ADR-0048) | done |
| `sculk-catalog` | Published Gradle version catalog (ADR-0048) | done |
| `sculk-paper-all` | POM-only aggregate depending on every Paper-side module, for authors who want everything; contains no code (ADR-0048) | done |
| `sculk-tooling-core` | What every build tool shares, with no Gradle or Maven API (ADR-0060) | done |
| `sculk-gradle-plugin` | `studio.sculk`: `sculk { }` DSL, metadata, library loading or shading, run tasks, Doctor, resource packs, the compatibility report, Migrate, publishing (ADR-0049, ADR-0051) | done |
| `sculk-codegen-annotations`, `sculk-codegen-ksp` | Optional annotation frontends for commands and listeners, compiled by KSP into the DSL (ADR-0064) | done |
| `sculk-maven-plugin` | Java Mojos over `sculk-tooling-core`: `sculk:metadata`, `sculk:doctor`, `sculk:relocations` (ADR-0050) | done |

- `sculk-bom`: an `api` constraint for every project that applies `sculk.publish` and for
  `sculk-paper-all`, imported by Maven and Gradle consumers in `verifyConsumers`.
- `sculk-catalog`: version `sculk`, `bom`, `paperAll` and a camel-case alias per module
  (`commandsPaper`), from the same list; `[plugins] sculk` for the Gradle plugin (ADR-0049).
- `sculk-paper-all`: every module that runs on a plain Paper or Folia server with nothing else
  installed, chosen from each module's `compileOnly` dependencies; no Velocity, Canvas, test kit,
  integration, packet backend or driver binding.
- `sculk-tooling-core`: plugin model and metadata writers, the Paper loader source, the provided-API
  list, the Sculk module table, the build-time Doctor checks on the finding model in `sculk-core`, the
  pack builder and typed assets, the Paper API index and compatibility analysis, the Sculk 5 migration
  table, the translation-bundle lint, the project generator's templates and renderer, and the Modrinth
  and Hangar upload requests. Nine build-time checks with per-tool fixes (ADR-0049, ADR-0050,
  ADR-0051); the plugin layout both build plugins share; the embedded Paper API index is read with ASM.
  Published, but not in the BOM and not in the API reference: everything public is `@SculkInternal`
  except the enums the build plugins' DSL takes (`PluginFlavour`, `Packaging`, `LoadOrder`,
  `PackEmbedding`, `ReleaseChannel`; `Packaging.VELOCITY_RUNTIME` is experimental), documented in the Gradle plugin and publishing guides.
- `sculk-gradle-plugin`: metadata for all three flavours; `sculkLibrary` and the generated Paper
  loader; Shadow relocation; `runServer`, `runFolia` and `runVelocity` with `-Dsculk.development=true`
  and opt-in JetBrains Runtime hot swap (`sculk { dev { hotswap } }`, no reload command); `sculkDoctor`
  (SD001 to SD009); `codegen()` for the annotation frontends (ADR-0064); `VELOCITY_RUNTIME` packaging against `sculk-velocity-runtime` (ADR-0063); `sculkResourcePack` and `generateSculkAssets`; `sculkCompatibility`;
  `sculkTranslations` (bundle lint in `check`); bStats shaded and relocated with a generated
  `SculkMetrics` (ADR-0061); `sculkMigrate`; `publishModrinth`, `publishHangar` and `sculkPublish`; the
  `studio.sculk.init` settings plugin with `sculkInit` (ADR-0060). TestKit-proved on Gradle 9.7.0 and
  9.9.1 with the configuration cache and Isolated Projects. Not in the BOM.
- `sculk-codegen-annotations`, `sculk-codegen-ksp`: since 6.1, experimental. The Kotlin DSL stays the
  complete API (ADR-0010); the processor writes the same `command(...)` and `events.listen(...)` calls, with
  build-time errors and no reflection (ADR-0064). The annotations are neutral, `SOURCE`-retained and in the
  BOM; the processor is published but not in the BOM and depends on the KSP API only. Neither is in
  `sculk-paper-all` or `sculk-velocity-runtime`: both are build-time only. `sculk { codegen() }` adds both;
  Maven is unsupported.
- `sculk-maven-plugin`: metadata for all three flavours, the generated Paper loader, scope-based
  library loading, the Doctor; `sculk:relocations` prints the `maven-shade-plugin` configuration to
  paste. Its descriptor comes from `tooling/maven-descriptor`. Proved by real builds on Maven 3.9.16,
  3.10.2 and 4.0.0-rc-7. Not in the BOM; the generator has no Maven project template yet (`REBUILD.md`,
  M6).

Never published: `integration-tests/*` (server-side test plugins and the consumer builds in
`integration-tests/consumers`), `tooling/compatibility` (the Paper API scanner), `tooling/maven-descriptor` (the
annotation processor that writes `sculk-maven-plugin`'s `plugin.xml`), and `tooling/lincheck-support` and
`tooling/fuzz-support` (the shared settings and budgets of the `lincheckTest` and `fuzzTest` source sets).

## Rules the architecture check enforces

| Rule | Scope |
| --- | --- |
| No `org.bukkit`, `io.papermc`, `com.velocitypowered` | every module marked neutral |
| No `com.mojang.brigadier` (platform API, as `paper-api` and `velocity-api` bring it) | every module marked neutral |
| No `net.minecraft`, CraftBukkit, or any other `com.mojang` package | everything outside `sculk-internals-*` |
| No PacketEvents | outside `sculk-packets-packetevents` |
| No ProtocolLib | outside `sculk-packets-protocollib` |
| No JDA | outside `sculk-discord-jda` |
| No Ktor | outside `sculk-web-ktor`, `sculk-resourcepack-ktor` |
| No SQL driver packages | outside `sculk-data-*` driver modules |
| No `BukkitScheduler` | everywhere |
| No `runBlocking` | all main source sets |
| No `kotlin-reflect` | every runtime classpath |
| No class file above major 65 | every published jar |
| Every public declaration carries one stability marker | every published module |
