# Migrating from Sculk 5 to Sculk 6

Sculk 6 is a rewrite. There is no compatibility facade (ADR-0017). This guide maps every public
5.2.0 symbol to its 6 replacement and records behaviour that changed on purpose. The `sculkMigrate`
Gradle task does the mechanical part and lists the rest (see [Migrate](#migrate)).

Status: incomplete. The module map, the core and platform symbols, the behaviour changes and `sculkMigrate`
are written; the symbol tables for the other modules are a 6.0 release blocker (`REBUILD.md`). The 5.2.0
surface is inventoried in `docs/research/a-sculk5-audit.md` §2.

## Modules

| Sculk 5 | Sculk 6 | Notes |
| --- | --- | --- |
| `sculk-common` | `sculk-core`, `sculk-coroutines` | Result, handles, version, tasks and clocks move to core; scheduler and coroutine scope are replaced by execution contexts and dispatchers. |
| `sculk-platform` | `sculk-paper` (+ `sculk-canvas`) | `SculkPlugin` becomes `SculkPaperPlugin`; `Sculk.attach(plugin)` is the primary entry point. |
| `sculk-text` | `sculk-text`, `sculk-placeholders` | Placeholders become a reactive, typed layer. |
| `sculk-config` | `sculk-config` | Same philosophy; comments and unknown keys survive a save, versioned migrations keep a backup, reload is transactional, and `${NAME}` environment placeholders resolve (ADR-0021). |
| `sculk-series` | `sculk-registry` | Registry keys, tags and sets replace string lookups; aliases only where upstream renamed. |
| `sculk-items` | `sculk-items` | `ItemBuilder` becomes an immutable `ItemSpec`; typed PDC absorbed here. |
| `sculk-integrations` | `sculk-permissions`, `sculk-luckperms`, `sculk-vault`, `sculk-placeholderapi`, `sculk-miniplaceholders`, `sculk-nexo`, `sculk-oraxen`, `sculk-itemsadder` | One artifact per integration; typed, cached adapters. |
| `sculk-commands` | `sculk-commands`, `sculk-commands-paper`, `sculk-commands-velocity` | Same `CommandSpec` idea; the neutral module has no Brigadier dependency, and each platform module compiles specs through that platform's own Brigadier API with native argument types (ADR-0022). The KSP annotation frontend is planned after 6.0. |
| `sculk-gui` | `sculk-inventory` | State-driven, diff-rendered menus; typed native views. |
| `sculk-hud` | `sculk-presentation` | Render graph with update policies; tab list, nametags and below-name join sidebar and boss bars. |
| `sculk-visual` | `sculk-scenes`, `sculk-effects` | Scene graph over display entities; animation engine; particle shapes. Holograms and nametags become scene nodes and presentation surfaces. |
| `sculk-data` | `sculk-data`, `sculk-data-*`, `sculk-cache`, `sculk-cache-*` | Drivers and caches split from the core; Caffeine and Valkey become backends. |
| `sculk-packets-*` | `sculk-packets-*` | Same names; `PacketGuard` applies to every backend. |
| `sculk-discord`, `sculk-discord-jda` | same | Ported under the 6 lifecycle, error model and testkit. |
| `sculk-web`, `sculk-web-ktor` | same | Documented for the first time. |
| `sculk-bom` | `sculk-bom`, `sculk-catalog` | Version catalog added. |

## Symbols

Filled per module. Format: 5 symbol → 6 symbol, with a before/after snippet where the shape changed.

### Core

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkResult.Failure(message, cause)` | `SculkResult.Failure` becomes a sealed hierarchy (`UnsupportedCapability`, `InvalidConfig`, `NetworkTimeout`, `DatabaseFailure`, `MissingIntegration`, `InvalidResource`, …); `message` remains a sentence. |
| `SculkHandle` | `SculkHandle`, owned by a `ResourceScope`. |
| `SculkScheduler.runSync(entity, task)` and friends | `withEntity(entity) { }`, `withRegion(location) { }`, `withGlobal { }`, `withAsync { }` on the runtime; tick scheduling through `sculk.tasks`. |
| `SculkCoroutineScope.launchMain / launchAsync` | `sculk.scope.launch(sculk.dispatchers.global)` and `.async`; the default dispatcher is no longer async. |
| `SculkTasks.repeating / delayed / cron / debounce / throttle` | Same names on `sculk.tasks`, with entity and region overloads. |
| `MinecraftVersion` | `MinecraftVersion` in `sculk-core`, now aware of the `26.x` format. |

### Platform

| Sculk 5 | Sculk 6 |
| --- | --- |
| `class MyPlugin : SculkPlugin() { override fun setup() }` | `class MyPlugin : SculkPaperPlugin() { override suspend fun start() }` or `Sculk.attach(this)` from any `JavaPlugin`. |
| `+commandSpec` (`unaryPlus`) | `commands { register(spec) }` or `command("name") { }` inside `start()`. |
| `keep(handle)` | Resources are scoped automatically; `scope.own(handle)` for externally created ones. |
| `sculk.events.listen<T> { }` | `events.listen<T> { }` (immediate) and `events.observe<T> { }` (suspending). |

Not written yet: text, config, registry, items, commands, inventory, presentation, scenes, data,
packets, discord and web.

## Behaviour changes

| Area | Sculk 5 | Sculk 6 |
| --- | --- | --- |
| Command execution thread | Executors ran on the async dispatcher by default, without saying so. | Executors run in the context the spec declares; the default is the sender's ownership context. Async work is explicit. |
| Sidebar scoreboard | Replaced the player's scoreboard and could not restore it. | Presentation surfaces lease scoreboard state and restore it on close. |
| Folia | Declared in docs, never booted; HUD, holograms and nametags ran player work from the global task. | Every surface runs on the owning entity or region; tested on real Folia builds. Sidebar, below-name and nametag teams need `sculk-presentation-packets` and a packet backend on Folia, otherwise they report `Unavailable` (ADR-0023). |
| Packet guard | ProtocolLib handlers were unguarded. | Every backend runs handlers through the guard. |
| Integrations | Reflection resolved per call for Vault and LuckPerms. | Handles resolved once at startup. |
| Registry misses | Memoised forever. | Negative cache with expiry; providers can reload. |
| Directory watching | No debounce; one save reloaded several times. | Debounced, transactional reload. |
| Supported Minecraft | 1.21.x only. | 1.21.4 through 26.3, and 26.4 on Paper's alpha channel; see `COMPATIBILITY.md`. |
| Java | 21. | JVM 21 bytecode; Java 25 on 26.x servers. |
| Adventure | 4.x only. | 4.20 to 5.2 across the matrix. |

## Removed without replacement

| Symbol | Reason |
| --- | --- |
| `SculkBlocksKt` sculk-sensor helpers | Unused brand pun. |
| `PacketDebugService` | Undocumented and unused; PacketEvents' own tooling covers it. |
| `LegacyCodes` on the public surface | Legacy colour codes are not part of the 6 API; a one-shot migration utility converts stored templates. |

## Migrate

Apply `id("studio.sculk")` to the 5.x project and run `./gradlew sculkMigrate`: a dry run that prints, and
writes to `build/reports/sculk/migrate.txt`, what it would change and what needs a person.
`./gradlew sculkMigrate --apply` writes the changes; a second run changes nothing. It works on the project it is
applied to, so run it in each subproject of a multi-project build. The table it uses is
`MigrationTable` in `sculk-tooling-core` (ADR-0051).

| Rewritten | Example |
| --- | --- |
| JitPack coordinates in `build.gradle(.kts)`, `settings.gradle(.kts)` and `gradle/libs.versions.toml` | `com.github.SculkStudios.sculk-library:sculk-platform:5.2.0` → `studio.sculk:sculk-paper:<6 version>` |
| Catalog versions named `sculk*` with a 5.x value | `sculk = "5.2.0"` → `sculk = "<6 version>"` |
| Imports of classes that moved package or were renamed | `studio.sculk.discord.webhook.DiscordWebhook` → `studio.sculk.discord.DiscordWebhook`; `studio.sculk.platform.SculkPlugin` → `studio.sculk.paper.SculkPaperPlugin`, and its uses in that file |
| Wildcard imports of folded packages | `studio.sculk.discord.message.*` → `studio.sculk.discord.*`, merged with any duplicate |

Reported with file and line, never rewritten: imports from a 5 package that has no 6 package (`gui`, `hud`,
`visual`, `series`, `scheduler`, `coroutine`, the rest of `platform`, `items` and `integrations`); the split
`sculk-integrations` artifact; `override fun setup()`, `SculkResult.failure(...)`, unary-plus registration,
`keep(...)`, the scheduler and coroutine scope, `sculk.events.listen`, `ItemBuilder`, `SculkMessages`,
`SculkTheme`, `MinecraftFont`, `LegacyCodes`; a JitPack repository. Behaviour changes (below) are never
detected; read them.

## Procedure

1. Run `./gradlew sculkMigrate` on the 5.x project for the report, then `sculkMigrate --apply`.
2. Replace module coordinates per the table above and import the 6 BOM.
3. Fix imports module by module, following the symbol tables.
4. Review every command executor and scheduled task for the execution context it needs.
5. Run against Paper 1.21.11 and 26.3 before release.
