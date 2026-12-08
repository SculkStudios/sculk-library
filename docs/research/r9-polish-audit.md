# R9: Polish audit for Sculk Studio 6

Read-only audit at `dev` 758e8523 (2026-12-08). Nothing was compiled or run. Counts come from `grep` and small
read-only scripts over 1,420 tracked text files: every `sculk-*` module (about 118,000 lines of main code, 69
library modules), `build-logic`, `tooling`, `integration-tests`, `examples`, `benchmarks`, the root `*.md`
files, `README.md` and `docs/src/content/docs` (75 pages). It extends R8 and does not repeat it. Standard
applied: `CLAUDE.md` (comments and KDoc) and `API_POLICY.md` (ownership shapes).

## Summary

- The code base is cleaner than the brief assumes. Marketing wording, narration, history comments, banners,
  TODOs, commented-out code, debug prints and emoji are **absent or near-absent**. Do not spend a wave on them.
- The real polish debt is in five places, in this order of visibility:
  1. **Stale and unreadable status prose**: `docs/src/content/docs/reference/roadmap.mdx:29-38` contradicts
     `REBUILD.md`, `PERFORMANCE.md` and the repo (macro benchmarks, migration guide and compiled docs snippets
     are listed as open and all exist). `REBUILD.md:83-87` has table cells of 939 to 5,138 characters.
  2. **Naming drift between modules**: `Config`/`Settings` mean opposite things in `sculk-data` and
     `sculk-inventory`; `find`, `get`, `resolve` return nullable in one module and `SculkResult` in another;
     `open` means two things; eight type names exist twice; integration entry points disagree with
     `API_POLICY.md`.
  3. **Public KDoc**: 1,721 of 6,630 public declarations have none (214 of them functions, classes or objects),
     19 restate the identifier, 34 nullable returns do not say what `null` means, and 59 KDoc blocks in 40 files
     end with `Not API.` beside an `@SculkInternal` marker that already says it.
  4. **Docs hygiene**: six hidden MDX comments leak process metadata (a commit hash, "as indexed by Context7");
     13 temporal "today" statements; two pages narrate the build ("kept compiling and passing in
     `CommandGuideTest`").
  5. **Small mechanical items**: 58 `@Suppress` without a reason, 81 files whose name matches none of their
     declarations (about 15 matter), mixed `Long`/`Int` tick parameters, raw `Millis` parameters in public API.

## 1. Counts per category

| Category | Count | Verdict |
| --- | --- | --- |
| 1 AI-slop wording, confirmed | 6 | Clean. 35 marker terms scanned over 1,420 files; every other hit is a technical term (see 2.1). |
| 1 Emoji, "Note:" padding, "In this guide", empty intros and outros | 0 | Clean. |
| 1 Em dashes in prose | 0 | The 44 in Markdown are empty table cells (`MODULES.md`, `COMPATIBILITY.md`); 4 in code are a benchmark table and a test string. |
| 1 Process metadata leaked into docs | 6 hidden comments, 13 "today", 2 build-narrating paragraphs | Fix. |
| 2 Narration, history, banners, TODO/FIXME/XXX, commented-out code, restating comments | 0 each | Clean. `//` lines are 1,769 of 118,232 (1.5%); no comment block over 3 lines in `sculk-*` main code. |
| 2 `//` runs over 3 lines | 8 (all build scripts) | Trim. |
| 2 Decision or milestone IDs in comments | 157 `ADR-n`, 5 `Mn`/`docs/research` | Judgement call, see 2.3. |
| 2 `Not API.` in KDoc beside `@SculkInternal` | 59 in 40 files | Remove. |
| 2 Dated statements in KDoc | 4 | Keep 3, reword 1. |
| 3 Public declarations (explicit `public`, non-override) | 6,630 | |
| 3 Without KDoc | 1,721 (val 1,450, var 57, fun 164, class 45, object 5, interface 0) | 214 fun/class/object matter; many `val`s are documented by the class KDoc. |
| 3 KDoc restating the identifier | 19 | Fix. |
| 3 Nullable return without saying what `null` means | 34 of 161 | Fix. |
| 3 World-touching API without any threading word in the file's KDoc | 5 files | Fix; threading is otherwise well covered. |
| 4 Cross-module type names defined twice | 8 pairs | Rename. |
| 4 Verbs with two meanings | 5 (`open`, `find`, `get`, `resolve`, `create`) | Converge. |
| 5 Test names not sentences | 0 of 2,258 backtick tests; 38 are 3 to 5 words and 3 are weak | Clean. |
| 6 `println`/`print` outside test clients, `printStackTrace` | 0 in library modules | Clean. The `integration-tests/bot*` and `macro` hits write the protocol the harness reads. |
| 6 `@Suppress` | 71, of which 58 have no reason (53 `UNCHECKED_CAST`) | Add one-line reasons. |
| 6 Unused-parameter hack | 1 (`HudLayout.kt:96`) | Replace. |
| 6 Files whose name matches none of their declarations | 81 | About 15 matter. |
| 7 Docs pages graded | 15 | 9 A, 4 A-/B+, 1 B, 1 C. |

## 2. Findings by category

### 2.1 AI-slop wording

Confirmed hits, all of them (exact):

| File:line | Text | Fix |
| --- | --- | --- |
| `docs/src/content/docs/guides/entities.mdx:199` | "To teleport and **simply** carry on where you are" | "To teleport and carry on where you are". |
| `sculk-config-admin/src/main/kotlin/studio/sculk/config/admin/ConfigAdmin.kt:40` | "is as **powerful** as being a server operator" | "gives the power of a server operator" or "is as sensitive as". It is a warning, so keep the idea, drop the adjective. |
| `sculk-network/src/main/kotlin/studio/sculk/network/NetworkSettings.kt:19` | "plugin config leaks more **easily** than the proxy's own files" | Fine as a security statement; leave. Listed so a reviewer does not re-flag it. |
| `REBUILD.md:34`, `:51`, `:85` | "**First-class** runtime, not a utility", "First-class consumption" | `:34` "A full runtime, not a utility."; `:51` "Supported consumption". |
| `sculk-coroutines/src/main/kotlin/studio/sculk/execution/ContextDispatcher.kt:61` | "easy to spot in a profile" | Fine; leave. |

Terms with zero hits anywhere: seamless, robust, leverage, effortless, blazing, cutting-edge, comprehensive, delve,
streamline, empower, "it's important to note", "in this guide", "Note:", `gracefully`, `straightforward`,
`basically`, `essentially`, `obviously`, `of course`, `in order to`, `make sure`, `keep in mind`, `be aware`,
`whether you`, `get started`.

Noise that is not slop: `harness` (79, the integration-test harness and a JMH harness), `unlock` (40, VaultUnlocked,
`unlockMigrations`, `pg_advisory_unlock`), `elevat` (`docs/DESIGN.md` "Elevation & Depth", a design-system term),
`just` (28, all temporal: "just before", "just under").

Process metadata that should not ship in docs:

| File:line | Problem |
| --- | --- |
| `docs/src/content/docs/migrate/overview.mdx:8`, `migrate/scoreboards.mdx:16` | Hidden `{/* ... dev at d2ea4e13 ... */}`: a commit hash that is already stale. |
| `migrate/menus.mdx:16`, `migrate/scheduling.mdx:16`, `migrate/scoreboards.mdx:16` | Hidden comments say "as indexed by Context7". |
| `migrate/commands.mdx:16`, `migrate/config.mdx:16` | Hidden "Checked against" blocks. |
| `docs/src/content/docs/guides/commands.mdx:28-31` | Narrates which tests keep the snippets compiling. |
| `docs/src/content/docs/guides/menus.mdx:489-503` | A 190-word inventory of what an integration suite clicks, inside an `<Aside>`. |
| `docs/src/content/docs/concepts/execution.mdx:19`, `:145` | "the API that exists today", "modules that exist today". |

Fix: keep the "checked against" facts, move them into each page's frontmatter as `checkedAgainst:` (the site can
render a small "Verified against ACF 0.5.1" line), and delete the hash and tool names.

Temporal "today" and "not yet" in docs (13 and 9): `concepts/execution.mdx:19,145`, `concepts/lifecycle.mdx:21`,
`guides/registry.mdx:89`, `reference/compatibility.mdx:93`, `reference/roadmap.mdx:10,13`, `start/installation.mdx:10,217`,
`start/java.mdx:3,10,77`, `start/velocity.mdx:47,158`, `guides/connections.mdx:8,9`, `guides/networking.mdx:9`,
`guides/resource-packs.mdx:9,250`. Pre-release these are honest; each is a future stale claim. Keep the ones in
`support:` frontmatter (they are data); reword the prose ones to state a fact ("`BOOTSTRAP` is reserved; no runtime
enters it") without "today".

### 2.2 Comments that break the rule

Result: the rule holds. Sampled and counted across all modules; per-module counts are zero for narration, history,
banners and restating comments. A heuristic that compares each one-line comment with the line below it (token
overlap of at least 75%) found 0 of 1,769. The only comment problems:

`//` runs over 3 lines (8, all build scripts; trim to three or move the detail to an ADR):

1. `build-logic/src/main/kotlin/sculk.fuzz.gradle.kts:4` (6 lines)
2. `integration-tests/macro/build.gradle.kts:18` (5)
3. `integration-tests/integrations/build.gradle.kts:32` (5)
4. `build-logic/src/main/kotlin/sculk.paper-adapters.gradle.kts:4` (5)
5. `integration-tests/entity/build.gradle.kts:14` (4)
6. `integration-tests/consumers/build.gradle.kts:7` (4)
7. `integration-tests/consumers/build.gradle.kts:129` (4)
8. `build-logic/src/main/kotlin/sculk.publish-base.gradle.kts:5` (4)

Milestone and research pointers in comments (history by another name; the ADR number carries the same pointer):

9. `integration-tests/leaks/build.gradle.kts:16`: "(M7)"
10. `integration-tests/menus/build.gradle.kts:13`: "the M4 gate's inventory ownership tests"
11. `build-logic/src/main/kotlin/sculk.release.gradle.kts:12`: "(docs/research/n-m7-hardening-and-release.md §1.2)"
12. `sculk-tooling-core/src/main/kotlin/studio/sculk/tooling/doctor/BuildChecks.kt:12`: "(`docs/research/m-m6-tooling.md` §7)"
13. `sculk-discord/src/main/kotlin/studio/sculk/discord/DiscordBot.kt:60`: "Since 16 November 2026 a channel the bot cannot view arrives with..." Keep the fact, drop the date: "A channel the bot cannot view arrives with...".
14. `sculk-discord/src/main/kotlin/studio/sculk/discord/DiscordLimits.kt:7,46`: "stated them on 2026-12-07", "since September 2026". Keep line 7 (a source date is a compatibility reason); reword 46.

### 2.3 Decision IDs and `Not API.` in KDoc

- **`Not API.`**: 59 occurrences in 40 files, always on a type already annotated `@SculkInternal`
  (`connection/paper/Adapters.kt:22,40,50,57`, `connection/Configuration.kt:96`, `commands-paper/NewerArguments.kt:103,107`,
  `effect/Adapters.kt:13,23`, `entity/Variants.kt:167`, `npc/MannequinAdapter.kt:10`, `item/ItemCompiler.kt:26,39`,
  `dialog/Dialogs.kt:27`, `inventory/SignPrompts.kt:101`, `packet/PacketBackendLoader.kt:11`, ...). The marker is the
  contract; the sentence is the restated identifier. Delete it. Run
  `grep -rn "Not API" sculk-*/src/main` for the full list.
- **ADR numbers in KDoc**: about 88 in library KDoc (not counting `build-logic` and `integration-tests`), densest in
  `sculk-tooling-core` (11), `sculk-presentation` (6), `sculk-packets-api` (6), `sculk-world` (5), `sculk-scenes` (5).
  They are pointers, not history, so they pass `CLAUDE.md`. But a consumer reading the published sources jar cannot
  open `docs/adr/`. Recommendation: keep the number only where the ADR explains a surprising constraint a caller can
  trip over (`Chat.kt:20`, `Packets.kt:12`, `Capability.kt:6`); delete it from the 60 or so that sit after a plain
  description ("(ADR-0040)" on the four `*Items` entry points, "(ADR-0028)" on every adapter). The decision map
  belongs in `MODULES.md`, which already links ADRs per module.

### 2.4 KDoc quality

Method: every line matching `public (fun|val|var|class|interface|object|typealias)` that is not an `override`,
with the KDoc above it (annotations skipped).

Per-module counts, highest missing first (declarations / without KDoc / restating):

| Module | Declarations | No KDoc | Restates | Of the no-KDoc: fun, class, object |
| --- | --- | --- | --- | --- |
| `sculk-discord` | 450 | 233 | 4 | 54 |
| `sculk-items` | 467 | 133 | 1 | 2 |
| `sculk-world` | 320 | 129 | 0 | 1 |
| `sculk-packets-api` | 271 | 103 | 0 | 5 |
| `sculk-registry` | 179 | 79 | 0 | 7 |
| `sculk-commands` | 282 | 78 | 0 | 13 |
| `sculk-effects` | 274 | 68 | 0 | 8 |
| `sculk-entity` | 220 | 67 | 0 | 2 |
| `sculk-scenes` | 175 | 60 | 0 | 2 |
| `sculk-web` | 140 | 54 | 0 | 9 |
| `sculk-data` | 183 | 53 | 0 | 0 |
| `sculk-core` | 206 | 50 | 0 | 13 |
| `sculk-connection` | 173 | 46 | 0 | 8 (+5 in `-paper`) |
| `sculk-chat` | 166 | 44 | 0 | 7 |
| `sculk-resourcepack-model` | 276 | 41 | 12 | 0 |
| `sculk-testkit` | 172 | 39 | 0 | 19 |
| `sculk-commands-paper` | 68 | 14 | 0 | 11 |
| `sculk-gradle-plugin` | 172 | 20 | 0 | 9 |

All other modules are under 40 missing; 18 modules have 0 to 3. The full per-module table is reproducible with the
script described in section 7.

The `val` and `var` entries (1,507) are mostly constructor properties of data-like classes and enum entries whose
type KDoc describes them; `sculk-discord` (`Commands.kt:18-30`, `:52-116`) and `sculk-items` are the exception, where
whole option sets have no description. The 214 function, class and object entries are the target.

#### The worst 40

Restating the identifier (19). Rewrite each as the contract or delete the KDoc and rely on the name:

1. `sculk-coroutines/.../task/Answer.kt:64` `isSettled`: "Whether it is settled." Say when it flips: "True once a value, a failure or a cancellation is recorded; never reverts."
2. `sculk-discord/.../DiscordJson.kt:24` `FLAG_COMPONENTS_V2`: "`IS_COMPONENTS_V2`, `1 << 15`." Name the flag's effect.
3. `sculk-discord/.../DiscordJson.kt:27` `FLAG_SUPPRESS_NOTIFICATIONS`: same.
4. `sculk-discord/.../DiscordJson.kt:30` `FLAG_SUPPRESS_EMBEDS`: same.
5. `sculk-discord/.../DiscordJson.kt:33` `FLAG_EPHEMERAL`: same.
6. `sculk-items/.../testing/FakeMapScreens.kt:47` `FakeMapScreen`: "A screen of [FakeMapScreens]."
7. `sculk-resourcepack-model/.../Assets.kt:272` `PIG_SADDLE`: "Pig saddles."
8. `sculk-resourcepack-model/.../Glyphs.kt:134` `font`: "The font."
9. `sculk-resourcepack-model/.../ItemModels.kt:222` `bundleHasSelectedItem`: "Whether the bundle has an item selected."
10. `sculk-resourcepack-model/.../ItemModels.kt:406` `trident`: "A trident."
11. `sculk-resourcepack-model/.../ItemModels.kt:409` `conduit`: "A conduit."
12. `sculk-resourcepack-model/.../Json.kt:76` `JsonArray`: "A JSON array."
13. `sculk-resourcepack-model/.../Json.kt:87` `JsonString`: "A JSON string."
14. `sculk-resourcepack-model/.../Json.kt:129,133,136,145` `JsonBoolean`, `TRUE`, `FALSE`, `JsonNull`: "A JSON boolean.", "`true`.", "`false`.", "JSON `null`."
15. `sculk-resourcepack-model/.../PackBuilder.kt:32` `DEFAULT`: "The defaults." Say which.
16. `sculk-tooling-core/.../init/AgentFiles.kt:29` `cursorRule`: "The Cursor rule."
17. `sculk-commands-paper/.../NewerArguments.kt:23,26,29,32,35`: five KDoc that are only a link, "[angle].", "[axes]." and so on.
18. `sculk-chat/.../Chat.kt:366` `set`: "Sets one value."
19. `sculk-core/.../SculkResult.kt:55`: "True for a [SculkFailure]." (the property is `isFailure`).

Public API missing the contract (21). Each is `@SculkStable` or `@SculkExperimental` and has no KDoc; the missing part
is named:

20. `sculk-events/.../SculkEvents.kt:86,93,99` the three reified `listen`, `observe`, `await` extensions (stable, the most-used entry points, no KDoc at all; say which thread the handler runs on, that the returned `SculkHandle` unsubscribes, and what `timeoutMillis` expiry does).
21. `sculk-core/.../service/ServiceRegistry.kt:38,41,44` `register`, `find`, `require`: duplicate registration behaviour, and that `find` returns null while `require` throws.
22. `sculk-discord/.../DiscordBot.kt:30,32,37` `send`, `edit`, `channel` on `DiscordConnection`: failure cases of `SculkResult`, rate-limit behaviour.
23. `sculk-discord/.../DiscordBot.kt:50` `DiscordBackend.connect`: whether it suspends until ready, and what a bad token returns.
24. `sculk-discord/.../Interactions.kt:28-41` the seven `InteractionResponder` members: which may be called once, which only after `defer`, and the 3-second window.
25. `sculk-discord/.../Interactions.kt:173-186` `text`, `integer`, `number`, `bool`, `entity`, `attachment`: null meaning (not submitted versus empty).
26. `sculk-chat/.../Chat.kt:238` `muted`, `:349` `publish`, `:375` `remove`: thread, and what `publish` does for a muted sender.
27. `sculk-coroutines/.../execution/TaskTracker.kt:47,55` `run`, `retire`: what "retired" does to a waiting coroutine.
28. `sculk-coroutines/.../execution/SculkExecution.kt:55,58` `EntityResult.Ran`, `Gone`: the two outcomes callers must handle.
29. `sculk-coroutines/.../task/Tasks.kt:152` `trigger`: thread and whether it coalesces.
30. `sculk-commands-paper/.../PaperCommands.kt:184` and `sculk-commands-velocity/.../VelocityCommands.kt:97` `register`: Folia refusal of `add()` is in the docs but not on the function.
31. `sculk-commands/.../CommandMiddleware.kt:18` `intercept`, `CommandSpec.kt:293` `test`, `Suggestions.kt:85` `suggest`: thread and exception behaviour.
32. `sculk-packets-api/.../Packets.kt:169` `Packets(runtime, backends)`: a function named like a service constructor that returns `SculkResult`; the failure is the whole point.
33. `sculk-packets-api/.../EntityValues.kt:103,132` `has`, `set`.
34. `sculk-network/.../Network.kt:100` `stats`.
35. `sculk-cache/.../CacheLoader.kt:15,17` `load`, `loadAll` and `CacheStore.kt:21-27`: null versus absent, and whether `loadAll` may omit keys.
36. `sculk-core/.../Secret.kt:12` `reveal`: this is the one place a secret leaves the wrapper; the class KDoc says so, the function should repeat the constraint.
37. `sculk-dialogs/.../Dialogs.kt:37` `close`: thread and what the player sees.
38. `sculk-paper/.../OwnerTasks.kt:45` `schedule` on `Cleanup`: "throws when the platform refuses" is on the interface, not on the method.
39. `sculk-testkit/.../FakeCommandSource.kt:60,64,68` `grant`, `revoke`, `clearMessages` and `FakeRuntime.kt:42-51` `paper`, `folia`, `canvas`, `velocity`: published fakes are the first thing a plugin author reads.
40. `sculk-web/.../Route.kt:137,141,151,162,173,203` `route`, `get`, `post`, `put`, `delete`, `of`: duplicate-route behaviour and path syntax.

Nullable return with no statement of what `null` means (34; first ten):
`sculk-chat/.../Chat.kt:238`, `sculk-commands/.../Flags.kt:109`, `sculk-core/.../service/ServiceRegistry.kt:41`,
`sculk-connection-paper/.../Adapters.kt:60`, `sculk-discord/.../DiscordHttp.kt:83`,
`sculk-discord/.../Interactions.kt:173,175,177,179,184`, `sculk-effects/.../Adapters.kt:28`. Documented but
without the meaning of `null`: `sculk-dialogs/.../DialogSpec.kt:158-174` (five `get`), `sculk-items/.../CustomItems.kt:81,134,152`,
`sculk-paper/.../EntityMetadata.kt:56,59`, `sculk-tooling-core/.../ProvidedApis.kt:56,59`.

Threading and execution context missing (5 files, all minor): `sculk-entity/.../EntitySpec.kt` (7 functions taking a
`Location` or `World`), `sculk-effects/.../ParticleSpec.kt`, `sculk-prompts/.../Surfaces.kt`,
`sculk-items/.../pdc/StoredLocation.kt:29` (`resolve()` calls `Bukkit.getWorld`), `sculk-items/.../ItemCompiler.kt`.
Everything else that touches the world states its context.

### 2.5 Naming across modules

Checked against `API_POLICY.md` ("Ownership": two shapes, `X(runtime)` and `X.open(scope, settings, ...)`).

| Concept | What the code does today | Proposed single convention |
| --- | --- | --- |
| **Scope-owned resource** | `open(scope: SculkScope, settings, collaborators.., onFailure = scope.failures)` in 11 places: `Cache.kt:90`, `ValkeyCaches.kt:339`, `Database.kt:134`, `DiscordBot.kt:151`, `Network.kt:118`, `Failures.kt:235`, `EmbeddedPackHost.kt:269`, `Updates.kt:108`, `ValkeyConnection.kt:79`, `WebServer.kt:61`, `ConfigAdmin.kt:80`. Conforms, except `Database.open` takes `config: DatabaseConfig` and `PluginMessaging.open(channel, receiver)` has no scope. | Keep. `Database.open(scope, settings: DatabaseSettings)`. Restrict `open` to this shape. |
| **Registration on a platform service** | Seven spellings: `Recipes.register(scope: ResourceScope, ...)` (`Recipes.kt:47`), `TranslationFiles.register(scope, name)` (`:40`), `Loot.modify(scope, rule)` (`Loot.kt:114`), `ClickCallbacks.create(scope, ...)` (`ClickCallbacks.kt:95,114`), `MapScreens.create(world, picture, scope = this.scope)` (`Maps.kt:96`), `Npcs.spawn(location, spec, scope = ...)` (`Npcs.kt:129`), `Worlds.ticket(world, area, scope = this.scope)` (`Worlds.kt:46`), `PlayerViews.weather(player, ..., scope)` (`PlayerViews.kt:41,60`), `Entities.sit/controls(..., scope = this.scope)`. `API_POLICY.md` has no shape for these. | Add a third shape to `API_POLICY.md`: **a thing a service hands out** is `service.verb(args, scope: ResourceScope = this.scope): SculkHandle-subtype`, scope last with a default. Move `scope` to the end and give it the service default in `Recipes.register`, `TranslationFiles.register`, `Loot.modify`, `ClickCallbacks.create`, `PlayerViews.weather/distances`. Verb: `register` for something added to a registry (recipes, translations, loot rules, placeholders), `spawn` for a world object, `create` is dropped. |
| **Verb `open`** | Two meanings: a scope-owned resource (above) and showing a GUI: `Menus.open(player, menu)` (`Menus.kt:246,256`), `SignPrompts.open` (`:105`), `ClientScreens.open` (`:80`), `HudBoards.open` (`:22`), `PacketBoards.open` (`:70`). `Dialogs.show` already uses the right verb. | `open` is for resources only. A UI shown to a player is `show`: `Menus.show`, `SignPrompts.show`, `ClientScreens.show`. `HudBoards.open` returns a closable `HudBoard`; it is a registration and becomes `HudBoards.attach(player, redraw)`. Count `menus.open(` in docs and examples before renaming; this is the largest rename. |
| **`Spec` / `Config` / `Settings` / `Options`** | `*Spec` (48 types) is consistent: an immutable definition compiled to a platform object. `*Config` is the file form of a spec in `MenuConfig`, `NpcConfig`, `SceneConfig` and `ItemConfig`. But in `sculk-data`, `DatabaseConfig` is the resolved runtime object passed to `open` and `DatabaseSettings` (`@Serializable`, owner-editable) is the file form: the exact opposite. `ConfigOptions`, `DisplayOptions` (inside `SceneSpec.kt:22`), `TransactionOptions`, `WebhookOptions` and `WebhookSettings` in one file. | `Spec` = definition. `Config` = loadable file form of a spec or section, with `toSpec()`/`toSettings()`. `Settings` = what `open` takes. `Options` = optional per-call parameters. So **swap** `DatabaseConfig`/`DatabaseSettings` (and rename `toConfig` to `toSettings`). Move `DisplayOptions` out of `SceneSpec.kt`. |
| **Handle / registration / subscription** | `SculkHandle` is the one closable type (31 types extend it). Suffix `Handle` appears on `EffectHandle`, `EntityHandle<T>`, `GoalHandle`, `ModifierHandle`, `PacketHandle` and on `ArgumentHandle<T>` (`CommandSpec.kt:166`), which is **not** closable and unrelated. `Registration` and `Subscription` do not exist, good. | Name a `SculkHandle` subtype for what it is (`Seat`, `Controls`, `ChunkTicket`, `WebServer`: most already do); keep `*Handle` only for the five where no domain noun exists. Rename `ArgumentHandle` to `ArgumentRef`. Functions that only register return plain `SculkHandle`. |
| **Platform service accessor** | `Menus(runtime)`, `Dialogs(runtime)`, `Npcs(runtime)`, `Worlds(runtime)` ... plural nouns, per policy. Exceptions: `Chat(...)` (`PaperChat.kt:39`), `Loot(runtime)` (`PaperLoot.kt:27`) are singular; `PaperConnections`/`VelocityConnections` carry a platform prefix where `Menus` does not; `EntityMetadata(runtime)` (`sculk-paper`) collides with the packet `EntityMetadata` in `sculk-packets-api` (`Packet.kt:105`). | A service is named for the feature, plural when it manages many things (`Menus`), singular when it is the feature (`Chat`, `Loot`); record both in the policy. Drop the platform prefix from `PaperConnections`/`VelocityConnections` and let the receiver pick the platform. Rename the Paper `EntityMetadata` service `EntityMeta`. |
| **Integration entry point** | Policy says `X(runtime)`. Actual: lowerCamel functions returning `SculkResult`, with and without a runtime: `luckPerms()`, `economy(...)`, `placeholderApi(runtime)`, `miniPlaceholders()`, `bedrockPlayers()`, `clientVersions()`, `serverMetrics()`, `worldEdit(runtime)`, `nexoItems(runtime)`, `oraxenItems(runtime)`, `itemsAdderItems(runtime)`, `craftEngineItems(runtime)`. Three more use `Companion.find(runtime): SculkResult` (`PacketBoards.kt:89`, `PositionalWaypoints.kt:54`, `PacketSceneTexts.kt:101`). | Rule: an integration is a lowerCamel function named for the capability, taking `runtime` always, returning `SculkResult<T>` because the upstream may be absent. Fix the policy text (it says `X(runtime)` for integrations), add `runtime` to the five that lack it, replace the three `find` with `packetBoards(runtime)`, `positionalWaypoints(runtime)`, `packetSceneTexts(runtime)`. The `*Bridge` suffix (`LuckPermsBridge`, `PlaceholderApiBridge`, `MiniPlaceholdersBridge`, `WorldEditBridge`) versus capability names (`Economy`, `BedrockPlayers`, `ClientVersions`, `ServerMetrics`) is already consistent: Bridge when the upstream plugin is the identity, capability name when several upstreams can serve it. State it in the policy. |
| **Lookup verbs** | `find` returns `T?` in `ServiceRegistry.kt:25`, `PermissionResolver.kt:32`, `SculkModules.kt:28`, `ApiReferences.kt:173`, `findService`, but `SculkResult` in the three packet adapters above and `Repository.findById` is `SculkResult<T?>`. `get` returns `T?` (`Metadata.kt:35`, `EntityMetadata.kt:48`, `ComponentSounds.kt:40`), `SculkResult<T>` (`Registries.kt:31`) or non-null (`Weather.kt:30`, `Borders.kt:72`). `resolve` returns `T?` (`StoredLocation.kt:29`, `Files.kt:59`), `SculkResult<T>` (`RegistryNames.kt:32`, `WorldKeys.kt:57`, `RegistryEntrySet.kt:46`) or a `TagResolver` (`resolver()`, unrelated). | `find`: nullable, absence is normal. `get`/`require`: non-null, or `SculkResult` when the key is user input. `resolve`/`parse`: `SculkResult` from text. `load`: I/O, `SculkResult`. Apply: `Registries.get` becomes `Registries.require`, `StoredLocation.resolve()` becomes `find()`, `Files.resolve` becomes `find`. |
| **Fakes** | 75 `Fake*` types and 7 helpers (`RecordingLog`, `RecordingFailureSink`, `CommandTester`, `CommandRun`, `SuggestionCheck`, `LeakAudit`, `Faults`). Package is `studio.sculk.<x>.testing` in the owning module and `studio.sculk.testkit` for core. Consistent with `CLAUDE.md`. Oddities: `FakeHandle` is a public abstract class in `FakeEffects.kt:73`. | Keep: `Fake*` is an in-memory implementation, `Recording*` captures, `*Tester` drives. Make `FakeHandle` internal. |
| **Time units** | `Duration` in 191 public parameters. Raw units in public API: `AwaitableEvents.await(timeoutMillis: Long)` and `DEFAULT_TIMEOUT_MILLIS` (`SculkEvents.kt:64,102`), `NpcConfig.clickCooldownMillis` (`NpcConfigs.kt:53`), `SceneNodeConfig.clickCooldownMillis` (`SceneConfigs.kt:83`), `BorderSpec.warningTimeSeconds` (`Borders.kt:38`), `FakeExecutor.tickUntil/run(maxWaitMillis)` (`:192,221`). Ticks are `Long` in 8 `delayTicks` and `Int` in 3; `periodTicks` is `Int` ×5 and `Long` ×3. | `Duration` for wall-clock time; config files already read `30s`, so `clickCooldown: Duration`. Ticks: `Int` everywhere (R8 proposes a value class; do that or standardise on `Int`, not both). |
| **Types defined twice** | `CommandSpec` and `CommandContext` (`sculk-commands`, `sculk-discord`); `DoctorReport` and `MigrationReport` (`sculk-doctor`/`sculk-data`, `sculk-tooling-core`); `BuiltPack` (`sculk-resourcepack-model`, `sculk-tooling-core`); `RateLimit` (`sculk-commands`, `sculk-web`); `PluginDependency` (`sculk-tooling-core` and the Java `sculk-maven-plugin`); `EntityMetadata` (above); `Visibility.Everyone/Only` (`sculk-scenes`) and `Viewers.Everyone/Only` (`sculk-effects`) are the same concept; `Vec3d`/`Rotation3d`/`Transform3d` (`sculk-effects`, double) and `Vec3`/`Rotation`/`Transform` (`sculk-scenes`, float) are two geometry vocabularies. | Prefix by feature where they must differ: `DiscordCommandSpec`, `DiscordCommandContext`, `DataMigrationReport`, `ToolingBuiltPack`. Unify `Visibility`/`Viewers` in `sculk-core`. For geometry, share the type or document the float/double split in one place and rename to `SceneVec3`/`EffectVec3`. |

Not found, so no action: `*Manager`, `*Helper`, `*Util(s)`, `*Factory`, `Registration`, `Subscription`, `Binding`
suffixes. That is unusually good.

### 2.6 Test names

2,258 backtick test names and 8 camelCase names that are not tests (`@BeforeEach fun upstreamLinks`, helper
functions). No test is called `test*`, `should*`, `works`, `correctly`, `properly`. 38 names are 3 to 5 words, all
sentences; three are weak because they restate the verb instead of the invariant:

| File:line | Name | Better |
| --- | --- | --- |
| `sculk-text/src/test/kotlin/studio/sculk/text/CallbackRegistryTest.kt:98` | "options refuse nonsense" | "callback options refuse a negative lifetime and zero uses" (name the values the test passes) |
| `sculk-core/src/test/kotlin/studio/sculk/capability/CapabilitiesTest.kt:56` | "capability ids are validated" | "a capability id with upper case or a space is refused" |
| `sculk-coroutines/src/test/kotlin/studio/sculk/execution/ExecutionTest.kt:258` | "world keys must be namespaced" | "a world key without a namespace is refused" (states the observable result) |
| `sculk-core/src/test/kotlin/studio/sculk/integration/IntegrationGuardTest.kt:26` | `fun upstreamLinks()` with `@BeforeEach` | Rename `resetBrokenFlag`. |

Integration suites (`integration-tests/*`) report through `verdict` strings; not audited line by line.

### 2.7 Leftovers

- TODO, FIXME, XXX, HACK: **0**. Commented-out code: **0**. `println`, `System.out`, `printStackTrace` in library
  modules: **0** (hits in `integration-tests/bot`, `bot-driver`, `macro`, `leaks` are the line protocol and a heap-path
  report, by design).
- `@Suppress` without a reason (58 of 71). Non-cast, fix first:
  `sculk-config/.../ConfigField.kt:61` `LongParameterList`; `sculk-packets-paper/.../PaperViewers.kt:128` `DEPRECATION`;
  `sculk-velocity/.../SculkVelocityPlugin.kt:53,75` `UNUSED_PARAMETER` on `@Subscribe` handlers (name the parameter
  `_event`? Kotlin cannot; use one comment: "Velocity requires the event parameter");
  `integration-tests/integrations/.../IntegrationsCheckPlugin.kt:2` and `TestEconomies.kt:1` file-level `DEPRECATION`;
  `build-logic/.../GeneratePluralRules.kt:69` (generated code). Then 53 `UNCHECKED_CAST`, most in
  `sculk-registry` (6), `sculk-items` (4), `sculk-commands-paper` (4), `sculk-inventory` (3), `sculk-events` (3),
  `sculk-core` (3), `sculk-config` (3): each needs "the key's type parameter proves it" or similar, one line.
- `sculk-presentation/.../HudLayout.kt:96`: `@Suppress("UNUSED_PARAMETER") primary: Unit` is an overload
  disambiguator. Use a `@SculkInternal` private-constructor marker or move the logic into a factory.
- Files whose name matches none of their declarations (81; 15 that matter, by visibility):
  `sculk-cache-caffeine/.../CaffeineCache.kt` (declares `CaffeineStore`, `openCaffeine`);
  `sculk-world/.../Borders.kt` (declares `BorderSpec`, `WorldBorders`, `PlayerBorder`, `ShownBorder`: split or rename
  `WorldBorders.kt`); `sculk-items/.../Maps.kt` (`MapPicture`, `MapScreens`, `MapScreen`);
  `sculk-chat/.../PaperChat.kt` (declares `Chat(...)`) and `sculk-loot/.../PaperLoot.kt` (declares `Loot(...)`);
  `sculk-presentation/.../ClientScreens.kt` (`TabListEntries`, `Books`: split);
  `sculk-world/.../Support.kt`, `sculk-npcs/.../NpcInternals.kt`, `sculk-placeholderapi/.../Bridging.kt`
  (catch-all names); `sculk-connection-paper/.../Adapters.kt`, `sculk-effects/.../Adapters.kt`,
  `sculk-resourcepack/.../Adapters.kt` (same name three times, three unrelated contents);
  `sculk-core/.../annotation/Stability.kt` (declares three annotations, fine, but name it `Stability.kt` consistently);
  `sculk-effects/.../Geometry.kt` and `sculk-scenes/.../Geometry.kt` (see 2.5);
  `sculk-doctor-paper/.../PaperDoctor.kt` (declares `PaperFactSource` and `doctor`). The other 66 are grouping files
  (`Annotations.kt`, `Components.kt`, `Tasks.kt`) whose names describe the group and are acceptable.

## 3. Docs voice: 15 pages graded

Grades: A reads like a careful human engineer wrote it; B has a lapse in tone or a stale line; C has a paragraph
that needs rewriting; D would embarrass the project. No page is a D.

| Page | Grade | Why |
| --- | --- | --- |
| `README.md` | A | Opens with the claim, shows a whole plugin, says plainly the release status. No adjectives. |
| `start/why-sculk.mdx` | A | Problems named with the mechanism that causes them ("Paper cancels a plugin's global and async tasks but has no API to cancel its region or entity tasks"). |
| `start/first-plugin.mdx` | A- | Every step lists files and compiles. "You will replace both files below" is a little loose. |
| `concepts/execution.mdx` | A- | Exact table. Two "exists today" phrases (lines 19, 145). |
| `guides/commands.mdx` | B+ | Good content; lines 28-31 narrate which tests cover which snippet. |
| `guides/menus.mdx` | B | The 190-word `<Aside>` at 489-503 is a test inventory, not guidance. |
| `reference/common-mistakes.mdx` | A | Wrong/Right pairs, each says why it fails on Folia. |
| `migrate/overview.mdx` | A- | Clear ordering. Leaked hidden comment with a commit hash (line 8). |
| `guides/security.mdx` | A | Rules stated as consequences ("lets a player named `<click:run_command:/op>` inject tags"). |
| `reference/performance.mdx` | A- | Honest caveat ("a machine also running other work"). Names a CPU model; fine. |
| `reference/roadmap.mdx` | C | Lines 29-38 are one dense paragraph of milestone history and are stale (see rewrite 1). |
| `start/installation.mdx` | A- | Direct. "decided but not done" is the right register. |
| `guides/doctor.mdx` | A | Opens with the structure, then the commands. |
| `guides/world.mdx` | B+ | Intro (lines 8-12) is one sentence listing eight features; the page is better than its lede. |
| `start/folia.mdx` | A- | Precise. "Every push runs the threading scenarios on a real Folia 26.3 server" is a CI claim that will rot; link `COMPATIBILITY.md`. |

Pattern across the set: the prose is specific, short and consistent (en-GB: licence, behaviour, colour, normalise;
the exception is `README.md:129` "## License" against "Licence" in the docs and `LICENSING.md`). Sentence-case
headings throughout (3 of 484 H2s have three capitalised words, all fine). The weakness is **status prose**
(roadmap, REBUILD, test inventories), where facts that belong in a table or a changelog are poured into one
paragraph.

### Five weakest paragraphs, before and after

**1. `reference/roadmap.mdx:29-38` (and stale)**

Before:

> In short: M0 to M5 are done, from research and build engineering through the author-experience modules (text,
> config, commands, events, permissions) and items, inventory, dialogs and presentation to scenes, effects, resource
> packs, world, data, network, packets, integrations, Discord and web. M1's supply-chain checks moved to M3, where
> they are in force, and M7. M6 (tooling and docs) is mostly built: [...]. Still open are a Maven project template and
> compiled documentation snippets checked in CI. M7 (hardening and the release candidate) is under way: [...] the
> release key, provenance attestations, macro benchmarks and the migration guide are not.

Problems: contradicts `REBUILD.md:87` (macro benchmarks done, +3.44 ms on Paper), `PERFORMANCE.md`,
`reference/performance.mdx`, `MIGRATION_5_TO_6.md`, the `compiled: true` pages and `tooling/docs-snippets`.

After (generate it from `REBUILD.md` or keep it to this length):

> Milestones M0 to M6 are done except two items: a Maven project template and the release key with provenance
> attestations. M7, hardening and the release candidate, has leak, concurrency and fuzz tests, an SBOM,
> reproducible artifacts and macro benchmarks in place. The full status per milestone is in
> [`REBUILD.md`](...#milestones-and-gates).

**2. `guides/menus.mdx:489-503` (Aside test inventory)**

Before: "Sculk's `integration-tests/menus` suite joins every supported Paper version, Folia and Canvas with a real
client, clicks, shift-clicks and swaps into a menu, and checks that handlers run on the player's thread and that no
item gets in. It also answers and cancels an anvil prompt, makes one trade go through and another be refused, and
plays an exploit client: double-clicks, swaps, drops, drags, [...]"

After:

> A real client clicks these menus on Paper 1.21.4 and 26.3, Folia and Canvas in CI. The suite covers handler
> threading, item theft through shift-click, swap, drag, drop and double-click floods, tab and scroll updates, and
> prompts. The list of what it asserts is in `integration-tests/menus`.

**3. `guides/commands.mdx:28-31`**

Before: "The command declarations and test snippets on this page are kept compiling and passing in the module's
`CommandGuideTest`; the registration and custom-message snippets are not. What a real client sees, completions,
tooltips, help and error markers included, is checked on Paper 1.21.4, Paper 26.3, Folia 26.3 and Velocity by the
integration suites."

After:

> Snippets marked `nocompile` are illustrative; the rest compile in CI. Completions, tooltips and error markers are
> checked with a real client on Paper, Folia and Velocity.

(The `compiled: true` frontmatter and the `nocompile` fence flag already carry the first sentence on other pages;
use the same wording everywhere or drop the paragraph.)

**4. `concepts/execution.mdx:19` and `:145`**

Before: "This page summarises it and shows the API that exists today, in `sculk-coroutines` ..." and "the ones that
apply to the modules that exist today:"

After: "This page summarises it. The API is in `sculk-coroutines` (package `studio.sculk.execution`) and `sculk-paper`
(package `studio.sculk.paper`)." and "The rules that apply to every module:".

**5. `guides/resource-packs.mdx:66-76`**

Before: one 170-word paragraph covering the name syntax, replacement, URL scheme, caching headers, status codes,
rate limit, memory caps, `unpublish`, `published`, shutdown and the failure case.

After, as a list the reader can scan:

> - A pack name is 1 to 64 of `a-z`, `0-9`, `_`, `-` and `.`. Publishing the same name again replaces the pack.
> - A pack is served at `/packs/<sha1>.zip`, so a new build always has a new URL and no cache returns an old one.
>   The response carries the SHA-1 as its `ETag` and a one-day `Cache-Control`; a client that has it gets `304`.
> - Every other path is `404`. Each address may make 30 requests a minute unless `WebSettings.rateLimit` says otherwise.
> - Packs are held in memory: at most 16 names (`maxPacks`) and 512 MiB (`maxTotalBytes`). A publish past either
>   fails with `InvalidInput`.
> - `host.unpublish(name)` stops serving one pack and `host.published` lists them. The host stops when its scope
>   closes or on `host.close()`.

Also unreadable, outside `docs/src`: `REBUILD.md:83-87` (cells of 939, 699, 2,403, 1,992 and **5,138** characters; the
M7 cell narrates what the leak test "found and fixed"), `MODULES.md:53-176` (19 cells over 600 characters),
`SECURITY.md:23-42` (7 cells over 650). Convert each cell to a bullet list under a heading per milestone or module.

## 4. Proposed conventions (for `API_POLICY.md`)

Add one section, "Naming", after "Ownership":

1. **Three ownership shapes**, not two: platform service `X(runtime)`; resource `X.open(scope: SculkScope, settings: XSettings, ...)`;
   a thing a service hands out `service.verb(args, scope: ResourceScope = this.scope)`.
2. **`open` is for resources; `show` is for UI; `register` is for registries; `spawn` is for world objects.** No
   `create` on public API except `ItemSpec.create` (a pure value factory).
3. **Suffixes**: `Spec` definition, `Config` loadable file form, `Settings` argument of `open`, `Options` optional
   per-call arguments, `Handle` only for a `SculkHandle` with no domain noun, `Fake` in-memory implementation,
   `Recording` capturing, `Bridge` an integration whose upstream plugin is its identity.
4. **Lookup verbs**: `find` nullable; `get`/`require` non-null (or `SculkResult` for user input); `resolve`/`parse`
   `SculkResult` from text; `load` I/O.
5. **Integrations** are lowerCamel functions taking `runtime` and returning `SculkResult<T>`.
6. **Units**: `Duration` for time, `Int` ticks, no `Millis`/`Seconds` suffixes in public API.
7. **No type name appears in two published modules**; prefix by feature when two meanings are real.

## 5. Mechanical fix plan

Order is by visibility. Steps 1 to 4 touch no code; steps 5 onward need `./gradlew updateKotlinAbi` where they rename
public symbols.

1. **Docs facts** (one commit, `docs:`)
   1. Rewrite `reference/roadmap.mdx:29-38` per rewrite 1; verify against `REBUILD.md` first (`macro`, `MIGRATION_5_TO_6.md`, `compiled: true`).
   2. Delete hidden comments at `migrate/overview.mdx:8` and the six `{/* Checked against ... */}` blocks at
      `migrate/{commands,config,menus,scheduling,scoreboards}.mdx:16`; move the library versions into a frontmatter key
      `checkedAgainst:`. `grep -rn "{/\*" docs/src/content/docs` must return nothing.
   3. Apply rewrites 2 to 5; fix `guides/entities.mdx:199` ("simply").
   4. Reword the 13 "today" sentences listed in 2.1 (skip `support:` frontmatter).
   5. `README.md:129`: "## Licence".
2. **Root docs** (`docs:`): split `REBUILD.md:83-87`, `MODULES.md` (19 cells), `SECURITY.md` (7 cells) into bullets; fix
   `REBUILD.md:34,51` ("First-class"); update `API_POLICY.md` ("Planned metadata (M6)" says none exists; confirm and
   reword) and add the section from 4.
3. **Comments** (`chore:`, no behaviour change)
   1. `sed -i 's/ Not API\.//'` over the 59 hits after checking the declaration carries `@SculkInternal`
      (`grep -B6` for each; a type that is public but lacks the marker is a real finding, report it).
   2. Reword `DiscordBot.kt:60`, `DiscordLimits.kt:46`; drop `(M7)`, `the M4 gate's`, the two `docs/research/...` pointers
      (2.2 items 9 to 12).
   3. Trim the 8 `//` runs (2.2 items 1 to 8) to three lines.
   4. Remove ADR numbers from the roughly 60 KDoc where they follow a plain description (2.3); keep those with a
      constraint.
   5. Add one-line reasons to the 58 `@Suppress`; do the 5 non-cast ones by hand and the 53 `UNCHECKED_CAST` as
      `// The key's type parameter proves it.` variants chosen per site.
4. **KDoc** (`docs:` or `chore:`): rewrite the 19 restating blocks (list 1 to 19); add contracts to the 21 groups
   (list 20 to 40); state `null` for the 34 nullable returns; then take the 214 remaining fun/class/object without KDoc
   by module in the table order (`sculk-discord`, `sculk-testkit`, `sculk-core`, `sculk-commands`, ...). Do not add
   KDoc to constructor properties already described by the class KDoc. Gate: `./gradlew build` (Dokka and ktlint run).
5. **Renames** (`refactor!:` per item, each with `./gradlew updateKotlinAbi`, then `docs` snippets:
   `:tooling:docs-snippets` compile via `./gradlew build`)
   1. `ArgumentHandle` to `ArgumentRef` (`CommandSpec.kt:166`).
   2. Swap `DatabaseConfig`/`DatabaseSettings`; `Database.open(scope, settings)`; `toConfig` to `toSettings`.
   3. `find(runtime)` to `packetBoards(runtime)`, `positionalWaypoints(runtime)`, `packetSceneTexts(runtime)`.
   4. Give `runtime` to `luckPerms`, `economy`, `miniPlaceholders`, `bedrockPlayers`, `clientVersions`, `serverMetrics`.
   5. Lookup verbs: `Registries.get` to `require`, `StoredLocation.resolve` and `Files.resolve` to `find`.
   6. Scope parameter last, with the service default: `Recipes.register`, `TranslationFiles.register`, `Loot.modify`,
      `ClickCallbacks.create` (becomes `register`), `PlayerViews.weather/distances`.
   7. `SculkEvents.await(timeoutMillis)` to `timeout: Duration`; `clickCooldownMillis` to `clickCooldown: Duration` in
      `NpcConfig` and `SceneNodeConfig`; `BorderSpec.warningTimeSeconds` to `warningTime: Duration`.
   8. Unify `delayTicks`/`periodTicks` to `Int` (or the R8 value class).
   9. Type names defined twice (2.5, last row).
   10. `Menus.open` to `Menus.show` and the other UI `open`s last, after counting call sites in docs and examples
       (`grep -rn "menus.open(" docs examples integration-tests`).
6. **File names** (`refactor:`): rename or split the 15 files in 2.7 with `git mv` so history follows; no ABI change.
7. **Tests** (`test:`): rename the four names in 2.6.

Verification for every step: `./gradlew build` (compile, ktlint, tests on 21 and 25, ABI, architecture, bytecode) and,
for docs steps, the docs build. Method for re-running the counts: the KDoc and test scans are regular-expression
scripts over `sculk-*/src/main/**/*.kt` (declaration lines matching
`public (fun|val|var|class|interface|object)`, KDoc detected by `*/` on the previous non-annotation line); they are
not committed and should be rebuilt as a `tooling` task if the maintainer wants a CI gate.

## 6. What to leave alone

- Comment discipline, test names, the `SculkResult` and `Duration` conventions, the absence of `Manager`/`Util`
  classes, the `X(runtime)` accessors for platform services, and the specificity of the docs prose are the project's
  strengths. A cleanup wave must not rewrite them.
- ADR references in `build-logic` and `integration-tests` comments (about 70): they point build tooling at its
  decision record and are read by contributors, not consumers.
- `Mannequin`, `Bridge`, `Spec` and `Fake` vocabulary: coherent as defined in section 4.

## 7. Limits of this audit

Counts are regex-based and were not compiled. The restating-KDoc detector only catches short KDoc whose content
words are all in the identifier, so true restatement is somewhat higher than 19. Missing-KDoc counts include members
documented by their class KDoc, so 1,721 is an upper bound. The `sculk-*` main-code comment scan covered
`src/main`; `src/adapters`, `src/test` and `functionalTest` source sets were sampled, not exhaustively read. 15 docs
pages were read in part (the first 30 to 45 lines plus targeted passages), not in full. The `docs/adr` and
`docs/research` trees were excluded as historical records.
