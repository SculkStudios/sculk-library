# Modules

One module, one capability. A module depends only on what it uses. Platform-neutral modules
never reach Bukkit, Paper or Velocity; the architecture check enforces every rule in the last
column.

Names follow one rule. A module is named for what it holds, in the plural where it holds many
(`sculk-items`, `sculk-dialogs`); its package is the singular area, `studio.sculk.item`,
`studio.sculk.dialog`. A platform or companion module extends its parent's package
(`sculk-commands-paper` is `studio.sculk.command.paper`, `sculk-config-admin` is
`studio.sculk.config.admin`), and a module with two areas has one package each (`sculk-items` also
holds `studio.sculk.pdc`).

Every module below ships in 6.0; nothing is deferred to a later minor. The Status column says
where the implementation stands on `dev` today: **done** (exists, tested, ABI dumped), **in
progress** (exists, incomplete), **planned** (designed, no code yet). The milestone that builds each
planned module is in `REBUILD.md`.

## Foundation

| Module | Capability | Depends on | External | Neutral | Status |
| --- | --- | --- | --- | --- | --- |
| `sculk-core` | `SculkResult` and typed failures, `SculkHandle`, `ResourceScope`, lifecycle phases, `MinecraftVersion`, capability API, `Clock`, service registry, the integration loader every integration module goes through (a changed upstream is `IncompatibleIntegration`, never a thrown `LinkageError`), `Cooldowns` and volatile `Metadata` (`studio.sculk.state`), live snapshots of scopes, tasks and handlers, diagnostics model (the report and the Doctor's `Severity`, `Finding`, `DoctorCheck` and id scheme, ADR-0052), stability annotations | — | — | yes | done |
| `sculk-coroutines` | Execution contexts (`Global`, `Region`, `Entity`, `Async`, `Proxy`), dispatcher contract, scope hierarchy, tasks (repeating, delayed, cron, debounce, throttle, batch), the development thread checker (`ThreadChecker`) | core | kotlinx-coroutines-core | yes | done |
| `sculk-platform-api` | Runtime contract implemented by each platform: audiences, permissions, scheduling primitives, capability provider, lifecycle hooks, live inspection (`inspect()`), plugin messaging (`studio.sculk.messaging`), failure reporting with dedup, rate limits and redaction (`studio.sculk.failure`) | core, coroutines | — | yes | done |
| `sculk-testkit` | Fakes for core, coroutines and platform-api interfaces, and for web, Discord, network, connection and packets (other modules ship theirs in their own `testing` package); fake ownership runtime that asserts required versus actual context; deterministic clock and scheduler; `assertClean()` leak audits and `RecordingFailureSink` | core, coroutines, platform-api | kotlinx-coroutines-test | yes | done |
| `sculk-testkit-paper` | Fakes for the Paper interfaces Sculk's Paper modules use: a persistent data container | testkit | — (paper-api compileOnly) | yes | done |

## Platforms

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-paper` | `Sculk.attach`, `SculkPaperPlugin`, Paper and Folia runtime, capability adapters per anchor, bootstrap hook, event bridge, permission backend, `ClickCallbacks` for the neutral contract in `sculk-text`, per-player scopes and event nodes, self-clearing `EntityMetadata`, `publishService` through the `ServicesManager`. Folia needs no module of its own: Paper exposes the same region schedulers and ownership checks | platform-api, events, permissions, text | paper-api (compileOnly) | done |
| `sculk-canvas` | Canvas capability provider: regionized data, bounding-box and movement ownership checks, async world unload, tick manager | paper | canvas-api (compileOnly) | done |
| `sculk-velocity` | Velocity runtime: lifecycle over Guice construction, proxy dispatcher, events, permission backend | platform-api, events, permissions | velocity-api (compileOnly) | done |
| `sculk-velocity-runtime` | Optional provider plugin carrying Kotlin, kotlinx and Sculk once for every Velocity plugin on a proxy, because Velocity's class loaders share classes across plugins (`LICENSING.md`, Consumers) | velocity | — | planned |

## Author experience

| Module | Capability | Depends on | External | Neutral | Status |
| --- | --- | --- | --- | --- | --- |
| `sculk-text` | Themes, semantic styles, trusted-template rendering, translations and plurals, glyph metrics, wrapping, centring | core | adventure, minimessage (compileOnly) | yes | done; translations on Adventure's `GlobalTranslator`, jar defaults with operator overrides and reload, CLDR 49 plural rules for every locale (ADR-0024) |
| `sculk-placeholders` | Typed placeholders as `TagResolver`s with refresh policy and change signals; global, audience, relational, contextual | text, coroutines | — | yes | done |
| `sculk-config` | Typed YAML with comment and unknown-key preservation, new keys added with their comments, migrations with a dry-run plan, validation, transactional reload, environment placeholders, secrets, a file watcher owned by a scope | core, coroutines | kotlinx-serialization-core, snakeyaml-engine | yes | done |
| `sculk-commands` | Immutable `CommandSpec`, DSL, neutral argument model (primitive types and validators), middleware, cooldowns, confirmation, flags, help and usage, server-free test runner that interprets the spec (ADR-0022) | text, coroutines, permissions | — (no Brigadier) | yes | done |
| `sculk-commands-paper` | Compiles a spec through Paper's `io.papermc.paper.command.brigadier` API (`Commands`, `ArgumentTypes`, `LifecycleEvents.COMMANDS`); Paper argument catalogue: players, entity selectors, positions, registry resources | commands, paper | paper-api (compileOnly; brings Brigadier) | no | done |
| `sculk-commands-velocity` | Compiles a spec into a `BrigadierCommand`; proxy catalogue (player, server); backend-only types sent as strings and validated on the proxy, since Velocity supports no custom argument types | commands, velocity | velocity-api (compileOnly; brings velocity-brigadier) | no | done |
| `sculk-events` | `listen` (immediate), `observe` (suspending), `next` (one-shot, suspending), handler filters and expiry, event nodes bound to a scope, lifecycle-bound handles | coroutines, platform-api | — | yes | done |
| `sculk-permissions` | Permission descriptors grouped per plugin, registration over each platform's native system (Bukkit registry on Paper, a per-plugin resolver on Velocity), context-aware checks, command requirements (ADR-0027) | core | — | yes | done |
| `sculk-doctor` | Runtime Doctor: checks SD101–SD110 over facts read from the live server (Java, server version against the tested anchors, Folia support, other plugins' unrelocated Sculk and Kotlin, module versions, packet backend, integrations, unloaded jars, logged API warnings, the plugin's command trees), `/sculk doctor`, `doctor.json` and a startup summary, on the finding model in `sculk-core` the build-time Doctor shares; `FakeFactSource` in its `testing` package (ADR-0052) | commands, platform-api | — | yes | done |
| `sculk-doctor-paper` | Fact source and `PaperRuntime.doctor()` for Paper, Folia and Canvas | doctor, paper | paper-api (compileOnly) | no | done: `/sculk doctor` run on Paper 1.21.4, 26.3, Folia 26.3 and Canvas 26.3 |
| `sculk-doctor-velocity` | Fact source and `VelocityRuntime.doctor()` | doctor, velocity | velocity-api (compileOnly) | no | done |
| `sculk-updates` | Opt-in update checks: `UpdateChecker.http` reads Modrinth (by type and loader), Hangar (latest release or a channel) or GitHub (latest release) without blocking a thread, with a timeout and a cached answer; `Updates.open` checks after startup and every few hours in the scope it is opened in, logs each new version once and lets a join handler `greet` permitted players through a template with unparsed values; `UpdateSettings` for the plugin's config, `-Dsculk.updates=false` for the whole server; `FakeUpdateChecker` in its `testing` package (ADR-0060) | text, permissions, platform-api | kotlinx-serialization-json | yes | done: tested against a loopback HTTP server and the fake runtime; experimental |
| `sculk-connection` | Login gates and preloads with timeouts that fail closed and release what they loaded, configuration steps, typed per-plugin cookies capped at 5 KiB with an HMAC `CookieSigner` and expiry, validated transfer targets, server links (http/https only), client information, MOTD rendering with unparsed values and centring, favicons, proxy routing chains; the pipelines both platforms share; fakes in `sculk-testkit` (ADR-0055) | text, platform-api | — | yes | done |
| `sculk-connection-paper` | `PaperConnections`: gates on `AsyncPlayerPreLoginEvent`, steps in the configuration phase (1.21.7+) or after join (1.21.4), login cookies (1.21.7+), spawn location, links, ping, client options; newer hooks in the adapters source set | connection, paper | paper-api (compileOnly) | no | done: real clients on Paper 1.21.4 and 26.3 |
| `sculk-connection-velocity` | `VelocityConnections`: gates on `LoginEvent`, steps on the first configuration, initial and kick routing with fallback chains, cookies, links, transfers, ping | connection, velocity | velocity-api (compileOnly) | no | done: real client on Velocity 4.3.1 |

## Content

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-items` | `ItemSpec` compiled to data components (native on every anchor; tooltip hiding and `unbreakable` through an adapter per ADR-0028); typed PDC codecs for every holder, including `@Serializable` values as bounded CBOR, item stacks and locations; custom-item provider SPI, plugin item sources with load readiness, blocks and furniture, and `ItemRef` for configuration (ADR-0040); `CustomItems(runtime)` per plugin; specs in configuration with lenient registry names (`ItemConfig`); map screens that draw a picture for everyone or per viewer (`MapScreens`, `FakeMapScreens`) | text, paper, registry, config | kotlinx-serialization-cbor | done |
| `sculk-registry` | Registry keys, tags, key and value sets, bootstrap mutation, aliases from generated mappings, datapack discovery | core | — | done: lookups, tags, entry sets from configuration, bootstrap compose and entry changes (freeze on 1.21.4, compose from 1.21.11, ADR-0028), datapack discovery, and aliases for renamed and removed keys, checked against the real registries of every supported version; typed content specs (enchantments, damage types, jukebox songs, instruments, trims, banner patterns, paintings, mob variants, world clocks and timelines on 26.3, and sound variants on 26.4) and tag registration at bootstrap (ADR-0057) |
| `sculk-recipes` | Recipe DSL for every vanilla type including brewing and transmute; data-driven `BrewingRecipe` on 26.3 and potion mixes before; exact ingredients a player could forge are refused | items, paper | — | done |
| `sculk-loot` | Loot rules on `LootGenerateEvent`: add or replace a container's loot by table, luck and looter, on copies; `FakeLoot` in its `testing` package (ADR-0057) | items, paper | — | done: experimental |
| `sculk-advancements` | Custom advancements registered as a bootstrap datapack (impossible criterion, icon from an `ItemSpec`, frame, toast, announce), grant and revoke; `FakeAdvancements` in its `testing` package (ADR-0057) | items, paper | — | done: experimental |

## Interface

| Module | Capability | Depends on | Status |
| --- | --- | --- | --- |
| `sculk-inventory` | State-driven menus with diff rendering, anvil prompts and trade menus, full interaction policy, pagination, entity-owned sessions | items, text, placeholders, paper | done: state-driven chest, hopper and dispenser menus with diff rendering, the locked interaction policy, pagination, tab menus and scroll menus over live lists, player-owned sessions, anvil text prompts, sign prompts (not on 1.21.4) and trade menus, input slots, back and forward navigation, confirm, pick-one and amount presets, menus described by a `MenuConfig` from configuration with actions bound in code, ticking, animated menus that redraw when a placeholder they show changes, and vanilla workstations opened without their block, tested with a real client. A crafter view was dropped: its only difference from a 3×3 menu is slot toggles, which no menu needs |
| `sculk-dialogs` | `DialogSpec`, typed responses, registered and dynamic dialogs, explicit fallback | text, registry, items, paper | done: dynamic dialogs with text, toggle, number and choice inputs, checked typed answers on the player's thread, the explicit fallback, and dialogs registered at bootstrap and offered on the pause screen or quick actions key; dialog lists, server links, item bodies, base fields, link, copy and command buttons and a per-player back-stack; tested with a real client |
| `sculk-presentation` | Render graph with update policies; sidebar, below-name, tab list, header and footer, action bar, boss bars, titles, nametags; conditions; animated text; rules choosing a layout by world, permission or condition, and per-player toggles kept in player data; scoreboard leases; the `HudBoards` seam for other scoreboard drawings. No packet dependency: on Folia, sidebar, below-name and nametag teams report `Unavailable` without `sculk-presentation-packets` (ADR-0023) | text, placeholders, items, paper | done: action bar, boss bars, tab header and footer, sidebar, nametags, below-name lines and titles, with recorded placeholder dependencies, diffed output and scoreboard leases, tested with a real client (ADR-0030); tab list entries (name, order, per-viewer listing), books and the `Toasts` interface, with fakes; per-viewer text is `sculk-presentation-packets` |
| `sculk-presentation-packets` | Opt-in packet-backed sidebar, below-name and nametag teams for Folia, through whichever packet backend is installed | presentation, packets-api | done: `PacketBoards` behind `Huds` draws all three per viewer with names unique to each instance, yields like the native surfaces and cleans up on quit and scope end; `UnsupportedCapability` without a backend; tested with two real clients over PacketEvents on Paper 1.21.4, 26.3 and Folia 26.3 and over ProtocolLib on 1.21.4 and 26.3; nametag and below-name text per viewer through relational placeholders; a server-free constructor for tests over `FakePackets` (ADR-0039 amendment); `PacketToasts` and per-viewer tab list names (ADR-0056) |
| `sculk-chat` | Chat over Paper's `AsyncChatEvent` and `ChatRenderer` with signatures kept: per-viewer formats, channels with read and speak permissions, recipient filters and focus, mentions, an ordered filter pipeline with anti-spam and link filters, mute and flag hooks, signed-message deletion, a cross-server relay hook, questions answered in chat (`ChatInputs`); `FakeChat` in its `testing` package (ADR-0054) | text, paper | done: proved with two real clients on Paper 1.21.4, 26.3 and Folia 26.3 |
| `sculk-prompts` | Surface-adaptive questions: `Prompts.text`, `confirm` and `choose` on the first surface the server has (Bedrock form with `sculk-prompts-floodgate`, dialog, anvil, sign, menu, chat), one `Answer` and one validation rule for all; `FakePrompts` in its `testing` package | dialogs, inventory, chat, paper | done: experimental; checked with a real client through dialogs on the newer anchors and the anvil, menu and chat fallbacks on 1.21.4 |
| `sculk-config-admin` | Opt-in operator editor generated from a config schema, dialog first with explicit fallback | config, dialogs, inventory, permissions, paper | done: a dialog editor built from `ConfigFile.fields`, a menu fallback, validated saves through `ConfigFile.update`, tested with a real client |

## Visuals and assets

| Module | Capability | Depends on | Status |
| --- | --- | --- | --- |
| `sculk-npcs` | Player-shaped NPCs on Paper's Mannequin entity (1.21.9+): skins by UUID or textures, names, poses, equipment, click handlers on the player's thread, click action lists (messages, commands, sounds, delays, transfers, permission and item requirements) built in code or parsed from configuration, look-at on the NPC's own region, removal with a ResourceScope; UnsupportedCapability on 1.21.4 without drawings; the `NpcDrawings` seam and per-viewer names (`nameFor`) (ADR-0033, ADR-0047) | items, paper | done: mannequin NPCs tested with a real client on every anchor from 1.21.11, Folia and Canvas |
| `sculk-npcs-packets` | Opt-in `PacketNpcs` for `Npcs`: player NPCs drawn with packets where mannequins are missing (or everywhere, by choice) and per-viewer names on mannequins, through whichever packet backend is installed (ADR-0047) | npcs, packets-api | done: tested with two real clients over PacketEvents on Paper 1.21.4, 26.3, Folia 26.3 and Canvas 26.3 and over ProtocolLib on 1.21.4; `UnsupportedCapability` without a backend |
| `sculk-scenes` | Scenes over display entities: text, item and block nodes and interaction click boxes as immutable specs, diffed updates with client interpolation, animation by `sculk-effects` tracks with one write per linear segment, clicks delivered on the player's thread, fixed or following anchors, everyone or chosen viewers, per-viewer text as one entity per chosen viewer or, with a `ViewerTexts`, one shared entity for everyone (ADR-0032, ADR-0046) | items, placeholders, effects, paper | done |
| `sculk-effects` | Animation engine (keyframes, easing, tracks), particle shapes and emitters under a per-player visual budget, Adventure sound cues, post effects (26.3) and entity waypoints (1.21.11+) behind adapters; positional waypoints are `sculk-effects-packets`; sounds and particles parsed from configuration text (ADR-0035) | paper, registry | done |
| `sculk-scenes-packets` | Opt-in per-viewer scene text for everyone: one shared display whose text each client receives rendered for it, through whichever packet backend is installed; `UnsupportedCapability` without one; a server-free constructor for tests over `FakePackets` (ADR-0046) | scenes, packets-api | done: tested with two real clients over PacketEvents on Paper 1.21.4, 26.3, Folia and Canvas 26.3 and over ProtocolLib on 1.21.4 and 26.3 |
| `sculk-effects-packets` | Opt-in waypoints at a place on chosen players' locator bars, sent per viewer within range and world, through whichever packet backend can send them (1.21.6+; ProtocolLib only from its 26.x development build) (ADR-0046) | effects, packets-api | done: tested with a real client over PacketEvents on Paper 26.3, Folia and Canvas 26.3 and over ProtocolLib's development build on 26.3; `UnsupportedCapability` on 1.21.4 |
| `sculk-resourcepack-model` | The pack model, platform-neutral so the Gradle plugin and a server share it: typed item model definitions, model files, textures, atlases, fonts, glyphs and the shift font, equipment models, sounds and language files written through a JSON serializer at checked resource-id paths; `PackBuilder` with size caps, `PackMerger` with conflict reports, `PackRules` (PR001 to PR014, 1.21.4 to 26.4) and the generated `PackFormatTable`; compiled at Kotlin language level 2.3, the newest Gradle 9.7 reads (ADR-0059) | core | done: golden-JSON tests for every generator and rule; a built pack served, downloaded with a matching SHA-1 and reported loaded by the test client on Paper 1.21.4 and 26.3 (`integration-tests/resourcepacks`; the client does not render assets) |
| `sculk-resourcepack` | Pack descriptors and stack management, hosting SPI, configuration-phase sending, glyph metrics feed, the pack model bridge (built and merged packs to `PackFiles`, `PackFiles.check`, bundled glyphs to `Glyphs`) | text, paper, resourcepack-model | done: per-player stacks with an explicit state machine and a suspend `await`, Allow, Hold and Kick policies, join packs in the configuration phase where the API has it (probed) and on join with a hold on 1.21.4, `pack.mcmeta` ranges from the server's `version.json`, reproducible zips, `PackHost` with an external host, bitmap and space fonts scanned into `GlyphWidths`, fakes in its `testing` package; tested with a real client on Paper 1.21.4 and 26.3 (ADR-0043) |
| `sculk-resourcepack-ktor` | Embedded pack host | resourcepack, web-ktor | done: `EmbeddedPackHost` at content-addressed paths with a SHA-1 `ETag`, 304, a rate limit and a public URL for reverse proxies, 404 for anything else; tested over a real socket and on Paper 1.21.4 and 26.3 |
| `sculk-resourcepack-velocity` | Proxy-level packs with ids distinct from the backends' | resourcepack, velocity | done: `VelocityPacks` run on Velocity 4.3.1 with a real client and two Paper 26.3 backends: a required proxy pack offered on first connect walks offered, accepted, downloaded, loaded; a backend pack loads beside it with no id clash and a backend's id is refused; the proxy pack stays applied across a server switch and a repeat offer sends nothing; removal pops a loaded pack, and an unanswered one once the client answers; a declined required pack kicks (Velocity's rule), a declined optional one does not; a pending pack ends `DISCONNECTED` when the player leaves |

## World

| Module | Capability | Depends on | Status |
| --- | --- | --- | --- |
| `sculk-world` | Game rules by registry key on every version (1.21.4 names translated), rule change events, world clocks and timelines on 26.3 (ADR-0034); region-partitioned block batches bounded per tick, reference-counted chunk tickets owned by a scope, worlds by key with the pre-26 names and both storage layouts, world and per-player borders, world weather, explosions on their region, and a player's own weather and view and simulation distance owned by a scope, block and entity ray tracing on the owning region, world creation and unloading with Folia's refusal and Canvas's async unload typed (ADR-0045); block states parsed from configuration text with crop, waterlog and facing helpers | coroutines, paper, registry | done |
| `sculk-entity` | Spawn specs applied before the entity enters the world, lifecycle handles that follow an entity across chunk reloads and end with its scope, teleports that continue on the entity's owner at the destination, `walkTo` and Paper Goal API wrappers, attributes by registry key, equipment (ADR-0038) | items, paper | done |

## Data and network

| Module | Capability | Depends on | External | Neutral | Status |
| --- | --- | --- | --- | --- | --- |
| `sculk-data` | Suspend repositories, query DSL, transactions, migrations with history and checksums, dialects | core, coroutines | kotlinx-serialization-core, HikariCP | yes | done for 6.0 (ADR-0036): pool and bounded dispatcher, repositories from descriptors, generated keys, the query DSL compiled to prepared statements, transactions, additive migration, versioned scripts with history, checksums and an engine lock, and `FakeDatabase` modelling all of it but script SQL |
| `sculk-data-sqlite` / `-mysql` / `-mariadb` / `-postgres` | Driver binding and dialect | data | driver (compileOnly) | yes | done for 6.0: dialects for repositories, generated keys, queries, limits, text order, transactions and both migrations, run against real SQLite, MySQL 8.4, MariaDB 11.8 and PostgreSQL 18 and compared with the fake by `verifyDatabases` |
| `sculk-cache` | Cache contract, TTL, negative caching, stampede protection, invalidation | core, coroutines | — | yes | done: `Cache.open` in memory, loads shared per key and owned by the cache's scope, expiry after write and access on a `SculkClock`, remembered absences, invalidation that keeps a running load's result out (ADR-0037) |
| `sculk-cache-caffeine` | Local backend | cache | Caffeine | yes | done: `Cache.openCaffeine`, passing the same contract tests as `Cache.open` |
| `sculk-valkey` | One Valkey client a plugin configures once: `ValkeySettings` (password as a `Secret`, TLS, database, timeouts, queue limit) and `ValkeyConnection.open`, shared by the cache and network modules; no Lettuce type in its API but the internal `client` | coroutines | Lettuce (compileOnly) | yes | done: tested against a refused port; the Valkey suite exercises it |
| `sculk-cache-valkey` | Shared backend with pub/sub invalidation | cache, valkey | Lettuce (compileOnly) | yes | done: `ValkeyCaches.open` and `cache(name, ...)`, a copy per server replicated through Valkey with pub/sub invalidation and a bootstrap for late servers; passes the shared contract tests against a real Valkey (ADR-0041) |
| `sculk-network` | Typed messages, RPC, frame security, transport SPI, and the plugin-messaging transport over the platform-api messaging contract. Plugin messaging needs a connected player on the target server: with none, the transport reports no carrier as a capability and a send fails with `NoCarrier` rather than queueing silently | core, coroutines, platform-api | kotlinx-serialization-cbor | yes | done: `Network.open` with typed `MessageType` and `RequestType`, HMAC-signed versioned frames with size, age and replay checks, `PluginMessagingTransport` over `PaperRuntime.messaging` and `VelocityRuntime.messaging` with a proxy relay, `FakeNetwork` and `FakePluginNetwork` in the test kit, proved between real Paper and Velocity (ADR-0041) |
| `sculk-network-valkey` | Valkey pub/sub transport, which reaches servers with no players online | network, valkey | Lettuce (compileOnly) | yes | done: `ValkeyTransport`, tested against a real Valkey |

## Packets

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-packets-api` | Send, observe and guard a typed model of block, entity, command and interaction packets, and send scoreboard objective, score and team packets, player-list entries, equipment, head rotations and tracked waypoints; `canSend` says which types the server and backend can send; client blocks and virtual entities per viewer, owned by scopes; the backend found by name, `UnsupportedCapability` without one; `FakePackets` in testkit (ADR-0039). Neutral: no platform types | platform-api | — | done |
| `sculk-packets-paper` | The Paper side both backends share: players, worlds, entity ids, real blocks, chunk sends. Not API | packets-api, paper | — | done |
| `sculk-packets-packetevents` | Primary backend; decodes every modelled packet | packets-api, paper | PacketEvents 2.14.0 (compileOnly, GPL-3.0) | done |
| `sculk-packets-protocollib` | Best-effort backend; decodes all but teleports, so virtual entities move by spawning again | packets-api, paper | ProtocolLib 5.4.0 (compileOnly, GPL-2.0-or-later, read from source headers) | done |

## Integrations

Each is a thin adapter with handles resolved once at startup. All upstream dependencies are
`compileOnly`. An adapter activates only when its plugin's classes are present and the plugin is
enabled; otherwise its entry point returns `SculkFailure.MissingIntegration`. Consumers shade these
modules, because the Paper library loader cannot see other plugins' classes (ADR-0040). Each ships
its fake in its own `testing` package, so `sculk-testkit` stays free of plugin APIs.

| Module | Upstream | Neutral | Status |
| --- | --- | --- | --- |
| `sculk-luckperms` | LuckPerms: live contexts, query options per context, offline users loaded without blocking a tick, node values, meta, prefix, suffix and groups, each user a `sculk-permissions` subject | yes | done |
| `sculk-vault` | Economy through VaultUnlocked (UUID-based, `BigDecimal`, multi-currency, async where the provider offers it) as the primary target, with the legacy Vault `Economy` service as fallback; blocking providers run on the global context, so it is Folia-safe | no (Paper) | done |
| `sculk-placeholderapi` | PlaceholderAPI both ways: Sculk placeholders as an expansion, and `%placeholders%` as inserted (never parsed) `<papi>` and `<papi_rel>` tags | no (Paper) | done |
| `sculk-miniplaceholders` | MiniPlaceholders both ways, as tag resolvers | yes | done |
| `sculk-floodgate` | Bedrock detection and context (device, input mode, UI profile, linked account) for UX adaptation | yes | done |
| `sculk-prompts-floodgate` | `sculk-prompts` questions as Bedrock forms (Cumulus, through Floodgate) for Bedrock players: text, confirm and choose, found by `Prompts` when shaded | no (Paper) | done: experimental; forms built and answered in unit tests over Cumulus 1.1.2 and built against the installed Floodgate in `verifyIntegrations`; never shown to a real Bedrock client |
| `sculk-nexo` | Nexo 1.30.2 items, blocks and furniture as a `CustomItemSource` (`nexo:` ids), loaded on `NexoItemsLoadedEvent`; compiled only, the plugin is paid | no (Paper) | done |
| `sculk-oraxen` | Oraxen 1.221.0 items, blocks and furniture as a `CustomItemSource` (`oraxen:` ids), loaded on `OraxenItemsLoadedEvent`; compiled only, the plugin is paid | no (Paper) | done |
| `sculk-itemsadder` | ItemsAdder items, blocks and furniture as a `CustomItemSource` under ItemsAdder's own namespaces, loaded on `ItemsAdderLoadDataEvent`; against the MIT API stub on Central, compiled only, the plugin is paid | no (Paper) | done |
| `sculk-craftengine` | CraftEngine 26.11 items, blocks and furniture as a `CustomItemSource` under CraftEngine's own namespaces, loaded on `CraftEngineReloadEvent`; against `craft-engine-core` and `craft-engine-bukkit` (GPL-3.0, compileOnly) | no (Paper) | done |
| `sculk-spark` | TPS, tick durations and CPU usage through `spark-api` | yes | done |
| `sculk-worldedit` | WorldEdit 7.4.6 and FastAsyncWorldEdit 2.16.3 through the API both share: selections, schematic load and save, copy, paste with turns, fill; edits on `Async` under FastAsyncWorldEdit and on the owning region under WorldEdit, a Folia edit across regions refused | no (Paper) | done |
| `sculk-viaversion` | Client protocol version through `viaversion-api` | yes | done |

## Standalone

Never reach Bukkit, Paper or Velocity. A bot or web service uses them directly.

| Module | Capability | Depends on | External | Status |
| --- | --- | --- | --- | --- |
| `sculk-discord` | Backend-neutral Discord: message tree, Components V2, slash specs, typed interactions, collectors, webhooks | core, coroutines | kotlinx-serialization-json | done: sealed Components V2 and classic message tree, `componentsMessage { }` builder, limits validated to `SculkResult`, Markdown escaping, `IS_COMPONENTS_V2` JSON, webhooks over the JDK client with 429 and bucket handling, slash and context menu specs, typed interactions with modal radio and checkbox groups, button and modal collectors, `FakeDiscord` in the test kit (ADR-0044) |
| `sculk-discord-jda` | JDA backend | discord | JDA (compileOnly) | done: `JdaBackend` (light client, no intents by default, obfuscated channels reported hidden) and `JdaMapping`, checked against `DiscordJson` offline |
| `sculk-web` | Routes as data, lifecycle, auth helpers, health | core, coroutines | — | done: `WebServer.open` owned by a scope, typed path parameters, body, time and target limits, rate limits, bearer, shared-secret and HMAC webhook auth, `FileRoot` serving that cannot leave its root, SHA-1 entity tags with 304, a health endpoint, loopback by default, `FakeWebEngine` in the test kit (ADR-0042) |
| `sculk-web-ktor` | Ktor CIO backend | web | Ktor 3.6.2 (compileOnly) | done: `KtorWebEngine`, tested over a real loopback socket |

## Internals

Experimental in their entirety. Each exists only with an ADR and a benchmark that justify it
(ADR-0007); 6.0 may ship with none, and that is a decision, not a deferral.

| Module | Status |
| --- | --- |
| `sculk-internals-api`, `sculk-internals-paper`, `sculk-internals-canvas` | planned, only where a benchmark justifies them |

## Build tooling

| Module | Capability | Status |
| --- | --- | --- |
| `sculk-bom` | Version alignment, generated from the module list | done: an `api` constraint for every project that applies `sculk.publish` and for `sculk-paper-all`, imported by Maven and Gradle consumers in `verifyConsumers` (ADR-0048) |
| `sculk-catalog` | Published Gradle version catalog | done: version `sculk`, `bom`, `paperAll` and a camel-case alias per module (`commandsPaper`), from the same list (ADR-0048); `[plugins] sculk` for the Gradle plugin (ADR-0049) |
| `sculk-paper-all` | POM-only aggregate depending on every Paper-side module, for authors who want everything; contains no code | done: every module that runs on a plain Paper or Folia server with nothing else installed, chosen from each module's `compileOnly` dependencies; no Velocity, Canvas, test kit, integration, packet backend or driver binding (ADR-0048) |
| `sculk-tooling-core` | What every build tool shares, with no Gradle or Maven API: plugin model and metadata writers, the Paper loader source, the provided-API list, the Sculk module table, the build-time Doctor checks on the finding model in `sculk-core`, the pack builder and typed assets, the Paper API index and compatibility analysis, the Sculk 5 migration table, the translation-bundle lint, the project generator's templates and renderer, and the Modrinth and Hangar upload requests (ADR-0060) | done: metadata, loader, module classification, the plugin layout both build plugins share, eight build-time checks with per-tool fixes (ADR-0049, ADR-0050, ADR-0051), pack validation and reproducible zips, the embedded Paper API index (ASM), Migrate rewrites; published, not in the BOM and not in the API reference: everything public is `@SculkInternal` but the enums the build plugins' DSL takes (`PluginFlavour`, `Packaging`, `LoadOrder`, `PackEmbedding`, `ReleaseChannel`), documented in the Gradle plugin and publishing guides |
| `sculk-gradle-plugin` | `studio.sculk`: `sculk { }` DSL, metadata generation, library loading or shading, run tasks, Doctor, resource-pack build and typed assets, the compatibility report, Migrate | done: DSL, metadata for all three flavours, `sculkLibrary` and the generated Paper loader, Shadow relocation, `runServer`/`runFolia`/`runVelocity` with `-Dsculk.development=true` and opt-in JetBrains Runtime hot swap (`sculk { dev { hotswap } }`, no reload command), `sculkDoctor` (SD001 to SD008), `sculkResourcePack` and `generateSculkAssets`, `sculkCompatibility`, `sculkTranslations` (bundle lint in `check`), bStats shaded and relocated with a generated `SculkMetrics` (ADR-0061), `sculkMigrate`, `publishModrinth`/`publishHangar`/`sculkPublish`, and the `studio.sculk.init` settings plugin with `sculkInit` (ADR-0060); TestKit-proved on Gradle 9.7.0 and 9.9.1 with the configuration cache and Isolated Projects (ADR-0049, ADR-0051); not in the BOM |
| `sculk-codegen-annotations`, `sculk-codegen-ksp` | Optional annotation frontends for commands and listeners | planned |
| `sculk-maven-plugin` | Java Mojos over `sculk-tooling-core`: `sculk:metadata`, `sculk:doctor`, `sculk:relocations` (the `maven-shade-plugin` configuration to paste) | done: metadata for all three flavours, the generated Paper loader, scope-based library loading, the Doctor; descriptor from `tooling/maven-descriptor`; proved by real builds on Maven 3.9.16, 3.10.2 and 4.0.0-rc-7 (ADR-0050); not in the BOM; the generator has no Maven project template yet (`REBUILD.md`, M6) |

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
