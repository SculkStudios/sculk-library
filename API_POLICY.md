# API Policy

## Stability markers

Every public type and member carries exactly one marker.

| Marker | Promise | Allowed changes within a major version |
| --- | --- | --- |
| `@SculkStable` | Source and binary compatible across all 6.x releases. | Additive only: new members with defaults, new types, new overloads that do not change resolution. |
| `@SculkExperimental` | May change in any minor release. Consumers opt in with `@OptIn`. | Anything, recorded in the changelog. |
| `@SculkInternal` | Not API. Excluded from the `.api` dump and from documentation. | Anything, silently. |

An unmarked public symbol fails the build.

## Platform metadata (designed, not built)

The design: where a symbol depends on the platform, it also declares that dependency, so the
documentation and the compatibility report can be generated rather than written.

| Annotation | Meaning |
| --- | --- |
| `@SinceMinecraft("1.21.4")` | Native support begins at this version. Older versions follow the capability's documented fallback. |
| `@Platforms(PAPER, FOLIA, CANVAS)` | Where the symbol is available. Absence means every platform. |
| `@Requires(ExecutionKind.ENTITY)` | The ownership a caller must hold. Absence means any thread. |

None of these annotations exists. Until they do, each docs page carries the same facts in its
frontmatter (`module`, `since`, `runs`, `support`; `DOCS_ARCHITECTURE.md`), and the Gradle plugin's
compatibility report reads Paper API use from the compiled classes. The annotations would be
informational for the compiler.

## Ownership

Four shapes, and no others in public API:

- A platform-bound service (menus, dialogs, NPCs, worlds, recipes) is reached through the runtime,
  `X(runtime)`, cached per runtime. It lives as long as the runtime.
- A capability that may be missing (an integration such as LuckPerms or Vault, a packet backend, a
  surface drawn over one) is a lowerCamel function named for what it gives, `luckPerms()`,
  `packets(runtime)`, `packetBoards(runtime)`, returning `SculkResult<T>`. It takes the runtime when
  the adapter acts for the calling plugin (registers a listener, an expansion or a task); one that
  only reads a process-wide upstream takes none, so a neutral module stays neutral.
- A resource a plugin opens (database pool, cache, Valkey connection, network node, web server,
  Discord bot, pack host, update checks) comes from `X.open(scope: SculkScope, settings, ...)`: the
  owning scope first, then the settings, then collaborators such as an engine, a transport or a log.
  It returns a `SculkHandle` the scope owns: it closes with the scope at the latest and may be
  closed earlier. A collaborator passed to `open`, such as a `NetworkTransport`, belongs to the
  handle `open` returns. Neutral modules take a `SculkScope`, never a platform runtime, a bare
  `CoroutineScope` or a `ResourceScope`.
- A thing a service hands out (a recipe, a loot rule, a click callback, a chunk ticket, an NPC) is
  `service.verb(what, scope = this.scope)`: the arguments that describe it, then the scope that owns
  it, then a trailing lambda if any. A service reached through a runtime defaults the scope to the
  plugin's; one with no runtime (`TranslationFiles`, `PlayerViews`) takes it required, in the same
  place. It returns the `SculkHandle` subtype that undoes it.

## Naming

Verbs:

| Verb | Means | Returns |
| --- | --- | --- |
| `open` | A resource with a lifetime, the third ownership shape above. Never a screen. | `SculkResult<X>` where `X : SculkHandle` |
| `show` | Something a player sees: a menu, a dialog, a book, a HUD. | The session, or `SculkResult` when the content can be refused |
| `register` | Something added to a registry the server or a service keeps: recipes, translations, loot rules, click callbacks, item providers. | `SculkHandle` |
| `spawn` | An object in the world: an NPC, a scene, a display. | The object, which is a `SculkHandle` |
| `attach` | Behaviour bound to something that already exists: a board to a player, text to an entity. | `SculkHandle` |
| `find` | A lookup where absence is normal. | `T?`, null meaning absent; `SculkResult<T?>` when the lookup does I/O |
| `get` | A lookup where absence is a failure. | `T`, throwing for a programmer error, or `SculkResult<T>` when the key or the platform decides. Never `T?`, except `operator fun get`, which keeps `Map` semantics for index syntax |
| `require` | A precondition. | `T`, or throws `IllegalArgumentException` or `IllegalStateException` |
| `resolve` | Text or a reference turned into a live object, such as a world name into a `World`. | `SculkResult<T>`, the failure naming what was wrong |
| `parse` | Text turned into a value with no lookup. | `SculkResult<T>`; `parseOrNull` returns `T?` where the caller needs no message |
| `load` | I/O. | `SculkResult<T>` |
| `create`, `build` | A value, such as `ItemSpec.create`, or a persistent server object the result names (`Worlds.create`). Never something a scope owns. | The value |

A domain verb that says more than these is welcome (`Worlds.ticket`, `Entities.sit`,
`MapScreens.draw`); a generic one that says less is not.

Conversions follow the standard library: `toX()`, and `toXOrNull()` when the conversion can miss
(`StoredLocation.toLocationOrNull()`). A noun-named accessor (`channel(name)`, `npc(entity)`) reads a
property-like value and may return null; its KDoc says what null means. Caches keep the
`get`/`getAll`/`getIfPresent` vocabulary every JVM cache uses, where `get` loads on a miss.

Suffixes:

| Suffix | Means |
| --- | --- |
| `Spec` | An immutable definition, compiled to a platform object. |
| `Config` | The `@Serializable` file form of a spec or a section, edited by server owners, with `toSpec()` or `toSettings()`; or an object that reads and writes one value in a config section, with `read`, `write` and a `serializer` (`ItemConfig`, `ShapeConfig`, `RegionConfig`). |
| `Settings` | What `open` or a service factory takes. It may also be `@Serializable` when it holds nothing the file cannot. |
| `Options` | Optional per-call arguments. |
| `Ref` | A typed reference that is not closable, such as `ArgumentRef`. |
| `Limits` | Bounds a value or a request is checked against: sizes, counts, lengths and timeouts (`WebLimits`, `PackLimits`, `DiscordLimits`). Exceeding one is a refusal, never a truncation. |
| `Rules` | A set of rules: checks or decisions applied by id or priority (`HudRules`, `PackRules`), or the game rules a world keeps (`WorldRules`). |
| `Policy` | A choice of behaviour taken when something happens, or the one rule a family of values must meet (`RequiredPackPolicy`, `SecretPolicy`). |
| `Request` | One request, immutable: an incoming one handed to the handler that answers it (`WebRequest`, `PingRequest`, `SpawnRequest`), or one a client sends (`DiscordHttpRequest`). |
| `Handle` | A `SculkHandle` subtype with no better domain noun (`EffectHandle`, `GoalHandle`). Name the rest for what they are: `Seat`, `ChunkTicket`, `WebServer`. |
| `Bridge` | An integration whose upstream plugin is its identity (`LuckPermsBridge`). A capability several upstreams can serve takes the capability's name (`Economy`, `ClientVersions`). |
| `Fake`, `Recording`, `Tester` | An in-memory implementation, a capturing one, and a driver for tests. |

Services are named for the feature: plural when they manage many things (`Menus`, `Npcs`), singular
when they are the feature (`Chat`, `Loot`). A platform prefix (`PaperConnections`,
`VelocityConnections`) marks a service whose surface differs per platform.

No public type name appears in two published modules. When two meanings are real, the narrower one
takes its feature as a prefix (`DiscordCommandSpec` beside `CommandSpec`) or a more exact noun
(`RequestLimit` for the web server beside the command `RateLimit`, `EntityMeta` beside the
`EntityMetadata` packet). `@SculkInternal` tooling types are exempt. The two geometry vocabularies are
deliberate: `Vec3`, `Rotation` and `Transform` in `sculk-scenes` are `Float`, as display entities
store them; `Vec3d`, `Rotation3d` and `Transform3d` in `sculk-effects` are `Double`, as particle
paths need.

Time has two units. Wall-clock time is a `kotlin.time.Duration` (`timeout`, `clickCooldown`,
`warningTime`); no public name ends in `Millis` or `Seconds` except a field of a wire or file format
that is defined in that unit. Game time is counted in ticks: a span (a delay, a period, an interval,
a length) is an `Int` named `…Ticks` or `ticks`, and a running counter or a clock position is a
`Long`. Ticks are not a value class, because a value class in a signature mangles the JVM name and
Java can neither call nor implement it.

## Binary compatibility

`.api` dumps are committed for every published module. CI fails when the public surface changes
without a matching dump change. Reviewers treat an API diff with the same seriousness as an
implementation diff: a new line in a dump is a promise.

## Versioning

Semantic versioning on the artifact set as a whole. All `sculk-*` artifacts in one release share
one version and are published together; the BOM and version catalog pin that set.

| Change | Version bump |
| --- | --- |
| Removing or changing a `@SculkStable` symbol | Major |
| Changing a `@SculkExperimental` symbol | Minor |
| Adding stable API, raising a minimum platform version within a supported tier | Minor |
| Bug fix with no public surface change | Patch |

## Deprecation

A stable API is never deleted in the release that replaces it.

1. The replacement ships, marked stable.
2. The old symbol gains `@Deprecated(message, ReplaceWith(...), level = WARNING)` naming the
   exact migration. The changelog carries a before/after example.
3. It stays for at least two minor releases.
4. The level rises to `ERROR` for at least one further minor release.
5. It is removed in the next major release.

Experimental APIs may skip steps 3 and 4 but never step 2.

## Platform and Java

Published artifacts target JVM 21 bytecode. Raising that is a major change. Raising the minimum
supported Minecraft version within the 1.21 to 26.x range is a minor change announced one minor
release in advance. Dropping a platform is a major change.

Sculk is Kotlin first; the Kotlin API is never bent for Java. A small Java surface is kept usable
from a plain `JavaPlugin`, and a Java consumer in `integration-tests/consumers` calls it:

- **Scope.** `Sculk.attach`, `ItemSpec.builder`, and the database through `Database.openAsync`,
  `connectionAsync`, `migrateAsync` and `Sqlite.file`. Commands, events, menus and the rest are
  Kotlin DSLs, and repositories need kotlinx.serialization entities: a Java plugin uses Paper's own
  APIs there, and their KDoc promises nothing for Java.
- **Suspending calls** on the surface have a non-suspending twin named `…Async` that takes the
  owning `SculkScope` and returns `CompletableFuture<SculkResult<T>>`; cancelling the future cancels
  the work.
- **Annotations.** `@JvmStatic` on object and companion entry points, `@JvmOverloads` where defaults
  matter, and `@file:JvmName` on a file of top-level entry points when the name does not collide
  with a type of the package (`Items.item(...)`, not `ItemSpecKt.item(...)`).
- **Time.** A surface member taking a `kotlin.time.Duration` has an overload of the same name taking
  a `java.time.Duration` and no defaults; the two never clash, as the value class mangles the first.
- **Builders** stand in for receiver lambdas, which Java can only call by returning `Unit.INSTANCE`.

## Internals tier

`sculk-internals-*` modules are `@SculkExperimental` in their entirety. No `net.minecraft` type
appears in any signature outside them. They may break on a Minecraft update without a major
version bump, and each one exists only with an ADR and a benchmark that justify it.
