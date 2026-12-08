# ADR-0061: bStats as a build feature of the Gradle plugin

**Status**: Proposed · **Date**: 2026-12-08 · **Supersedes**: the metrics bullet of ADR-0060

## Context

ADR-0060 decided that Sculk ships no metrics module and documents the two build lines that shade and relocate
bStats. Its reason still holds: the bStats client must be relocated into each plugin (`MetricsBase` refuses to run
from `org.bstats`), so a shared runtime copy is impossible. But the docs-only answer leaves each author to pick an
artifact per platform, keep its version current, write a relocation that matches the rest of their shading, and
remember that the library loader cannot carry it. `docs/research/r4-frameworks-and-testing.md` row 20 lists this as
a gap against frameworks that make metrics one line. The Gradle plugin already owns Shadow, the relocation prefix
and generated sources, so the two lines can become one without adding anything to a server.

bStats 3.2.1 (`org.bstats:bstats-bukkit`, `bstats-velocity`, both on `bstats-base`) is MIT, read from its POMs on
Maven Central on 2026-12-08. `org.bstats.bukkit.Metrics(Plugin, int)` is public; on Velocity the `Metrics` and
`Metrics.Factory` constructors are private and the factory is injected by Guice, checked with `javap` on 3.2.1.

## Decision

- `sculk { metrics { bstats(12345) } }` sets a service id. With one, the Gradle plugin adds `bstats-bukkit` (Paper
  and Bukkit-style) or `bstats-velocity` at `BStats.VERSION` (overridable as `bstatsVersion`) to `implementation`,
  so it is shaded under every packaging, and relocates `org.bstats` to `bstats` under the relocation prefix, which
  the Doctor sees with the other relocations.
- `generateSculkMetrics` writes a Java class, `SculkMetrics` beside the main class by default, holding the service
  id and a `start` method: `start(Plugin)` on Paper, `start(Metrics.Factory, Object)` on Velocity, where the plugin
  injects the factory. The plugin calls it and owns the returned `Metrics`, including `shutdown()`. The build does
  not start bStats behind the plugin's back: there is no hook into a main class Sculk does not own, and an explicit
  call keeps the plugin's own disable path in charge.
- The artifact choice, the relocation and the generated source live in `sculk-tooling-core` (`BStats`), so a Maven
  goal can reuse them; the Maven plugin does not offer this yet.
- Still no runtime Sculk module and no bStats in any Sculk artifact's graph.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Keep ADR-0060's docs-only answer | Every author repeats the same artifact choice, relocation and version upkeep the build already knows how to do. |
| A `sculk-metrics` runtime module | bStats must be relocated per plugin; a shared copy cannot run. |
| Start bStats automatically from generated code | Needs a hook into the author's main class or lifecycle; a hidden start also hides the `shutdown()` a reloadable plugin needs. |
| A Kotlin generated class | Java compiles in Java-only and Kotlin projects alike, as the generated Paper loader does. |
| Load bStats through the library loader | Loaded libraries are never relocated, and bStats refuses to run unrelocated. |

## Consequences

- The bStats version is pinned in `sculk-tooling-core`; bumping it is a code change Renovate does not see. Authors
  can override it per build.
- A plugin in the default package gets `bstats` under the prefix `libs`, like its other shaded libraries.
- Revisit if bStats publishes a relocation-free client, or if the Maven plugin gains a generation step for it.
