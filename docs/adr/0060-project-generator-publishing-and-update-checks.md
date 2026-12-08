# ADR-0060: The project generator, Modrinth and Hangar publishing, and opt-in update checks

**Status**: Proposed · **Date**: 2026-12-08 · **Supersedes**: —

## Context

The last open M6 item is the project generator (`REBUILD.md`: "generated projects build under Gradle and Maven"),
and workstream W8 of `docs/research/p-feature-gap-plan.md` adds what `docs/research/o5-developer-demand.md` lists as
steps 2 and 10 of a new author's first hour: creating a project, and publishing it with an update check and
metrics. `docs/research/m-m6-tooling.md` §8 and `docs/research/f-build-distribution.md` §8 recommend one template
tree in the repository, rendered by a web page on the docs site and a `create-sculk-plugin` CLI, with Gradle's
incubating `BuildInitSpec` and the LGPL IntelliJ plugin as later options. No ADR took that decision. The proof the
milestone needs is a build that generates each template and builds it against the Sculk this checkout publishes,
which is a JVM build; a TypeScript renderer would have to run under Bun inside it.

Publishing and update checks are small, but each touches a secret or the network: a token must never land in a
build file, and a check must never hold up a server's startup or a tick.

## Decision

- **Generator.** The template tree is a set of resources in `sculk-tooling-core`
  (`studio/sculk/tooling/init/templates/`), in a minimal language: `{{key}}` values and line-level
  `{{#if key}}` / `{{#unless key}}` blocks, so any renderer, the docs site's included, can read the same files.
  `ProjectGenerator` renders them, pure and validated (name, group, package, modules against the published module
  table), into four templates: `paper`, `folia` (`folia-supported`), `velocity`, and `network` (a `paper` and a
  `velocity` project in one build), with `paper-plugin.yml` or `plugin.yml`, extra modules placed on the side they
  run on, an optional test-kit test and an optional GitHub Actions workflow pinned by commit. Versions (Sculk,
  Kotlin, the Paper floor API, Velocity, JUnit, the foojay resolver) are embedded at build time from this build's
  own. A snapshot reads `studio.sculk` from `mavenLocal()` only, through `exclusiveContent`.
- **Front end.** `studio.sculk.init`, a settings plugin in the `sculk-gradle-plugin` artifact: applied in the
  settings file of an empty directory, it adds `sculkInit`, which writes the project and finalizes with Gradle's
  `wrapper`. It refuses a directory that already holds a build. Gradle Kotlin DSL is the only output for 6.0.
- **Proof.** `:integration-tests:consumers:verifyGeneratedProjects` generates each template through the published
  settings plugin and builds it with its own new wrapper, tests and `sculkDoctor` included, with deprecations
  failing the build, against a local Maven repository in the shape `publishToMavenLocal` writes. CI runs it after
  `verifyConsumers`.
- **Publishing.** `sculk { publish { modrinth { } hangar { } } }` registers `publishModrinth`, `publishHangar` and
  `sculkPublish`. Requests are built and sent by `studio.sculk.tooling.publish.Publishing` with the JDK client:
  Modrinth `POST /v2/version` (multipart `data` and `file`, the token as `Authorization`), Hangar
  `POST /api/v1/authenticate?apiKey=` for a session, then `POST /api/v1/projects/{id}/upload` (`versionUpload` and
  `files`), the shape `hangar-publish-plugin` sends. Game versions default to the tested anchors from the plugin's
  `apiVersion` up. Tokens are read from an environment variable or a Gradle property, never from the DSL; a task
  fails when its token appears in a `gradle.properties`, build or settings script inside the build, and redacts it
  from every message. `--dry-run` writes the metadata and sends nothing.
- **Update checks.** A neutral module, `sculk-updates`: `UpdateChecker.http` for Modrinth, Hangar or GitHub, one
  unauthenticated GET, suspended rather than blocking, with a timeout and a cached answer; `Updates.start` is the
  opt-in, checking in the plugin's scope after startup and on the async context, logging once per new version, and
  `greet` for the platform's join event, which reads only the cache. `UpdateSettings` sits in the plugin's config so
  the owner can switch it off; `-Dsculk.updates=false` switches every Sculk plugin off.
- **Metrics.** No module and no dependency. bStats is the de-facto service; its client must be shaded and relocated
  into each plugin and is relocated by convention to the plugin's own package, which a shared Sculk copy would
  break. The docs show the two lines that shade and relocate it with `studio.sculk`.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| A TypeScript renderer on the docs site and `bunx create-sculk-plugin` first | The proof runs in a JVM build; a second renderer is still possible on the same template files. |
| Gradle `init --type` through `BuildInitSpec` | Incubating, and how a third-party spec is loaded is undocumented (`m-m6-tooling.md` §8). |
| A `sculkInit` task on the `studio.sculk` project plugin | It needs a build script in a directory that has none yet, and applies Java, Shadow and run-task to do nothing. |
| A Maven archetype or a `sculk:init` goal | Not cheap enough for this step; the Maven plugin has no generation goal and its tests are a separate harness. |
| `minotaur` and `hangar-publish-plugin` | Two more plugins on every author's classpath for two multipart POSTs; neither refuses a committed token. |
| Update checks inside `sculk-paper` and `sculk-velocity` | Every plugin would carry them; the checker is neutral and the join hook is one line per platform. |
| A `sculk-metrics` module over bStats | Relocation is per plugin by design; wrapping it would ship bStats in Sculk's graph for a one-line integration. |

## Consequences

- A template change is a resource change in the tooling core, covered by unit tests of the rendering and by the
  generated builds. A new Sculk module is offered by the generator as soon as it is in the module table.
- The generated Paper template shows three SD008 warnings from Sculk's own generated `PluginLoader`, which uses
  experimental Paper loader API; the Doctor should learn to skip the loader it generates.
- Maven output, a web page and `BuildInitSpec` remain open. `REBUILD.md`'s M6 gate asks for Maven too; until a
  Maven template exists, the generator item is done for Gradle only.
- The publishing requests are proved against a loopback fake, not against Modrinth or Hangar; a field either
  service renames shows only on a real upload.
- Revisit the metrics decision if bStats offers a relocation-free client or authors ask for a Sculk-owned service.
