# Review: data, cache, network, integrations, web, discord, resource packs, updates, doctor

Scope: `sculk-data*`, `sculk-cache*`, `sculk-network*`, every integration module, `sculk-web*`,
`sculk-discord*`, `sculk-resourcepack*`, `sculk-updates`, `sculk-doctor*`, and their fakes. Read at
`dev` a16c930d. Read-only: nothing was built or run (no Gradle), so every claim comes from reading
source, the committed ABI dumps and the guides. Behaviour I could not confirm without running is marked
"unverified". Line numbers are per file, as of that commit.

Effort: S under half a day, M a day or two, L a week or more. "Breaking" means a source or ABI break of
an `@SculkExperimental` or `@SculkStable` declaration; since 6.0 is unreleased, breaking is cheap now and
expensive after.

## What is already good (do not regress)

- SQL is never built from values. `QueryCompiler` quotes identifiers through the dialect and binds every
  value (`QueryCompiler.kt` `condition`, `compare`); `Field.isIn` caps at 1000; `likeLiteral` exists. No
  string-concatenated values anywhere in `sculk-data*`.
- Transactions, cancellation and pool bounds are carefully done: permits equal pool size so nobody waits
  inside Hikari (`JdbcDatabase.kt:57-60`), writes survive caller cancellation (`:152-165`), per-statement
  `queryTimeout` (`JdbcRepository.kt:178-187`), engine locks around migrations. The doc comments on
  `Database.transaction` about lost updates and compare-and-set are better than any competitor's docs.
- `sculk-network` verifies HMAC before decoding, bounds the replay window, per-sender queues (1024) and
  idempotency keys. `sculk-web` has loopback default, body/target/time limits, constant-time auth, IPv6
  prefix bucketing, bounded rate-limit table. `EmbeddedPackHost` has per-client download slots.
- `Secret` never prints; `DatabaseConfig`, `NetworkSettings`, `WebAuth`, `DiscordWebhook` all keep it out
  of `toString`, and the webhook redacts the token from failure text (`DiscordWebhook.kt` `redact`).
- No `!!`, `runBlocking`, `GlobalScope` or `TODO` in any of these modules (grep over `src/main`).

## Executive summary: top 10 changes, ranked by value over effort

| # | Change | Effort | Breaking | Why it ranks here |
| - | --- | --- | --- | --- |
| 1 | One ownership convention: every opener takes a `SculkScope` first and returns a handle the scope owns | M | yes | Eight openers use five different shapes today; this is the first thing every plugin author hits |
| 2 | One integration loader in core replaces 12 copy-pasted probe/adapter loaders, and turns `LinkageError` into a failure | S | internal only | Real crash path when an upstream plugin changes; kills ~400 duplicated lines |
| 3 | One shared Valkey connection (`ValkeyConnection`) with Sculk-shaped config, owning the Lettuce client | M | yes | Removes duplicated `ClientLimits`, halves connections, stops mutating the plugin's client, hides Lettuce from the API, and gives Secret/TLS a home |
| 4 | Authenticate cache events on Valkey and set one secret-strength policy in core | S-M | no (adds an option) | Cache pub/sub is unsigned while network frames are signed; secret minimums are 12 chars vs 32 bytes |
| 5 | Transaction options and retry (isolation, read-only, deadlock/serialization retry, timeout) plus property-reference fields | M | no | Biggest DX gap against Exposed; retry on deadlock is a correctness need on MySQL/Postgres |
| 6 | A shared `SculkHttp` (one client owned by a scope, body cap, connect timeout, retry with jitter) | M | mostly no | Three divergent HTTP stacks, two unbounded body reads, static `HttpClient`s that outlive plugin reloads |
| 7 | One settings shape (final class, builder or DSL, optional `@Serializable` DTO) and Duration everywhere | M | yes | `DatabaseConfig` is a data class with an 11-argument mangled `copy`; `checkEveryHours: Int`, `stopTimeoutMillis: Long` |
| 8 | Close the unbounded and untimed spots (list in section 4) | S each | no | Vault `await()` with no timeout inside `NonCancellable`, JDA `awaitReady`, unbounded interaction fan-out, pack memory |
| 9 | Cache DX: bound loader, bulk `getAll`, refresh-ahead, stats; make closed-cache a failure | M | additive, one behaviour change | Matches the Caffeine features people expect and removes the `IllegalStateException` on a closed scope |
| 10 | Fakes in one place, with fault injection | M | yes (package moves) | `FakeDatabase` ships in the production `sculk-data` jar; fakes live in three different places against `CLAUDE.md` |

If only three get done before 6.0: 1, 2 and 7. They change public shape, so they cost the most later.

---

## 1. API consistency

### 1.1 Five ways to say "owned by this scope" (breaking, M) - ranked 1

| Entry point | File:line | Takes |
| --- | --- | --- |
| `Database.open(config, scope, onWarning)` | `sculk-data/.../Database.kt:99` (companion) | `ResourceScope`, third positional lambda that is required |
| `Cache.local(scope, settings, clock, loadContext)` | `sculk-cache/.../Cache.kt:70` | `CoroutineScope` |
| `ValkeyCaches.connect(scope, client, prefix, onFailure)` | `sculk-cache-valkey/.../ValkeyCaches.kt:287` | `CoroutineScope` plus a Lettuce `RedisClient` |
| `ValkeyTransport(client, prefix, ...)` | `sculk-network-valkey/.../ValkeyTransport.kt:63` | no scope at all; ownership comes later through `Network.open` |
| `Network.open(runtime, transport, settings)` | `sculk-network/.../Network.kt:112` | `SculkRuntime` |
| `Updates.start(runtime, checker, ...)` | `sculk-updates/.../Updates.kt:96` | `SculkRuntime` |
| `WebServer.start(scope, engine, settings, routes)` | `sculk-web/.../WebServer.kt:58` | `SculkScope` |
| `DiscordBot.start(scope, backend)` | `sculk-discord/.../DiscordBot.kt:137` | `SculkScope` |
| `EmbeddedPackHost.start(scope, settings, engine)` | `sculk-resourcepack-ktor/.../EmbeddedPackHost.kt:235` | `SculkScope` |
| `economy(runtime, api)` | `sculk-vault/.../Economy.kt:97` | `PaperRuntime` |

Consequences: a plugin author passes `sculk.scope.resources` here, `sculk.scope` there, `sculk` somewhere
else (the guide itself shows `sculk.scope.resources`, `databases.mdx:49`). A `CoroutineScope` without a
`Job` fails at runtime with `requireNotNull` (`StoreBackedCache.kt:32`, `ValkeyCaches.kt:103`), so the type
does not state what it needs. Order of the settings argument differs (`engine, settings, routes` versus
`settings, engine`).

Suggested change: `X.open(scope: SculkScope, settings: XSettings, ...)` everywhere, `scope` first, one
settings object, optional collaborators (`engine`, `backend`, `transport`) named with defaults. Where a
module only needs resource ownership, still take `SculkScope`; it exposes `.resources`. Keep `.start` for
things that listen (server, bot, checker) and `.open` for things that connect (database, cache, network,
valkey); that rule is already almost true.

Before:

```kotlin
val db = Database.open(Sqlite.file(path), sculk.scope.resources) { logger.warning(it) }.getOrElse { return }
val cache = Cache.local<UUID, Profile>(sculk.scope, CacheSettings(1000, expireAfterWrite = 5.minutes))
val net = Network.open(runtime, ValkeyTransport(client), NetworkSettings("lobby-1", secret))
```

After:

```kotlin
val db = Database.open(sculk.scope, Sqlite.file(path)).getOrElse { return }          // warnings go to scope.log by default
val cache = Cache.open<UUID, Profile>(sculk.scope, CacheSettings(1000, expireAfterWrite = 5.minutes))
val net = Network.open(sculk.scope, NetworkSettings("lobby-1", secret), valkey)       // see 1.4
```

### 1.2 Callbacks for background failures disagree (S, breaking)

`Database.open` demands an `onWarning` lambda (`Database.kt` open signature), `ValkeyCaches.connect`
takes an optional `onFailure` defaulting to `{}` (`ValkeyCaches.kt:291`), `WebServer` reports through the
scope's `CoroutineExceptionHandler` (`WebServer.kt:60-62`), `Network` logs through `runtime.log`
(`NetworkNode.kt` `runtime.log.warn`). A forgotten `onFailure` means Valkey write failures vanish silently,
which is exactly the case where the cache quietly stops sharing. Make the default "log through the scope's
logger" everywhere and keep the lambda as an override, as a `onProblem: ((SculkProblem) -> Unit)? = null`
with a single shared type.

### 1.3 Mixed error style for invalid arguments (S-M, breaking behaviour)

Rule in `CLAUDE.md`: `SculkResult` for fallible I/O and user input, throw for programmer error. The edge
is inconsistent where input comes from config or a command:

- `Postgres.server(...)` returns `SculkResult<DatabaseConfig>` for a bad host (`Postgres.kt:34`) but the
  `DatabaseConfig` constructor it calls throws `IllegalArgumentException` for bad pool size or timeouts
  (`DatabaseConfig.kt:41-49`). One config value from a file can take either path.
- `Network.send(to = ...)` and `request` throw on a bad node name (`NetworkNode.kt:67`, `:94`), yet the
  name often comes from a command argument or config. `NetworkFailure`/`InvalidInput` would fit.
- `DiscordWebhook.parse(url)` returns a failure; `DiscordWebhook.of(id, token)` throws (`DiscordWebhook.kt`
  companion).
- `Cache.get` throws `IllegalStateException` once the scope is closed (`StoreBackedCache.kt:65`), while
  `Database` returns `DatabaseFailure.Closed` for the same situation, and `Network` returns
  `NetworkFailure.Closed`.

Suggested rule, and apply it: constructors of settings throw (programmer error, value known at build time);
every `parse`/`of`/`server` that takes a runtime string returns `SculkResult`; every call on a closed
handle returns a typed `Closed` failure, never throws. Add `SculkFailure.Closed(resource)` in core so
`DatabaseFailure.Closed`, `NetworkFailure.Closed`, a new cache one, and the web/bot equivalents share a type.

### 1.4 Naming of integration entry points and bridge types (S, breaking)

| Module | Entry | Result type |
| --- | --- | --- |
| luckperms | `luckPerms()` | `LuckPermsBridge` |
| vault | `economy(runtime, api)` | `Economy` |
| placeholderapi | `placeholderApi(runtime)` | `PlaceholderApiBridge` |
| miniplaceholders | `miniPlaceholders(trusted)` | `MiniPlaceholdersBridge` |
| floodgate | `bedrockPlayers()` | `BedrockPlayers` |
| viaversion | `clientVersions()` | `ClientVersions` |
| spark | `serverMetrics()` | `ServerMetrics` |
| nexo / oraxen / itemsadder / craftengine | `nexoItems(runtime)` ... | `CustomItemSource` |
| worldedit | `worldEdit(runtime)` | `WorldEditBridge` |

Four differences with no reason: some take a runtime and some do not; the suffix `Bridge` appears on four
of twelve; the function is named for the plugin in five cases and for the capability in four; a failure is
`MissingIntegration` everywhere but the hint text differs. Pick the capability-named type with no suffix
(`LuckPerms`, `PlaceholderApi`, `MiniPlaceholders`, `WorldEdit`) and one verb: `LuckPerms.connect(runtime)`.
Always take the runtime (several adapters need it to register listeners and an `Async` dispatcher; the
no-runtime ones then stop being special). Document the one rule in `integrations.mdx`.

### 1.5 Timeouts and durations are not specified the same way (S, breaking)

All public durations should be `kotlin.time.Duration`. Exceptions:

- `UpdateSettings.checkEveryHours: Int` (`Updates.kt:30`) next to `UpdateChecker.http(cacheFor: Duration,
  timeout: Duration)` and `Updates.start(firstCheckAfter: Duration)`. Make it `checkEvery: Duration`.
- `KtorWebEngine(stopTimeoutMillis: Long)` (`KtorWebEngine.kt:50`, public property plus constant). Use
  `stopTimeout: Duration`.
- Driver defaults documented in different units: MySQL and MariaDB `connectTimeout` in milliseconds,
  PostgreSQL in seconds (`MySql.kt`/`Postgres.kt` `DEFAULTS`). Internal, but the docs say "ten seconds";
  fine. Expose them as a `DatabaseConfig.connectTimeout`/`socketTimeout` pair so nobody writes raw
  `properties`.
- Names for the same idea differ: `timeout` (`UpdateChecker`, `ExternalPackHost`, `WebhookSettings`),
  `requestTimeout` (`WebLimits`, `NetworkSettings`), `connectionTimeout`/`queryTimeout` (`DatabaseConfig`),
  and `Cache.get` has none. Rule: `connectTimeout`, `requestTimeout` (one exchange), `operationTimeout`
  (a whole logical call including retries).
- `YAML` form: `kotlin.time.Duration` serialises as ISO `PT5S` in a config file. Check that
  `sculk-config` gives `Duration` a human `5s`/`10m` form; I could not find one
  (`sculk-config/src/main/...` has no `Duration` handling). Unverified; if confirmed, settings DTOs
  (1.6) must carry it.

### 1.6 Settings shape (M, breaking) - ranked 7

Four different styles in one product line:

| Type | Shape | File |
| --- | --- | --- |
| `DatabaseConfig` | `data class`, 11 constructor params | `DatabaseConfig.kt:28` |
| `CacheSettings` | `data class`, 4 params | `CacheSettings.kt:19` |
| `NetworkSettings`, `WebSettings`, `WebLimits`, `PackHostSettings` | final class, `val`s, no `copy` | `NetworkSettings.kt:30`, `WebSettings.kt:66` |
| `UpdateSettings` | `data class`, `@Serializable`, ready for a config file | `Updates.kt:24` |
| `WebhookSettings`, `PackHostSettings`, `JdaBackend`, `ExternalPackHost` | constructors with many defaulted params | various |

Problems:

- A public `data class` with an inline `Secret`/`Duration` signature has a mangled, hash-suffixed `copy`
  (`copy-KjHFb1g`, `sculk-data/api/sculk-data.api:54`). Adding any field is a binary break and Java
  callers cannot call it. `CacheSettings` has the same (`copy-PsnFbKw`). Final classes with a builder or a
  `with...` function avoid this.
- Only `UpdateSettings` is `@Serializable`. For every other module the author writes their own DTO and
  maps it by hand: host, port, database, user, password, pool size becomes `Postgres.server(...)`. The
  guide does exactly that (`databases.mdx:62-72`). A first-class serializable settings object is the
  difference between "ten lines of glue" and "paste the config section".
- `PackHostSettings` repeats `port`, `host`, `basePath`, `trustedProxies`, `rateLimit` from `WebSettings`
  and rebuilds a `WebSettings` from them (`EmbeddedPackHost.kt:58-66` and `:241-249`). Embed `WebSettings`.
- The three driver `server(...)` factories (`MySql.kt:31`, `MariaDb.kt:30`, `Postgres.kt:34`) are
  identical but for the URL scheme and default port, and none exposes `queryTimeout`, `connectionTimeout`
  or `properties`, so the first non-default value forces `.copy(...)` on the data class.

Suggested change, with sketch:

```kotlin
// config file section, serializable, secrets and durations typed
@Serializable class DatabaseSettings(
    val engine: Engine = Engine.SQLITE,          // SQLITE, MYSQL, MARIADB, POSTGRES
    val host: String = "localhost", val port: Int? = null, val database: String = "minecraft",
    val username: String? = null, val password: Secret? = null,
    val pool: PoolSettings = PoolSettings(),     // size, connectTimeout, idleTimeout, maxLifetime, queryTimeout
)
val db = Database.open(sculk.scope, config.database.toConfig(dataFolder)).getOrElse { return }
```

`toConfig(dataFolder)` picks the driver module that is present and returns `SculkResult`, so a missing
driver is a `MissingIntegration` with the library name, as today. The SQLite default needs the data folder,
which is why the sketch passes it. Keep the existing `Sqlite.file(...)` for code-first users. Convert
`DatabaseConfig` and `CacheSettings` to final classes with a `DatabaseConfig { ... }`-style builder.

### 1.7 Smaller alignments

- `Repository` has overlapping reads: `findBy(property: String, value, serializer)`, `select(where)`,
  `select(Query)` (`Repository.kt:53`, `:71`, `:74`). `findBy` is the string-typed spelling of what the
  DSL already does with a typed `Field`. Deprecate-free removal now: delete `findBy` and its inline
  extension. S, breaking.
- `Repository.count()` and `count(where)`, `findAll()` and `select(Query.all())` repeat each other. Keep
  `findAll`/`count` as conveniences but say so in KDoc, or drop them.
- `Network.listen`/`respond` return `SculkHandle` and throw `IllegalStateException` for a second handler;
  `DiscordBot.onCommand`/`onButton` do the same; `WebServer.addHealthCheck` too. Consistent, keep, but name
  the shared rule once in `API_POLICY.md`.
- `DiscordWebhook` has two functions named `parse` in the same companion, one public (url) and one private
  (JSON text) (`DiscordWebhook.kt` companion). Rename the private one `json`.
- `Cache.getIfPresent`/`put`/`invalidate*` are blocking-looking non-suspend functions, `get` suspends: fine,
  but `invalidateIf` visits every entry "while the cache holds a lock" (`Cache.kt:54-58`); on a shared
  Valkey cache it also scans the keyspace (`ValkeyCaches.kt` `invalidatedIf`). Say in the type's doc which
  backends make it O(n) on the wire.

---

## 2. Duplicated code, dead code, over-exposed API

### 2.1 Twelve copies of the "probe, then load adapter by name" loader (S) - ranked 2

- Identical `Upstream.kt` (33 lines) in `sculk-luckperms`, `sculk-floodgate`, `sculk-viaversion`,
  `sculk-spark` (byte-identical after renaming the module); a variant with a constructor argument in
  `sculk-miniplaceholders`; a variant taking `PaperRuntime` and checking `isPluginEnabled` in `sculk-nexo`,
  `sculk-oraxen`, `sculk-itemsadder`, `sculk-craftengine` (identical to each other).
- `sculk-placeholderapi` (`PlaceholderApiBridge.kt:87-103`) and `sculk-worldedit` (`WorldEdit.kt:149-182`)
  each hand-roll their own `present()` plus `Class.forName` plus `newInstance`; `sculk-vault` has a third
  copy in `Backends.load` (`VaultEconomy.kt:57`, with an `if (plugin !=\n null\n)` formatting oddity from
  the formatter).

Correctness bug hiding in the duplication: the first half (the probe) tolerates `LinkageError`; the second
half is not protected. `Class.forName(adapter, true, loader)` runs the adapter's static initialiser and
`newInstance` resolves the upstream types. If the upstream plugin is a different major than the one Sculk
compiled against (renamed class, removed method, moved package), the failure is `NoClassDefFoundError` or
`ExceptionInInitializerError` or `InvocationTargetException` wrapping `NoSuchMethodError`. The shared
loader handles only `InvocationTargetException` whose cause is `IllegalStateException`
(`sculk-luckperms/.../Upstream.kt:28-31`); the others escape from `luckPerms()` as exceptions and can fail a
plugin's `onEnable`. `WorldEdit.kt:174` and `PlaceholderApiBridge.kt:90` have no `InvocationTargetException`
handling at all. This is the core promise of the module ("returns `MissingIntegration`, never crashes").

Suggested change: move one `@SculkInternal object IntegrationLoader` into `sculk-core`
(`load(module, plugin, probe, adapter, vararg args)`), which also checks `isPluginEnabled` when a platform
hook is supplied, and maps `LinkageError`, `ExceptionInInitializerError` and `InvocationTargetException`
to a new `SculkFailure.IncompatibleIntegration(plugin, found, expected, cause)`. Adapter methods that run
later (event handlers, `create`, `identify`) should go through the same guard once: on the first
`LinkageError` flip the adapter to "disabled", log once, and return failures after. Also record the tested
upstream version range (the module table already lists Nexo 1.30.2, Oraxen 1.221.0, WorldEdit 7.4.6) in a
constant the Doctor can compare with the installed plugin version. Effort S for the loader, M for the
runtime guard. Breaking: none public; `MissingIntegration` stays and gains a sibling.

### 2.2 Integration facts listed three times (S)

`Integrations.ALL` in `sculk-doctor/.../Integrations.kt:7` (module to plugin names), the Sculk module table
in `sculk-tooling-core` (unverified, by name from `MODULES.md`), and each module's own `probe` string. They
will drift. Have each integration module expose one `IntegrationDescriptor(module, plugins, probe,
testedVersions)` (a constant in the module, collected by the loader), and let the Doctor and the build
tooling read it.

### 2.3 `ClientLimits` duplicated and invasive (S) - part of ranked 3

`sculk-cache-valkey/.../ClientLimits.kt` and `sculk-network-valkey/.../ClientLimits.kt` are the same 40
lines. Both do `client.options = builder.build()` (`:31`), which changes options of the plugin's own
`RedisClient` after the fact, for every connection the plugin makes afterwards, including connections
unrelated to Sculk. The doc says so ("apply to every connection the client opens afterwards"), but a plugin
sharing one client for a rate limiter or Redisson-style usage gets a 10-second command timeout and
`REJECT_COMMANDS` it never asked for. Fix as part of 3.

### 2.4 Three HTTP stacks, two of them with a static client (M) - ranked 6

| Where | Client | Connect timeout | Body cap | Redirects | Retry |
| --- | --- | --- | --- | --- | --- |
| `UpdateChecker.kt:133` | static `HttpClient`, built once | none | none (`BodyHandlers.ofString`, `:95`) | NORMAL | none |
| `DiscordHttp.kt:22-45` | lazy static | 10 s | none (`ofByteArray`, `:35`) | NEVER | in `DiscordWebhook.attempts` |
| `PackHost.kt:160` (`fetch`) | new client per call, closed | = total timeout | 250 MiB streaming cap | manual, 3, re-checked | none |
| `sculk-tooling-core` `Publishing.kt:177`, `build-logic` `UpstreamBuilds.kt:87` | blocking `send` | unverified | none | unverified | none |

Problems:

- A static `HttpClient` in a plugin class loader holds a selector thread and executor for the life of the
  JVM; on `/reload` or plugin unload the loader cannot be collected (unverified on JDK 21, but a classic
  leak). `Updates` and `DiscordHttp.shared` both do this.
- Updates and Discord read the whole response body with no cap. The source URL is `apiUrl`, a
  constructor parameter (`UpdateSource.Modrinth(apiUrl = ...)`), so a mistyped or hijacked mirror can feed
  an unbounded string into memory.
- Retry/backoff exists once, hand-written, inside `DiscordWebhook.attempts` (`:222-250` region): fixed
  exponential 1 s base without jitter (`delay(RETRY_BASE * (1 shl attempt))`), and it retries a
  non-idempotent `POST` after a 5xx. A 5xx after Discord stored the message produces a duplicate post.
- The private-address/SSRF guard (`refusal`, `PackHost.kt` ~220) exists only in `ExternalPackHost.fetch`.
  The update source and webhook `apiBase` accept any URL.

Suggested change: a small `@SculkInternal` `SculkHttp` in `sculk-core` or a new `sculk-http`: one client
per scope (`HttpClient` closed with the scope, `connectTimeout`, `NEVER` redirects by default), `get`
and `send` returning `SculkResult` with a required `maxBytes`, an optional `Retry(maxAttempts, base, jitter,
retryOn)` that never retries non-idempotent methods unless the caller says so, and the SSRF check as an
opt-in `HostPolicy.PublicOnly`. `DiscordHttp` stays as the test seam over it. Non-breaking for callers
except `UpdateChecker.http(...)` gaining a scope.

### 2.5 Secrets and signing helpers (S) - part of ranked 4

HMAC-SHA256 plus constant-time compare plus hex appear in `Frames.kt` (network), `WebAuth.kt` (web),
`CookieSigner.kt` (connection). Three secret-length policies: 12 characters in `NetworkSettings` and
`WebAuth` (`NetworkSettings.kt:58`, `WebAuth.kt:65`), 32 bytes in `CookieSigner` (`CookieSigner.kt:76`).
Hex decode is hand-written in `WebAuth.kt` and a `ETag.hex` encoder lives in `sculk-web`, and
`MigrationScript` formats hex with `"%02x".format` (slow, per byte) while `DriverSupport` does the same.
Move `Secret.strength(minBytes)`, `Hmac.sha256`, `constantTimeEquals` and `Hex` into `sculk-core` and pick
32 bytes of key material for anything that signs. A 12-character key is a short, possibly human-chosen
HMAC key over frames an attacker can capture on a proxy link and brute-force offline. The module derives a
domain-separated key (`Frames.kt` `DOMAIN`) but with a single HMAC, not a password KDF. Either require
32 characters or run HKDF/PBKDF2; error text should say how to generate one.

### 2.6 Duplicated "request a validated name" regexes

`[A-Za-z0-9_.-]{1,64}` appears as node name (`NetworkSettings`), cache name (`ValkeyCaches.kt:277`), Valkey
prefix patterns (`:278`, `ValkeyTransport.kt:208`), pack name (`PackHost.kt:62`). Fine to keep, but each has
its own message; one `Identifier` helper in core would give identical errors. Low priority (S).

### 2.7 Over-exposed public API (S, breaking, cheap now)

- `DriverSupport` is `public object` marked `@SculkInternal` (`DriverSupport.kt:14`) with public helpers
  (`quote`, `onConflictUpsert`, `getLock`, `lockKey`). It has to be public for the driver modules, which is
  the legitimate reason; `@SculkInternal` covers it. Keep, but confirm the ABI dump excludes it from the
  docs (the policy says internal is excluded from the reference).
- `CacheStore`, `storeBackedCache`, `remainingNanos` are `@SculkInternal` public for the Caffeine and
  Valkey backends. Same reasoning. Fine.
- `NetworkSettings.requireNodeName` is a public static on a settings class (`NetworkSettings.kt:77` region);
  used by the testkit. Move to an `@SculkInternal` helper or make `NodeName` a value class that validates
  on construction; `send(to: String)` then becomes `send(to: NodeName)` with `Network.PROXY` already a
  `NodeName` constant. Fixes the throw-on-user-input in 1.3.
- `DiscordHttpRequest.body()` and `DiscordHttpResponse.body()` copy the array on every call
  (`DiscordHttp.kt:59`, `:76`) and the constructors copy too: a 8 MiB attachment is copied three times per
  send. Expose a read-only view or `ByteBuffer.asReadOnlyBuffer`. S.
- `EmbeddedPackHost.published`, `unpublish`, `port`, `publicUrl` are public conveniences; fine. `internal
  val downloadsInFlight` and `internal fun download` exist for tests only. Fine.
- `ExternalPackHost.fetch` is a public static taking four defaults and doing network I/O from a companion
  (`PackHost.kt:154`); move to a `PackFetcher` so `ExternalPackHost` is only a host.
- `JdbcDatabase` is `internal`, good. `Statements`, `Dialect` are public (see `Dialect.kt`, 128 lines); is
  `Dialect` meant for third-party drivers? If not, mark it `@SculkInternal`. Unverified: check the
  stability marker on `Dialect` and `DatabaseDriver.prepare`.

### 2.8 Dead or suspicious code

- `PostgresDialect.kt:56` polls the migration advisory lock with `Thread.sleep` for up to two minutes on a
  pool thread, holding a connection, and a cancelled caller cannot stop it (cancellation does not
  interrupt `Thread.sleep` inside `withContext`). Use `pg_advisory_lock` with `SET LOCAL lock_timeout`, or
  check `Thread.interrupted` and let `runInterruptible` carry the cancellation. S, not public.
- `ValkeyCaches.kt:136-142` and `VaultEconomy.kt:57-60` contain a formatter-induced layout
  (`if (ttl ==\n null\n)`); not a bug, but readability. Run ktlint with a rule or restructure the
  expression.
- `StoreBackedCache.invalidateIf` removes from `flights.keys` and from the store separately and
  non-atomically (`StoreBackedCache.kt:155-158`): a flight that commits between the two lines can survive
  the predicate. The same race exists for `invalidateAll` (`:150-153`) in principle, but `commit` checks
  that the flight is still registered, so for `invalidateAll` it holds; for `invalidateIf` the flight
  removal goes first, so also holds. Looks correct on reading; add a lincheck case if one is missing
  (`sculk-cache` has a `lincheckTest` convention per `tooling/lincheck-support`; unverified for this
  module).

---

## 3. `CLAUDE.md` rule violations

I looked for each rule in the review checklist.

- Explicit API, markers, no `!!`, no `runBlocking`, no `GlobalScope`: clean in these modules (greps above).
- "Every interface a consumer calls ships a fake in `sculk-testkit`": violated in practice by location.
  Data, updates, resource pack, doctor and every integration keep their fakes in their own `testing`
  package inside the production jar (`sculk-data/src/main/kotlin/.../testing/FakeDatabase.kt`,
  `FakeRepository.kt` 168 lines, `sculk-vault/.../testing/FakeEconomy.kt`, ...), while web, discord,
  network and connection keep theirs in `sculk-testkit` (`FakeWebEngine.kt`, `FakeDiscord.kt`,
  `FakeNetwork.kt`). `MODULES.md` states the integration case on purpose ("so `sculk-testkit` stays free
  of plugin APIs") but says nothing for data, updates and resource packs, and `CLAUDE.md` says the
  opposite. See 5.9; ranked 10.
- "Prefer a real engine to a mock": met, `FakeDatabase` is compared against four real engines by
  `verifyDatabases` per `databases.mdx`.
- "Comments state an invariant ... no history, no banners, no narration". Mostly met. Spot violations of the
  "one to three lines" rule: the `Database` and `Network` KDoc blocks are long but they are KDoc contracts,
  allowed. Inline: `ValkeyTransport.kt:44-60` class KDoc is 17 lines mixing contract and licensing
  instructions (shading advice belongs in the guide), `NetworkSettings.kt:19-31`. Judgment call; flag only.
- "Every world-touching API states the execution context it requires": `Doctor.run`, `Network.send`,
  `Economy` state it. `EmbeddedPackHost.start` says "Call it off every game thread" but `publish` says
  nothing about the thread while holding a `synchronized(this)` and copying the pack (`:104-115`); fine
  because it is not world-touching.
- "Templates are trusted; values enter MiniMessage only as unparsed": `Updates.greet` passes `plugin`,
  `current`, `latest`, `url` as plain values (`Updates.kt:68-73`); `latest` and `url` come from the remote
  release source, so this is the rule doing its job. Good.
- "Test names are sentences": not checked (test sources out of scope).
- `SculkResult` for fallible I/O: the exceptions to it are in 1.3. Also `Cache.get` throws
  `IllegalStateException` for a closed scope and `StoreBackedCache.kt:32` `requireNotNull(...)`.
- "No ambiguous nested receivers / operator-overload DSLs": `Field.plus`/`minus`/`eq`/`gt` are `infix fun`
  with names, not operators. Compliant, and nicer than overloading `==`.

## 4. Correctness and security smells

Severity: H likely to hurt a real server, M plausible, L tidy. "S/M/L" effort. All "unverified" items need a
running server to confirm.

### 4.1 Blocking and thread contexts

- M `ValkeyTransport.Lease.stop()` blocks up to one second on `.get(1, TimeUnit.SECONDS)`
  (`ValkeyTransport.kt:196`) and runs inside the handle's close. Closing the network from `onDisable` on
  the main thread, or during a proxy shutdown on an event-loop thread, stalls it for up to a second per
  node when Valkey is slow. Release asynchronously and let the lease expire, as the comment already
  allows. S.
- M `JdbcDatabase.close()` calls `pool.close()` synchronously (`JdbcDatabase.kt:241`), documented as
  "waits for it to shut down". `ResourceScope.close()` is on the server thread in `onDisable`. Hikari close
  can take the connection timeout when a statement hangs. Close the pool on `Dispatchers.IO` with a bounded
  wait. S-M.
- M `Running.close()` in `KtorWebEngine.kt:181-185` blocks in `server.stop(0, stopTimeoutMillis)` up to
  1 s by default; same shape. S.
- L `ValkeyCaches.connect` and `Database.open` correctly hop to `Dispatchers.IO` for the blocking connect.
  Keep.
- M Netty/Lettuce threads: `ValkeyTransport` hands each inbound frame to `inbound.receive(message)` on the
  Lettuce thread (`ValkeyTransport.kt:123`). `NetworkNode.receive` then does the HMAC over up to 1 MiB
  (`DEFAULT_MAX_FRAME`) and CBOR decode of the listener's message before handing over to a dispatcher
  (`NetworkNode.kt:211-224`, `Listener.deliver` decodes on the receiving thread). The contract says
  "must not block"; HMAC and decode are CPU, not blocking, but a 1 MiB frame is not trivial, and
  authenticated peers can send many. Move decode to the listener's dispatcher, or `Dispatchers.Default`.
  S-M.
- M `VaultEconomy` runs every non-asynchronous provider call on the global/main thread
  (`VaultEconomy.kt:294`, `Call.Blocking`), by design and documented. Competitor behaviour is identical (the
  legacy Vault API is main-thread). The Doctor could surface "your economy provider is blocking" by timing
  it; not necessary.

### 4.2 Missing timeouts and cancellation

- H `VaultEconomy.kt:191` awaits a provider's `CompletableFuture` with no timeout, and the money paths run
  inside `withContext(NonCancellable)` (`:199-210`). A provider whose future never completes hangs that
  coroutine for good with no way to cancel it, and, because it is non-cancellable, the owning scope close
  cannot stop it either. Add `withTimeout(settings.providerTimeout)` inside the non-cancellable block
  (default 30 s) and return `EconomyFailure("timed out, outcome unknown")`, which matches how
  `Network.request` documents an unknown outcome. S, non-breaking.
- M `JdaBackend.connect` waits `jda.awaitReady()` inside `runInterruptible` with no timeout
  (`JdaBackend.kt:100`). If Discord is unreachable at startup, `DiscordBot.start` suspends until JDA gives
  up on its own schedule, and the plugin's enable awaits it if called inline. Add a `connectTimeout` to
  `JdaBackend` and map to `DiscordFailure.Unreachable`. S.
- M `UpdateChecker.http` builds its client without a connect timeout (`UpdateChecker.kt:133`);
  `HttpRequest.timeout` bounds the response but `HttpClient.connectTimeout` is the documented bound for
  connect. The checker is wrapped in `withTimeoutOrNull`, so it is not a hang, but leaves the connection
  attempt running after the coroutine gave up. S.
- M `ExternalPackHost.fetch` resolves the host with `InetAddress.getAllByName` on `Dispatchers.IO`
  (`PackHost.kt:227`), which is blocking and not cancellable; the surrounding `withTimeoutOrNull` cannot
  interrupt DNS. Run the lookup under `runInterruptible`. Also a TOCTOU (comment admits it): the check
  resolves, the client resolves again, so DNS rebinding bypasses "public only". Pin the resolved address
  with a custom `SocketFactory`/proxy selector or document it as advisory. M.
- L `Network.request` computes `limit` from the caller but the responder "never cuts its handler off at the
  deadline" (documented, deliberate for state changes). Good; pair with a per-responder
  `handlerTimeout` option for read-only handlers so a stuck handler cannot hold a coroutine forever. S.

### 4.3 Unbounded growth

- H `EmbeddedPackHost` caps pack count (16) but not total bytes (`PackHostSettings.maxPacks`,
  `EmbeddedPackHost.kt:50`); 16 packs at the 250 MiB client limit is 4 GiB held in heap, plus
  `publish(bytes)` copies (`WebBody.Bytes.of(bytes)`). Add `maxTotalBytes` (default 512 MiB), reject on
  exceed. S, additive.
- M `DiscordBot.dispatch` launches one coroutine per interaction with no cap
  (`DiscordBot.kt:284`, `scope.launch(Dispatchers.IO)`). Interactions are user-initiated, so a button
  spammed in a big guild fans out on the shared IO pool, and handlers commonly hit the database. Add a
  `maxConcurrentHandlers` (default 64) with an immediate "busy" reply path, plus optional per-user
  cooldown helper. M.
- M `KtorWebEngine` / `WebLimits` bound body size per request but there is no cap on concurrent connections
  or concurrent in-flight requests (`WebSettings.kt`), only a token bucket per client. With
  `maxBodyBytes = 1 MiB` and many connections the buffered bodies add up. Add `maxConnections`/
  `maxConcurrentRequests` to `WebLimits` (the pack host already shows the pattern with `DownloadSlots`).
  S-M.
- L `RateLimiter.prune` sorts all entries (`RateLimit.kt` `prune`, up to 10 000) under load when every
  client is limited. It halves the table so it self-corrects; acceptable.
- L `ValkeyCache` `bootstrap` scans the keyspace under `prefix:name:*` on every server start with a
  `SCAN`. Fine, bounded by `maximumSize`. Note that `invalidatedAll` and `invalidatedIf` scan too; on a
  shared Valkey with many keys that is slow for an `invalidateAll()` on a hot path. Document or use a
  per-cache generation counter in the key (`prefix:name:<gen>:key`) so `invalidateAll` is one `INCR`. M.
- L Hikari `maximumPoolSize` default 10 and a one-thread pool on SQLite are bounded; `Repository.findAll`
  and `select(Query.all())` materialise whole tables as a `List` with no streaming or paging default
  (`JdbcRepository.kt:40`, `:193-195`). Add `Repository.stream(query): Flow<T>` (fetch size aware) and
  `selectPage(query, page)`; a 5-million-row table in `findAll()` is an OOM on a plugin server. M, additive.
  This is also the main DX gap listed in 5.1.

### 4.4 Secrets

- M `DatabaseConfig.password` becomes a `String` in `HikariConfig.password` (`JdbcDatabase.kt:275`),
  and Hikari's own `toString`/diagnostics can log config under debug; the Hikari object is not exposed. Fine.
- M Valkey connection: no field for Valkey password or TLS in any Sculk type; the plugin hand-builds a
  Lettuce `RedisURI` with a password string. A `ValkeyConnection` settings type with `Secret` (3) fixes
  the way a password reaches the config and keeps it out of logs.
- M Cache events are unauthenticated (see 4.5).
- L `NetworkSettings.toString` prints `secret=$secret` (`NetworkSettings.kt:62`); `Secret.toString` is
  `<redacted>`, so this is safe, but a reviewer reading it will ask. Print `secret=<redacted>` literally or
  drop the field.
- L `DiscordWebhook.parse(url: Secret)` regex accepts `discordapp.com`, `ptb`, `canary` and optional
  query; fine. `DiscordHttpRequest.toString` shows the host and first path segments only; good.

### 4.5 Cache poisoning and replay on Valkey (M) - ranked 4

`ValkeyCaches.received` decodes and applies any message on the shared channel from any client that can
`PUBLISH` (`ValkeyCaches.kt:242-254`); the only check is `sender == origin` to skip itself. There is no
signature, unlike network frames, which authenticate every frame. Anyone with Valkey write access (a
compromised sibling plugin, a leaked Valkey password, an unauthenticated Valkey on a flat network, which
is common) can overwrite or invalidate cached values on every server. The same access gives them the data
anyway if it is cached in Valkey itself, but the network layer chose not to rely on that, and the cache
payload may be consumed as trusted state (permissions, ranks, ownership). Also the written `SET` keys are
trusted on bootstrap.

Suggested change: sign cache events and stored entries with the same domain-separated HMAC machinery as
`FrameCodec` (a `CacheSettings`-level `signingSecret: Secret?`, required by default, with an explicit
`unsafeUnsigned()` opt-out), include name and key in the MAC, include a timestamp for the stale-replay
window. Cost: M if done through the shared Valkey connection (3); S if just the MAC around
`CacheEvent`. Non-breaking additive if optional, breaking-but-right if required.

### 4.6 Integration adapters (see 2.1)

- H as stated: unprotected `LinkageError` and `InvocationTargetException` in `luckPerms()`,
  `placeholderApi()`, `worldEdit()` and the Vault `Backends.load`.
- M Version drift is invisible. Nexo/Oraxen/ItemsAdder/CraftEngine/WorldEdit change API often; nothing
  checks the installed version against what `MODULES.md` says Sculk was built against (Nexo 1.30.2,
  Oraxen 1.221.0, CraftEngine 26.11, WorldEdit 7.4.6, FAWE 2.16.3). Add the tested range, log once on a
  mismatch, and have the Doctor warn (the Doctor already reads the integration list in `Integrations.kt`).
- M `NexoAdapter.kt:35-37` and the siblings register an event listener and a "loaded" signal in the
  constructor with a guess ("it keeps no flag, so its item names stand in", `:36-37`): if Nexo loads zero
  items the signal never fires and `onLoad` callbacks never run. Say so in the KDoc (they use "isLoaded" in
  the public type), or offer `onLoad(timeout)`.
- L `LuckPermsAdapter.contexts` and `loadedUser` return failures for offline users, documented. `inherits`
  does case-insensitive group compare (`LuckPermsAdapter.kt:215`), which LuckPerms treats as lower-case
  names; correct.
- L `LegacyVaultBackend.createAccount` returns `!hasAccount && createPlayerAccount`, so "already exists"
  and "provider refused" are both `false` (`LegacyVaultBackend.kt:350-353`); the public contract says
  "false when it already existed". Distinguish.

### 4.7 SQL and data layer

- No string-built SQL from values. `MigrationScript` text is trusted and documented as such; correct.
- M No retry on deadlock or serialization failure for transactions; on MySQL/Postgres a busy plugin sees
  `Deadlock found` and `could not serialize access` and the caller gets `QueryFailed`. See 5.1 for the API.
- M Only the first `FOR UPDATE` row lock is offered (`Query.forUpdate`); no `skipLocked`/`noWait`. For job
  queues (a common plugin use) `SKIP LOCKED` matters. L, additive.
- L `SqlSplitter` does not handle dollar quoting or backslash escapes (documented; `MigrationScript.parse`
  KDoc). Provide `MigrationScript.fromResource(version, "migrations/V3__add_index.sql")` and
  `Migrations.fromResources(classLoader, "migrations/")` to avoid hand-splitting, but keep the statement
  list as the canonical form. M, additive.
- L `MigrationRunner` checksum covers statements only, not version or description
  (`MigrationScript.kt:28`); a renamed description is not detected. Intentional probably; note it.
- L SQLite default `foreign_keys=true` plus `journal_mode=WAL` on a plugin data folder is right. `Sqlite.file`
  uses `path.toAbsolutePath()` in the URL without escaping `?`/`#` in a path (`Sqlite.kt:35`); a data folder
  containing `?` or `#` breaks the URL. Use `jdbc:sqlite:file:...?` with URI encoding or `Path.toUri()`.
  S.

### 4.8 Web

- M Reverse-proxy trust is exact string match on IPs (`WebSettings` KDoc), no CIDR. Containers and
  Cloudflare ranges are CIDRs. Add `TrustedProxies.cidr(...)`. S, additive.
- M No TLS option, intentionally (docs say use a reverse proxy). OK, but `WebAuth.bearer` over plain HTTP on
  `0.0.0.0` is the common misconfiguration. Make binding a non-loopback host with an auth-less route emit a
  Doctor finding and a startup warning. S.
- L `WebHeaders.requireValid` exists for response-splitting; good.

### 4.9 Doctor

- L `Doctor.writeJson` writes `doctor.json.tmp` with a fixed name (`Doctor.kt:70`); two concurrent runs
  (command and startup) race on it. Use `Files.createTempFile` in the same directory. S.
- L `RuntimeScan` reads every jar in `plugins/` with `ZipFile`, and the last 1 MiB-ish of the log
  (`RuntimeScan.kt:89`, `:184`); documented as `Async`. Fine. Cap the number of jars scanned and report if
  truncated.

---

## 5. Developer experience against the best competitors

I checked Exposed and Caffeine through Context7 for the claims below (Exposed: `transaction`/
`suspendTransaction` take `db`, `transactionIsolation`, `readOnly`, `maxAttempts`, `queryTimeout`;
Caffeine: `refreshAfterWrite`, `recordStats`, `AsyncLoadingCache.getAll` with bulk load). Redisson,
RedisBungee, JDA-KTX, Creative and PackSquash points are from general knowledge and should be re-checked
before being quoted in marketing.

### 5.1 Data versus Exposed, jOOQ, Ktorm, Hikari patterns (M each)

Where Sculk is better: entities from `kotlinx.serialization` descriptors with no table objects to keep in
sync, an additive migrator, a fake that behaves like four engines, a compare-and-set story in the docs, and
a pool that cannot make a tick thread wait. Where it is behind:

1. Typed fields. `field<Int>("balance")` is string-named and checked at runtime
   (`Query.kt:15`, `:113`, `QueryRules.check`). A typo is an `IllegalArgumentException` at the call, not a
   compile error. Exposed and Ktorm give typed columns. With `kotlinx.serialization` the property name is
   known from a property reference, which does not need `kotlin-reflect` (a `KProperty1`'s `name` is
   available without it):

   ```kotlin
   // before
   val balance = field<Long>("balance")
   accounts.update((field<String>("id") eq player) and (balance ge price), balance minus price)
   // after: fields bound to the entity, no strings
   val balance = Account::balance.field()               // Field<Long>, name from the reference
   accounts.update((Account::id eq player) and (Account::balance ge price), Account::balance minus price)
   ```

   Implement as `inline fun <reified V> KProperty1<*, V>.field(): Field<V>` and infix operators on
   `KProperty1`. Keep `field<T>(name)` for dynamic cases. Additive, S-M.

2. Transaction options and retry. Exposed's `transaction` accepts isolation, read-only, `maxAttempts` and
   `queryTimeout`. Sculk's `Database.transaction(block)` takes only the block (`Database.kt:364` region).
   The KDoc spends a paragraph explaining that isolation is the engine default and that lost updates
   happen; users who need `SERIALIZABLE` or a retry have no switch. Suggested:

   ```kotlin
   db.transaction(TransactionOptions(isolation = Isolation.REPEATABLE_READ, readOnly = false,
                                     retries = 3, retryOn = Retry.DEADLOCK_AND_SERIALIZATION,
                                     timeout = 10.seconds)) { ... }
   ```

   The retry must re-run the block, so the block must be idempotent against its side effects; say that in
   the KDoc and run it only when the failure class is a known transient SQLState (`40001`, `40P01`, MySQL
   1213/1205). Additive, M.

3. Streaming and paging. `findAll` and `select` return `List<T>` only (`Repository.kt:44`, `:71`). Add
   `Flow<T>` streaming with a fetch size, and keyset/offset paging helpers. Hikari-backed JDBC streaming
   needs the connection held for the duration, so pair it with a bounded `streamTimeout`. Additive, M.

4. Projections, joins, aggregates. `count`/`exists` exist; `sum`, `max`, `group by`, joins, column subsets
   do not. A "premium" plugin (economy leaderboards) needs `SELECT name, balance ORDER BY balance DESC
   LIMIT 10` returning a small DTO, not whole entities, and `SUM(balance)`. Exposed/jOOQ do this; Sculk
   forces everything through a whole-entity `select`. Sketch: `repo.project(Account::name, Account::balance)
   .where(...).orderBy(...).limit(10)` returning `List<Row>` with typed getters, and `repo.sum(Account::balance)`.
   Additive, L. Joins can stay out of scope (state it in the guide: "for joins, use your own JDBC through
   `database.useConnection`"), but then provide that escape hatch:

   ```kotlin
   db.connection { c -> c.prepareStatement("...").use { ... } }   // runs on the pool's thread, joins the current transaction
   ```

   Without a raw escape hatch a plugin author who needs one join leaves Sculk's data layer entirely. M,
   additive, high value.

5. Indexes and constraints. The entity-to-table migrator creates columns but no `@Index`, `@Unique`,
   foreign keys or column length/precision (`Id.kt` has only `@Id` and `@GeneratedKey`). Versioned scripts
   are the answer, but then the entity and the script drift. Add `@Indexed`/`@Unique(name)`/`@Column(
   length)` that the migrator applies additively. M.

6. Migrations from files. See 4.7.

7. Observability. No slow-query log threshold, no pool metrics (`Database.stats()` with active/idle/waiting
   and a `slowQueryThreshold` setting). Hikari exposes `HikariPoolMXBean`; surface `activeConnections`,
   `waiting`, `totalQueries` and wire to the Doctor and to PlaceholderAPI. S-M, additive. Also set
   `leakDetectionThreshold` (unset today in `hikariConfig`, `JdbcDatabase.kt:270-282`) in non-production
   mode to catch a transaction block that never returns.

8. Cross-database: SQLite is one connection (documented). Document that a `findAll()` on SQLite holds the
   only connection until it finishes, so a long stream stalls every other repository call. Say it in the
   KDoc of the streaming API.

### 5.2 Cache versus Caffeine, Redisson, Lettuce (M)

Sculk gives stampede protection, absence caching, cancellation-aware loads and a shared backend, which is
more than Caffeine's `LoadingCache` documents. Gaps against Caffeine's documented feature set:

- The loader is passed on every `get(key, load)` (`Cache.kt:39`). Caffeine's `LoadingCache` binds one
  loader at creation, so call sites are `cache.get(key)`; call-site loaders let two call sites load a key
  differently, which defeats a cache. Add `Cache.open(scope, settings) { key -> load }` returning
  `LoadingCache<K, V>` with `suspend fun get(key)`, keep the lambda form as `getOrLoad`.
- No bulk load: Caffeine's `getAll` with `asyncLoadAll`. Plugins load N player profiles for a leaderboard
  with N queries. Add `getAll(keys, loadMissing: suspend (Set<K>) -> Map<K, V>)`. M.
- No refresh-ahead: `refreshAfterWrite` returns the stale value while a reload runs in the background
  (Caffeine documents this and swallows exceptions). Add `CacheSettings.refreshAfterWrite`. M.
- No stats: Caffeine's `recordStats()` gives hit rate, load time, evictions. Add `Cache.stats()`
  (hits, misses, loads, failures, evictions, absences) and publish it through the Doctor and a placeholder
  provider. S.
- No weigher (`maximumSize` counts entries); large values with a count cap are a heap risk. Add
  `maximumWeight` with a `weigher`. M. The Caffeine module is listed as a backend, so the weigher can be
  backed by Caffeine only; document that `Cache.local` rejects it or implements it.
- Redisson's value is distributed locks, atomic counters and rate limiters as first-class structures.
  Sculk's guide correctly tells people to keep money in the database. A tiny `ValkeyLock`/`ValkeyCounter`
  (`SET NX PX` plus the existing Lua pattern already in `ValkeyTransport.kt:212-214`) would cover the two
  most-requested cases (a cross-server cooldown, a "once per network" job lock) without importing Redisson.
  M, additive, new module `sculk-valkey`.
- `Cache.get` throws `IllegalStateException` when the scope is closed (`StoreBackedCache.kt:65`); make it
  `CacheFailure.Closed` (1.3).

### 5.3 Network versus RedisBungee-style libraries and Velocity messaging helpers (M-L)

Sculk has the harder parts (signed versioned frames, typed requests, idempotency keys, transport SPI,
works with no player online over Valkey). RedisBungee's value to users is something else: a network-wide
view. What operators ask for:

- Presence and server registry: which nodes are online, their player counts and last heartbeat, and
  `network.nodes()` with `onJoin`/`onLeave`. Today a node only learns another node exists when a send
  fails with `NoCarrier`. The Valkey lease key (`ValkeyTransport.kt:162-198`) is already a heartbeat;
  expose it as `Network.nodes(): StateFlow<Set<NodeInfo>>`. M, additive.
- Network-wide player directory: `network.players` (UUID, name, node, proxy), updates on join/quit. This
  is RedisBungee's headline feature and the thing every Sculk network plugin (chat relay, `/find`, friends,
  staff chat) re-implements on top of `broadcast`. Provide it as an optional module
  `sculk-network-players` fed by the connection modules' join/quit signals. L.
- Request fan-out: `request` goes to one node. Add `requestAll(type, request, timeout): Map<String,
  SculkResult<R>>` for "which server has player X". S-M.
- Retries: `send` is at-most-once by design and says so. Offer `sendReliable` using a Valkey stream with
  consumer groups for the few cases that need it (queued staff alerts to an offline node). L; also be clear
  that Pub/Sub plus a lease will not do this.
- Codec choice: CBOR is fixed (`NetworkNode.kt` `cbor`). Fine; expose it as `NetworkSettings.codec` only if
  someone asks.
- Message type ids are one `String` regex `ns:path` and `listen` allows exactly one handler per type per
  node (`NetworkNode.kt:128-132`). A second plugin on the same node listening to the same type throws. State
  that ids are per-plugin namespaces, and consider multi-listener `listen` with `onMessage` versus an
  exclusive `respond`. S.
- Clock skew: replay windows are 60 s by default and use `runtime.clock` on both ends; two servers with a
  minute of NTP drift will reject each other's frames and the symptom is `rejectedReplay`. The guide
  should say "keep clocks within `maxFrameAge`/2" next to the counters (check `networking.mdx` section
  "What the signature protects" for it; I did not find it in the headings).

### 5.4 Discord versus JDA/Kord/jda-ktx (M)

Sculk's backend-neutral message tree, validation to `SculkResult` and `FakeDiscord` are better than raw JDA
for plugin authors; the unusual strength is limits checking before sending. Gaps:

- Handlers are `onCommand(name) { ... }` with no automatic deferral: Discord needs an acknowledgement in
  3 seconds and a handler that queries a database often does not make it ("An interaction nobody handles
  is left unanswered", `DiscordBot.kt` KDoc; "interaction failed" otherwise). Offer
  `onCommand(name, defer = Defer.AUTO)` which acknowledges after 2 seconds if the handler has not
  replied, as JDA-ktx and Kord's helpers do. S-M.
- No per-user cooldown and permission helpers as middleware beyond `requirePermissions`. S.
- Gateway reconnection state: `DiscordConnection` has no `isConnected`/`onDisconnect`; a plugin cannot show
  "bot offline" in its status or Doctor. JDA exposes status; map it. S.
- Rate limits: webhook sends are serialised per webhook with a bounded queue and honour buckets (good);
  `DiscordConnection.send` goes straight to JDA, which has its own limiter. Fine.
- The 5xx retry duplicate-post risk and fixed backoff (2.4).
- Components V2: covered; `FakeDiscord` is in `sculk-testkit`; good.

### 5.5 Resource packs versus Creative, Polymath, PackSquash (M-L)

Sculk is unusually strong on the runtime side (stack state machine, configuration-phase sending, pack
format ranges, glyph widths, merge conflicts with a report). Compared with PackSquash and Polymath:

- Optimisation: PackSquash recompresses PNG/OGG/JSON and strips whitespace; Sculk builds a reproducible
  zip but does not optimise (`PackBuilder.kt`, 226 lines; the size cap is enforced). Offer an optional
  `PackOptimizer` SPI with a built-in JSON minifier and ZIP level 9, and a documented bridge to run
  PackSquash as an external tool in the Gradle plugin rather than reimplementing image compression. S for
  the minifier, M for the bridge.
- Hosting: Polymath-style "upload to a service and get a URL" is not offered; `ExternalPackHost` expects the
  operator to upload. A `PackUploader` SPI with first-party S3-compatible, GitHub Releases and
  Cloudflare R2 implementations would remove the most common support question. The Gradle plugin already
  has a `publishModrinth`/`publishHangar` HTTP client in `sculk-tooling-core`; reuse it (and the shared
  `SculkHttp`). M-L.
- Delta/versioned URL: content-addressed URLs are already done (`/packs/<sha1>.zip`, good).
- Memory: the embedded host holds all packs in heap (4.3). A disk-backed variant (`LocalPathContent`
  streaming is already used for `WebBody.File` in `KtorWebEngine.kt:150`) would remove the cap.
  `WebBody.File` exists, so `EmbeddedPackHost` could write the bytes to the data folder and serve the
  file. S-M.

### 5.6 Web (S-M)

The module is deliberately small and says "not a dashboard framework". The two DX gaps: no typed JSON body
helpers (`request.json<T>()` over `kotlinx.serialization`; check `WebRequest.kt`, 48 lines, for what it
offers; unverified) and no OpenAPI-ish route listing. A typed `post("/hook", body = Payload.serializer())`
would cover the webhook case that `WebAuth.hmacSha256` was built for. S.

### 5.7 Updates (S)

`UpdateChecker.http` plus `Updates.start` is good. Missing: SemVer pre-release handling is in
`PluginVersion` (not read); the template renders the remote `url` unparsed (good). Add a `changelog`
field when the source has one, and an `Updates.command()` that renders status like `Doctor.command()`.

### 5.8 Doctor (S)

`/sculk doctor` with stable ids SD101-SD109 is the best part of the product for support. Add: a check that
reports pool exhaustion and slow queries (needs 5.1 stats), valkey connectivity, integration version drift
(4.6), and "bound to a public interface without auth" (4.8). Make checks pluggable per module so a module
contributes its own (the data module registers `SD2xx`): today the check list is a fixed set in
`RuntimeChecks.kt`.

### 5.9 Fakes (M) - ranked 10

- `FakeDatabase` and `FakeRepository` (211 + 168 lines) ship inside the production `sculk-data` jar, which
  every plugin relocates and shades or loads at runtime (`sculk-data/src/main/.../testing/`). Same for
  `FakeEconomy`, `FakeLuckPerms`, `FakeWorldEdit` and the other integration fakes, `FakeUpdateChecker`,
  `FakeResourcePacks`, `FakeFactSource`. Harmless but it is dead weight on a server, and they appear in the
  public API reference.
- Move them to the testkit pattern: either `sculk-testkit` (breaking the "no plugin API" rule for
  integrations, so no) or one published test-fixtures artifact per module (`sculk-data:testFixtures` via the
  `java-test-fixtures` plugin, published as `sculk-data-testing`), consistently, and document the rule in
  `MODULES.md` and `CLAUDE.md` (they currently disagree).
- Fault injection: `FakeDatabase` cannot be told to fail the next write, time out, or deadlock; nor can
  `FakeNetwork` drop, delay or duplicate (it has `connect/disconnect`, `FakeNetwork.kt:88-95`), nor
  `FakeEconomy` refuse. Plugin authors test the happy path and the first outage is production. Add
  `database.failNext(DatabaseFailure.QueryFailed(...))`, `network.dropNext(n)`, `economy.refuse(reason)`.
  S each, additive, high value for the "premium reliability" story.
- No fake for `ValkeyCaches`/`ValkeyTransport`; `Cache.local` and `FakeNetwork` cover the contract, so fine.

---

## 6. Documentation gaps

The guides are thorough on the happy path (`databases.mdx` 376 lines, `networking.mdx` 235, `web.mdx` 202,
`discord.mdx` 244, `resource-packs.mdx` 270). Gaps I found by reading headings and bodies:

1. Databases: no section on connecting from a config file with secrets (the example builds `Postgres.server`
   by hand from a `settings` object not shown). Add "Database settings in your config" once 1.6 lands, and
   until then show a complete `@Serializable` DTO with `Secret` and the `getOrElse` handling.
2. Databases: no "how do I do a join / raw SQL" answer (5.1.4), no pagination/streaming (4.3), no pool
   diagnostics, no guidance on `maximumPoolSize` versus the server's `max_connections` across many Sculk
   plugins (each plugin opens its own pool of 10 by default; ten plugins is 100 connections).
3. Databases: retry on deadlock is not mentioned; the transaction section explains lost updates but not
   deadlocks.
4. Cache: Valkey section does not say events are unauthenticated (4.5). It also should show how to build a
   `RedisClient` with password and TLS; the example assumes one exists.
5. Network: say plainly that frames are authenticated but not encrypted, and that Valkey transport
   confidentiality needs TLS on the Lettuce client; and the clock-skew requirement (5.3).
6. Integrations: one table with module, plugin, tested version, softdepend name, whether it needs
   `PaperRuntime`, and what happens on mismatch; also say whether to shade or rely on Paper's library
   loader per module, because `MODULES.md` says "Consumers shade these modules" while Ktor/Lettuce/JDA
   modules say "list under `libraries`". A newcomer will mix them up.
7. Vault: the main-thread behaviour for legacy providers is in KDoc but not in `integrations.mdx`'s economy
   section (check the heading "Economy: VaultUnlocked and Vault"; unverified whether it repeats it).
8. Web: security checklist as a page (loopback default, trusted proxies CIDR, auth required for
   non-loopback), with the Doctor finding from 4.8.
9. Resource packs: memory cost of the embedded host and the disk-backed alternative (5.5); hosting options
   comparison table (embedded, external with verify, upload SPI).
10. Updates: what leaves the server (a GET to Modrinth/Hangar/GitHub with a fixed User-Agent) and how to
    switch it off per plugin and per JVM; a privacy sentence that sells.
11. Testing concept page (`concepts/testing.mdx`): a table of every fake, where it lives, what it models and
    refuses, once 5.9 settles the location.
12. A "choose your transport" decision table (plugin messaging, Valkey, both) with latency, requirement
    (a player online or not), delivery guarantees. The guide has the prose; a table helps.

## 7. Suggested order of work

1. Core first (all additive in core): `IntegrationLoader` (2.1), `SculkFailure.Closed` and
   `IncompatibleIntegration`, `Hex`/`Hmac`/`Secret.strength` (2.5), `SculkHttp` (2.4). One PR.
2. Public shape pass, in one breaking PR per area so the ABI dumps move once: scope-first openers (1.1),
   settings shape and Duration (1.5, 1.6), integration naming (1.4), error-style rule (1.3).
3. Valkey: shared `ValkeyConnection` (2.3), signed cache events (4.5), generation-key `invalidateAll`.
4. Data DX: property-reference fields, transaction options and retry, `connection { }` escape hatch,
   streaming, stats (5.1).
5. Hardening bundle (4.1 to 4.3): vault timeout, JDA ready timeout, bot fan-out cap, pack bytes cap, web
   concurrency cap, async close for Hikari/Valkey/Ktor.
6. Fakes relocation and fault injection (5.9), then the docs list above.

Items 1 and 5 are the ones I would not ship 6.0 without; item 2 is the one that cannot be done after.

## 8. What I did not verify

- Nothing was compiled or run. Behavioural claims about Lettuce, JDA, Hikari and the JDK `HttpClient` come
  from reading Sculk's code and from general knowledge, except the Exposed and Caffeine feature lists,
  which I checked against their current documentation.
- I did not read test sources, `sculk-tooling-core` publishing, `sculk-connection*`, the Velocity pack
  module's body, `RuntimeChecks`, `Dialect.kt`, `Statements.kt`, `RowCodec.kt`, `EntitySchema.kt`,
  `WebDispatcher.kt`, `Routes`/`Route.kt`, `Components.kt`/`Interactions.kt` or the JDA mapping in full.
  Findings on those are limited to what their signatures and neighbours showed.
- The statement about `sculk-config` and `Duration` (1.5) is an absence of evidence from a grep.
