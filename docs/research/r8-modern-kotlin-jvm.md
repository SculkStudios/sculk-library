# R8: Modern Kotlin and JVM for Sculk Studio 6

Read-only audit at `dev` 08e5ed98 (2026-12-08). Nothing was compiled or run; counts are from `grep` over
`sculk-*/src/main/**/*.kt` (about 74,000 lines, about 80 modules with Kotlin; 6 Java files, all in
`sculk-maven-plugin`). Kotlin facts come from the kotlinlang.org pages cited in section 1. JDK facts come from
the OpenJDK release pages and JEPs from memory and were **not re-fetched** in this session; verify the JEP
numbers before quoting them in an ADR.

## Summary

- The code base is already in good shape: no function over 160 lines, 15 over 60, no `!!`, no `values()`
  outside Java enums, comments almost never narrate history, `data object` used 42 times, `SculkResult`
  is the one result type, I/O already goes through bounded dispatchers.
- Features Kotlin 2.0-2.5 add that Sculk uses **zero** times: guard conditions, context parameters, explicit
  backing fields, name-based destructuring, `kotlin.uuid.Uuid`, `kotlin.time.Clock`/`Instant`, the
  return-value checker, `@MustUseReturnValues`. Of these only the **return-value checker** is a real win.
  The others are near-zero payoff here (section 3 says why).
- The best readability gains are structural, not syntactic: `ItemSpec` (52-field hand-written
  `equals`/`hashCode`), `PaperScene` (750 lines, one class), ktlint-mangled conditions (`if (x ==\n null\n)`),
  a duplicated `Recording` resolver with drifted semantics, 45 hand-written `catch (CancellationException)`
  rethrows, and untyped tick counts (62 `Long`/`Int` parameters).
- Kotlin 2.5.0: upgrade, on a branch, behind three gates (section 2). Do not merge the Renovate PR blind.
- Java interop: keep "Kotlin first" (REBUILD.md); adopt a four-rule minimum policy (section 6).

## 1. Feature table

Sources: [2.0](https://kotlinlang.org/docs/whatsnew20.html), [2.1](https://kotlinlang.org/docs/whatsnew21.html),
[2.2](https://kotlinlang.org/docs/whatsnew22.html), [2.3](https://kotlinlang.org/docs/whatsnew23.html),
[2.4](https://kotlinlang.org/docs/whatsnew24.html), [2.5](https://kotlinlang.org/docs/whatsnew25.html),
[2.5 compatibility guide](https://kotlinlang.org/docs/compatibility-guide-25.html),
[name-based destructuring blog, May 2026](https://blog.jetbrains.com/kotlin/2026/05/the-road-to-name-based-destructuring/),
[ktlint releases](https://github.com/pinterest/ktlint/releases), [Dokka releases](https://github.com/Kotlin/dokka/releases).

### Kotlin language and compiler

| Feature | Stable in | Use in Sculk? | Where / why |
| --- | --- | --- | --- |
| K2 compiler, smart-cast gains | 2.0 | Already | n/a |
| Guard conditions in `when` (`is X if cond ->`) | 2.2 (preview 2.1) | Yes, narrowly: 6 sites | Section 3 item 9. Needs no flag on 2.4. Caution: a guarded arm does not count toward exhaustiveness, so sealed `when` statements gain an `else` they do not have today. |
| Non-local `break`/`continue` | 2.2 | Opportunistic | `ConfigField.kt:87` already uses `else -> ... else continue`. No sweep. |
| Multi-dollar interpolation | 2.2 | No | No JSON/shell templates in strings; `"$"` count is interpolation, not literals. |
| Context parameters | 2.4 (except context arguments and callable references, still experimental) | Not yet | 0 uses. They would replace the `ExecutionContext`/`SculkScope` receivers threaded through APIs, but that is an ABI break across every public signature. Candidate for 6.1 on `@SculkExperimental` surface only. |
| Explicit backing fields | 2.4 (experimental in 2.3) | No | 0 `private val _x` patterns exist; nothing to simplify. |
| Name-based destructuring `(val a, val b)` | 2.5 in `only-syntax` mode, per the 2.5 page. The destructuring doc and a search result still described it as experimental, so **verify before relying**. | No | 40 positional `val (a, b) =` sites, mostly `Pair` and `Map.Entry`. Wait for ktlint 2.x (support landed in 2.0.0-ALPHA-4) and the Kotlin 2.7 plan. |
| `data object` | 1.9 | Already | 42 uses. 5 plain nested `object`s in sealed hierarchies still print as `Foo@1a2b`: `ChatFilters.kt:31`, `ItemModels.kt:135,141`, `BoardEngine.kt:33`, `FakeNetwork.kt:129`. |
| `@JvmInline value class` | 1.5 | Yes, more | 7 uses. Section 3 item 6 (ticks, channel names, permissions). Full value classes (`-Xfull-value-classes`) are experimental in 2.5: ignore. |
| Unused return value checker, `@MustUseReturnValues`, `@IgnorableReturnValue` | Experimental 2.3-2.4. **Stable in 2.5.0, on by default in `check` mode** | **Yes, top item.** | Section 3 item 1. Note the annotation is plural: `@MustUseReturnValues`. `-Xreturn-value-checker=check|full`; Gradle DSL `returnValueCheckerMode` (2.5, needs `@OptIn(ExperimentalKotlinGradlePluginApi::class)`). |
| `-Xwarning-level`, `-Wextra` | 2.1-2.2, experimental/opt-in | Maybe | `-Wextra` enables `UNUSED_VARIABLE`-class checks; cheap to try after the checker lands. |
| `-jvm-default=no-compatibility` | Stable flag since 2.2 | Try | 135 public interfaces. Drops `DefaultImpls` and bridges from published bytecode. Changes the ABI dumps, so do it with `updateKotlinAbi`. Pre-2.2 Kotlin consumers would lose the bridges, which does not matter for a 6.0 API. |
| `-Xconsistent-data-class-copy-visibility` | Default behaviour in current Kotlin | Moot | 0 `data class ... private constructor` in main sources. |
| Lambdas via `invokedynamic` | 2.0 default | Already | Do not use `-Xlambdas=class`. |
| Companion extensions and `companion {}` blocks | **Experimental** in 2.5 (a search snippet said stable; the 2.5 page says experimental) | No | Would remove the need for `@JvmStatic` (generated as static members) and fix Java call sites, but experimental. Revisit at 2.6. |
| Collection literals, `@IntroducedAt`, `returnsResultOf` contract | Experimental (2.4) / `@IntroducedAt` stable 2.5 | No | n/a |
| Rich errors / union types | Not found in any 2.0-2.5 page fetched | No | Not researched beyond that. `SculkResult` stays. |

### Kotlin stdlib and coroutines

| Feature | Stable in | Use in Sculk? | Where |
| --- | --- | --- | --- |
| `Enum.entries` | 1.9 | Already (no `values()` in Kotlin enums) | The 5 `.values()` hits are Java/Adventure types: `ItemComponents.kt:84,162,179`, `Registries.kt:67`, and `WorldRules.kt:41` (`GameRule.values()`, Bukkit's `GameRule` is a class with `values()`; leave). |
| `kotlin.uuid.Uuid` | 2.4 (V4/V7 generators still experimental) | Boundary only | 848 `UUID` mentions are `java.util.UUID` because every Bukkit/Velocity API takes it. Use `Uuid.parseHexDashOrNull(...).toJavaUuid()` at the 3 parse sites (`PathParam.kt:50`, `ArgumentType.kt:171`, `ConfigSerializers.kt:118`) to drop `runCatching` and the length-36 workaround. Verify `toJavaUuid` is stable on 2.4 before use. Not worth a sweep. |
| `kotlin.time.Clock`, `kotlin.time.Instant` | 2.3 | No | `SculkClock.now(): java.time.Instant` is Java-friendly and the whole JVM ecosystem is on `java.time`. Revisit only if the project goes multiplatform. |
| `kotlin.time.Duration`, `TimeSource.Monotonic` | 1.x | Already (153 uses), with gaps | 9 raw `System.nanoTime()` sites bypass `SculkClock.monotonicNanos()`; see item 8. |
| `HexFormat` / `ByteArray.toHexString()` | 2.2 | Yes | 6 sites hand-roll `joinToString("") { "%02x".format(it) }`: `DriverSupport.kt:111`, `MigrationScript.kt:30`, `PackDescriptor.kt:20`, `Json.kt:221`, `DoctorReport.kt:138`, plus `VelocityPacks.kt` already uses `java.util.HexFormat`. |
| `kotlin.io.encoding.Base64` | 2.2 | No | 4 sites use `java.util.Base64`, which is fine. |
| `AutoCloseable.use`, `buildList`/`buildMap`/`buildString` | 2.0 / 1.6 | Already (71 uses) | n/a |
| kotlinx.coroutines 1.11.0 | n/a | Already current | Changes between 1.10 and 1.11 were **not** verified here. `limitedParallelism(n, name)` is used and compiles, so the repo is on the naming-capable API. |

### JVM

JVM 21 bytecode with `-Xjdk-release=21` means a JDK 22+ API is a compile error, so each row says what it takes.

| Feature | JDK | Verdict | Where |
| --- | --- | --- | --- |
| Virtual threads (JEP 444) | 21 final | **Use now, narrowly** | Blocking I/O that is not pooled and is not guarded by `synchronized`. See section 4: `ConfigWatcher` is the only clear win. JDBC stays on `Dispatchers.IO.limitedParallelism(pool size)`: on 21 a virtual thread pins its carrier inside `synchronized`, which MySQL and MariaDB drivers use, and Hikari already bounds concurrency. |
| Sequenced collections (JEP 431) | 21 final | Use now, carefully | `getFirst/getLast/removeFirst/removeLast` are 13 and 59 uses. They compile against the JDK 21 API, so they are fine on the 21 floor. **`list.reversed()`**: with JDK 21 on the classpath Kotlin resolves `List.reversed()` to the JDK member, a live view, not the stdlib copy. 0 uses today; add it to `ArchitectureCheck` so it stays 0. Use `asReversed()` or `toList().asReversed()`. |
| Pattern matching for `switch`, record patterns (JEP 440/441) | 21 final | n/a in Kotlin | Kotlin `when` covers it. For Java interop, `sealed interface` hierarchies are exposed as Java sealed types, so Java 21 consumers can `switch` over `SculkResult` today. |
| `HttpClient` | 11+ | Already | `DiscordHttp.kt:38` uses `sendAsync(...).await()`; `UpdateChecker.kt:137` builds a client with timeouts. |
| Records | 16+ | No | Kotlin `data class` is enough; `@JvmRecord` is not used and not needed. |
| Scoped values (JEP 506) | 25 final | **Not with JVM 21 bytecode** | The 5 `ThreadLocal`s (`Menus.kt:227`, `Frames.kt:63,70`, `CacheSigning.kt:56`, `ValkeyCache.kt:108`) stay. Coroutine context is the right carrier in suspend code anyway. |
| Stream gatherers (JEP 485) | 24 final | Not with 21 bytecode | Kotlin `Sequence`/`windowed`/`chunked` cover the need. |
| FFM API (JEP 454) | 22 final | Not with 21 bytecode | No native-call need identified. |
| Structured concurrency (JEP 505) | 25, still preview | No | kotlinx.coroutines is the structured-concurrency layer here. |
| Virtual-thread pinning fix for `synchronized` (JEP 491) | 24 | Informational | Makes the 233 `synchronized` blocks harmless under virtual threads on 24+, but the floor is 21, so write as if pinning exists. |
| Compact object headers (JEP 519), AOT cache (JEP 483, 514, 515), generational ZGC | 24/25 / 21 | Server-side flags, not code | Worth a line in `PERFORMANCE.md` for server owners; no source change. |
| Multi-release JAR | n/a | Not now | ADR-0003 already rejected it. Revisit only if a JDK 25 API gives a measured win in a hot path (REBUILD "internals tier" rule). |

## 2. Upgrade to Kotlin 2.5.0 (released 2026-12-02): yes, on a branch

Why: the return-value checker is stable and is the best correctness feature available to a library whose API
is built on a result type that is easy to drop. 2.5 also drops language versions 2.0 and 2.1 (irrelevant) and
is the compiler ktlint 2.0.0 is built on.

Gates, in order. Do not merge until each passes:

1. **Return-value checker versus `allWarningsAsErrors`.** On 2.5 the checker is on by default in `check`
   mode, which warns on ignored results of marked APIs (most of the stdlib). `sculk.jvm` makes every Kotlin
   warning an error, so the upgrade can fail the build on dropped stdlib results the first time. Plan: on the
   branch, set `returnValueCheckerMode = Disabled`, upgrade, get green, then adopt per item 1.
2. **Tooling.** ktlint 1.8.0 (the repo's pin, `languageVersion` 2.0) predates 2.5; ktlint **2.0.0** shipped on
   07 Dec, built on 2.5, with new Maven coordinates (`io.github.ktlint.core`) and an Analysis API
   dependency, so the ktlint-gradle plugin must support it. Dokka 2.3.0 is the latest release; no source says
   it reads 2.5 metadata, so run `dokkaGenerate` on the branch. The ABI validation is Kotlin's own
   experimental `abiValidation`; run `checkKotlinAbi` and expect either no diff or a metadata-only diff.
3. **Build tooling.** Kotlin 2.5 lists Gradle 8.14 through 9.8.1 as fully supported; the wrapper is 9.9.1, so expect
   Gradle-side deprecation noise, not Kotlin errors. `kotlin-dsl` embeds Gradle's own Kotlin, separate from
   the project's 2.4.21, but `build-logic` also depends on `kotlin-gradle-plugin`, `kotlin-allopen` and
   `kotlin-serialization` from the catalog; bump all three and `kotlin-metadata-jvm` (used by tooling) with
   the same `kotlin` version, and run `:build-logic:build` first.

Other 2.5 risks from the compatibility guide, all source-level: `T::class` on an unbounded reified `T` becomes
`KClass<T & Any>` (19 `reified` sites in main; grep `T::class.java` and add explicit types if a call
breaks), inference changes that can alter inferred public types (watch the ABI dump), and "plugin applied
more than once" is now an error (declare Kotlin once in the root with `apply false`).

**Consumer-facing decision to make while upgrading.** Published jars carry the compiler's metadata version,
and Kotlin reads at most one version ahead. Compiling with 2.5 (no `-language-version` is set today) means a
plugin author on Kotlin 2.3 cannot compile against Sculk. Pick a floor, write it in `COMPATIBILITY.md`, and
enforce it with `languageVersion`/`apiVersion` in `sculk.jvm`. This is a product decision; I did not pick one.

## 3. Modernisation plan, ranked by readability gain over churn

Counts are over main sources. "Churn" is files touched and ABI impact.

| # | Change | Gain | Churn | Count and examples |
| --- | --- | --- | --- | --- |
| 1 | **Adopt the return-value checker** (`check` on 2.5, then `full` per module, `@IgnorableReturnValue` on builders and `onSuccess`/`onFailure`) | High: a dropped `SculkResult` is a swallowed failure | Medium; grows with the number of ignored results the first run finds | 1,287 `SculkResult` mentions, 162 public `suspend fun`. Enable `check` first, then `full` module by module starting with `sculk-data`, `sculk-network`, `sculk-config`. |
| 2 | **Collapse `ItemSpec`'s state into one private data class**; `equals`/`hashCode` come from it, the 52 `= builder.x` lines become one copy | High: 52 fields now appear in four places (property, builder, `equals`, `hashCode`); a new field is silently left out of one | 1 file, no ABI change | `ItemSpec.kt:82-420`, `equals` 303-359, `hashCode` 362-420. Keep the cached `hash` and the cheap-first compare. |
| 3 | **Stop ktlint-mangled conditions**: extract a named `val` | Medium: `if (channelName ==\n null\n)` reads as an error | Tiny, 39 sites, 17 of them single-token wraps | `ChatEngine.kt:234,258`, `ValkeyCaches.kt:144`, `Commands.kt:235,290`, `MessageValidator.kt:241,368`, `ItemSpec.kt:463`, `PackValidator.kt:29`, `VaultUnlockedBackend.kt:44`, `ProtocolLibBackend.kt:255`. |
| 4 | **One cancellation-safe wrapper instead of 45 hand-written rethrows** | Medium: each is 4 lines; a missing rethrow is a real bug class | Low-medium | 45 `catch (x: CancellationException)` (`sculk-data` 5, `sculk-network` 4, `sculk-web` 3, `sculk-network-valkey` 3, `sculk-cache` 3). `SculkResult.catching` is already `inline`, so suspend calls work inside it, but it has only 16 users against 81 `catch (Exception/Throwable)`. |
| 5 | **Deduplicate `Recording` TagResolver and the six `onPlayer`/`writes` helpers** | Medium; also removes a semantic drift | Low | `Huds.kt:312` records a tag only if `resolve` returned non-null; `PaperScene.kt:731` records it whenever `has(name)`. Same class, different rule. `onPlayer`: `PaperChat.kt:220`, `PaperClickCallbacks.kt:100`, `Dialogs.kt:227`, `Menus.kt:478`, `Npcs.kt:208`, `Huds.kt:307,453`. `writes`: `Huds.kt:449,611`. Move to `sculk-paper`'s `OwnerTasks`. |
| 6 | **Split `PaperScene` and `Huds.kt`** | Medium | Medium, internal classes only | `PaperScene.kt` is one 700-line class (~60 members: animation, chunk-awaiting, per-viewer text, follow). `Huds.kt` (619) holds `Huds`, `PlayerHud`, `PaperSink`, `BoardSink`, `NameBoards`: one type per file. `ProtocolLibBackend` (604) and `PacketEventsBackend` (572): move the `containers`/`wrappers` encode tables (123 and 109 lines, `ProtocolLibBackend.kt:303`, `PacketEventsBackend.kt:328`) into their own file. |
| 7 | **Value classes for untyped numbers and names** | Medium | High (public ABI) | 62 `xTicks: Long/Int` params (`sculk-effects` 15, `sculk-scenes` 13, `sculk-paper` 9, `sculk-coroutines` 7): add `@JvmInline value class Ticks`. Strings that are really names: 13 `channel`, 8 `permission`, 24 `node`, 15 `namespace` public params. Do `Ticks` and `ChannelName` only; the rest is churn for little. Java callers see mangled names for value-class params, see section 6. |
| 8 | **Route time through `SculkClock`** | Low-medium (testability) | Low | `System.nanoTime()` at `Huds.kt:217,305`, `MigrationRunner.kt:135,169`, `CanvasRegionData.kt:68,74`, `PaperResourcePacks.kt:155,157`; `System.currentTimeMillis()` at `MigrationRunner.kt:168`, `PacketEventsBackend.kt:450`, `FakeDatabase.kt:115`. `Huds.now()` could be `TimeSource.Monotonic.markNow()` with `elapsedNow() / 50.milliseconds`. |
| 9 | **Guard conditions where a `when` arm is `is X -> if (c) ...`** | Low | Low | 6 real candidates: `EntityLayout.kt:98-102` (constant-subject `when`, no exhaustiveness issue), `DisplayWriter.kt:59-61`, `PaperScene.kt:496-498` and `SceneRules.kt:57-58` (sealed subjects: adding a guard needs an `else`, which loses the exhaustiveness check, so **leave these**). Net: change `EntityLayout` only. |
| 10 | **`data object` for the 5 plain `object` arms** | Low | Trivial | Files listed in section 1. |
| 11 | **`toHexString()` for 6 hand-rolled hex joins** | Low | Trivial | See stdlib table. |
| 12 | **Replace hand-built JSON in the health endpoint** | Low, but it is an injection edge: names are not escaped | Trivial | `WebDispatcher.kt:154-161` builds JSON with `append`. Use the `kotlinx.serialization` `buildJsonObject` the module can already see (`UpdateChecker.kt:121` does). |
| 13 | **Virtual thread for `ConfigWatcher`** | Low | Trivial | Section 4. |
| 14 | **KDoc that restates the name** | Low | Mechanical | About 100 of 3,736 single-line KDocs (2.7%), mostly Gradle DSL: `SculkExtension.kt:50,53,56,123,128,241-256`, `SculkPublish.kt:66-105,152`, `ItemSpec.kt:655` ("Replaces the lore."). State a unit, a default, or delete. |
| 15 | **Naming: `*.testing` packages in published modules vs `sculk-testkit`** | Judgment call | High | 22 modules ship a `testing` package with 37 `Fake*` classes in main sources while CLAUDE.md says fakes live in `sculk-testkit`. Not a modernisation; flag for an ADR (ship-with-module is defensible because testkit would otherwise depend on every module). |

Things the user asked about that need **no** work: nested scope functions (14 same-line nests, all short and
readable), history-narrating comments (a grep for `previously|used to|no longer|formerly|legacy|TODO|FIXME`
found 6 hits, all describing current invariants), `Result` vs `SculkResult` (the only `kotlin.Result` is the
`resumeWith` override at `IntegrationGuard.kt:73`; 36 `runCatching` are all non-suspend probes or best-effort
cleanup, though `PluginCoroutines.kt:40,73` should be checked that they cannot swallow a cancellation),
`CompletableFuture` (28 mentions, all platform bridges: Paper `AsyncPlayerPreLoginEvent` cookies, Vault, Brigadier
suggestions, `HttpResponse.BodyHandler`), classes over 600 lines (only `ItemSpec.kt` 844, `PaperScene.kt` 752,
`Huds.kt` 619, `ProtocolLibBackend.kt` 604; files, not single classes, except `PaperScene`), and functions
over 60 lines (15; the genuine ones are `SculkPlugin.configureTasks` 153, `ApiReferences.scanClass` 107,
`JdaBackend.onEvent` 89, `RuntimeChecks.gameVersion` 85, `SculkPublish.register` 83, `PackValidator.validate` 82;
the two over 100 in the packet backends are `when` tables, not logic). The long-function scan is a
brace-matching heuristic; spot-check before acting.

Inconsistent naming noticed: package singular vs module plural (`sculk-items` / `studio.sculk.item`) is
consistent and fine; `Huds`/`Menus`/`Npcs` (plural facades) against `Chat`, `Effects`, `Dialogs` is not a
convention anyone can state; verbs for opening things split 21 `open`, 16 `show`, 11 `create`, 10 `send`, 9
`build`, 5 `start`, 5 `spawn` across public APIs. Write the verb rule into `API_POLICY.md` before 6.0
freezes it (suggestion: `open` for sessions the user sees, `show` for transient output, `create`/`build` for
values, `start` for lifecycle).

## 4. Concurrency review

Counts: `ConcurrentHashMap` 247, `Atomic*` 156, `synchronized` 233, `@Volatile` 111, `Mutex` 9,
`ReentrantLock/withLock` 8, `Thread(` 18. That is a lot of manual concurrency in a coroutine library, but
the state is held by platform callbacks (Bukkit events, packet threads), so it is justified, and Lincheck
tests exist (`sculk.lincheck`). Nothing to convert wholesale.

- **Virtual threads, use now:** `ConfigWatcher.kt:26-27,75` runs a platform polling thread plus a
  single-thread `ScheduledExecutor` for the debounce. `WatchService.take()` is a plain blocking call that
  parks a virtual thread cleanly, and `ConfigFile.kt:191` already has a scope, so the debounce can be a
  `delay(...)` in that scope: before, two threads and a `Future`; after, one virtual thread
  (`Thread.ofVirtual().name("sculk-config-watch-...").start { poll() }`) plus a cancellable `Job`.
  Daemon status is implicit for virtual threads.
- **Do not move to virtual threads:** JDBC (`JdbcDatabase.kt:64`, bounded by Hikari, `synchronized` pinning on 21),
  Valkey connects (`ValkeyCaches.kt:354`, `ValkeyTransport.kt:109` are one-shot), `WebDispatcher.kt:116`
  (`Dispatchers.IO + execution`, bounded by `requestTimeout`), `PaperExecutor.kt:37` (`limitedParallelism`
  gives the async context a fixed cap, which is a feature).
- **Coroutines where `java.util.concurrent` still sits:** `PaperResourcePacks.kt:155-157` busy-computes a deadline
  with `System.nanoTime()`; `PackHost.kt:236` wraps `InetAddress.getAllByName` in `CompletableFuture.supplyAsync(...).await()`
  where `withContext(Dispatchers.IO) { ... }` is shorter (same pool).
- **Reverse direction (coroutines where a primitive fits):** `Tasks.kt:149` uses a `Mutex` for a single-flight guard;
  fine.

## 5. Readability grades (15 files) and rewrites

A = nothing I would change; B = small local fixes; C = a structural change would help. Files I read fully are
marked **R**; the rest were read in the relevant region plus a member outline (**P**).

| File | Grade | Note |
| --- | --- | --- |
| `sculk-core/.../SculkResult.kt` (R) | A | Sealed result, KDoc states contract. `catching` is the model for item 4. `Success` hand-writes `equals`/`hashCode`/`toString`, which is right for a non-data variance-friendly class. |
| `sculk-core/.../time/SculkClock.kt` (R) | A- | `monotonicNanos(): Long` would be a `TimeSource` in a new design; leave. |
| `sculk-web/.../PathParam.kt` (R) | A- | See rewrite 5. |
| `sculk-config/.../ConfigWatcher.kt` (R) | B+ | Two threads where one virtual thread plus `delay` would do (section 4). |
| `sculk-data/.../JdbcDatabase.kt` (P, 100-280) | A- | Excellent comments (each states an invariant). Repeated `catch Cancellation; catch Exception` (`:142-148`, `:160-166`). |
| `sculk-packets-api/.../EntityLayout.kt` (P) | A- | Only the `when` guard (rewrite 4). |
| `sculk-scenes/.../DisplayWriter.kt` (P) | B+ | Fine; leave the `when` as is (guard would cost exhaustiveness). |
| `sculk-chat/.../ChatEngine.kt` (P, 225-320) | B- | `decide` is 50 lines with eight exits; the wrapped conditions at `:234,258` read as errors; `channelName: String?` and `signature: Any?` are the stringly/loosely typed parts. Rewrite 3. |
| `sculk-network/.../NetworkNode.kt` (P, 180-260) | B+ | Good; `sendFrame` has `timeoutMillis: Int` beside a `Duration`-based API (`settings.maxFrameAge`), and the hand-written cancel rethrow (`:208-212`). |
| `sculk-commands/.../CommandBuilder.kt` (P, 180-260) | B+ | `(group?.type as FlagsArgument)` at `:227` throws on a null `group` with an unhelpful message, and fully-qualified `java.util.UUID` / `net.kyori.adventure.key.Key` at `:189,192` should be imports. `declareFlag` mixes validation, tree surgery and declaration. |
| `sculk-web/.../WebDispatcher.kt` (P, 95-175) | B | `handle` and `run` are clear; `run` is rewrite 2; hand-built JSON at `:154-161` (item 12). |
| `sculk-packets-protocollib/.../ProtocolLibBackend.kt` (P, 296-370) | B- | `containers` is a 123-line `when` of builders, readable but should sit in its own file; `else`-less sealed match is good. |
| `sculk-presentation/.../Huds.kt` (P) | B | Five types in one file; duplicated `Recording`; `now()` bypasses the clock. |
| `sculk-scenes/.../PaperScene.kt` (P: outline, 485-500, 729-752) | C+ | One class, ~60 members and 8 mutable collections. The most "god object" file in the repo. I did not read lines 247-485 and 540-720 in full. |
| `sculk-items/.../ItemSpec.kt` (R: 82-150, 296-430) | C+ | Grade driven by the 52-field state. Rewrite 1. |

### Rewrite 1: `ItemSpec` state in one place

Before (`ItemSpec.kt:83-120, 303-359`, repeated for 52 fields):

```kotlin
public class ItemSpec private constructor(builder: ItemSpecBuilder) {
    public val type: Material = builder.type
    public val amount: Int = builder.amount
    // ...50 more
    override fun equals(other: Any?): Boolean { /* 56 lines of a == other.a && */ }
    override fun hashCode(): Int { /* 58 lines of 31 * result + a.hashCode() */ }
}
```

After (sketch; keep the cached hash and the cheap-field-first ordering by declaring cheap fields first):

```kotlin
public class ItemSpec private constructor(private val state: State) {
    private data class State(
        val type: Material,
        val amount: Int,
        // ...fields, cheap ones first
    )

    public val type: Material get() = state.type
    public val amount: Int get() = state.amount

    private var hash = 0   // same benign-race cache as today

    override fun equals(other: Any?): Boolean =
        this === other || (other is ItemSpec && (hash == 0 || other.hash == 0 || hash == other.hash) && state == other.state)

    override fun hashCode(): Int = hash.takeIf { it != 0 } ?: state.hashCode().also { hash = it }
}
```

`data class` equals compares in declaration order and short-circuits, so the "cheap first" intent survives.
Careful: `minimumAttackCharge` uses `sameFloat` (NaN-safe) today; keep a `Float` wrapper or compare bits.

### Rewrite 2: cancellation-safe `run` (WebDispatcher.kt:136-143)

Before:

```kotlin
private suspend fun run(route: Route, request: WebRequest): WebResponse = try {
    route.handler(request)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    report.report(SculkFailure.OperationFailed("answer $request with the handler of $route", error))
    problem(500, "Internal Server Error")
}
```

After (`catching` is `inline`, so `route.handler(request)` may suspend inside it):

```kotlin
private suspend fun run(route: Route, request: WebRequest): WebResponse =
    SculkResult.catching("answer $request with the handler of $route") { route.handler(request) }
        .getOrElse { failure ->
            report.report(failure)
            problem(500, "Internal Server Error")
        }
```

### Rewrite 3: ChatEngine.decide (ChatEngine.kt:234-240, 258-262)

Before:

```kotlin
val channel = if (channelName ==
    null
) {
    focused(sender.id)
} else {
    channel(channelName) ?: return Decision.Blocked("There is no channel $channelName.")
}
...
if (took >
    settings.slowFilter.inWholeNanoseconds
) {
```

After:

```kotlin
val channel = when (channelName) {
    null -> focused(sender.id)
    else -> channel(channelName) ?: return Decision.Blocked("There is no channel $channelName.")
}
...
val slowLimit = settings.slowFilter.inWholeNanoseconds
if (took > slowLimit) platform.warn("Chat filter ${entry.filter.javaClass.name} took ${took / NANOS_PER_MICRO} µs", null)
```

### Rewrite 4: guard on a constant-subject `when` (EntityLayout.kt:97-103)

Before:

```kotlin
when (entry.index) {
    FLAGS -> if (value is Byte) EntityField.FLAGS.forEach { set(it, value.toInt() and it.flagBit != 0) }
    CUSTOM_NAME_VISIBLE -> if (value is Boolean) set(EntityField.CUSTOM_NAME_VISIBLE, value)
    SILENT -> if (value is Boolean) set(EntityField.SILENT, value)
    NO_GRAVITY -> if (value is Boolean) set(EntityField.NO_GRAVITY, value)
}
```

After:

```kotlin
when (entry.index) {
    FLAGS if value is Byte -> EntityField.FLAGS.forEach { set(it, value.toInt() and it.flagBit != 0) }
    CUSTOM_NAME_VISIBLE if value is Boolean -> set(EntityField.CUSTOM_NAME_VISIBLE, value)
    SILENT if value is Boolean -> set(EntityField.SILENT, value)
    NO_GRAVITY if value is Boolean -> set(EntityField.NO_GRAVITY, value)
}
```

Behaviour is identical here because the `when` is a statement with no `else`.

### Rewrite 5: strict UUID parse (PathParam.kt:49-51)

Before:

```kotlin
if (segment.length != UUID_LENGTH) null else runCatching { UUID.fromString(segment) }.getOrNull()
```

After (verify `Uuid` and `toJavaUuid` are stable on the pinned compiler first):

```kotlin
Uuid.parseHexDashOrNull(segment)?.toJavaUuid()
```

`parseHexDashOrNull` accepts only the canonical 36-character form, which is exactly what the length check was
re-creating.

### Rewrite 6: duplicated `Recording`

Make one `internal class RecordingResolver` in a module both already depend on (check `MODULES.md`; `sculk-text` is the likely home) with the
`PaperScene` rule (watch before reading, so no change races past; record a name when `has(name)`), and delete
the `Huds` copy. Then add one test that pins the rule: the drift between "recorded when resolved non-null"
and "recorded when `has`" is the sort of thing that surfaces as a HUD that never refreshes.

## 6. Java interop policy

State today: 0 `@JvmStatic`, 0 `@JvmOverloads`, 0 `@JvmName`, 0 `@JvmField`. 162 public `suspend fun`,
85 public extension functions, 44 receiver-lambda parameters, 153 `kotlin.time.Duration` mentions, 357
`companion object`s, 7 value classes, 0 `@file:JvmName`. The only Java consumers tested are class-link checks
(`ThroughMaven.java` and its siblings). `REBUILD.md` fixes the stance: "Kotlin first ... No Java-parity
distortion." `Sculk.attach(plugin)` from a `JavaPlugin` is a supported flavour (ADR-0008), so a Java plugin can
start, but it cannot comfortably call most of the API.

What a Java caller hits today:

- **`suspend fun`** compiles to `Object f(args, Continuation)`: unusable.
- **`Duration`** (value class) parameters are name-mangled (`cooldown-LRDsOJo`) and take a `long` of encoded bits.
- **Companion members** need `Foo.Companion.bar()`.
- **Top-level functions** land in `FooKt` classes (`HudsKt`, `ItemSpecKt`).
- **Receiver lambdas** (`ItemSpecBuilder.() -> Unit`) become `Function1<ItemSpecBuilder, Unit>` and Java must `return Unit.INSTANCE`.
- **`SculkResult`** works: sealed interface, `Success.getValue()`, `SculkFailure` subtypes; Java 21 can `switch` over it.

Recommended policy: do not restructure the Kotlin API. Add four cheap, additive things, each only where a
Java plugin author would otherwise be blocked.

1. **Scope**: the "Java surface" is the entry points and the three things every plugin does: lifecycle
   (`Sculk.attach`), commands/events/menus registration, and config/data access. Everything else is
   Kotlin-only and the docs say so. Write this in `API_POLICY.md`.
2. **Async bridge for suspend entry points on the Java surface**: for each `suspend fun` on that surface add a
   non-suspend `fooAsync(...): CompletableFuture<SculkResult<T>>` using `scope.future { }`
   (`kotlinx.coroutines.future`, already a dependency: `PaperConnections.kt:9`). Target about 20-30 methods
   (data, cache, network, discord), not 162. Name them consistently (`*Async`), mark `@SculkStable`.
3. **Jvm annotations on the Java surface only**: `@JvmStatic` on companion factories that Java must call
   (`Sculk.attach`, `item(...)`, `Huds(...)`), `@JvmOverloads` on constructors and factories with default
   arguments, `@file:JvmName("Items")` on top-level files so Java sees `Items.item(...)` rather than `ItemSpecKt`.
   Kotlin 2.5's experimental `companion {}` blocks would make `@JvmStatic` unnecessary; do not wait for it.
4. **Duration and lambdas**: accept `java.time.Duration` overloads (`@JvmName("cooldownJava")`, 20 or so
   public sites that take `Duration`) only on the Java surface, and use `fun interface` rather than Kotlin function types for
   single-method callbacks (25 `fun interface`s exist already; extend that habit). Receiver-lambda DSLs stay
   Kotlin-only; give the Java surface a builder (`ItemSpec.builder(type).name(..).build()`), which
   `ItemSpecBuilder` nearly already is.

Add one compiled Java consumer to `integration-tests/consumers` that **calls** (not just links) the Java
surface: create an item, register a command, run a data call through the `Async` bridge. Without that test
the policy decays. Also set `-jvm-default=no-compatibility` only after checking no Java consumer relies on
`DefaultImpls`. Estimated effort: 2-3 days for 1-4 plus the test; the policy itself costs nothing.

## 7. Suggested order

1. Branch `chore/kotlin-2.5`: bump Kotlin, `kotlin-metadata`, ktlint and ktlint-gradle together; checker
   `Disabled`; green build; run Dokka and `checkKotlinAbi`. Decide the language-version floor.
2. Items 3, 10, 11, 12 (an hour; one commit each module group).
3. Item 2 (`ItemSpec`) and item 5 (`Recording`, `onPlayer`).
4. Item 1: checker `check`, then `full` per module.
5. Item 4 (cancellation wrapper), item 6 (splits), item 13 (`ConfigWatcher`).
6. Item 7 (`Ticks`) only with the ABI-break window before 6.0 closes; items 8, 9, 14 opportunistically.
7. Java policy rules 1-4 plus the calling consumer test, before the 6.0 API freeze.

## 8. What this audit did not do

No build, test, or Gradle run. No JDK page was re-fetched; JEP numbers are from memory. Coroutines 1.10 and
1.11 release notes were not read. Rich errors were not found in any Kotlin 2.0-2.5 page and were not
researched further. Dokka and ABI-plugin compatibility with 2.5 is unverified. The long-function and
KDoc-restatement counts come from heuristic scripts. `PaperScene.kt`, `ProtocolLibBackend.kt` and
`PacketEventsBackend.kt` were read only in part.
