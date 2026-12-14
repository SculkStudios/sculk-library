# ADR-0040: Plugin integrations: activation, licensing boundary and snapshot APIs

**Status**: Accepted · **Date**: 2026-12-07 · **Supersedes**: —

## Context

M5 adds adapters for plugins a server operator installs: LuckPerms, VaultUnlocked and Vault,
PlaceholderAPI, MiniPlaceholders, Floodgate, ViaVersion and spark (`docs/research/k-m5-upstreams.md`).
A consumer plugin must load and run whether or not each one is installed, and must not ship any of
their code: PlaceholderAPI is GPL-3.0, VaultUnlocked LGPL-3.0 or later, the ViaVersion and spark
plugins GPL-3.0, and every plugin already provides its own API classes at runtime, so a second copy
breaks type identity.

Paper loads a plugin's `libraries` through a separate class loader that sees the server and
Maven libraries but not other plugins. Code loaded there cannot link against LuckPerms or Vault.

Floodgate's API and spark's API are published only as snapshots (`repo.opencollab.dev`,
`repo.lucko.me`), as the Paper 1.21.x APIs are.

## Decision

Each integration is its own module, compiled `compileOnly` against the upstream API artifact only:
`net.luckperms:api`, `VaultUnlockedAPI` (which carries both `net.milkbowl.vault2` and the legacy
`net.milkbowl.vault`), `me.clip:placeholderapi`, `miniplaceholders-api`, Floodgate's `api` with
Geyser `common` for its enums, `viaversion-api` and `spark-api`. Never a plugin's implementation
module. Repositories are filtered to the one group or module each serves.

Activation follows ADR-0028: the public entry point (`luckPerms()`, `economy(runtime)`,
`placeholderApi(runtime)`, `miniPlaceholders()`, `bedrockPlayers()`, `clientVersions()`,
`serverMetrics()`) probes for an upstream class without initialising it, then loads the adapter by
name, built from its own package so relocation keeps working. Nothing outside the adapter mentions
an upstream type. Absent classes, or an upstream that throws `IllegalStateException` because it has
not enabled yet, return `SculkFailure.MissingIntegration` with a hint to list the plugin under
`softdepend`. A plugin that is present but cannot do what was asked (no economy provider, one
currency, no ticks on a proxy) returns `SculkFailure.UnsupportedCapability`.

Consumers shade the integration modules into their jar, relocated or not, and never shade an
upstream API. The library loader cannot be used for them, for the class-loader reason above.

`sculk-vault` reads VaultUnlocked first and the legacy Vault service as a fallback, because
VaultUnlocked 2.20.1 bridges neither way. Asynchronous VaultUnlocked providers are awaited; every
blocking provider call runs on `ExecutionContext.Global`, which keeps Folia safe since providers
assume the main thread. Sculk does not register itself as an economy provider.

Fakes live in each module's `testing` package, beside the code, as `FakeEffects` and the data fake
do (ADR-0035, ADR-0036), so `sculk-testkit` stays neutral and free of plugin APIs.

Floodgate, Geyser `common` and `spark-api` are pinned by exact snapshot timestamp and recorded in
`gradle/verification-metadata.xml` by SHA-256. Sculk compiles against them and never ships them,
the same carve-out the Paper 1.21.x snapshot APIs have.

The `integrations` suite installs each real plugin, pinned by URL and SHA-256 in
`gradle/servers.json`, on Paper 1.21.4, Paper 26.3 and Folia 26.3.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| One `sculk-integrations` module | Every consumer would compile against every plugin's API, and a licence question in one would reach all of them. |
| Reflection instead of compiled adapters | Loses compile-time checking of the upstream API, for no gain: the probe already keeps absent plugins harmless. |
| Fakes in `sculk-testkit` | Would make testkit depend on seven plugin APIs and on Paper. |
| Waiting for release builds of Floodgate and spark | Neither publishes releases to a Maven repository; the snapshot is the API. |

## Consequences

- A consumer adds `softdepend` entries and shades the modules; the guide says so on every page.
- A missing plugin is a typed failure, never a `NoClassDefFoundError`.
- An upstream snapshot can disappear from its repository; the timestamp pin then fails the build
  loudly, and the next pin is a deliberate catalog change.
- Gradle cannot record a timestamped snapshot (a recorded entry makes `--write-verification-metadata`
  fail with a duplicate key), so the three snapshots are trusted by version pattern, like Paper's.

## Amendment: custom items and WorldEdit (2026-12-07)

### Context

The second batch adds Nexo 1.30.2, Oraxen 1.221.0, ItemsAdder, CraftEngine 26.11, WorldEdit 7.4.6
and FastAsyncWorldEdit 2.16.3. The four item plugins load their content asynchronously after they
enable and again on each reload, so an item read in `onEnable` is missing. Nexo, Oraxen and
ItemsAdder are paid plugins; CraftEngine, WorldEdit and FastAsyncWorldEdit have free builds.
WorldEdit 7.4 is compiled for Java 25, FastAsyncWorldEdit for Java 21. WorldEdit on Folia drops
block writes outside the region the edit runs on.

### Decision

- `sculk-items` gains an experimental `CustomItemSource` extending the stable `CustomItemProvider`:
  the plugin name, whether ids carry the plugin's own namespaces (ItemsAdder's `iasurvival:ruby`,
  CraftEngine's `default:topaz`) or the module's (`nexo:`, `oraxen:`), `isLoaded`, `ids()`,
  `onLoad(scope, action)` and optional `CustomBlocks` and `CustomFurniture`. Each module marks the
  source loaded on the plugin's own event (`NexoItemsLoadedEvent`, `OraxenItemsLoadedEvent`,
  `ItemsAdderLoadDataEvent`, `CraftEngineReloadEvent`), and at activation when the plugin already
  lists items, because none of the four exposes a non-deprecated loaded flag. `CustomItems` also
  asks every source with its own namespaces (never for a `minecraft:` id) and answers
  `ItemsNotLoaded` instead of an unknown id while such a source is still loading. `ItemRef` names
  vanilla, defined and plugin items alike for configuration.
- Entry points take the `PaperRuntime`, whose events carry the load listener: `nexoItems(sculk)`,
  `oraxenItems(sculk)`, `itemsAdderItems(sculk)`, `craftEngineItems(sculk)`. A present but disabled
  plugin is `MissingIntegration` with the `softdepend` hint.
- ItemsAdder's API stub moved from JitPack to Maven Central (`beer.devs:itemsadder-api`); Sculk
  pins 4.0.18-beta-10, the newest stub, for the 4.0.18 plugin. Its POM declares MIT; the plugin
  itself stays proprietary.
- `sculk-worldedit` compiles against `worldedit-core` and `worldedit-bukkit` 7.4.6 and calls only
  what FastAsyncWorldEdit 2.16.3 shares with them (for example `ClipboardFormats.findByFile`, which
  WorldEdit deprecates and FastAsyncWorldEdit alone keeps). It reads schematics and writes Sponge v3
  `.schem` files on `Async`. Edits run on `Async` under FastAsyncWorldEdit, which queues its own
  world writes, and under WorldEdit on the region owning the edit's minimum corner after checking
  that this region owns the whole box: on Folia a box spanning regions is `UnsupportedCapability`
  rather than half applied. On Paper the check is the main thread and always passes.
- Fakes: `FakeCustomItemSource` in `sculk-items`' `testing` package serves all four item modules,
  since they share one interface; `FakeWorldEdit` in `sculk-worldedit`. Neither builds item stacks
  or touches blocks, which need a server.
- The `integrations` suite adds CraftEngine on every server, WorldEdit on the Java 25 servers and
  FastAsyncWorldEdit on Paper 1.21.4 (Java 21). Nexo, Oraxen and ItemsAdder are never downloaded,
  vendored or published in a fixture; unit tests and compilation against their APIs cover them.

### Consequences

- The three paid adapters are checked against their APIs at compile time but never against the
  running plugin; a behavioural change in a paid plugin reaches consumers before CI.
- `sculk-worldedit` requests Java 25 artifacts on its compile classpath; its bytecode stays at 21,
  and it runs only beside an installed engine.
- A WorldEdit edit on Paper still runs on the main thread, the only safe place WorldEdit has;
  FastAsyncWorldEdit is the answer for edits too large for one tick.

## Amendment: votes from server lists (2026-12-14)

### Context

Vote plugins listen for NuVotifier's event, the de facto standard that its forks (azuvotifier,
VotifierPlus) keep under `com.vexsoftware.votifier`. The event is a Bukkit event on Paper and a
plain class on Velocity, fired through each platform's event manager; NuVotifier publishes its API
to JitPack only, under GPL-3.0. Its 2.7 Bukkit build schedules through the Bukkit scheduler, which
Folia refuses.

### Decision

- Three modules. `sculk-votifier` is neutral: the typed `Vote`, the `Votes` handlers and
  `FakeVotes`. `sculk-votifier-paper` and `sculk-votifier-velocity` each adapt one platform's event
  with `votes(runtime)`. One module reaching both platforms would be classed as Paper by the
  author tooling, which reads a module's platform from the APIs it compiles against.
- Handlers are registered on the runtime's events through a node of the caller's scope, so they keep
  `sculk-events`' threading and end with that scope. The voter's UUID is resolved from connected
  players and, on Paper, the user cache; Mojang is never asked.
- The library stops at delivery. Queuing a vote for an offline player, cooldowns, reminders and
  rewards are a vote plugin's product, built on player data and its own storage.
- `nuvotifier-api`, `-bukkit` and `-velocity` 2.7.2 are `compileOnly` from JitPack, through an
  exclusive repository filter; 2.7.3 was never built there, and its API is the same.

### Consequences

- No test server runs NuVotifier yet: its port and its lack of Folia support need a suite of their
  own. The adapters are compiled against the real API and the missing-plugin path is unit-tested.
