# Sculk Studio 6: rebuild charter

Sculk 6 is a ground-up rewrite. The 5.x tree on `main` is evidence of behaviour users
rely on, lessons already paid for, and mistakes not to repeat. It is not the specification.

## Goal

Be the platform a Kotlin developer starts with when targeting Paper, Folia, Canvas or Velocity,
so that the usual pile of ten unrelated helper libraries is unnecessary, while a tiny plugin can
still depend on one small module.

## Principles

| Principle | What it means in code |
| --- | --- |
| Kotlin first | `suspend`, structured concurrency, receiver DSLs, immutable specs, sealed hierarchies, value classes, kotlinx.serialization. No Java-parity distortion. |
| Progressive disclosure | Every subsystem has a five-line path and an expert escape hatch. Neither requires understanding the whole framework. |
| API first, internals capable | Paper/Canvas/Velocity API by default. Internals only when the API cannot do it or a benchmark proves a material gain in a hot path. |
| Modular | One module, one capability. `sculk-config` never drags in JDA, Ktor, SQL, Redis or a packet backend. |
| Composition before inheritance | `Sculk.attach(plugin)` is the primary entry point. `SculkPaperPlugin` is convenience. |
| Capability, not version | Application modules consume `Native / Emulated / Degraded / Unavailable` capabilities. Version checks live only at adapter boundaries. |
| Ownership, not sync | Work is `Global`, `Region`, `Entity`, `Async` or `Proxy`. The platform adapter decides the thread. |
| Resource ownership | Everything Sculk creates belongs to a `ResourceScope` and closes with it. |
| Templates trusted, values not | Untrusted text enters MiniMessage only through unparsed or component placeholders. |

## Platform contract

| Tier | Targets | Promise |
| --- | --- | --- |
| Current | Paper 26.3 | Every applicable capability. |
| Compatible | Paper 1.21.4 (floor), 1.21.11, 26.1.2, 26.2 | Same high-level API where semantics hold; capabilities report otherwise. |
| Preview | Paper 26.4 (alpha channel) | Pinned and run by the real-server suites that have the plugins they need; becomes Current when Paper 26.4 is stable. |
| Platform-specialised | Folia, Canvas | Region-aware implementations and platform-exclusive features, tested on obtainable builds only. |
| Proxy | Velocity 4.3 | A full runtime, not a utility. |
| Canary | Upcoming Paper / Folia / Canvas / Velocity builds | CI signal. Never advertised as stable. |

Pinned builds and the reasoning behind the floor are in `COMPATIBILITY.md`.

Bytecode targets JVM 21, built on JDK 25. Anything that genuinely needs Java 25 lives in a
clearly named module. Fabric, Sponge, Minestom and Bungee are out of scope for 6.0; the
platform API must not prevent them later.

## Decisions already taken

| Decision | Choice | Reason |
| --- | --- | --- |
| Repository | Same repo, two branches: `main` carries 5.x until 6.0 ships, `dev` carries the rewrite (ADR-0020). | History stays reachable; no code is copied from 5.x. |
| 5.x compatibility facade | Not shipped. `MIGRATION_5_TO_6.md` plus a `sculkMigrate` analysis task instead. | 5.x never reached public distribution; a facade would constrain the new architecture to serve one consumer. |
| Persistence | JDBC + HikariCP + bounded IO dispatcher in 6.0. | Mature and predictable. R2DBC and Exposed are 6.x candidates behind the same repository contract. |
| Code generation | KSP2, Gradle first. Annotations compile into the same models the DSL produces. Planned after 6.0: 6.0 ships the DSL, which is complete without them. | One command model, no runtime scanning. Maven KSP only once CI proves it. |
| Maven | Supported consumption and `sculk-maven-plugin` (metadata and verification goals) in 6.0; the Maven plugin is built in M6 after the Gradle plugin. | Correct metadata and a BOM come first. Maven KSP stays documented as unavailable until CI proves it (ADR-0010). |
| Scope of 6.0 | Every module in `MODULES.md` except those marked planned after 6.0: `sculk-codegen-annotations` and `sculk-codegen-ksp` (scoped out 2026-12-08). `sculk-velocity-runtime`, scoped out the same day, shipped after 6.0.0 (ADR-0063), and so did both codegen modules (ADR-0064). Where a plan is thin it is strengthened, not cut. | The rebuild replaces the whole 5.x surface and the integrations authors rely on. The two scoped out have no code; the DSL covers what the annotation frontends would. |
| Commands | Each platform's own Brigadier: Paper's `io.papermc.paper.command.brigadier` API and Velocity's `BrigadierCommand`. The neutral `sculk-commands` module has no Brigadier dependency (ADR-0022). | Native client-side validation without binding a neutral module to one Brigadier build. |
| Packets | PacketEvents primary, ProtocolLib where tests pass. Both `compileOnly`, never bundled. Scoreboard surfaces on Folia need an opt-in packet module (ADR-0023). | Upstream tracks protocol changes; Sculk should not. Licence stance in `LICENSING.md`. |
| Documentation | A custom Astro site without Starlight (ADR-0031, superseding ADR-0016), described in `DOCS_ARCHITECTURE.md`. | The sidebar is written by hand in reading order and checked by the build: a published page missing from it, or an entry with no page, fails the build. The roadmap is rendered from `MODULES.md`, and per-page platform support comes from frontmatter. |

Decisions that need research evidence are recorded as ADRs under `docs/adr/`.

## Milestones and gates

No milestone writes bulk code before the previous gate is green.

### Status at a glance

| Milestone | State | Left |
| --- | --- | --- |
| M0 Research and architecture | done | |
| M1 Build engineering | done | Its supply-chain checks moved to M3 (in force) and M7. |
| M2 Core and platforms | done | |
| M3 Author experience | done | |
| M4 Content and UI | done | |
| M5 Scenes, assets, world, data, network | done | |
| M6 Tooling and docs | mostly done | A Maven project template. |
| M7 Hardening and release candidate | in progress | The first run of the release workflow, pilot migrations, wider macro benchmarks. After 6.0: a second-runner rebuild. |

### Open release blockers

Each is a line of the [release blockers](#release-blockers) checklist that does not hold yet.

- **First release run.** `.github/workflows/release.yml` (ADR-0062) signs, uploads to Maven Central, waits for
  validation and pushes to repo.sculk.studio. Signing and Central are ready: the `studio.sculk` namespace is
  verified, the release key `6F128C3A9B1013A0D311202DD1CB3D94A75B9306` is published, and the signing key, its
  password, the Central token and the repo.sculk.studio deploy key are repository secrets. It is rehearsed
  locally into a scratch repository; it has not yet run on GitHub, dry or real. A manual dry run needs the
  workflow on the default branch, which still carries 5.x; the tag `v6.0.0` runs it from the tagged commit.

For the maintainer, not a blocker: add required reviewers to the `release` environment in the repository
settings, so a person approves the Central upload; until then its branch policy is the only gate (ADR-0062).
After 6.0, once a version is on Central: run `Release rehearsal` with `compare-central: <version>` to rebuild its tag
and compare every file with what Central serves.

### Milestone detail

Each milestone lists its scope and gate, what was built and what is left. ADRs record the decisions;
`COMPATIBILITY.md` records which servers each suite runs on.

#### M0 Research and architecture

- **Scope:** research reports, this charter, `ARCHITECTURE.md`, `MODULES.md`, `COMPATIBILITY.md`,
  `THREADING.md`, `PERFORMANCE.md`, `SECURITY.md`, `API_POLICY.md`, the `MIGRATION_5_TO_6.md` skeleton,
  `DOCS_ARCHITECTURE.md`, `LICENSING.md`, ADRs.
- **Gate:** documents reviewed and approved; no production code.

#### M1 Build engineering

- **Scope:** convention plugins, JDK 25 to JVM 21, architecture checks, the compatibility generator
  skeleton, publishing, a hand-written CI matrix, the integration harness.
- **Gate:** one module compiled on JDK 25 boots on Java 21 with Paper 1.21.x and on Java 25 with Paper 26.3.
- Dependency verification, lockfiles, the licence allow-list, the SBOM and provenance were planned here.
  Verification and the allow-list are in force since M3; lockfiles are not used (`LICENSING.md`); the
  SBOM and provenance are M7.

#### M2 Core and platforms

- **Scope:** `sculk-core`, `sculk-coroutines`, `sculk-platform-api`, `sculk-paper`, `sculk-canvas`,
  `sculk-velocity`, region batching, `sculk-testkit`, real-server tests.
- **Gate:** Folia and Canvas threading scenarios pass on real servers; no `runBlocking` in runtime code.
- Threading is proven on real Paper, Folia, Canvas and Velocity.

#### M3 Author experience

- **Scope:** text, then translations on Adventure stores (ADR-0024); placeholders; config; commands with
  `sculk-commands-paper` and `sculk-commands-velocity` (ADR-0022); events; permissions. Carried over from
  M1: dependency verification metadata and the licence report with its allow-list in `check`. Added: a
  CI server matrix generated from the anchors and Fill, and method-level probes in the compatibility
  generator.
- **Gate:** two example plugins run on the full matrix; JMH baselines for rendering and commands;
  supply-chain checks fail the build on a violation.
- Text with translations on Adventure and CLDR 49 plurals; config with previews of what a load would
  change; events with filters, expiry and `events.next`; placeholders; permissions.
- Commands: typed bodies per kind of sender, optional arguments anywhere, enum and choice arguments,
  suspending suggestions with tooltips, keyed cooldowns, rate limits and bypass permissions, paged
  clickable help, errors that point at the mistake, answers in each sender's language, commands added
  and removed at run time, a command tester and tree snapshots, and a command manifest the Doctor audits.
- Economy and network examples run on every server.
- Every server is pinned in `gradle/servers.json` and checked against the catalog and `COMPATIBILITY.md`;
  the compatibility scan records each anchor's Adventure, Brigadier and JSpecify.

#### M4 Content and UI

- **Scope:** items, PDC, registry, recipes, inventory, dialogs, presentation, the config admin UI.
- **Gate:** menu, staff and HUD examples rebuilt; Folia inventory-ownership tests pass.
- Items with PDC and item values, specs read from configuration, heads, and maps drawn per viewer;
  the registry with aliases checked against every supported version and lenient names with
  suggestions; recipes; menus with anvil, sign and trade prompts, input slots, navigation, ticking and
  animated slots, menus from configuration and vanilla workstations; dialogs, dynamic and registered;
  the presentation render graph with every native surface, scoreboard leases, HUD rules and shared
  sidebars; the in-game config editor.
- `sculk-prompts` asks a question on the best surface the player has, a Bedrock form through
  `sculk-prompts-floodgate` first.
- A real test client joins the server suites (ADR-0029); the HUD, shop and staff examples run together
  with it on Paper 1.21.4 and 26.3, Folia and Canvas.
- `sculk-presentation-packets` moved to M5, after the packets API it builds on.

#### M5 Scenes, assets, world, data, network

- **Scope:** NPCs, scenes, effects, resource packs, world, entity, data, cache, network, packets,
  `sculk-presentation-packets`, integrations, Discord, web.
- **Gate:** real-database CI with Valkey; a Paper to Velocity network test; packet tests on every
  anchor. Met, with Folia and Canvas as well.

| Area | Modules | ADR |
| --- | --- | --- |
| NPCs | `sculk-npcs` on mannequins, `sculk-npcs-packets` where mannequins are missing and for per-viewer names | 0033, 0047 |
| Scenes | `sculk-scenes` on display entities, `sculk-scenes-packets` for per-viewer text for everyone | 0032, 0046 |
| Effects | `sculk-effects`, `sculk-effects-packets` for waypoints at a place | 0035, 0046 |
| Resource packs | `sculk-resourcepack`, `-model`, `-ktor`, `-velocity` | 0043 |
| World and entities | `sculk-world`, `sculk-entity` | 0034, 0045, 0038 |
| Data and cache | `sculk-data` and its four drivers, `sculk-cache`, `-caffeine`, `-valkey` | 0036, 0037, 0041 |
| Network | `sculk-network`, `sculk-network-valkey` | 0041 |
| Packets | `sculk-packets-api` with PacketEvents and ProtocolLib backends, `sculk-presentation-packets` | 0039 |
| Integrations | LuckPerms, VaultUnlocked with Vault fallback, PlaceholderAPI, MiniPlaceholders, Floodgate, ViaVersion, spark, Nexo, Oraxen, ItemsAdder, CraftEngine, WorldEdit and FastAsyncWorldEdit | 0040 |
| Discord and web | `sculk-discord`, `sculk-discord-jda`, `sculk-web`, `sculk-web-ktor` | 0044, 0042 |

- Packet NPCs are tested with two real clients on Paper 1.21.4 and 26.3, Folia and Canvas.
- Resource packs are tested with a real client on Paper 1.21.4 and 26.3, and proxy packs on a real
  Velocity 4.3.1 with two backends.
- The world module is tested on Paper 1.21.4, 26.1.2 and 26.3, Folia 26.3 and Canvas 26.3.
- Data steps 1 to 6 (below) run on all four engines.
- The paid Nexo, Oraxen and ItemsAdder are compiled and unit-tested only.
- What each module covers is in `MODULES.md`.

#### M6 Tooling and docs

- **Scope:** the Gradle plugin, the BOM, the catalog and `sculk-paper-all`, the Maven plugin, the docs
  portal, the project generator, Modrinth and Hangar publishing, `sculk-updates`, the Doctor, internals
  only if benchmarked.
- **Gate:** generated projects build under Gradle and Maven; docs and snippets build in CI.
- Gradle plugin `studio.sculk` (ADR-0049, ADR-0051): metadata for all three flavours, library loading
  through `libraries` or a generated Paper loader, shading with relocation, run tasks with opt-in hot
  swap, bStats in one line, translation-bundle lint, resource packs with validation and typed assets,
  the compatibility report over an embedded Paper API index, and `sculkMigrate`. Proved by TestKit builds
  on Gradle 9.7.0 and 9.9.1 with the configuration cache.
- BOM, catalog and `sculk-paper-all`, generated from the projects that apply `sculk.publish` and proved by
  a Gradle and a Maven consumer in `verifyConsumers` (ADR-0048).
- `sculk-maven-plugin` with `sculk:metadata`, `sculk:doctor` and `sculk:relocations`, its descriptor
  written by Sculk's own annotation processor and checked against `maven-plugin-plugin` 3.16.0, proved by
  real builds on Maven 3.9.16, 3.10.2 and 4.0.0-rc-7 (ADR-0050).
- The Doctor: build-time checks SD001 to SD008 and runtime checks SD101 to SD110 with `/sculk doctor`,
  `doctor.json` and a startup summary (ADR-0049, ADR-0052).
- The generator for Gradle: `studio.sculk.init` and `sculkInit` render the Paper, Folia, Velocity and
  network templates with agent instructions (`AGENTS.md`), each built with its own wrapper, tests and
  Doctor by `verifyGeneratedProjects` (ADR-0060).
- Modrinth and Hangar publishing and `sculk-updates` (ADR-0060).
- The docs site on a custom Astro stack (ADR-0031), with Markdown and `llms.txt` exports, an API index,
  and compiled snippets on every page with Sculk Kotlin (below).
- **Left:** a Maven project template.

#### M7 Hardening and release candidate

- **Scope:** macro benchmarks, leak tests, concurrency tests, a security audit, pilot migrations, the
  migration guide, a reproducible signed release, a CycloneDX SBOM, build-provenance attestations and a
  second-runner checksum rebuild. Evidence: `docs/research/n-m7-hardening-and-release.md`.
- **Gate:** every [release blocker](#release-blockers) is checked.

Done:

- **Leaks.** `integration-tests/leaks` disables a plugin using most of Sculk under a real client on
  Paper 1.21.4 and 26.3, and requires its class loader collected with no thread, listener, command,
  task, channel, service, permission, ticket or translation left. Folia is not run (`COMPATIBILITY.md`).
- **Concurrency.** Lincheck 4.0 model checking and stress tests in a `lincheckTest` source set per
  module (`lincheckTest`, `lincheckTestJdk25`) cover resource scopes, cooldowns, confirmations, dialog
  showings, the click budget, callback uses, the network replay window, idempotent answers and the
  cache's shared loads. Scoreboard leases are confined to their owner thread and are not modelled.
- **Fuzzing.** Jazzer 0.30.0 targets in `fuzzTest` cover player MiniMessage values and chat, amounts,
  command lines, network frames and payloads, Valkey cache events and stored values, configuration
  YAML, signed cookies and pack JSON, each under a time and allocation budget. Seeds and past failures
  replay as tests; `fuzz` fuzzes one target. Each target ran 60 s clean after the fixes below. CI runs the Lincheck and fuzz suites on pull requests; the
  `Fuzz` workflow fuzzes every target on demand.
- **Supply chain.** A CycloneDX SBOM on every published module but the Gradle plugin, and an aggregate
  from `cyclonedxBom`, scanned by osv-scanner in CI. One Central Portal bundle through nmcp, checked by
  `verifyCentralBundle` before any upload. Jars, sources, javadoc, POMs, module files and SBOMs rebuild
  byte for byte in a second directory (`checkReleaseReproducible`, the `Release rehearsal` workflow) and
  on a second runner image (ubuntu-22.04 against ubuntu-24.04, the same Temurin 21 and 25; the rehearsal
  gates, `release.yml` repeats it beside the Central upload), signed with a throwaway key, SBOMs included. gitleaks scans the whole history in CI; it is clean after
  two reviewed false positives.
- **Migration guide.** `MIGRATION_5_TO_6.md` has a symbol table for every 5.x area: core, platform, text,
  config, registry, items, commands, inventory, presentation, scenes and effects, data, packets, Discord and
  web. Each row was checked against the 5.x ABI dumps and the 6.0 ones; a symbol 6 drops names its
  replacement or says it is removed.
- **Provenance and code scanning.** `release.yml`'s `attest` job records signed SLSA build provenance
  (`actions/attest-build-provenance`, pinned by SHA) for every published jar, every module SBOM and the
  aggregate SBOM once Central has accepted the release, before the push to repo.sculk.studio; it is the only
  job with `id-token: write` and `attestations: write`. The `CodeQL` workflow analyses the docs'
  TypeScript on pull requests into main, pushes to main and weekly. Kotlin is not analysed yet: CodeQL 2.27.6
  refuses Kotlin 2.5.0 ("supports versions below 2.4.30"), so the java-kotlin job returns once a CodeQL release
  supports 2.5.
- **Release signing and Central** (ADR-0062). The `studio.sculk` namespace is verified on Maven Central; releases
  are signed by `6F128C3A9B1013A0D311202DD1CB3D94A75B9306` (Sculk Studios Releases, on keys.openpgp.org until
  2029-12-07); the signing key, its password, the Central token and the repo.sculk.studio deploy key are
  repository secrets under the names `release.yml` reads.
- **Security audit.** Its hardening is in: shared pack bodies with download caps, a whole-fetch deadline
  and CGNAT refusal for external packs, `FileRoot` short names, path parameters, IPv6 rate-limit buckets,
  environment placeholders, permissions and stale values in the config editor, dialog answers bound to
  their showing and the plugin's lifetime, limited and reach-checked virtual entity clicks, and bounded
  Valkey cache events.
- **Benchmarks** (`PERFORMANCE.md`). JMH microbenchmarks with `-prof gc` cover text with placeholders,
  menu diffs, the HUD render graph, the packet pre-filter, per-viewer scene text, filtered chat,
  commands, item specs, config and caches; `compareBenchmarks` fails on a 20% regression against a
  committed baseline. A packet no handler claims costs under 10 ns and allocates nothing, in the backends
  as well. `integration-tests/macro` measures tick time with and without Sculk under 50 real protocol
  clients: +3.44 ms mean on Paper 26.3 and +3.85 ms on Folia 26.3.

Defects these suites found, each fixed with a regression test:

- Leaks: kotlinx worker threads and thread event loops of a plugin's own coroutines copy, Brigadier
  nodes and help topics kept after a disable, and dialog callbacks held by Paper.
- Concurrency: two confirmations racing for one sender both missed the pending one; a confirmation is
  now one atomic step per sender.
- Fuzzing: a five-byte CBOR header declaring 2^31 elements made decoding throw `OutOfMemoryError`
  (`CborBounds` now checks every declared length first); a key argument with a bad namespace character
  threw `StringIndexOutOfBoundsException` from Adventure (in `sculk-effects` as well); pack JSON numbers in other scripts' digits
  threw `NumberFormatException`; a configuration file of only comments threw `UnsupportedOperationException`, and a
  comment in an unclosed anchored list `ClassCastException` from snakeyaml-engine; a key over 128 characters followed by blank lines was
  rewritten into a file that no longer parsed (such a file is now left untouched).
- Macro benchmark: a sidebar re-rendered every line when one placeholder changed. A change now
  re-renders only the lines that use it (22.4 µs to 4.6 µs, 78 KB to 19 KB per change), and the Paper
  cost fell from +6.16 ms to +3.44 ms.

Left:

- Required reviewers on the `release` environment: a repository setting for the maintainer, not a blocker.
- The first release through `release.yml` (ADR-0062): a dry run on GitHub, then the tag `v6.0.0`; the licence
  report as a release asset. A Plugin Portal listing is optional, since the plugin markers are on Central.
- After 6.0: the first run of `Release rehearsal` with `compare-central: 6.0.0` once 6.0.0 is on Central; it is
  written and tested against a stand-in for Central, not yet against the real thing.
- Pilot migrations of the in-house plugins (ADR-0017).
- Macro benchmarks at 100 and 500 viewers and on Canvas, and a CI baseline recorded from the
  `Benchmarks` workflow.

### Order inside M5: data

The whole data plan ships in 6.0 (ADR-0014). It is built in this order, each step usable and
tested on real SQLite, MySQL, MariaDB and PostgreSQL before the next starts, so the most-used
path is solid first:

1. Pool and dispatcher: HikariCP behind the bounded IO dispatcher, driver modules, SQLite settings.
2. Repositories generated from kotlinx descriptors, executed only through prepared statements with
   bound parameters, upserts and batching.
3. Transactions spanning repositories.
4. Additive entity-table migration, then the versioned script runner with history and checksums.
5. Dialects completed for every engine in the suite.
6. Query DSL, compiled to prepared statements by the same dialects; nothing in it concatenates
   values into SQL.

### Done in M6: compiled snippets everywhere

`:tooling:docs-snippets` compiles every Kotlin and Java block of the README and of every docs page with
Sculk Kotlin: the guides, concepts, start, reference and migration pages, 59 pages marked `compiled: true`
(`DOCS_ARCHITECTURE.md`, "Compiled examples"). The classpath is every published library and the plugin
APIs they compile against, Velocity's included. Each page's prelude declares what its prose says the reader
already holds, so the examples stay short. Not compiled, by design:

- Code for another library on a migration page, marked `foreign`, and code shown as wrong, marked `nocompile`.
- Build scripts titled `*.kts`, YAML and Maven POMs; `:integration-tests:consumers:verifyConsumers` builds
  the Gradle and Maven setups the start pages show.

### After 6.0: tooling for coding assistants

Recorded so they are not built early. The docs already publish Markdown, `llms.txt`, an API index and
generated `AGENTS.md` files (`docs/research/r5-llm-friendly.md`).

- **An MCP server** that answers from the API index and the docs: look up a symbol, its stability and
  platform support, and the page that explains it.
- **A Claude Code plugin** bundling that server with skills for creating a project, adding a command or menu
  and reviewing Folia safety.
- **`sculkAgentDocs`**: a docs bundle published with each release and pinned to it, so an assistant
  offline or on an older version reads the matching pages instead of the live site.

## Definition of done for a public feature

Implementation · tests · integration tests where platform behaviour is involved · KDoc contract ·
docs page with metadata · compiled example · threading contract · compatibility contract · error
behaviour · resource cleanup · stability marker · performance sanity check · `.api` dump.

## Release blockers

6.0 does not ship while any line below fails.

| Blocker | State |
| --- | --- |
| A Paper anchor fails | Held: the real-server suites run on every anchor in CI. |
| Declared Folia or Canvas support fails | Held: the same suites run on Folia and Canvas. |
| Velocity fails | Held: the Velocity suites run on a real proxy. |
| A platform-neutral module reaches Bukkit | Held: the architecture check fails the build. |
| Blocking IO on a known tick path | Held by API shape: database, cache and HTTP calls are suspend-only. |
| A coroutine outlives its scope | Held: the leak suite and `assertClean()` audits. |
| Compatibility docs disagree with CI | Held: `checkServerMatrix` compares `COMPATIBILITY.md` with `gradle/servers.json`. |
| An example or documentation snippet fails to compile | Held: `:tooling:docs-snippets` compiles the README and every docs page with Sculk Kotlin in `./gradlew build`. |
| An API dump change is unreviewed | Held: committed ABI dumps are checked by the build. |
| The migration guide is incomplete | Held: `MIGRATION_5_TO_6.md` maps every 5.x module and every public 5.x class and top-level function, checked against the 5.x and 6.0 ABI dumps, with the behaviour that changed. |
| Maven or Gradle consumers cannot build | Held: `verifyConsumers` builds a Gradle consumer (BOM, catalog, `sculk-paper-all`, the `studio.sculk` plugin through `pluginManagement`) and a Maven consumer (BOM, `sculk-paper-all`, `sculk-maven-plugin`), against this build's publications and, in the release workflow, against the staged release. |
| Release artifacts are unsigned or cannot be published | Held: the release key is published, the `studio.sculk` namespace is verified on Central, and the signing key, Central token and deploy key are repository secrets (ADR-0062); unsigned releases are refused by the build. |
| A release does not reach Central and repo.sculk.studio intact | **Open** until `release.yml` has run on GitHub; rehearsed locally (ADR-0062). |
| Release artifacts are not reproducible | Held: every file rebuilds byte for byte in a second directory (`checkReleaseReproducible`) and on a second runner image, ubuntu-22.04 against ubuntu-24.04 (`Release rehearsal`, gating; `release.yml` repeats it beside the Central upload and gates nothing). `Release rehearsal` with `compare-central: <version>` rebuilds a released tag and compares every file with what Central serves; its first run waits for 6.0.0 to be on Central. |
| A dependency boundary is broken | Held: the architecture check. |
| Dependency verification, the licence allow-list, the SBOM or provenance attestations are missing | Held: verification and the allow-list fail the build, every module and the release carry a CycloneDX SBOM, and `release.yml` attests build provenance for the jars and SBOMs; CodeQL scans the docs on pull requests into main (Kotlin once CodeQL supports 2.5). |
| A module marked for 6.0 is missing | Held: every 6.0 module in `MODULES.md` is done, and since 6.0.0 `sculk-velocity-runtime` (ADR-0063) and `sculk-codegen-annotations` and `sculk-codegen-ksp` (ADR-0064); the BOM and catalog, generated from the published projects, name the annotations and leave out the processor, a build tool. |

## Code

- Comments state an invariant, a concurrency requirement, a security boundary, a compatibility
  reason, an upstream bug or a non-obvious performance choice. One to three lines. No history,
  no banners, no narration of what the code does.
- KDoc states the contract: what it does, which thread it requires, how it fails. It never
  restates its identifier.
- No `!!`. No operator-overload DSLs. No nested receivers where `this` is ambiguous. Public data
  is immutable; mutable internals are encapsulated and measured.
- Files stay focused. Functions stay short. Early returns over nesting.
- `./gradlew build` is green with explicit API, warnings as errors, ktlint, architecture checks
  and API validation. Every change to the public surface shows up in a committed `.api` diff.

## What Sculk 6 is not

Not another LuckPerms, WorldEdit, PacketEvents, Adventure, Ktor, JDA or ORM. Not a reflection
DI container, a runtime annotation scanner, an NMS-first framework, a packets-first framework, a
pre-1.21 compatibility layer, or a web UI framework forced into inventories. Those projects are
integrated, not rebuilt.

## Audit 2026-10-12

Corrections made to the plan after review. Details are in the commits of that date.

| Area | Correction |
| --- | --- |
| Scope | Every planned module ships in 6.0; `sculk-viaversion`, internals and `sculk-maven-plugin` moved out of 6.1. Narrowed 2026-12-08: the Velocity runtime and codegen frontends are planned after 6.0; both shipped on `dev` for 6.1 (ADR-0063, ADR-0064). |
| Modules | `MODULES.md` shows done / in progress / planned; `sculk-core` lists no coroutines dependency; `sculk-paper-all` is a POM-only aggregate. |
| Commands | ADR-0022 supersedes ADR-0009: platform Brigadier only, neutral module without Brigadier, new `sculk-commands-paper` and `sculk-commands-velocity`. |
| Architecture rule | `com.mojang.brigadier` is platform API (forbidden in neutral modules); the rest of `com.mojang` stays internals-only. Enforced by `ModuleRules` in `build-logic`. |
| Velocity | Removed the false claim that Velocity accepts custom argument types. |
| Folia HUD | ADR-0023 supersedes ADR-0012: on Folia, sidebar, below-name and nametag teams are `Unavailable` without the opt-in `sculk-presentation-packets`. |
| Licences | Paper is GPL-3.0 with no classpath exception; MiniPlaceholders is Apache-2.0; rows added for WorldEdit, FAWE, ViaVersion, spark, PlaceholderAPI, Vault, VaultUnlocked, LuckPerms, Floodgate, Oraxen, Nexo, ItemsAdder; shade refusal list extended. |
| Velocity runtime | `sculk-velocity-runtime` stays in 6.0 as an optional provider plugin; `LICENSING.md` no longer says otherwise. Reversed 2026-12-08: planned after 6.0. Done 2026-12-14 (ADR-0063). |
| Supply chain | Verification and the licence allow-list are in force since M3; lockfiles are not used (see `LICENSING.md`); SBOM and provenance remain M7 release blockers. |
| Economy | `sculk-vault` targets VaultUnlocked, with legacy Vault as fallback. |
| Compatibility | Removed fallbacks below the 1.21.4 floor (`ItemMeta`, `editMeta`, `createInventory`) and the `ItemMeta` benchmark. |
| Adventure | Shared modules compile once and run their tests again against Adventure 5.2.0 jars; they are not compiled twice. |
| CI matrix | One shared `ServerMatrix` in `build-logic` feeds every suite; deriving its pins from Fill stays planned. |
| Experimental API | Per-method opt-ins and probes for 26.3 `ArgumentTypes.angle`, `axes`, `columnBlockPosition`, `columnFinePosition`, `blockInWorldPredicate`. |
| Translations | ADR-0024: translations on `MiniMessageTranslationStore` and `GlobalTranslator`, with CLDR plurals. |
| Network | Valkey transport in its own `sculk-network-valkey`; plugin messaging reports a missing carrier; no routing through `sculk-data`. |
| Resource packs | ADR-0025: creative assessed; Sculk keeps a narrow own model until creative publishes a release covering 1.21.4 to 26.3. Rechecked in ADR-0043 (2026-12-07): still no release since 1.7.3. |
| Data | Work order fixed: repositories and prepared statements first, query DSL last. |
| Research | Stale kaml, 1.21.11-floor and 5.x-name content marked; PacketEvents repository reconciled (CodeMC, not Maven Central). |
| Migration guide | Dropped the "layered sources" claim, which no decision backs. |
| Charter | Canary row moved into the platform table. |
| Region contexts | A region context names a chunk, not a section computed at an assumed width; executors expose the real region shift, read from Folia and Canvas, and batches group by it. Proven on Folia at grid-exponent 4 and 5. |
| Lifecycle | Phases run in order and every action runs even when one throws; a runtime that never finished starting runs no startup actions while stopping; closing is idempotent and never leaks the scope. |
| Execution | Scopes cancel coroutines before closing resources; refused dispatches cancel on a dedicated thread; every executor retires its pending work at shutdown; zero delays mean the next tick; repeating, cron and batch tasks survive a failing run; the debouncer never cancels a running action; cron follows daylight-saving changes and refuses impossible dates. |
| Platforms | Removed entities and unloaded worlds are unowned; async work is bounded per plugin; a failed start logs once and disables at once; Canvas is detected by class as well as brand; Velocity enters READY when the proxy listens. |
| Test kit | Fakes, including a clock, live in `sculk-testkit` instead of unpublishable test fixtures; the fake executor models ownership per thread. |
| Build and CI | Root-anchored ignore patterns; unsigned releases refused; Canvas server jar pinned by SHA-256; warnings are errors in test code too; Gradle cache written from dev; canary runs on version changes. |
