# ADR-0040: Plugin integrations: activation, licensing boundary and snapshot APIs

**Status**: Proposed · **Date**: 2026-12-07 · **Supersedes**: —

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
