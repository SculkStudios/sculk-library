# Licensing

Sculk Studio is MIT licensed. This file records how optional dependencies with other licences
are kept separate so that remains true for every artifact we publish, and what consumers must know
when they bundle Sculk into their own plugins. It is a documented engineering stance, not legal
advice. Licences below were read from each project's repository on 2026-10-12 unless marked
unverified.

## Published artifacts

Every `studio.sculk:*` artifact is MIT, contains only Sculk source, and has a runtime dependency
graph limited to MIT, Apache-2.0, BSD and public-domain libraries (Kotlin, kotlinx, snakeyaml-engine,
HikariCP and the SLF4J API it needs, Caffeine). Adventure is provided by the server and never
bundled.

One artifact bundles third-party code: `sculk-velocity-runtime`'s `plugin` jar, a Velocity plugin
(ADR-0063). It carries Sculk (MIT) and, unmodified and unrelocated, the Kotlin standard library,
JetBrains annotations, kotlinx-coroutines, kotlinx-serialization (core, JSON, CBOR), snakeyaml-engine,
Caffeine with JSpecify and Error Prone annotations, and HikariCP, all Apache-2.0. SLF4J is left out because
Velocity provides it. The jar lists each component with its licence in
`META-INF/sculk-velocity-runtime/THIRD-PARTY.txt` beside the MIT and Apache-2.0 texts. The build fails when
a component without a recorded licence would be bundled, so a new dependency cannot slip in unlisted.

MIT asks that its text travels with every copy, the copy shaded into a plugin included. So every published jar
carries this repository's `LICENSE` as `META-INF/LICENSE-sculk-studio.txt`, and `verifyJarLicence`, part of `check`,
fails when one does not. The path is Sculk's own, so it displaces no other library's `META-INF/LICENSE`. The Gradle
plugin and the `maven-shade-plugin` configuration `sculk:relocations` prints both keep the licence and notice texts of
every shaded library that uses the same path.

The build enforces this: `checkLicense`, which CI runs on every build and every publish task depends on,
checks each published module against `gradle/allowed-licenses.json` and fails when anything else reaches its
runtime classpath.

## Data Sculk ships

| Upstream | Licence | Sculk artifact | Notes |
| --- | --- | --- | --- |
| Unicode CLDR 49 plural rules (`cldr-json`, `supplemental/plurals.json`) | Unicode-3.0 (permissive) | `sculk-text` | Vendored in `sculk-text/src/cldr` and turned into Kotlin at build time. The licence asks for its notice to travel with the data and anything derived from it, so the jar carries it as `META-INF/LICENSE-unicode-cldr.txt`. |

## Build tooling Sculk publishes

`sculk-gradle-plugin`, `sculk-maven-plugin`, `sculk-tooling-core` and `sculk-codegen-ksp` are MIT and run in the author's build,
never on a server; nothing from them reaches a plugin jar except the metadata file and the generated loader
source, which the author's build writes. The plugins depend on these at build time (licences read from each
repository on 2026-12-07 and 2026-12-08):

| Upstream | Licence | Used for | Notes |
| --- | --- | --- | --- |
| jpenilla run-task 3.1.0 (`run-paper`, `run-velocity`) | Apache-2.0 | `runServer`, `runFolia`, `runVelocity` | Gradle Plugin Portal only. |
| Shadow 9.6.1 (`com.gradleup.shadow`) | Apache-2.0 | Shading, relocation, service-file merging | Brings Ant, commons-io, commons-codec, jdependency, plexus-utils, plexus-xml, log4j-core and kotlin-metadata-jvm (Apache-2.0), ASM (BSD-3-Clause, through jdependency) and JDOM 2 (BSD-style JDOM licence) into the build only. |
| Gradle plugin-publish 2.2.1 | Apache-2.0 | Publishing the plugin | Sculk's own build only; brings `maven-model` (Apache-2.0). |
| jpenilla resource-factory 1.5.0 | Apache-2.0 | Not used | Assessed (ADR-0049): its runtime variant requires Gradle 9.9.2. The metadata writers in `sculk-tooling-core` are Sculk's own code. |
| Maven 3.9.16 API (`maven-plugin-api`, `maven-core`, `maven-model`, `maven-artifact`) | Apache-2.0 | Compiling `sculk-maven-plugin`'s Mojos | `compileOnly`, without their dependencies: Maven itself supplies them to every plugin at run time, so they are not in the plugin's POM. |
| `maven-plugin-annotations` 3.16.0 | Apache-2.0 | The Mojo annotations | `compileOnly`, class retention; read by Sculk's own descriptor processor (`tooling/maven-descriptor`, never published, ADR-0050). |
| `maven-shade-plugin` 3.6.2 | Apache-2.0 | Shading in a Maven build | Not a dependency: `sculk:relocations` prints its configuration for the author's POM. |
| `maven-plugin-plugin` 3.16.0 | Apache-2.0 | Not used to build | Only the functional test runs it, to compare its descriptor with Sculk's (ADR-0050). |
| ProGuard 7.10.0 (`com.guardsquare:proguard-base`, with `proguard-core`) | GPL-2.0 | `sculk { obfuscate { } }` in the author's build | Not a dependency of any Sculk artifact. The author's build resolves it into its own `sculkProguard` configuration (version overridable) and runs it as a separate program in its own JVM, over the plugin's own classes; none of its code enters the plugin jar or the Gradle plugin, so its licence does not reach what either ships. Brings proguard-core (Apache-2.0), the Kotlin standard library, Gson and Log4j (Apache-2.0) and `org.json` (public domain) onto that tool's class path only. Read from its POM on Maven Central on 2026-12-14. |
| paperweight-userdev | LGPL-2.1 | Not used | Never a dependency of the plugin; authors who need it apply it themselves. |
| KSP 2.3.15 (`symbol-processing-api`) | Apache-2.0 | `sculk-codegen-ksp`, the annotation processor (ADR-0064) | Its only runtime dependency besides the Kotlin standard library; runs in the author's build. The Gradle plugin (`com.google.devtools.ksp`) and `symbol-processing-aa-embeddable` (Apache-2.0) are used by Sculk's own build and tests and are applied by the author, never by `studio.sculk`. Read from the repository on 2026-12-14. |

The project generator (`sculkInit`, ADR-0060) writes files from templates that are Sculk's own MIT source; the
projects it writes belong to their authors and pull only the dependencies listed above and Paper or Velocity API.
Modrinth and Hangar publishing uses the JDK's HTTP client and no library. Metrics are not a Sculk module: with
`sculk { metrics { bstats(id) } }` the Gradle plugin adds bStats 3.2.1 (`org.bstats:bstats-bukkit` or
`bstats-velocity`, with `bstats-base`; MIT, read from their POMs on Maven Central on 2026-12-08) to the author's
`implementation` and relocates it into their plugin (ADR-0061). It is never a dependency of a Sculk artifact; the
author's jar carries it. The bStats jars hold no licence file, so `sculk-tooling-core` carries the `LICENSE` of the
bStats repository at tag `v3.2.1` (read there on 2026-12-16) and the Gradle plugin puts it in the author's jar as
`META-INF/LICENSE-bstats.txt`. The Maven plugin has no metrics setting: a Maven author who adds bStats by hand
adds that text too.

The provided-API list above has an executable copy in `sculk-tooling-core` (`ProvidedApis`), which the
Doctor's SD005 check reads; the two change together.

## Test-only tools

Used by the server suites in CI and never published, shaded into a Sculk artifact or loaded by a
consumer (ADR-0029).

| Upstream | Licence | Used by | Notes |
| --- | --- | --- | --- |
| MCProtocolLib | MIT | `integration-tests/bot` | The headless client the suites drive; runs in its own JVM. |
| ViaVersion | GPL-3.0 | test servers older than the client; `integration-tests/integrations` | Downloaded by SHA-256 into a test server's plugins folder only. |
| LuckPerms, VaultUnlocked, PlaceholderAPI, MiniPlaceholders, Floodgate plugin jars | MIT, LGPL-3.0 or later, GPL-3.0, Apache-2.0, MIT | `integration-tests/integrations` | Downloaded by URL and SHA-256 from `gradle/servers.json` into a test server's plugins folder only (ADR-0040). |
| CraftEngine 26.11 (community build), WorldEdit 7.4.6, FastAsyncWorldEdit 2.16.3 plugin jars | GPL-3.0-only, GPL-3.0, GPL-3.0 | `integration-tests/integrations` | Downloaded from Modrinth by URL and SHA-256 into a test server's plugins folder only. Nexo, Oraxen and ItemsAdder are paid and never downloaded, vendored or put in a fixture. |
| PacketEvents 2.15.1, ProtocolLib 5.4.0 and its 2026-11-26 development build | GPL-3.0; GPL-2.0-or-later | `integration-tests/packets`, `integration-tests/npcs`, `integration-tests/leaks` | Plugin jars downloaded by SHA-256 into a test server's plugins folder only. |
| Testcontainers, docker-java | MIT; docker-java Apache-2.0 (JNA, which it uses, is Apache-2.0 or LGPL-2.1) | `integration-tests/databases` | Starts MySQL, MariaDB and PostgreSQL in Docker for the dialect suite; test classpath only. |
| MySQL, MariaDB, PostgreSQL server images | GPL-2.0 (MySQL, MariaDB), PostgreSQL licence | `integration-tests/databases` | Pulled by tag into Docker during the suite; never redistributed. |
| Lincheck 4.0 (`org.jetbrains.lincheck:lincheck`, with `lincheck-common`, `lincheck-jvm-agent` and `lincheck-trace`) | MPL-2.0 | `src/lincheckTest` of the modules it checks, `tooling/lincheck-support` | Read from its POM and repository 2026-12-08. MPL-2.0 is file-level copyleft and binds only modified Lincheck files; Sculk uses it unmodified on test classpaths and never ships, shades or publishes it. Brings `kotlin-reflect`, kotlinx-coroutines, atomicfu, ASM (BSD-3-Clause) and Byte Buddy (Apache-2.0) onto those classpaths only. |
| Jazzer 0.30.0 (`com.code-intelligence:jazzer-junit`, `jazzer`, `jazzer-api`) | Apache-2.0 | `src/fuzzTest` of the modules it fuzzes, their `fuzz` tasks | Read from its POMs 2026-12-08. The `jazzer` jar carries the native libFuzzer driver (LLVM, Apache-2.0 with LLVM exception) and shaded copies of the Kotlin standard library (Apache-2.0) and ClassGraph (MIT); it brings RE2/J 1.8 (`com.google.re2j:re2j`, BSD-3-Clause, the Go licence). Test classpath only. |

## Libraries and plugins Sculk compiles against

Every upstream below is `compileOnly`. No Sculk artifact contains its bytes; each adapter loads only
when the operator has installed the upstream plugin or library.

| Upstream | Licence | Sculk artifact | Notes |
| --- | --- | --- | --- |
| Paper API | GPL-3.0, inherited from Bukkit and CraftBukkit; contributions by the authors listed in Paper's `LICENSE.md` are MIT. There is no classpath exception. | all Paper-side modules | Provided by the server. Brings Brigadier (MIT). |
| Velocity API | MIT (`api/LICENSE`); the proxy itself is GPL-3.0 | all Velocity-side modules | Provided by the proxy. Brings `velocity-brigadier`. |
| PacketEvents | GPL-3.0 | `sculk-packets-packetevents` | Published to CodeMC, not Maven Central. |
| ProtocolLib | GPL-2.0-or-later (read from its source file headers, 2026-12-07; the jar ships no licence of its own) | `sculk-packets-protocollib` | Published to Maven Central (5.4.0); 26.x support only in development builds. Kept in its own adapter artifact so each backend stays optional. |
| WorldEdit, FastAsyncWorldEdit | GPL-3.0 | `sculk-worldedit` | Against `worldedit-core` and `worldedit-bukkit` 7.4.6 only, built for Java 25; FastAsyncWorldEdit provides the same classes at runtime. |
| ViaVersion | plugin GPL-3.0; `viaversion-api` MIT | `sculk-viaversion` | Against `com.viaversion:viaversion-api` only. |
| spark | plugin GPL-3.0; `spark-api` MIT | `sculk-spark` | Against `spark-api` only; never against `spark-common` or a platform module. |
| PlaceholderAPI | GPL-3.0 | `sculk-placeholderapi` | |
| NuVotifier | GPL-3.0 | `sculk-votifier-paper`, `sculk-votifier-velocity` | Against `nuvotifier-api` with `nuvotifier-bukkit` or `nuvotifier-velocity` 2.7.2, published to JitPack only. Its forks (azuvotifier, VotifierPlus) provide the same classes at runtime. `sculk-votifier` itself compiles against no NuVotifier class. |
| VaultUnlocked, Vault | LGPL-3.0 or later | `sculk-vault` | Against `VaultUnlockedAPI`, which carries both the VaultUnlocked (`net.milkbowl.vault2`) and the legacy Vault (`net.milkbowl.vault`) interfaces. Vault itself has had no commit since March 2024. |
| LuckPerms API | MIT | `sculk-luckperms` | |
| MiniPlaceholders | Apache-2.0 | `sculk-miniplaceholders` | |
| Floodgate | MIT | `sculk-floodgate`, `sculk-prompts-floodgate` | |
| Cumulus (`org.geysermc.cumulus:cumulus` 1.1.2) | MIT | `sculk-prompts-floodgate` | Bedrock forms; compileOnly, carried at runtime by the Floodgate plugin, and loaded only when Floodgate is installed. |
| CraftEngine | GPL-3.0, declared in the POMs of both API artifacts, `net.momirealms:craft-engine-core` and `craft-engine-bukkit` 26.11, read 2026-12-07; neither jar carries a licence file. The repository and the Modrinth listing say GPL-3.0-only | `sculk-craftengine` | Compiled against the two API artifacts from `repo.momirealms.net`, like PlaceholderAPI. `craft-engine-core` shades relocated libraries (Adventure, NBT, an expression parser) under `net.momirealms.craftengine.libraries`; Sculk calls none of them. |
| Oraxen | Oraxen License 1.0: not OSI-approved; forbids redistributing full, partial or modified versions; does not apply to code that uses Oraxen without containing it | `sculk-oraxen` | Never shaded, never vendored, never published in a test fixture. |
| Nexo | Proprietary; no licence published for its API, and `com.nexomc:nexo` 1.30.2's POM declares none (read 2026-12-07) | `sculk-nexo` | Treated as all rights reserved: never shaded or redistributed. The artifact is the plugin itself, used only to compile against. |
| ItemsAdder | Plugin proprietary. Its API stub, now `beer.devs:itemsadder-api` on Maven Central (4.0.18-beta-10), declares MIT in its POM (read 2026-12-07); the GitHub repository publishes no licence file | `sculk-itemsadder` | Never shaded: the plugin provides the real classes, and a stub copy would break type identity. |
| Ktor 3.6.2 (`ktor-server-core`, `ktor-server-cio`) | Apache-2.0; brings kotlinx-coroutines, kotlinx-io, kotlinx-serialization-core, `kotlin-reflect`, `ktor-network` (all Apache-2.0), Typesafe Config (Apache-2.0) and the SLF4J API (MIT) | `sculk-web-ktor`, `sculk-resourcepack-ktor` | `compileOnly`, never shaded: its coroutines and kotlinx-io would sit unrelocated next to the plugin's own. Paper plugins list `io.ktor:ktor-server-cio` under `libraries`. Only the CIO engine is used, so no Netty is involved (ADR-0042). |
| `team.unnamed:creative` | MIT | none | Assessed and not used (ADR-0025, rechecked in ADR-0043): no release since 1.7.3. Any code later ported from it keeps its MIT notice. |
| JDA | Apache-2.0, reaches LGPL-2.1 (`trove4j`, `jna`) | `sculk-discord-jda` | `compileOnly` on JDA 6.7.0 (excluding `club.minnced` audio and `com.google.crypto.tink`). Consumers add `net.dv8tion:JDA:6.7.0` through Paper's `libraries` loader or as a runtime dependency; it is never shaded (ADR-0044). `sculk-discord` itself needs only kotlinx-serialization-json (Apache-2.0) and the JDK. |
| SQLite JDBC | Apache-2.0 | `sculk-data-sqlite` | Paper ships it as a server runtime library. |
| MariaDB Connector/J | LGPL-2.1-or-later (the 4.0.0 POM, read 2026-12-08) | `sculk-data-mariadb` | Loaded from the server or the consumer's `libraries` entry. Tested with 4.0.0, which needs Java 17 and verifies TLS by default. |
| PostgreSQL JDBC | BSD-2-Clause | `sculk-data-postgres` | Loaded from the server or the consumer's `libraries` entry. |
| MySQL Connector/J | GPL-2.0 with Universal FOSS Exception (unchanged in the 26.10.0 POM, read 2026-12-08) | `sculk-data-mysql` | Paper ships it as a server runtime library, so nothing needs bundling. |
| Lettuce 7.9.0 | MIT (Netty 4.2 and Reactor required, both Apache-2.0) | `sculk-valkey`, `sculk-cache-valkey`, `sculk-network-valkey` | `compileOnly`, never shaded, because an unrelocated Netty is silently replaced by the server's copy; Paper plugins list it under `libraries`. Stay on 7.x until 8.0 is released. |

Adapter source is MIT. The commonly held positions on compiling against a GPL API without
distributing it range from "a combined work when linked at runtime" to "separate works, combined
by the operator who already holds the GPL program". Sculk takes the second position, which the
Paper ecosystem has relied on for a decade for ProtocolLib adapters in permissively licensed
libraries, and makes the consequence explicit: a consumer who shades a GPL library into their own
jar distributes a GPL-governed work, and a consumer who shades Oraxen, Nexo or ItemsAdder
redistributes code they have no licence to redistribute.

The Doctor in the Sculk Gradle and Maven plugins (SD005, ADR-0049, ADR-0050) fails the build with the reason when any of these is shaded:
PacketEvents, ProtocolLib, WorldEdit, FastAsyncWorldEdit, ViaVersion, spark, PlaceholderAPI,
Vault, VaultUnlocked, Oraxen, Nexo, ItemsAdder, CraftEngine, and the Paper and Velocity APIs. The
MIT and Apache-2.0 plugin APIs in the list (LuckPerms, MiniPlaceholders, Floodgate,
`viaversion-api`, `spark-api`, the ItemsAdder stub) are refused too, because the owning plugin
already provides those classes at runtime and a second copy breaks type identity.

## Consumers

Three supported ways to ship Sculk inside a plugin, in order of preference:

1. Runtime resolution through Paper's `MavenLibraryResolver` from a Central mirror. Nothing is
   bundled, nothing is relocated.
2. Shade and relocate `studio.sculk`, `kotlin` and `kotlinx` with minimisation off. The Gradle
   plugin configures this (`packaging = SHADE`, always on Velocity), and its Doctor fails a build that
   shades any upstream listed above. Its opt-in `minimize()` never minimises Kotlin, kotlinx or a
   library that loads classes by name, and every distinct licence text a shaded library carries
   stays in the jar.
3. On Velocity, the optional `sculk-velocity-runtime` provider plugin (ADR-0063), which carries
   Kotlin, kotlinx and Sculk once per proxy; the Gradle plugin builds against it with
   `packaging = VELOCITY_RUNTIME`. Velocity's plugin class loaders fall through
   to every other plugin's loader, so two plugins shading unrelocated Kotlin collide; plugins
   that depend on the provider avoid that, and plugins that shade and relocate (option 2) keep
   working without it. Paper gets no shared library plugin: option 1 already gives each plugin its
   own copy without collisions, and the module layout avoids static singletons so one stays
   possible.

## Supply chain

| Item | State |
| --- | --- |
| Dependency verification (`gradle/verification-metadata.xml`) | In force since M3. Every resolved artifact must match a recorded SHA-256 and, where the publisher signs, a PGP signature from a key in `gradle/verification-keyring.keys`. A mismatch fails the build. The frozen Paper 1.21.x snapshot APIs are trusted by version pattern: Gradle cannot record timestamped snapshots, and Sculk only compiles against them and never ships them. The Floodgate, Geyser `common` and `spark-api` snapshots (ADR-0040) are pinned by timestamp in the catalog and trusted the same way, because a recorded snapshot entry makes `--write-verification-metadata` fail with a duplicate key. |
| Licence allow-list | In force since M3. `checkLicense` (run by CI and before every publish) fails when a published module's runtime classpath reaches a licence not in `gradle/allowed-licenses.json` (Apache-2.0, MIT, BSD-2-Clause, BSD-3-Clause, public domain). |
| Dependency lockfiles | Not used. No dependency uses a dynamic version, so resolution is already fixed, and verification fails on any artifact whose checksum is not recorded, which also catches a changed transitive dependency. Lockfiles would add one file per project without catching anything more. |
| CycloneDX SBOM | Since M7. Every published module carries `<artifact>-<version>-cyclonedx.json` (CycloneDX 1.6) of its runtime classpath, except the Gradle plugin, whose publications also go to the Plugin Portal, which refuses JSON classifiers; `./gradlew cyclonedxBom` writes the aggregate of all of them to `build/reports/cyclonedx/bom.json`. The SBOMs carry no serial number, build URL or generation time, so they rebuild byte for byte like the jars. |
| Central bundle | Since M7. `sculk.release` gathers every published module into one Central Portal deployment (nmcp, `USER_MANAGED`); `verifyCentralBundle` checks it (every component, POM name, description, URL, licence, developer and SCM, jar, sources and javadoc, SBOM, matching `.md5` and `.sha1`, and an `.asc` beside every file for a release) and the upload depends on it. Rehearsed with a throwaway key; no upload has been made. |
| Reproducible artifacts | Since M7. Archives have fixed timestamps and entry order; `writeReleaseChecksums` lists the SHA-256 of every file in the bundle except signatures, and `checkReleaseReproducible -Psculk.release.reference=<file>` compares it with a build of the same commit in another directory. The `Release rehearsal` workflow builds twice in two directories of one runner and compares, then rebuilds on a second runner image (ubuntu-22.04 against ubuntu-24.04, same Temurin 21 and 25) and compares the SHA-256 of every file with the first build, listing each file that differs; `release.yml` runs the same second-image rebuild beside the Central upload and gates nothing. |
| Signed releases | Signed by `6F128C3A9B1013A0D311202DD1CB3D94A75B9306` in `release.yml` (ADR-0062); rehearsed with a throwaway key. Required reviewers on the `release` environment are for the maintainer to set in the repository settings; until then its branch policy is the only gate. |
| GitHub build-provenance attestations | Since M7. `release.yml`'s `attest` job signs SLSA build provenance (`actions/attest-build-provenance`) for every published jar, every module SBOM and the aggregate SBOM, after Central has accepted the release and before it reaches repo.sculk.studio. Only that job holds `id-token: write` and `attestations: write`. Verify with `gh attestation verify <file> --repo SculkStudios/sculk-library`. |
| Code scanning | Since M7. The `CodeQL` workflow analyses the docs' TypeScript on pull requests into main, pushes to main and weekly. Kotlin waits for a CodeQL release that supports Kotlin 2.5 (2.27.6 stops below 2.4.30). |
| Comparison of the published artifacts with a rebuild | On demand since 6.0: `Release rehearsal` with `compare-central: <version>` rebuilds the tag `v<version>` and compares every file in the bundle with what repo1.maven.org serves (`.github/scripts/release-reproducibility.sh`). Not yet run against a real release. |
| Licence report published with each release | M7 |

Build-only tools never reach a published artifact and are outside the allow-list: JMH 1.37 (GPL-2.0
with the Classpath Exception) runs only in the unpublished `benchmarks` project, which no published
module depends on; the `benchmarks` task and the on-demand `Benchmarks` workflow run it from that
project's own jar and upload only its JSON results. JMH's `-prof gc` profiler is part of JMH and adds
nothing. kotlinx-benchmark, the licence report plugin and the rest of the build tooling are Apache-2.0.
The macro benchmark (`integration-tests/macro`) uses only the JDK's management beans, Paper's API and,
on Folia, the server's own tick report read by reflection; it bundles nothing new and is never published. The release tooling, read
from each repository on 2026-12-08:

| Tool | Licence | Used for | Notes |
| --- | --- | --- | --- |
| CycloneDX Gradle plugin 3.6.1 (`org.cyclonedx.bom`) | Apache-2.0 | SBOMs | Build classpath only. Brings `cyclonedx-core-java`, Jackson, `packageurl-java`, `json-schema-validator` and parts of Maven's resolver into the build (Apache-2.0 or MIT). |
| nmcp 1.6.2 (`com.gradleup.nmcp`) | MIT | The Central Portal bundle and its upload | Build classpath only; resolves `nmcp-tasks` 1.6.2 (MIT) when its tasks run. vanniktech still writes the POMs and signs. |

## CI actions and scanners

What runs in GitHub Actions, and the terms that matter. None of it reaches an artifact. Read 2026-12-08.

| Tool | Licence or terms | Notes |
| --- | --- | --- |
| `actions/checkout`, `actions/setup-java`, `actions/upload-artifact` | MIT | Pinned by commit SHA. |
| `gradle/actions/setup-gradle` v6 | The action is MIT; its default "Enhanced Caching" is a proprietary component, free for public repositories and a "Free Preview" for private ones. `cache-provider: basic` is the MIT-only path. | CI uses the default while the repository is private. If it stays private past the preview, or the preview's terms change, set `cache-provider: basic` (less effective caching; how much is unmeasured). Once public, Enhanced Caching is free. |
| gitleaks 8.30.1 | MIT | The binary, downloaded by SHA-256 in the `secrets` job. Not `gitleaks-action`: since v2 that action is no longer MIT and needs a licence key (free, by sign-up) for organisation repositories, which `SculkStudios` is. |
| osv-scanner 2.7.1 | Apache-2.0 | The binary, downloaded by SHA-256, scans the aggregate SBOM in the build job. Needs no account or key. |
