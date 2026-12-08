# R2 - Commands parity: Sculk against Cloud, Lamp, CommandAPI and Paper's own API

Research for Sculk Studio 6, written 2026-12-08 against `dev` at `08e5ed98`. Goal: make `sculk-commands`,
`-paper` and `-velocity` the best command framework for Paper, Folia, Canvas and Velocity plugins. Builds on
`e1-commands-coroutines-compat.md` (the original competitor matrix, 2026-10-12) and ADR-0009 and ADR-0022; this
file re-checks versions, maps every feature against the code as it stands, and ranks what is left.

## Method and confidence

- Sculk column: read `sculk-commands/src/main`, `sculk-commands-paper/src/main`, `sculk-commands-velocity/src/main`,
  `docs/src/content/docs/guides/commands.mdx`, the three `.api` dumps, `integration-tests/commands`. File:line cites are
  against `08e5ed98`.
- Competitor column: GitHub release pages and issue lists (fetched 2026-12-08), cloud.incendo.org, docs.papermc.io, DeepWiki
  summaries, and the e1 research. DeepWiki answers were shallow for Cloud and Lamp, so features I could not confirm this
  session are marked `(e1)` (confirmed in the October research) or `(unverified)`.
- Release pages show day and month, not year. Treated as the most recent: **Cloud 2.1.0** (a fixes and BOM release; 2.0.0 was
  the rewrite), **Lamp 4.0.1** (4.0.0 stable added a Geyser module, "did you mean" suggestions, `rejectTrailingInput`, indexed
  literal dispatch), **CommandAPI 12.1.0** (Minecraft 26.3; 12.2.0 snapshot; 11.0.0 split Paper and Spigot modules and allowed
  bootstrap registration). Paper's `ArgumentTypes` has 37 factories.
- Complaint evidence is thin on every tracker because the heavily discussed items are old and closed. The recurring themes are
  below under "What users love and hate".

## What users love and hate

| Framework | Loved | Hated |
| --- | --- | --- |
| Cloud | Pipeline and extensibility (pre/post-processors, exception controller), `MinecraftHelp` and `MinecraftExceptionHandler` with captions, one codebase for many platforms, Kotlin coroutines module | Platform modules lag the core and "are not stable" per the 2.0.0 notes; setup ceremony (manager, coordinator, sender mapper, brigadier mapper); the `cloud-minecraft` tracker's top issues are platform plumbing (Brigadier availability on 1.20.5, namespaced labels, player-parser suggestions); suspend support defaults to `GlobalScope` (e1) |
| Lamp | Annotation ergonomics, `@Cooldown`, `@Range`, `@Optional`, Kotlin default values, "did you mean" in v4 | Brigadier added late (issue #3, then Velocity breakage in v4 RC2, #123); five native types; reflection; open CLI parse bug (#164); request for parent descriptions (#33) and Kotlin completer extensions (#11) |
| CommandAPI | Argument breadth (50+), vanilla feel, docs, async suggestions with tooltips, test toolkit, command conversion | Per-version NMS lock-step, 600 KB shade, Folia runtime registration (#686), cast-based Kotlin DSL (#544), top issues are namespaces and unregistering (#367, #210), better in-game help (#157) |
| Paper API | Zero dependencies, datapack-visible, client validation | No help, no flags, no cooldowns, no tests, `requires` changes need `updateCommands()`, sender versus executor confusion |
| ACF / KSpigot (summary) | ACF: annotation speed, but legacy `CommandMap`, no Brigadier tree, effectively unmaintained. KSpigot: Kotlin sugar over the legacy path. | Both lose client-side validation and are not Folia or Velocity aware. Not worth matching; included only so the matrix is complete |

## Parity matrix

Legend: Y = supported, P = partial, N = no. Sculk cells carry a file:line or "missing". Importance is 1 (nice) to 5
(adoption-blocking). All Sculk cites are under `sculk-commands/src/main/kotlin/studio/sculk/command/` unless a module is
given.

| # | Feature | Cloud 2.1 | Lamp 4.0 | CommandAPI 12.1 | Sculk | Imp | API sketch for the gap |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | Brigadier tree on Paper with client validation | Y (maps about 12 types, rest string) | P (5 types) | Y (NMS) | Y: `PaperTreeCompiler.kt:394-457`, lifecycle registration `PaperCommands.kt:248-252` | 5 | - |
| 2 | Velocity support | Y (`cloud-velocity`) | Y (module, v4 RC bug #123) | P (primitives) | Y, primitives native, rest string: `VelocityCommands.kt:102-110`, `VelocityTreeCompiler.kt` | 5 | - |
| 3 | Folia region-correct execution | N (no Folia code, e1) | N | P (basic, #686) | Y: `PaperCommands.kt:307` dispatches to the sender's context | 5 | - |
| 4 | Typed argument access, no casts | Y (`CommandContext.get`, Kotlin ext) | Y (method params) | P (`args["x"] as T`) | Y: `ArgumentHandle<T>` + `this[handle]`, `CommandContext.kt:33` | 5 | - |
| 5 | Suspend executors in plugin scope | P (opt-in module, `GlobalScope` default) | P (continuation, no scope) | N | Y: `CommandBuilder.kt:287`, cancelled with plugin `PaperCommands.kt:307` | 4 | - |
| 6 | Brigadier-native arg breadth (Paper) | about 12 mapped | 5 | 50+ via NMS | P: 17 of 37 Paper factories (`PaperArguments.kt:84-193`); missing list in gap 3 | 4 | see gap 3 |
| 7 | Primitive args with bounds | Y | Y (`@Range`) | Y | Y: `CommandBuilder.kt:130-160` | 5 | - |
| 8 | Enum argument | Y (`EnumParser`) | Y (auto) | P (`MultiLiteral`, custom) | **missing**: only `choice(Map)` (`CommandBuilder.kt:185`); no `enum<T>()` | 5 | `inline fun <reified E : Enum<E>> enum(name, ignoreCase = true, display: (E) -> String = ...)` |
| 9 | Duration, size and number-suffix args | Y (`DurationParser`) | N | N | Y and better: `duration` (`ArgumentType.kt:195`), `amount` BigDecimal `AmountArgument.kt:1-31` | 3 | - |
| 10 | Entity, player, selector args | Y (selectors where Brigadier maps) | N | Y | Y: `PaperArguments.kt:86-114`; resolves on sender thread | 5 | - |
| 11 | Locations and block positions | Y | N | Y (`LocationArgument`, 2D) | P: `blockPosition`, `position` only; no column, rotation, `centerIntegers` (`PaperArguments.kt:118-124`) | 4 | `columnBlockPosition`, `columnPosition`, `rotation`, `angle` |
| 12 | Items and blocks | P | N | Y (predicates too) | P: `itemStack`, `blockState`; no `itemPredicate`, `blockPredicate` (`PaperArguments.kt:136-142`) | 4 | `itemPredicate(name): ArgumentHandle<ItemStackPredicate>` |
| 13 | Ranges (`1..5`) | P | via `@Range` | Y (`IntegerRange`) | **missing**: Paper's `integerRange`, `doubleRange` unused | 3 | `intRange`, `doubleRange` |
| 14 | Quoted, greedy, word strings | Y (`StringParser` modes) | Y | Y | Y: `ArgumentShape` WORD, QUOTABLE, GREEDY `ArgumentType.kt:37-56` | 5 | - |
| 15 | Flags and switches | Y (`-f`, `--flag value`, chaining) | Y (`@Flag`, `@Switch`) | N | Y: `Flags.kt:17-84`; but tree shows one opaque greedy string, so no client underline inside flags | 4 | native flag nodes by expansion, see gap 12 |
| 16 | Optional args and defaults | Y | Y | Y | Y: `optional()`, `optional(default)` `CommandBuilder.kt:236-247`; tail-only | 4 | dynamic default `optional { source -> ... }` |
| 17 | Suggestions: sync | Y | Y (`@Suggest`) | Y | Y: `suggests`, `SuggestionProvider` `CommandSpec.kt:169` | 5 | - |
| 18 | Suggestions: async | Y (`CompletableFuture`, suspend in Kotlin) | Y (Paper async tab, `BrigadierAdapter` async) | Y (`ArgumentSuggestions.stringsAsync`) | **missing**: `SuggestionProvider.suggest` is blocking and returns `List<String>` (`CommandSpec.kt:169-171`, `PaperTreeCompiler.kt:459-466`, velocity `:60-64`) | 5 | `fun interface SuggestionProvider { suspend fun suggest(ctx: SuggestionContext): Suggestions }` |
| 19 | Suggestion tooltips | P | N | Y | **missing**: `List<String>` only | 3 | `Suggestions { add("stone", tooltip = Component) }` |
| 20 | Permission per node, hides branch | Y | Y | Y | Y: `Requirement` `CommandSpec.kt:179-208`, applied per node `PaperTreeCompiler.kt:426-427` | 5 | - |
| 21 | Permission defaults (op, true, false) | P (Bukkit `default`) | P | P | Y: `PermissionCheck` descriptors with defaults (docs `commands.mdx` 56-58) | 4 | - |
| 22 | Contextual (world, gamemode) requirement and resend | N | N | P (`updateRequirements`) | Y: `PaperCommands.kt:287-291` follows context | 3 | - |
| 23 | Sender typing (player only, console only, entity, block) | Y (`senderType`, source mappers) | Y (`@NotSender`, actors) | Y (executor overloads) | P: `player {}` flag only (`CommandBuilder.kt:292`); `SenderKind` is data not type (`CommandSource.kt:40`); ADR-0009 promised a sealed sender type | 5 | `player { this: PlayerContext }`, `console {}`, `entity {}`, `proxyPlayer {}` with `player: Player` non-null |
| 24 | Multiple executors per node by sender | N (one handler, sender type) | via overloads | Y | **missing** | 3 | `executes { }` plus `player { }` on the same node, most specific wins |
| 25 | Cooldowns | P (`cloud-processors`, no releases, e1) | Y (`@Cooldown`, `CooldownHandle`) | N | Y: `Cooldown` `CommandMiddleware.kt:36-56`, pluggable store (experimental) | 4 | per-argument cooldown key, `bypass` permission |
| 26 | Confirmation | P (`cloud-processors`, e1) | N | N | Y: `Confirmation` `CommandMiddleware.kt:98-124` | 3 | confirm that echoes parsed values: "Reset 14 homes? repeat /home reset" |
| 27 | Rate limit, max concurrency | N | N | N | **missing**; ADR-0009 lists rate limits | 2 | `rateLimit(5, per = 10.seconds)` |
| 28 | Middleware pipeline | Y (pre and postprocessor) | Y (`Hooks`) | N | Y: `CommandMiddleware` `:18-20`, double-proceed guard `CommandSpec.kt:151-164` | 4 | add post-hook (`afterRun`) and `onError` hook |
| 29 | Exception and error handler customisation | Y (`ExceptionController`) | Y (`ExceptionHandler`) | P | P: one-size `CommandResult` + `CommandMessages` (`CommandContext.kt:94-107`, `CommandDispatcher.kt:184-230`); no per-exception or per-command handler | 3 | `onError<IllegalStateException> { reply(...) }` |
| 30 | Captions and i18n | Y (`CaptionRegistry`, MiniMessage formatter) | Y (`Translator`) | N | P: one global `CommandMessages` set, no per-locale (docs: "no per-command or per-locale set", `commands.mdx` ~178) | 4 | `CommandMessages.localised(Translations)`, resolved from `Audience` locale |
| 31 | Generated help | Y (`MinecraftHelp`, paginated, clickable) | P (`Help.paginate`, relations) | P (`withHelp`, issue #157) | P: `help()` lists runnable forms (`CommandBuilder.kt:274-284`, `CommandSpec.kt:24-48`); no per-argument or per-branch description, no pagination, no click-to-suggest, no registry-wide `/help` | 5 | `describe("amount", "Coins to send")`, `help { paginate(8) }`, `sculk.commands().helpIndex()` |
| 32 | Descriptions on nodes | Y (`RichDescription`) | P (#33 open) | Y | P: only the command root `description` (`CommandBuilder.kt:62`) | 4 | `literal("give") { description = ...}`, `argument.describe(...)` |
| 33 | Registration without a server (unit test) | P (undocumented) | N | P (MockBukkit toolkit, primitives only) | Y and unique: `CommandDispatcher` `CommandDispatcher.kt:21-56` + `FakeCommandSource`; conformance test on real Paper `integration-tests/commands/CommandsPlugin.kt` | 5 | typed test DSL, see ideas |
| 34 | Tab-complete dry run in tests | N | N | N | Y: `CommandDispatcher.suggest` `:59-69` | 4 | - |
| 35 | Annotation frontend | Y (`cloud-annotations`, reflection) | Y (primary API) | P (experimental processor) | **missing**: ADR-0009 says "optional annotation frontend"; none exists | 3 | KSP-generated spec builder, see gap 9 |
| 36 | Dependency injection into handlers | P | Y | N | N: executors reach services via `sculk` in context (`CommandsPlugin.kt:95`) | 2 | `this.service<T>()` |
| 37 | Aliases | Y (not suggested, cloud-minecraft #5) | Y | Y | Y: `literal(name, aliases)` `CommandBuilder.kt:96`; spec aliases | 4 | - |
| 38 | Namespaced labels (`plugin:cmd`) | P (bugs #45) | P (bug #52) | Y (#367) | Y via Paper registrar `PaperCommands.kt:251` returns namespaced labels | 3 | - |
| 39 | Runtime (un)registration, reload | P | P | P (Folia #686, #210) | P: Paper registers once at enable (`PaperCommands.kt:282` refuses later); Velocity any time `:54-65`; unregister at disable `:261-274` | 3 | `register` returning `SculkHandle` for dynamic commands via Paper `Commands` on reload event |
| 40 | Brigadier fidelity of optional/flag red-underline | Y | N | Y | P: flags and non-native types are one string node; invalid values underline only after submission, not as you type (e.g. `duration`, `amount`, `choice`) | 5 | gap 2 |
| 41 | Paper `/help` and `HelpMap` integration | P | N | Y | P: description passed to registrar `PaperCommands.kt:251`; custom topics removed on unregister `:271`; no usage text in `/help <cmd>` | 3 | publish `usage()` as Paper `HelpTopic` |
| 42 | Command docs generation | N | N | N | **missing** (ADR-0009 promises "documentation command reference generated from the spec") | 4 | `./gradlew generateCommandDocs`, see ideas |

## Top 15 gaps, ranked

Ranking weighs adoption risk (what makes a developer choose Cloud or CommandAPI instead), user-visible quality, and fit with
Sculk's design (typed, data-first, Brigadier-native).

1. **Async suggestions with tooltips (matrix 18, 19).** Every serious competitor has them; Sculk's `SuggestionProvider` blocks the
   Brigadier thread and returns bare strings. Database-backed suggestions (homes, warps, offline players) are the commonest
   real command feature. Make it `suspend`, run it in the plugin scope, cancel on disconnect, cache per prefix. Sketch:
   ```kotlin
   val home = word("home").suggests { ctx ->           // suspend, SuggestionContext
       homes.of(ctx.source.uniqueId).forEach { add(it.name, tooltip = text("<muted>${it.world}")) }
   }
   ```
   Paper side: `SuggestionsBuilder` plus `CompletableFuture` already exists at `PaperTreeCompiler.kt:459-466`; use
   `scope.future` and `Message` tooltips (`MessageComponentSerializer`). Velocity: `suggestAsync` is supported by the API.

2. **Client-side validation for non-native types (40).** `duration`, `amount`, `choice`, `flags`, bounded strings travel as plain
   strings, so players get no red underline and no inline error as they type (`PaperTreeCompiler.kt:433-457`,
   `Converted` at `:472-494`). Paper's `CustomArgumentType.Converted` already lets the server validate during `parse`, which
   is what shows the underline in the client when the command is sent as a suggestion request. Make `Converted` throw during
   `listSuggestions` too, and add a `validate-as-you-type` path: during suggestion, run `type.parse` on the partial token and
   attach the error as a tooltip. For `choice` and enum, use the registered-words approach: expand to a literal subtree
   (`literal` per value) when the set is small (at most 50) so the client validates natively, falling back to the string type.
   This is the single feature that makes a Sculk command feel as native as `/gamemode`.

3. **Close the Paper argument catalogue (6, 11, 12, 13).** Sculk exposes 17 of Paper's 37 `ArgumentTypes`. Missing and cheap
   (each is one `paper(...)` line): `columnBlockPosition`, `columnPosition`, `rotation`, `angle`, `axes`, `blockPredicate`
   (`blockInWorldPredicate`), `itemPredicate`, `hexColor`, `style`, `signedMessage`, `scoreboardDisplaySlot`,
   `namespacedKey`, `integerRange`, `doubleRange`, `heightMap`, `objectiveCriteria`, `entityAnchor`, `templateMirror`,
   `templateRotation`, `resourceKey`. Also expose `finePosition(centerIntegers)`, `time(minTime)`, and offer
   `onlinePlayer` without a selector (`playerName`) for `@a`-hostile commands. Add a conformance test that fails when Paper adds
   a factory Sculk lacks (reflect over `ArgumentTypes` in `scanPaperApi`, the repo already has the tooling).

4. **Typed sender contexts (23, 24).** ADR-0009 promised a sealed sender type. Today `player { }` only checks the kind and the
   body still sees `CommandSource`, so `source.platformSender as Player` is the norm. Provide receiver types so the body is
   compile-time safe and the sender/executor split of `/execute as` is explicit:
   ```kotlin
   player { reply("Hello ${player.name}") }          // PlayerContext: player: Player (Paper) / com.velocitypowered Player
   console { ... }
   entity { entity.world }                            // Paper only
   ```
   Allow `player {}` and `console {}` on one node (most specific wins). Keep `executes {}` as "any sender".

5. **Enum and registry-typed arguments for plugin authors (8).** `enum<GameType>("type")` with display names, suggestions, case
   folding, per-constant permission and description. Today only `choice(Map)` exists (`CommandBuilder.kt:185`), which forces
   every plugin to write the map. Add `enum`, `choice` from a `Registry`/`Iterable`, and `dynamicChoice { source -> map }` for sender-dependent
   choice (permission-filtered worlds, kits).

6. **Help system v2 (31, 32, 41).** Add `describe(...)` on literals and arguments, a `help { }` block that paginates,
   makes entries clickable (`ClickEvent.suggestCommand`), filters by permission (already done), and shows argument types and
   descriptions. Add a registry-wide `/help`-style index, and register the generated usage as Paper `HelpTopic` so
   `/help <cmd>` is complete. Cloud's `MinecraftHelp` is the bar; Sculk already has the tree so this is pure presentation. All
   text goes through `CommandMessages`, so it localises (gap 8).

7. **Auto-generated "did you mean" and error context.** Lamp 4.0 ships ranked suggestions for mistyped literals; Brigadier
   gives only "Unknown or incomplete command, see below for error". Sculk already controls `CommandMessages.unknownCommand`
   and `Incomplete`; on a miss at a literal position, compute edit distance against the visible children and reply with
   `Did you mean /eco give?`. Also include the failing argument's position (a marker under the bad token, like vanilla's
   `<--[HERE]`). Cheap, visible and unmatched on Paper outside Lamp.

8. **Per-locale captions (30).** `CommandMessages` is one global set (`CommandContext.kt:94-107`). Resolve per-sender locale from
   `Audience.pointers` (`Identity.LOCALE`), taking a `Translations`/`CommandMessages` provider, with the built-in English set
   plus a bundled `de`, `es`, `fr`, `pt-BR`, `ru`, `zh-CN` pack for the framework's own messages. Cloud and Lamp both localise;
   in Minecraft servers with international players this is a frequent request.

9. **Annotation frontend through KSP, not reflection (35).** ADR-0009 lists an optional annotation frontend that never
   shipped. Lamp's popularity is annotation ergonomics. A KSP processor that emits a `CommandSpec` builder (zero runtime
   reflection, `kotlin-reflect` is banned by the build) would give Java developers and "annotation people" a path without
   giving up typed handles:
   ```kotlin
   @Command("pay") class Pay { @Executes fun pay(@Player sender: Player, @Arg target: Player, @Range(min = 0.01) amount: Double) }
   ```
   Importance 3 because the DSL is already good for Kotlin; do it after 1-8, but decide now since it shapes `CommandSpec`.

10. **Exception handling per type and per command (29).** Executors that throw show the generic message
    (`CommandResult.Error`). Add `onError<E>` on the builder, and a registry-wide handler list, with the `fail` path kept for
    expected errors. Cloud's `ExceptionController` and Lamp's `ExceptionHandler` set expectations. Also let `fail` accept a
    translatable key so outcomes localise.

11. **Typed command-test DSL and golden snapshots (33, 34).** Sculk already has the only server-less path; make it great (details
    in "Innovative ideas"): `assertThat(dispatcher).run(steve, "pay Alex 25").replied("Sent 25.0 coins to Alex.")`,
    `suggests("pay ").contains("Alex")`, `tree().matchesGolden("pay.tree")`.

12. **Native flag nodes (15, 40).** Today flags are one greedy `String` node (`CommandBuilder.kt:212-233`, `Flags.kt:29`). For
    commands with at most about 5 flags, expand to optional literal subtrees when unambiguous so the client suggests
    `--silent` natively and underlines a bad one, keeping the parse-in-Sculk path as fallback (the ADR-0009 consequence says
    "where the tree stays unambiguous"). Also accept `--amount=5` and `-n5`, and let flags have descriptions and permissions
    (`flag("silent").permission("x.silent")`).

13. **Dynamic and sender-aware optional defaults, optional in the middle (16).** `optional { source -> source.name }` and
    `optional(default)` that adapts (self-targeting `/heal [player]` is the pattern in every plugin; docs sample does
    `this[target] ?: source.name`, `commands.mdx` 92-98). Support an optional argument before a required one by compiling sibling
    branches as ADR-0009 says; the builder rejects it today (`CommandBuilder.kt:391-398`).

14. **Registration after startup on Paper and reload story (39).** `register` after the first lifecycle event throws
    (`PaperCommands.kt:282`). That is correct for the tree but makes dynamic features (custom per-world commands, config-defined
    aliases, user-defined kits) impossible; those are common in premium plugins. Offer `commands.registerDynamic(spec)` that
    re-fires registration through Paper's reload handler or `Commands.register` on the live `LifecycleEvent`, plus
    `updateCommands()` for affected players, plus a config-driven alias mechanism (`aliasesFrom(config.path)`).

15. **Rate limit, per-argument cooldown keys, bypass permission (25, 27).** Add `rateLimit`, cooldown keys by argument
    (`cooldown(30.seconds, key = target)` so spamming one target is limited, not the sender globally), and
    `studio.sculk.cooldown.bypass.<command>` permission. Persisted cooldown store is already an interface
    (`CooldownStore`, `CommandMiddleware.kt:64`); promote it from experimental and ship a `sculk-data` implementation.

Candidates considered and left off the list: Minestom or Fabric backends (out of scope, ADR-0022), DI (matrix 36, a service
lookup in `CommandContext` is enough), CLI (Lamp issue #164), Bedrock/Geyser actor types (Lamp 4.0 has them; revisit with
`sculk-floodgate`).

## Innovative ideas no competitor has

1. **Typed command testing with real Brigadier fidelity.** `CommandDispatcher` is a custom interpreter checked against Paper by a
   conformance suite (`integration-tests/commands/CommandsPlugin.kt`, 29 inputs). Add `sculk-testkit` assertions: `CommandTest`
   with `run`, `suggest`, `usage`, `tree`; time travel with `FakeClock` (`cooldown`, `confirm` already take it); and a *tree
   snapshot* (`assertTreeMatches("pay.tree")`) that prints the compiled Paper tree as text so a Brigadier-fidelity regression
   fails in CI without a server. CommandAPI's toolkit needs MockBukkit and throws `UnimplementedMethodException` beyond
   primitives (e1); Cloud has no documented test path.

2. **Generated help pages and docs from the same spec.** The docs site already renders commands; ADR-0009 promised a
   "documentation command reference generated from the spec". Ship a Gradle task `generateCommandDocs` in `sculk-gradle-plugin`
   that loads the plugin's specs and emits MDX/Markdown/JSON: usage lines, argument types with `expected` text, permissions
   with defaults (from the permission descriptors), cooldowns, aliases, examples taken from tests. One source of truth for
   `/help`, the website, and the Paper `HelpTopic`.

3. **LLM-friendly command manifest.** Emit `commands.json` (and an `llms.txt` fragment) with a stable schema: name, description,
   argument types, constraints, permission nodes, side effects tag (`destructive`, `reads`, `writes`), required confirmation,
   required context. Useful for in-game assistants, Discord bots (`sculk-discord`), MCP servers that run server commands, and
   for support staff. It is a few lines over `CommandSpec.root`; nobody else has a typed tree rich enough to export this
   faithfully (Cloud's tree is runtime-only).

4. **Permission and tree audit.** Because requirements are data (`Requirement.checks`, `CommandSpec.kt:191`), a `sculk doctor`
   check can list every node a default player can reach, every command with no permission, every permission with a default of
   `true` on a destructive (`confirm`) command, and permission nodes that are declared but never referenced. `sculk-doctor`
   exists; this is a new rule set. No framework offers a "who can run what" matrix without running a server.

5. **Same spec to slash-command, Discord, and web.** A `CommandSpec` is platform-neutral; a Discord `sculk-discord-jda` adapter
   could turn it into slash commands (choice, enum, ranges, autocomplete from `SuggestionProvider`) and `sculk-web` into a
   REST route table for admin panels. Lamp has a Discord module but not from one tree shared with Minecraft.

6. **Fuzz and property tests built in.** `CommandInputFuzzTest.kt` already fuzzes the reader. Expose a
   `CommandTestKit.fuzz(spec)` that generates valid inputs from the tree (using each type's bounds) and asserts "never throws,
   never runs twice, never runs an unauthorised branch", so plugin authors get the same robustness check for free.

7. **Safe-by-construction defaults other frameworks leave open.** `textComponent` strips click and hover events
   (`PaperArguments.kt:154-183`), values never parse as MiniMessage, executors cancel with the plugin, cooldowns state their
   anti-spam limit. Add a lint (`./gradlew verifyCommands`) that fails the build when a `greedy` argument feeds into a
   command with no permission, when a destructive-named literal (`reset`, `delete`, `wipe`, `clear`) lacks `confirm`, or when a
   permission string is a raw node instead of a descriptor.

8. **Live "explain" for admins.** `/sculk command explain /pay Alex 0` prints how the input was matched: chosen path,
   each argument's parse result, which requirement hid a branch, and which middleware stopped it. The dispatcher already knows
   (`Match.Invalid/Incomplete/Unknown`, `CommandDispatcher.kt:171-179`); exposing it removes the usual "why does my command
   say unknown" support burden.

## What Sculk already does better

- **Server-less execution that a conformance suite proves equals the real thing** (`CommandDispatcher.kt`,
  `CommandsPlugin.kt` runs 29 inputs against Paper and the interpreter and fails on any difference). No competitor has this.
- **Folia-correct execution context by default**: `PaperCommands.kt:307` starts the executor in the sender's region or the global
  region for the console; Cloud and Lamp have no Folia handling and CommandAPI's is "basic".
- **Structured concurrency**: executors are `suspend`, run in the plugin scope and are cancelled when the plugin disables
  (Cloud defaults to `GlobalScope`, Lamp has no scope, CommandAPI has no suspend).
- **No NMS and no per-version modules**: only public `ArgumentTypes`, so a Minecraft update does not need a framework release
  (CommandAPI ships one per Minecraft version).
- **Hostile-input robustness**: `isUnquotedChar` mirrors Brigadier's reader exactly (`ArgumentType.kt`), numbers reject `1e3`,
  `NaN`, `+5`, hex; there is a fuzz test and a Lincheck test for middleware races
  (`CommandMiddlewareLincheckTest.kt`).
- **Security defaults**: `textComponent` strips interaction (`PaperArguments.kt:154`); MiniMessage values only as unparsed
  placeholders; wall-clock-free cooldown on a monotonic fake-able clock; async profile lookup so one player cannot stall a region
  (`PaperCommands.kt:348-353`).
- **Permissions as first-class data**: descriptors with defaults, contextual checks that resend trees, per-branch hide, one
  `Requirement` type reused by help, Paper and Velocity (`CommandSpec.kt:179-208`). Competitors check raw strings.
- **Builder validation**: duplicate words, optional ordering, greedy-then-anything, name collisions throw at declaration
  (`CommandBuilder.kt:301-319`, `Draft.checkOptionalChain`); Cloud finds many of these only at registration or runtime.
- **Duration and exact `amount` (BigDecimal, `1.5k`)** arguments, not found in Lamp or CommandAPI; middleware that is
  reentrancy-safe (`CommandSpec.kt:156-163`).
- **One shipped tested example**: docs snippets are lifted from tests that run on every build.

## Recommended sequence

1. Async suggestions with tooltips (gap 1), the Paper catalogue (3) and enum (5): one wave, all additive, ABI-safe with
   `updateKotlinAbi`.
2. Typed senders (4) and per-node descriptions + help v2 (6): small breaking changes to `CommandBuilder`; do before 6.0 ships
   since `player {}` semantics change. `SuggestionProvider` change (1) is source-breaking too: do it in the same window.
3. Validate-as-you-type and native flags (2, 12): compiler-level, no DSL change.
4. Test DSL, doc and manifest generators, audit rules (11 and ideas 1-4): tooling wave with `sculk-gradle-plugin`.
5. Localisation (8), error handlers (10), "did you mean" (7): messages wave.
6. KSP annotations (9) last; it only needs the spec to stay stable.
