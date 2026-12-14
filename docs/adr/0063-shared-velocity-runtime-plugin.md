# ADR-0063: A shared Sculk runtime plugin for Velocity

**Status**: Accepted · **Date**: 2026-12-14

## Context

Velocity has no library loader, so every Sculk-based Velocity plugin shades Sculk, Kotlin and kotlinx, and
the Gradle plugin relocates them so two such plugins do not collide: Velocity's `PluginClassLoader` asks its
parent, then its own jar, then every other plugin's loader. A proxy running five Sculk plugins therefore holds
five relocated copies of the Kotlin standard library, kotlinx and Sculk. `MODULES.md` planned
`sculk-velocity-runtime`, a provider plugin that carries them once per proxy, and the 6.0 scope left it for later
(REBUILD.md, 2026-12-08).

The same fall-through makes sharing possible. Velocity creates every plugin's class loader before it constructs
any plugin, in dependency order. A plugin that declares a dependency on the provider and carries no Kotlin or
Sculk of its own therefore resolves those classes from the provider's jar. Its main class can even extend
`SculkVelocityPlugin` from that jar.

The task also asked for "a Velocity runtime with Paper's scope and lifecycle model". `sculk-velocity` already is
that runtime: `SculkVelocityPlugin` and `SculkVelocity.attach` give each plugin its own `VelocityRuntime`, with a
lifecycle over Guice construction, a root `SculkScope`, events, permissions and messaging. A provider plugin
that ran one runtime for every plugin would merge their scopes, failures and shutdown, which Paper never does.

## Decision

`sculk-velocity-runtime` is a published Velocity plugin with the id `sculk`. Its jar (classifier `plugin`) carries,
unrelocated:

- every Sculk library that runs on a proxy with nothing else installed: those whose only `compileOnly` external
  groups are `com.velocitypowered` and `net.kyori`, with their Sculk dependencies (`PublishedModules.velocitySide`,
  the Velocity counterpart of `paperSide`);
- their runtime dependencies: the Kotlin standard library, kotlinx-coroutines, kotlinx-serialization (core, JSON
  and CBOR), snakeyaml-engine, Caffeine and HikariCP, all Apache-2.0;
- a `THIRD-PARTY.txt` with every bundled component and its licence, and the MIT and Apache-2.0 texts.

SLF4J, Adventure and Brigadier are left out: Velocity provides them. Test kits, integrations that need another
plugin (LuckPerms, MiniPlaceholders, Floodgate, ViaVersion, spark) and packet backends are left out; a plugin
that uses one shades it.

The provider starts no runtime for others. Each dependent plugin still creates its own `VelocityRuntime`, so
scopes, lifecycles and failures stay per plugin exactly as when Sculk is shaded. On `ProxyInitializeEvent`
(first) the provider logs its Sculk and Kotlin versions and the plugins that depend on it. It also reads
`META-INF/sculk/velocity-runtime.properties` from each dependent's jar and logs an error when the plugin needs a
newer Sculk or another major version.

Its version is the Sculk version, in `velocity-plugin.json`, readable through Velocity's `PluginContainer`. It
adds no public API.

The Gradle plugin gains `Packaging.VELOCITY_RUNTIME` (experimental, Velocity only):

- `modules(...)` puts the runtime's modules on `compileOnly`; the shaded jar leaves out every component the
  runtime carries and keeps the rest, such as `sculk-luckperms`, unrelocated;
- `velocity-plugin.json` gains a required dependency on `sculk`;
- the jar records the Sculk version it was built with;
- `runVelocity` starts the proxy with the runtime plugin installed.

The default, `SHADE` with relocation, does not change. The build-time Doctor gains SD009 `velocity-runtime`. It
fails `VELOCITY_RUNTIME` outside Velocity, and a jar that carries its own Kotlin or a Sculk module the runtime
already shares. It warns when the version entry is missing. The Maven plugin refuses `VELOCITY_RUNTIME`: Maven's
shade plugin cannot leave out a dependency set computed at build time without the user's configuration.

`:integration-tests:velocity:verifyVelocity` proves it on a real proxy. A second Velocity starts with the runtime
and two plugins that carry neither Kotlin nor Sculk. Both load them from the `sculk` plugin, load typed settings,
run coroutines and Brigadier commands, and pass a Kotlin lambda and a `SculkResult` to each other.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| One runtime in the provider that every plugin attaches to | Merges scopes, failure reporting and shutdown across plugins; Paper gives each plugin its own runtime. |
| A bundle that lists modules by hand | Drifts as modules are added; the rule over `compileOnly` groups is the one `sculk-paper-all` already uses. |
| Bundling the integration modules too | They need LuckPerms, Floodgate or another plugin present, and would make the provider fail to load without them. |
| Relocating inside the provider | The point is that dependents compile against the real `studio.sculk` and `kotlin` names. |
| Making `VELOCITY_RUNTIME` the Velocity default | A proxy without the provider would fail to load the plugin; shading stays the default until the provider is common. |

## Consequences

Server owners install one more plugin, and every plugin built for it shares one Sculk version. A plugin built
against a newer Sculk logs an error naming the update and fails later with a missing class or method, so the
provider must be at least as new as its newest dependent. Since one copy is shared, a plugin cannot pin an
older Sculk. Plugins that shade and relocate keep working beside the provider. SD104 already accepts one shared
unrelocated copy. Paper still gets no shared plugin, as `LICENSING.md` explains.
