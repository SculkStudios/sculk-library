# Review: core, coroutines, text, config and commands (pre-6.0)

Read-only review of the core platform modules at `dev` a16c930d: sculk-core, sculk-coroutines, sculk-paper,
sculk-velocity, sculk-text, sculk-placeholders, sculk-config, sculk-config-admin, sculk-commands,
sculk-commands-paper, sculk-commands-velocity, sculk-permissions, sculk-registry and the matching testkit fakes.
Nothing was built or run; every finding comes from reading source and docs. `SECURITY.md`, the `<module>/api/*.api`
dumps, `Flags.kt`, `CommandReader.kt`, `AmountArgument.kt`, `VelocityTreeCompiler.kt` and most of `FakeExecutor.kt` were
not read in full, so treat those areas as unreviewed rather than clean.

Effort: S under half a day, M one to three days, L more. Breaking: whether the change alters a committed public
signature or behaviour (so needs `updateKotlinAbi` and a note in `API_POLICY.md` terms). Before 6.0 ships the
marker is "breaking for the ABI dump", not for users, so most "yes" items are cheap now and expensive after.

## 1. Executive summary

Overall: the foundation is unusually disciplined for a pre-release. `SculkResult`, the ownership-based
execution contexts, the immutable `CommandSpec` plus test interpreter, and the comment-preserving config are all
better than what Lamp, Cloud or Configurate give a plugin author out of the box. The problems are mostly seams
between modules written at different times: three spellings of "default text", two time types, two ways to declare
every argument, defaults that silently ignore the configured `Text`/clock, and a few places where the docs promise
something the code does not do.

Top 10, ranked by value over effort:

1. **Commands: `cooldown`/`confirm` ignore the dispatcher's `CommandMessages`, `Text` and clock** (S, no). They use
   defaults and the system clock, so a plugin that localises its command messages still shows English cooldown text,
   and tests with `FakeClock` cannot drive a cooldown. A correctness and testability bug on a headline feature.
   `CommandBuilder.kt:259-272`, `CommandMiddleware.kt:35-138`.
2. **Commands: hard-coded English in compiled trees** (S, no). `PaperTreeCompiler` `Converted.invalid` builds its
   own message instead of going through `CommandMessages`; the same class of bug as item 1.
3. **Alias handling: validated after build, and the guide claims case-insensitivity the code does not give**
   (S, no). `CommandBuilder.kt:43`, `docs/.../guides/commands.mdx`. A wrong doc promise on the first thing users
   write; fix the code or the sentence, and validate at declaration.
4. **One spelling of "the default `Text`"** (S, yes). `Text.DEFAULT` vs `Text()` is used interchangeably across 30+
   call sites (`Ping.kt:22`, `Doctor.kt:38`, `VelocityPacks.kt:44`, `PaperResourcePacks.kt:47` versus
   `Dialogs.kt:60`, `Entities.kt:197`, `CustomItems.kt:77` and others). `Text()` allocates a new expansion cache per
   call and `Text.withGlyphs` drops a custom MiniMessage. Pick `Text.DEFAULT` everywhere, make the constructor
   default delegate to it.
5. **Config cannot register contextual serializers** (M, no). `YamlDecoder.kt:34` and `YamlEncoder.kt:50` hard-wire
   `EmptySerializersModule`, so `Duration`, `UUID`, `Locale`, `Path` and `Key` fields need a hand-written
   `@Serializable(with=)` per field. `migrate/config.mdx:235` tells users to "use a kotlinx.serialization
   serializer" without saying it must be per-field. Add `ConfigOptions.serializers` and ship the standard set.
   Biggest DX gap against Configurate's `TypeSerializerCollection`.
6. **`onUnknownKey` is a silent no-op by default** (S, behaviour). `ConfigOptions.kt:37`, `ConfigLoader.kt:33`. A
   typo'd key in `config.yml` is ignored with no log. Default should log one warning per key with its line, which the
   decoder already tracks (`YamlDecoder.kt:227`).
7. **`Success` is a `data class`** (S, yes). `SculkResult.kt:16`. Data-class `copy`/`componentN` become permanent
   ABI on the type every module returns; `Capability` states are plain classes. Make it a plain `class` with
   `equals`/`hashCode`/`toString` before the dump freezes.
8. **PlaceholderRegistry has six near-duplicate registration methods and a cacheSize-squared relational cache**
   (M, partly yes). Collapse to one `register(spec)` plus thin helpers; bound the relational cache by entries.
9. **Time types: `java.time.Duration` in `task/Tasks.kt` (`cron`, line 16 import) and `FakeClock.kt:6`, `kotlin.time.Duration`
   everywhere else** (S, yes). One public duration type per surface, and `ConfigFile.watch` takes raw millis.
10. **Velocity `ListenerBoundEvent` handler never unregistered; `VelocityEvents.await` continuation risk** (M, no).
    `VelocityRuntime.kt` (`SculkVelocity.attach`), `VelocityEvents.kt`. Lifecycle leak on a platform where plugins
    can be reloaded, and the one place the ownership rule is not honoured.

Quick wins (S, no): items 1, 2, 3, 6, the duplicated result/log block in `VelocityCommands.kt:96-97`, the three unused
imports in `PaperCommands.kt:14,16,30`.

## 2. API consistency

| # | Where | Why it matters | Suggested change | Effort | Breaking |
| --- | --- | --- | --- | --- | --- |
| A1 | `Text.DEFAULT` (`Text.kt:100`) vs `Text()` (30+ sites, see item 4) | Two spellings, different cache identity; `Text()` per call defeats the shared expansion cache. | `Text.DEFAULT` as the one default; deprecate nothing, just change defaults. | S | yes (default arg values are in the dump) |
| A2 | `Tasks.kt:16` (`java.time.Duration` for `cron`) vs `kotlin.time.Duration` in `repeating`/`delayed`/`Debouncer`; `FakeClock.kt:6` | Callers convert for one function of five. | `kotlin.time.Duration` everywhere public; keep `java.time` only at the platform edge. | S | yes |
| A3 | `Tasks.kt`: `repeating`, `delayed`, `cron`, `batches`, `Debouncer`, `Throttler` order their parameters differently (period/initial/context/scope) | Named args hide it, positional calls break when moving between them. | Fix an order: `(every, initialDelay, context, block)`; check each in review. | S | yes |
| A4 | `ConfigFile.watch` (`ConfigFile.kt:119-121`) takes an `Executor` defaulting to `Runnable::run` and a millis value | Everything else in the platform takes an `ExecutionContext`/`SculkScope`; the default runs the user callback on the file-watcher thread. | `watch(scope: SculkScope, debounce: Duration = 250.milliseconds, context: ExecutionContext = Global)`; keep the `Executor` overload internal. | M | yes |
| A5 | `Arguments.kt:17-73` vs `CommandBuilder.kt:125-193` | Each built-in argument is declared twice, once as a value and once as a handle-returning builder method, with duplicated defaults. | Implement the builder methods as `argument(name, Arguments.x(...))` one-liners (already half true) and keep `Arguments` the only place with ranges and defaults. | S | no |
| A6 | `PaperCommands.kt:155` and `VelocityCommands.kt:213`: `commands(text, messages)` | First-call-wins on Paper: a second `commands()` with different `messages` is silently ignored. | Throw (programmer error) or return the existing registry and log; document in KDoc. | S | no |
| A7 | `SculkPaperPlugin` / `Sculk.attach` vs `SculkVelocityPlugin` / `SculkVelocity.attach` | Parallel but not identical shape; `attach` owners differ in what they register for close. | Share an abstract `PlatformBootstrap` contract in sculk-core; verify close order with a testkit assertion. | M | no |
| A8 | `PermissionResolver` is duplicated: `VelocityPermissions.kt:426-434` and `FakePermissions.kt` carry the same resolution loop | Two copies of Bukkit-style default/children resolution will drift; the fake is meant to model the real thing. | Move the loop into `sculk-permissions` as the one implementation both call. | S | no |
| A9 | Registration returns: `SculkHandle` from events/permissions, `Unit` plus `scope.resources.onClose` in `VelocityCommands.kt:64`, `own(SculkHandle.once(::unregister))` in `PaperCommands.kt:63` | Same job, three idioms; `onClose` hides the handle from the caller. | Always return the handle and own it in the scope (`resources.own`). | S | no |

## 3. Duplication, dead code, over-exposure

| # | Where | Finding | Change | Effort | Breaking |
| --- | --- | --- | --- | --- | --- |
| D1 | `PaperCommands.kt:14,16,30` | Three unused imports (the only ones found by a scripted scan of in-scope modules). ktlint evidently does not flag them. | Delete; enable `no-unused-imports` if it is off. | S | no |
| D2 | `VelocityCommands.kt:96-97` | Result handling and log call appear twice. | Extract one private function. | S | no |
| D3 | `PlaceholderRegistry.kt` | Six registration methods differing in value type and relational/non-relational; every one repeats key validation, `scope.resources.own` and cache wiring (`:55`, `:83`). | One internal `install(spec)` and thin public overloads. | M | partly (overloads stay) |
| D4 | `PlaceholderRegistry.kt` relational cache | Bounded by `cacheSize` per axis, so up to `cacheSize^2` entries. | Bound by total entries, or document the square. | S | no |
| D5 | `PaperEvents.kt` / `VelocityEvents.kt` private `report` helpers | Same "catch, log, continue" wrapper in both. | Share in sculk-core or sculk-coroutines. | S | no |
| D6 | `CommandMiddleware.kt:144` `Sweeper` plus `MemoryCooldownStore` sweep | Two sweepers (cooldowns and confirmations) with the same period logic. | One `ExpiringMap`. | S | no |
| D7 | `Text.kt:126-137` `BoundedCache` | Evicts `keys.firstOrNull()`, that is insertion order, not least-recently-used. A hot template inserted early is evicted first. | `LinkedHashMap(accessOrder=true)` under the lock, or document FIFO. | S | no |
| D8 | `Registries.kt` `isTagged` | Casts rather than using the typed API; one of the few unchecked casts in scope. | Check what type the Paper API returns and use it directly. | S | no |
| D9 | Public surface: `CommandMessages` (`CommandContext.kt:85`) has English defaults baked into the constructor | Public class whose defaults are policy. See section 4/5. | Keep public, move defaults into `CommandMessages.DEFAULT`. | S | yes |

Over-exposure was not exhaustively checked against the `.api` dumps (not read). `BuiltinArgument` is referenced from
public signatures only through `ArgumentType`, which is right; `Sweeper` and `senderKey` are private. The test
accessors `trackedSenders` (`CommandMiddleware.kt:51`, `:118`) are `internal`, which is the correct level.

## 4. CLAUDE.md rule violations

CLAUDE.md is mostly respected; there are no `!!`, `runBlocking` or `GlobalScope` hits in the code read. What
does break a rule:

| # | Rule | Where | Detail | Change | Effort | Breaking |
| --- | --- | --- | --- | --- | --- | --- |
| R1 | "Every interface a consumer calls ships a fake in sculk-testkit; fakes refuse what they cannot model" | `FakeCooldownStore.kt` exists, but the real `cooldown(...)` never takes it (item 1) so the fake is unreachable from the builder. | Thread the store/clock from the dispatcher into the middleware. | S | no |
| R2 | "Templates are trusted; values enter MiniMessage as unparsed/component placeholders" | `PaperTreeCompiler` `Converted.invalid` builds a message from a Brigadier error string; check it uses `unparsed`. Not verified. | Confirm and add a test with `<red>` in the error text. | S | no |
| R3 | "SculkResult for fallible I/O and user input; throw only for programmer error" | `SculkScope.launch` throws when closed (correct: programmer error). `Success` as data class is not a rule break but see item 7. `CommandBuilder` alias validation at `:43` throws after the whole tree is built, mixing user-visible and programmer errors. | Validate at declaration. | S | no |
| R4 | "Every public declaration carries exactly one stability marker" | The build enforces this; not rechecked. `Cooldown` is `@SculkExperimental constructor` (`CommandMiddleware.kt:35`) while the class around it is stable: acceptable but unusual, call it out in `API_POLICY.md`. | None. | - | no |
| R5 | "Every world-touching API states the execution context" | `delayTicks` falls back to `Async` (`SculkExecution.kt:221`) when the context has no tick source. The KDoc should say so, since a caller asking for a region delay may land off-thread. | KDoc plus a test. | S | no |
| R6 | "Comments state an invariant... no history, no narration" | Not systematically checked. The comments read in config and commands comply. | - | - | - |

## 5. Correctness smells

| # | Where | Smell | Suggested change | Effort | Breaking |
| --- | --- | --- | --- | --- | --- |
| C1 | `CommandBuilder.kt:259-272`, `CommandMiddleware.kt:35` | `cooldown`/`confirm` use `CommandMessages.DEFAULT` and the system clock (item 1). | Pass the dispatcher's messages and `SculkClock`. | S | no |
| C2 | `CommandMiddleware.kt:138` `senderKey` | Falls back to `"$kind:$name"` for non-player senders: two console-like senders with the same name share a bucket. Probably intended; document. | KDoc. | S | no |
| C3 | `Text.kt:76` `withGlyphs` | Builds a new `Text` and drops a custom `MiniMessage` instance. | Copy all fields; add a test. | S | no |
| C4 | `ClickCallbacks.kt:119-121`, `:154` | `create` registers into `live`, then `scope.onClose`; if the scope is already closed between the two, the entry leaks until `purge`. | Register the close hook first, or check `closed` and undo. | S | no |
| C5 | `VelocityRuntime.kt` `SculkVelocity.attach` | `ListenerBoundEvent` handler is never unregistered. | Own an unregister handle in the scope. | S | no |
| C6 | `VelocityEvents.kt` `await` | A continuation may resume after scope close; verify cancellation unregisters the listener and does not resume twice. | Test with a `FakeExecutor` closed mid-await. | M | no |
| C7 | `ConfigOptions.kt:37` | Unknown keys ignored by default (item 6). | Log a warning. | S | behaviour only |
| C8 | `ConfigAdmin.kt:85, 94-102, 181-190, 199` | The config editor commits and refreshes through several code paths; the failure branches at `:94-102` and `:181-190` differ in what they tell the player. Not traced end to end. | Route all failures through one `fail(player, failure)`. | M | no |
| C9 | `SculkExecution.kt:221` | See R5. | - | S | no |
| C10 | `PaperCommands.kt:155` | First-call-wins `commands()` (A6). | Throw on mismatch. | S | no |
| C11 | `commands.mdx` aliases | Docs say aliases are case-insensitive; Brigadier literals are case-sensitive and the code lower-cases nothing that was read. | Lower-case at declaration, or fix the sentence. | S | no |

## 6. DX versus competitors

### 6.1 Commands (Lamp, Cloud, CommandAPI, ACF)

Where Sculk wins: the tree is data (`CommandSpec`), so `CommandDispatcher` plus `FakeCommandSource` test a command
without a server; none of Lamp, Cloud or ACF give that. Typed `ArgumentHandle<T>` avoids Lamp's reflection and ACF's
string contexts. Middleware (`Cooldown`, `Confirmation`) are built in; Cloud needs a preprocessor.

Where it trails:

- Lamp has first-class suspend handlers and `@HandleException` mapping of a thrown type to a message. Sculk has
  coroutines but no per-command exception to message mapping beyond `SculkResult`.
- Lamp localises by `#{key}` messages; Sculk takes one `CommandMessages` object in English with no locale argument.
- CommandAPI ships dozens of Minecraft argument types; Sculk has a small set (`PaperArguments.kt`), probably enough
  for 6.0 but undocumented as a list.

Before:

```kotlin
command("pay") {
    val target = player("target")
    val amount = amount("amount")
    cooldown(5.seconds)        // English text, system clock, ignores dispatcher messages
    execute { /* ... */ }
}
```

After (same call site, the fix is in the wiring; plus the opt-in localisation):

```kotlin
val commands = runtime.commands(
    text = text,
    messages = CommandMessages.fromTranslations(translations), // keys: command.cooldown, command.usage, ...
)
command("pay") { /* ... */ cooldown(5.seconds) }              // now localised and clock-driven
```

### 6.2 Config (Configurate)

Where Sculk wins: comments survive a rewrite, failures carry file path, key path and line, `ConfigConflict` handles
two writers, and `Secret` redacts. Configurate needs hand-written transformations for each of those.

Where it trails: no `TypeSerializerCollection` equivalent (item 5), no `ConfigurationReference` style "latest value
plus error stream" (you call `watch` with callbacks), and watch runs on the watcher thread by default.

Before (today: one adapter per field):

```kotlin
@Serializable data class Cfg(@Serializable(with = DurationSerializer::class) val timeout: Duration)
```

After:

```kotlin
val cfg = SculkConfig.load<Cfg>(path) {
    serializers { contextual(Duration::class, HumanDurationSerializer) } // also UUID, Locale, Path, Key built in
    onUnknownKey = ConfigOptions.warn(logger)
}
```

### 6.3 Text (MiniMessage / Adventure)

Strong: the trusted-template rule is enforced by the API shape (`render(template, vararg values)` builds unparsed
placeholders), which MiniMessage itself does not do. `Translations` plugs into `GlobalTranslator`/`Translator`. The
gap is that `Translations.render(key, locale, ...)` (`Translations.kt:47`) takes a `Locale` explicitly, so call sites
need a `Player.locale()` that the commands module does not supply from the source: sketch
`ctx.render("shop.bought", "item" to name)` resolving the source locale itself.

### 6.4 Permissions (LuckPerms API style)

Declaring permissions as a `PermissionGroup` object is nicer than string nodes. Missing: a way to ask "does this
offline UUID hold X" (LuckPerms' `UserManager.loadUser`), which is outside the scope of a neutral module and should
stay an integration. Say so in the guide rather than leaving users to look for it.

## 7. Docs gaps

| # | Gap | Where | Change | Effort |
| --- | --- | --- | --- | --- |
| G1 | Alias case-insensitivity claim contradicts code (C11). | `docs/src/content/docs/guides/commands.mdx` | Fix one side. | S |
| G2 | `PermissionResolver` and `Violations` appear in no guide (grep found no mention). | `guides/permissions.mdx` | Short section on resolution order and a `Violations` example. | S |
| G3 | `fromEnvironment` and `withoutInteraction` are in no guide. | `guides/config.mdx` | Add under "Placeholders" and "Testing". | S |
| G4 | `CommandMessages` customisation exists only in `migrate/commands.mdx`. | `guides/commands.mdx` | Move to the guide, link from migrate. | S |
| G5 | Per-field serializers are the only extension point and are only mentioned in a "not like Configurate" bullet (`migrate/config.mdx:235`). | `guides/config.mdx` | Worked example, then update after item 5. | S |
| G6 | `delayTicks` falling back to Async (R5). | `concepts/execution.mdx` | One sentence. | S |
| G7 | No list of built-in command argument types. | `guides/commands.mdx` | Table generated from `Arguments` and `PaperArguments`. | S |

## 8. What is already good

- `SculkResult` and the five-kind `SculkFailure` are small and consistent; nothing in scope hid an exception in a
  catch-all that was read.
- The `SculkExecutor` contract (refusal is `IllegalStateException`, dispatchers abandon on `sculk-abandoned`) is
  documented and matched by `FakeExecutor`, which is rare.
- `ResourceScope`/`SculkHandle` give one cleanup idiom; 48 `own`/`onClose` calls across modules and the exceptions
  are few (C4, C5, A9).
- `CommandSpec` as immutable data with a test interpreter is a real differentiator over Lamp, Cloud and ACF.
- Config error messages (`YamlDecoder.kt`) carry key path, line and the received text, with `Secret` redaction and a
  YAML 1.2 decimal regex that rejects `NaN`/hex (`YamlDecoder.kt:177`).
- Permission default and children semantics are documented precisely (`guides/permissions.mdx`) including the
  operator edge case.
- The test-name and comment style rules are followed in the files read.
- Explicit-API plus stability markers means every item above that is "breaking: yes" is still cheap today.

## 9. Suggested order of work

1. One PR for the S/no items: 1, 2, 3, 6, D1, D2, C3, C4, C5, G1-G4, G6.
2. One ABI PR before 6.0 for the S/yes items: 4, 7, 9, A3, D9, run `updateKotlinAbi` once.
3. Separate PRs for item 5 (serializers), item 8 (placeholders) and A4 (`watch` signature).
4. Re-run this review against the unread files listed at the top once those land.
