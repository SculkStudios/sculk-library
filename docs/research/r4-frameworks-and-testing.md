# R4: Plugin frameworks, testing and developer-experience gaps

Read-only research, 2026-12-08, against `dev` at `08e5ed98`. Question: where is Sculk behind the wider
plugin-framework ecosystem, and where is it ahead?

Method and limits. Sculk side: read from source with file:line. Competitor versions and activity: GitHub API and
Maven Central metadata fetched today. Competitor behaviour: the maintainers' READMEs and long-standing public APIs
as I know them; I did not re-read every wiki, so claims about complaints are community consensus, not a measured
survey. Items marked (unverified) should be checked before they drive a decision. Where a Sculk ADR already
decided something, it is cited and the gap is framed as a revisit, not a mistake.

## 1. The field, current state

| Project | Current | Activity | What devs love | What devs complain about |
| --- | --- | --- | --- | --- |
| lucko/helper | no releases; MIT | last push 2024-06 (effectively dormant) | `Events.subscribe(E).filter().expireAfter().handler()`, `Schedulers`, `Terminable`/`CompositeTerminable` binding, `Metadata`, `Cooldown`, `Promise`, `Services`, menu DSL | Abandoned, Java-only, no Folia, no coroutines, needs a shaded runtime plugin, API frozen on old Bukkit |
| MCCoroutine | 2.23.0 (2026-09-20) | active | `suspend` on `@EventHandler`, `SuspendingCommandExecutor`, `plugin.launch {}`; covers Paper, Folia, Velocity, Fabric, Minestom, Sponge | Thin: no ownership model, no lifecycle beyond the plugin scope, no tests story, reflection-based listener wrapping |
| KSpigot (jakobkmar) | 1.21.10 (2025-12) | slow | `listen<E> {}`, `broadcast`, `command("x") {}`, `taskRunLater`, item and GUI DSL | Spigot-era, no Folia, no resource ownership, stale |
| Okaeri configs, platform, i18n | configs MIT, pushed 2026-04; platform 2026-05 | moderate | Config-as-class, many formats (YAML, JSON, HOCON, TOML), `@Comment`, reloadable `OkaeriConfig`, i18n message objects with pluralisation | Reflection and a custom DI runtime, large dependency surface, docs thin outside the Polish community |
| BoostedYAML | 1.3.8 (2026-10-26) | active | Comment-preserving YAML, version-id auto updater with declarative relocations, dynamic `get("a.b")`, defaults merged from a bundled resource | Stringly typed access, no schema, no validation |
| Configurate | 4.2.0 (2025-02) | maintained | Typed `ObjectMapper`, many loaders, `ConfigurationTransformation` for migration, used by Sponge and Velocity | Verbose, no comment fidelity in YAML round trips, Java-style API |
| MockBukkit | v4.134.0, pushed today | very active | Fake server, world, player, inventory, events and scheduler; `server.addPlayer()`, `PlayerMock.assertSaid`, `performTicks`; JUnit 5 | Lags Paper by weeks (Sculk's `COMPATIBILITY.md:303` notes no 26.3 artifact), no Folia region model, many unimplemented methods throw |
| bStats | bstats-bukkit 3.2.1 | active | Zero effort, the de-facto standard, custom charts, free dashboards | Shade and relocate per plugin, no build helper |
| FoliaLib / UniversalScheduler | FoliaLib 0.5.1 (2025-06), UniversalScheduler 0.1.7 (2025-06) | slow | One scheduler API over Bukkit, Folia and Canvas | Shaded, leaks Bukkit types, no ownership checks, no cancellation scoping |
| MorePersistentDataTypes | last push 2024-06 | dormant | `DataType.UUID`, `ITEM_STACK`, `asList`, `Location`, `Map`, arrays | Maintenance mode, relocation required |
| Libby | pushed 2026-06 | moderate | Runtime Maven download for Bukkit, Bungee, Velocity, Sponge, with relocation | First-start network cost; duplicated on Paper by `PluginLoader` and `MavenLibraryResolver` |
| Minestom | rolling `2026.12.07b-26.3` | very active | `EventNode` trees with filters, typed `Tag<T>`, `Scheduler` and `TaskSchedule`, tests need no server | Not Bukkit, so no plugin ecosystem; an ergonomics reference only |
| Paper plugin API | bootstrap, `PluginLoader`, lifecycle events, Brigadier, data components | very active | Bootstrap-time registry, command and datapack hooks; `MavenLibraryResolver` | `paper-plugin.yml` still experimental, `/reload` unsupported, a bootstrap exception stops the server |
| LuckPerms API | pushed 2026-11 | active | `LuckPermsProvider.get()`, `EventBus.subscribe(plugin, E, handler)` returning a subscription bound to the plugin, `CompletableFuture` everywhere, immutable nodes | Large surface; must not block the main thread |
| Vault, VaultUnlocked, EssentialsX | Vault 1.7.3 (2020, frozen); EssentialsX 2.22.0 (2026-05) | Vault dormant, successors alive | Everyone integrates `Economy` through the Bukkit `ServicesManager`; EssentialsX is the reference implementation | Vault is name-based, `double`, synchronous; EssentialsX economy has no public async API |

## 2. Parity matrix

Importance: 5 blocks serious adoption or correctness, 1 is polish. "Sculk" cites where it exists.

| # | Feature | Best competitor | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- | --- |
| 1 | Resource ownership and lifecycle | helper `Terminable` (Sculk is stronger) | `ResourceScope` own, onClose, onClosing, child, reverse close, closed-scope rejection: `sculk-core/src/main/kotlin/studio/sculk/ResourceScope.kt:13-99`; phases in `Lifecycle.kt` | 5 | have |
| 2 | Leak detection in tests (nothing outlives a scope) | none strong | Planned only: `THREADING.md:175` ("scope close audit") | 4 | `FakeRuntime.assertClean()` listing live tasks, handlers and child scopes after close |
| 3 | Event subscribe with filters | helper `.filter()`, Minestom filtered nodes | `listen` has priority and `includeCancelled` only: `sculk-events/.../SculkEvents.kt:25-30` | 4 | `events.listen<PlayerMoveEvent>(filter = { it.hasChangedBlock() }) { }` |
| 4 | Expiring handlers (after N calls, duration, predicate) | helper `expireAfter`, `expireIf` | Missing; only the scope ends a handler | 4 | `listen<E>(expireAfterCalls = 1)`, `expireAfter(30.seconds)`, `until { }`; returns the same `SculkHandle` |
| 5 | Suspend until the next event (await a chat reply, click, join) | MCCoroutine users, helper `Promise` | `observe` and `await` are persistent handlers, not one-shots: `SculkEvents.kt:37`, `:47`. `AwaitableEvents` is implemented only by the local bus and Velocity (`sculk-velocity/.../VelocityEvents.kt`), not Paper | 5 | `val reply = events.next<AsyncChatEvent>(timeout = 30.seconds) { it.player == p }`, null on timeout, cancelled with the scope |
| 6 | Merge several event types into one handler | helper `Events.merge` | Missing | 2 | `listen(PlayerQuitEvent::class, PlayerKickEvent::class) { e: PlayerEvent -> }` |
| 7 | Per-player or per-entity scoped listeners | Minestom `player.eventNode()` | Entity-owned menus and sessions exist (`sculk-inventory`); no general per-player event node | 4 | `player.session.events.listen<E> { }`, ends with the player scope |
| 8 | Handler error isolation and reporting | comparable | `report()` logs event type and plugin, other handlers continue: `sculk-paper/.../PaperEvents.kt:70-79` | 3 | have; add dedup and rate limit (gap 6) |
| 9 | Slow-handler warnings | spark | Missing | 3 | `dev { slowHandlerThreshold = 5.ms }` warns with the registration site |
| 10 | Suspend handlers resuming in the right context | MCCoroutine | `observe` resumes in the event's owner context: `PaperEvents.kt:44-50` | 5 | have (stronger) |
| 11 | Scheduling across Bukkit, Folia and Canvas | FoliaLib, UniversalScheduler | `SculkExecutor` and `ExecutionContext` (Global, Region, Entity, Async, Proxy); tasks `repeating`, `delayed`, `cron`, `batches`, `Debouncer`, `Throttler`: `sculk-coroutines/.../task/Tasks.kt:30-221`; `THREADING.md` | 5 | have (stronger: ownership is checked) |
| 12 | Development thread-ownership checker | none in libraries | Planned for M7, not built: `THREADING.md:175` | 5 | `-Dsculk.development=true` reports wrong-thread world or entity access with the call site |
| 13 | Standalone cooldowns | helper `Cooldown`, `CooldownMap` | Only inside commands; `FakeCooldownStore` exists in the testkit (unverified whether a public standalone type exists) | 3 | `Cooldowns.of(player, "kit", 30.seconds).tryUse()`; persistent variant in `sculk-data` |
| 14 | Volatile per-entity metadata | helper `Metadata` with expiry | Missing | 3 | `entity.meta[Key<Int>("combo")]`, optional TTL, cleared with the entity scope |
| 15 | Persistent data wrappers | MorePersistentDataTypes | `PdcCodec` with list, map, enum, UUID: `sculk-items/.../pdc/PdcCodec.kt:18-83` | 4 | Add `PdcCodec.serializable<T>()` over kotlinx.serialization, plus `ItemStack`, `Location`, `Component`, nullable |
| 16 | Typed config, comments, reload | Okaeri, BoostedYAML, Configurate | Transactional reload, comment and unknown-key preservation, conflict detection, secrets, validation, watcher: `sculk-config/.../ConfigFile.kt:24-249` | 4 | have (stronger) |
| 17 | Config migration | BoostedYAML updater, Configurate transformations | `migration(from) { rename; remove; set }`: `ConfigOptions.kt:79-110`. No dry-run diff, no auto-add of new keys with comments from a bundled default, no move-into-section | 3 | `ConfigFile.plan()` returns a human diff of an upgrade; `copy` and `split` steps |
| 18 | Multi-format config (JSON, HOCON, TOML) | Okaeri, Configurate | YAML only (`YamlDecoder.kt`, `YamlEncoder.kt`) | 2 | Leave; owners expect YAML |
| 19 | i18n | Okaeri i18n | `Translations` bundles, fallback chain, plurals, Adventure `Translator`: `sculk-text/.../Translations.kt:44-109`; `Audience.send(template, values)`: `Messages.kt:25`. Missing: send by key in the client's locale, bundle linting | 4 | `audience.sendT("shop.bought", "item" to name)`; Gradle check that each locale has every key and placeholder |
| 20 | Metrics | bStats | None by design: ADR-0060 (`docs/adr/0060-project-generator-publishing-and-update-checks.md:50,64`); docs only: `docs/src/content/docs/guides/updates.mdx:90-109` | 3 | Gradle `sculk { metrics { bstats(12345) } }` that shades, relocates and generates the call |
| 21 | Runtime dependency loading | Libby, Paper `MavenLibraryResolver` | Gradle plugin generates a Paper `PluginLoader`: `sculk-gradle-plugin/.../GenerateSculkLoader.kt:16-40`; Velocity gets a provider plugin (`MODULES.md:36`). No Bukkit-flavour loader | 3 | Document "Paper plugin required for libraries" or add a relocating loader |
| 22 | Paper bootstrap and loader | Paper API | ADR-0008: `Bootstrap` phase, `BootstrapContext` makes bootstrap-only APIs a compile error | 4 | have |
| 23 | Server-free tests: ownership and scheduler | none | `FakeRuntime`, `FakeExecutor` (`tick`, `tickUntil`, `run`), ownership checked like the real platform, `RecordingLog`: `sculk-testkit/.../FakeRuntime.kt`, `FakeExecutor.kt:71-203` | 5 | have |
| 24 | Server-free tests: Bukkit objects (players, worlds, inventories, events) | MockBukkit | Only fakes of Sculk's own interfaces plus `FakePersistentDataContainer` in `sculk-testkit-paper`. `ARCHITECTURE.md:120` and ADR-0029 treat MockBukkit as unit-level and prefer a real server | 5 | `sculk-testkit-mockbukkit` adapter wiring `FakeRuntime` to a `ServerMock`, plus a Sculk-native `FakePlayer` as `Audience` |
| 25 | Server-free command tests | none | Command test runner that interprets `CommandSpec` (`MODULES.md:45`) | 5 | have (unique) |
| 26 | Fakes that refuse what they cannot model | none | Project rule in `CLAUDE.md`, applied across `sculk-testkit` | 4 | have (unique) |
| 27 | Hot reload of a plugin | PlugMan (unsafe) | Not covered; `ResourceScope` would make a correct reload possible; `/reload` is disabled by lifecycle events (ADR-0008) | 3 | Development-mode `/sculk reload <plugin>`: close scope, start again (classloader feasibility unverified) |
| 28 | Dev server loop | run-paper | Gradle plugin applies run-paper and run-velocity: `sculk-gradle-plugin/.../SculkPlugin.kt:48,366` | 4 | have; add continuous rebuild with config, translation and pack refresh |
| 29 | Debugging and diagnostics | spark, Paper `dumpplugins` | `Doctor` SD101-SD109, `/<name> doctor`, `doctor.json`: `sculk-doctor/.../Doctor.kt`; `DiagnosticReport`; `SculkRuntime.diagnostics()` | 4 | have; missing live inspection of tasks, handlers and scopes |
| 30 | Error reporting | Sentry plugins, custom webhooks | `FailureReporter` interface, scope default writes to the log: `sculk-core/.../FailureReporter.kt:14-24` | 4 | `Failures.sinks(DiscordWebhook, File)` with dedup, rate limit, secret redaction and Doctor facts |
| 31 | Publish your own plugin's API for others | Vault, LuckPerms (`ServicesManager`) | `ServiceRegistry` is plugin-private: `sculk-core/.../service/ServiceRegistry.kt:8-30`; no publish-to-`ServicesManager` helper with scope-owned unregistration | 4 | `runtime.publishApi<MyApi>(impl)` registers with Bukkit `ServicesManager` and unregisters on scope close |
| 32 | Consume other plugins' APIs | LuckPerms, Vault, PlaceholderAPI | Integration modules with a loader that reports incompatible upstreams (`MODULES.md:23,133-144`) | 5 | have (stronger: version-checked) |
| 33 | Menus | helper menu DSL | `sculk-inventory`: state-driven diff rendering, anvil, trade, pagination, entity-owned (`MODULES.md:72`) | 4 | have |
| 34 | Cross-server messaging | helper Messenger | `sculk-network`, plugin messaging contract, Valkey transport (`MODULES.md:111-112`) | 4 | have |

## 3. Top 15 gaps, ranked

Weighting: blocks adoption or hides bugs first, then daily friction, then polish. Each names the competitor to beat.

1. **Development thread-ownership checker (row 12).** Designed (`THREADING.md:175`), not built. This is Sculk's headline promise and no other library has it; until it ships the ownership story is documented, not demonstrable. Beat: nobody, the gap is internal.
2. **Bukkit-level test story (row 24).** MockBukkit is how most devs test. Sculk offers fakes of its own interfaces only, so an author with an `@EventHandler` on `PlayerJoinEvent` has no supported unit path. Ship an opt-in `sculk-testkit-mockbukkit` adapter and a small Sculk-native `FakePlayer` or `FakeAudience`. Beat: MockBukkit.
3. **`events.next<E>()` one-shot suspend (row 5).** The most requested coroutine idiom: wait for the player's next chat message. Today `observe` and `await` are persistent handlers and Paper does not implement `AwaitableEvents`. Beat: helper `Promise`, and MCCoroutine users hand-rolling `suspendCancellableCoroutine`.
4. **Expiring and filtered handlers (rows 3, 4).** helper's `filter` and `expireAfter` are why people still depend on an unmaintained library. Cheap and additive. Beat: helper.
5. **Live introspection and leak audit (rows 2, 9, 29).** `/sculk tasks`, `/sculk handlers`, `/sculk scopes` (what is alive, who owns it, where it was registered) plus a test-time `assertClean()`. `TaskTracker` already counts live tasks (`sculk-coroutines/.../TaskTracker.kt:25`). Beat: spark for plugin-internal state.
6. **Error reporting pipeline (row 30).** `FailureReporter` is the seam but there is no sink, dedup, rate limit or redaction. Owners want one report per distinct failure with Doctor facts and no secrets; the existing `Secret` type supports this. Beat: ad-hoc Sentry setups.
7. **Publish your own plugin API (row 31).** Sculk consumes other plugins' APIs well but cannot expose one. Authors of core plugins (economy, punishments, votes) need `ServicesManager` registration with correct unregistration on disable. Beat: Vault and LuckPerms ergonomics (a subscription bound to the plugin).
8. **Per-player scoped event nodes (row 7).** `player.session.events.listen {}` that dies with the player, borrowed from Minestom. Removes the commonest Bukkit leak, listeners and state keyed by UUID in maps. Beat: Minestom.
9. **bStats ergonomics (row 20).** ADR-0060 rejected a wrapper module for good reason (relocation is per plugin). The gap is the build step and boilerplate, which the Gradle plugin can own without putting bStats in Sculk's graph. Revisit as a Gradle feature, not a module. Beat: bStats' manual setup.
10. **Standalone cooldowns and volatile metadata (rows 13, 14).** helper's two most copied utilities; Sculk has cooldowns only inside commands. Beat: helper.
11. **PDC codec breadth (row 15).** Add `PdcCodec.serializable<T>()`, `ItemStack`, `Location`, nullable. Beat: MorePersistentDataTypes, dormant since 2024.
12. **Locale-aware sending and bundle linting (row 19).** Per-client-locale `send("key")` and a Gradle check for missing keys and placeholders per locale. Beat: Okaeri i18n.
13. **Config upgrade dry-run and new-key merge (row 17).** Show operators what an upgrade changes before it writes; add new keys with their comments from defaults. Sculk's migrations are stronger than BoostedYAML's but less visible. Beat: BoostedYAML.
14. **Dev hot loop (rows 27, 28).** `runServer` exists; add continuous rebuild with scope-based reload in development mode. Feasibility depends on classloader isolation (unverified). Beat: PlugMan, which is unsafe.
15. **Bukkit-flavour runtime libraries (row 21).** The generated loader is Paper-only. Either a fallback or an explicit message that libraries need a Paper plugin avoids silent surprises for authors on `plugin.yml`. Beat: Libby.

Below the cut: event merge (row 6), slow-handler warnings (row 9), more config formats (row 18, recommend not doing).

## 4. Innovative ideas

- **Fake region grid.** `FakeExecutor` already models thread ownership (`FakeExecutor.kt:71-87`). Add a fake world with regions so a test can say "player teleports between regions mid-task" (scenarios T1 and T3 in `THREADING.md`) with no server. No other framework can unit-test Folia hazards.
- **Record and replay.** A development-mode event recorder dumps a session to a file and `FakeRuntime.replay(file)` feeds it back in a test, turning a production bug report into a regression test.
- **Bytecode hazard scan with fixes.** The Gradle Doctor (`SculkDoctor.kt`) could scan author bytecode for hazards from `THREADING.md` (synchronous teleport, `Bukkit.getScheduler` under Folia) and name the matching Sculk call.
- **Failure budget per feature.** A scope-level circuit breaker: after N failures in a window a feature's handlers disable themselves and report once, instead of log spam. Fits `FailureReporter` and `ResourceScope`.
- **Typed tags (Minestom `Tag<T>`).** One declaration, PDC-backed for persistence or metadata-backed when volatile, chosen by a flag rather than by rewriting call sites.
- **Config as a flow.** `ConfigFile.flow()` as a `StateFlow<T>` so consumers rebind on change. Natural with coroutines and absent in Okaeri and BoostedYAML.
- **Support bundle.** `/sculk support` writes one redacted zip (doctor.json, versions, live scopes and tasks, last N failures, config with secrets removed) and optionally uploads it to a configured paste service.
- **Tested-on badges.** The compatibility scan and boot matrix already know which servers pass; publish a "tested on 1.21.4 / 26.3 / Folia / Canvas" badge for premium plugin listings.

## 5. What Sculk already does better

- **Ownership, not just scheduling.** FoliaLib and UniversalScheduler pick a scheduler; Sculk models who owns an entity or region and rejects or hops contexts (`ExecutionContext`, `FakeExecutor`, `THREADING.md`). Observers resume in the event's own context (`PaperEvents.kt:44-50`), which MCCoroutine does not.
- **Lifecycle that cannot leak silently.** `ResourceScope` rejects registrations on a closed scope and closes the resource (`ResourceScope.kt:22-32`), runs `onClosing` first so coroutines stop before resources close (`:46`), and nests. helper's `Terminable` has no closed-scope guarantee.
- **Test fakes that refuse.** Fakes throw on what they cannot model, the command test runner needs no server, and `FakeRuntime` can be Folia, Canvas or Velocity. MockBukkit has no Folia model.
- **Config safety.** Atomic save, conflict detection against operator edits, comment and unknown-key preservation, secrets never echoed, transactional reload (`ConfigFile.kt:24-80`). BoostedYAML preserves comments but is untyped; Okaeri is typed but reflective.
- **Results over exceptions** for I/O and user input (`SculkResult`), with an actionable fix in failures (for example `Doctor.writeJson`). Competitors throw or return null.
- **Version-aware integrations.** The integration loader reports an incompatible upstream instead of crashing (`MODULES.md:23`); LuckPerms, Vault and PlaceholderAPI wrappers are async and context-aware.
- **Runtime Doctor and Gradle Doctor.** Findings with ids (SD101-SD109), `doctor.json`, anchors tested per Minecraft version. No competing framework ships this.
- **Typed bootstrap.** Bootstrap-only APIs need a `BootstrapContext`, so misuse is a compile error (ADR-0008) where Paper's own API fails at runtime.
- **Build-time enforcement for authors.** ABI dumps, stability markers, generated loader and metadata, dev servers per platform, all from one Gradle plugin.

## 6. Suggested sequencing

1. Ship the thread checker and `assertClean()` together (gaps 1 and 5); both are M7 work sharing the scope-close audit.
2. Event ergonomics bundle (gaps 3, 4, 8) as additive `@SculkExperimental` API in `sculk-events` and `PaperEvents`; implement `AwaitableEvents` on Paper only where the platform really waits (async pre-login).
3. MockBukkit adapter and `FakePlayer` (gap 2) after the event API settles, so the fakes mirror it.
4. Error pipeline, API publishing and the metrics Gradle feature (gaps 6, 7, 9) as a production-readiness group.
5. The rest are independent and small.

Open design questions for the maintainer, not research findings. Should `sculk-testkit-mockbukkit` exist, given ADR-0029 holds that a real server is the truth (it would be opt-in and unit-level only)? Is Bukkit `ServicesManager` publication acceptable when `ServiceRegistry` is deliberately private to stop accidental sharing between plugins that shade Sculk?
