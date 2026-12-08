# N — M7 hardening and release: publishing, reproducibility, SBOM, provenance, leak and concurrency tests, macro benchmarks, security audit

Research date: 2026-12-08. Builds on `f-build-distribution.md` (2026-10-12; §4 publishing pipeline, §5 dependency and licence
hygiene) and ADR-0015 and does not repeat them. Scope: the M7 row of `REBUILD.md` and its gate, "every release blocker below is
checked" (reproducible artifacts, SBOM, provenance attestations, dependency verification, licence allow-list, migration guide,
Maven and Gradle consumers).

Versions were read on the research date from Maven Central and Plugin Portal `maven-metadata.xml`, the GitHub API (releases,
licence detector, tag SHAs) or the official docs pages listed in §9. UNVERIFIED items are marked inline. Licence statements are what
the GitHub licence detector or the project's licence file shows; they are not legal advice. Cost figures in runner minutes are
estimates unless a source is named; the only measured anchors are the figures already in `ci.yml` (build job 30 to 40 minutes, real
servers and databases about 75 minutes) and the free tier ($12 a month of compute, about 2,000 Linux 2-core minutes, 500 MB artifact
storage, 10 GB cache).

---

## 0. Findings that change the plan

| # | Finding | Consequence |
| --- | --- | --- |
| 1 | **Artifact attestations do not work in a private repository on a Free, Pro or Team plan.** GitHub documents them as public-repository only on those plans; private and internal repositories need GitHub Enterprise Cloud. A private non-Enterprise repo can only produce an attestation with `skip-write` (nothing stored, nothing verifiable by `gh attestation verify`). The `docs.github.com` pages fetched today (concept and how-to) did not state the plan limit; it comes from a search summary of the same docs and the `actions/attest` README: UNVERIFIED against the primary page. | The 6.0 release workflow must run from the repository **after** it is public. Attestations cannot be rehearsed on the private repo. Plan the visibility flip before the first RC tag (§4). |
| 2 | **Environments and required reviewers are ignored on a Free-plan private repository** (GitHub docs: "Users with GitHub Free plans can only configure environments for public repositories"; protection rules and environment secrets are ignored while private and come back when public). The repo belongs to the organisation `SculkStudios`; its plan is not visible from the repo (UNVERIFIED). | ADR-0015's "GPG key as an environment secret behind required reviewers" works only once the repo is public or the org is on Team. Until then do not store the signing key in the repo at all. |
| 3 | **CodeQL is not free for private repositories** (needs a GitHub Code Security licence; Team or Enterprise plan). It is free on public repos. | No CodeQL before the flip. After it, Kotlin analysis needs a full Gradle build (`build-mode` autobuild or manual), so it costs a build per scan (§7). |
| 4 | **vanniktech uploads per module.** UNVERIFIED: I found no doc stating that it bundles a multi-module build into one Central deployment, and PR #935 ("improve deployment names for central portal") suggests one named deployment per project. With `automaticRelease = true` and about 67 modules, a mid-run failure would leave a partial release on Central that cannot be deleted. | Keep vanniktech for POM, signing and artifact assembly (it already is in `sculk.publish-base`), and upload everything as **one** bundle with nmcp (`publishAggregationToCentralPortal`, MIT, config-cache safe). Rehearse with `USER_MANAGED` first. |
| 5 | `gradle/actions` v6 `setup-gradle` defaults to "Enhanced Caching", a **proprietary** component: free for public repos and a "Free Preview" for private ones. `cache-provider: basic` is the MIT path. CI uses setup-gradle v6.4.1 today. | Licence-aware flag. Decide before the preview ends; `basic` costs some cache efficiency (UNVERIFIED how much). |
| 6 | **JCStress is GPL-2.0, spark is GPL-3.0, JMH is GPL-2.0, find-sec-bugs is LGPL-3.0, SpotBugs and Semgrep are LGPL-2.1, diffoscope is GPL-3.0** (UNVERIFIED for diffoscope: known, not fetched). All are tools run in CI or on a developer machine; none may land in a published artifact or in `runtimeClasspath` of a published module. JMH is already in `benchmarks/`, which is never published. | Keep them in non-published modules; `checkLicense` already guards `runtimeClasspath`. |

---

## 1. Publishing to Maven Central and the Plugin Portal

### 1.1 State of Central (read 2026-12-08)

OSSRH reached end of life on 2025-06-30 and is shut down; every namespace was migrated to the Central Publisher Portal. The
Portal has a bundle upload API (`POST /api/v1/publisher/upload`, multipart part `bundle`, optional `name` and `publishingType`;
status values PENDING, VALIDATING, VALIDATED, PUBLISHING, PUBLISHED, FAILED; `AUTOMATIC` publishes after validation,
`USER_MANAGED` waits for a manual publish call; auth is `Authorization: Bearer base64(user:pass)` of a user token). The API page
states no bundle size or file-count limit (UNVERIFIED whether one exists; a 67-module bundle with sources, javadoc, signatures and
checksums is large, so the staging rehearsal must measure it). Sonatype does not support Gradle plugins; the third-party plugins
below wrap this API. There is still no OIDC trusted publishing (ADR-0015 holds).

Snapshots: the namespace must have "Enable SNAPSHOTs" switched on in the Portal; the repository is
`https://central.sonatype.com/repository/maven-snapshots/`; snapshots are not validated and are removed after about 90 days.
Authentication for the deploy step is not described on that page (a user token is the expected credential, UNVERIFIED).

### 1.2 Plugin comparison

| Option | Version (2026-12-08) | Licence | Config cache | Notes |
| --- | --- | --- | --- | --- |
| **vanniktech gradle-maven-publish-plugin** | 0.37.0 (2026-06-21) | Apache-2.0 | Supported since 0.34.0 (changelog) | Min Gradle 9.0.0, tested to 9.6/9.7-m1, min KGP 2.2.0 tested to 2.4.0. Repo is on Gradle 9.9.1 and Kotlin 2.4.21, so it runs untested above its stated range (works today; watch). 0.37.0 drops redundant checksums (default md5, sha1); `mavenCentralDeploymentValidation` = VALIDATED by default. Snapshots: `publishToMavenCentral` on a `-SNAPSHOT` version. |
| **nmcp** (GradleUp) | 1.6.2 (2026-08-31) | MIT | Supported; also isolated projects | Does not create publications and does not sign. Settings plugin `com.gradleup.nmcp.settings` aggregates all projects into **one** upload. Tasks `publishAggregationToCentralPortal` and `publishAggregationToCentralSnapshots`. Needs Gradle 8.8+. README says to use vanniktech as the higher-level API on top. |
| **JReleaser** | 1.27.0 (2026-10-31) (Maven Central metadata for the Gradle plugin returned 404; version from GitHub releases) | Apache-2.0 | UNVERIFIED | Can also do Sigstore signing, GitHub release notes and announce in one tool. Second configuration surface; ADR-0015 keeps it as a fallback. |

**Recommendation:** keep vanniktech 0.37.0 as configured in `sculk.publish-base.gradle.kts`; add nmcp 1.6.2 only as the *upload*
step so the whole release is one atomic Central deployment, `publishingType = "USER_MANAGED"` for RCs and the first GA dry run,
`AUTOMATIC` after one clean rehearsal. If nmcp cannot consume vanniktech's signed publications (the README says the combination is
intended; not tested here), fall back to vanniktech's own `publishToMavenCentral` and accept per-module deployments with
`USER_MANAGED` and a manual "Publish all" click. UNVERIFIED either way until the staging run.

### 1.3 Signing in CI

`sculk.publish-base` already reads `signingInMemoryKey` and fails a non-SNAPSHOT release without it. Practices:

- Properties `ORG_GRADLE_PROJECT_signingInMemoryKey` (ASCII-armoured, `gpg --export-secret-keys --armor`),
  `...KeyId` and `...KeyPassword` (vanniktech docs).
- A dedicated release key with a signing subkey, expiry of two to three years, and the revocation certificate stored offline.
  Publish the public key to `keyserver.ubuntu.com` and `keys.openpgp.org` (Central checks keyservers; which ones exactly:
  UNVERIFIED, so publish to three).
- Secret scope: environment `release` with required reviewers, which only exists once the repo is public (finding 2).
- PGP signatures contain a signing timestamp, so `.asc` files differ between two builds of the same bytes. The reproducibility
  comparison therefore covers jars, POMs and `.module` files, never `.asc` (§2).

### 1.4 Gradle plugin to the Plugin Portal in the same release

- `com.gradle.plugin-publish` is at 2.2.1 on the Plugin Portal (already `plugin-publish = "2.2.1"` in the catalog).
- Credentials: `GRADLE_PUBLISH_KEY` and `GRADLE_PUBLISH_SECRET` environment variables. `./gradlew publishPlugins --validate-only`
  checks without uploading. The `signing` plugin signs plugin artifacts automatically.
- First publication of a plugin id goes through manual approval ("can take a few days", per the Gradle docs); ADR-0015's early
  placeholder release is still the right mitigation.
- Since plugin-publish 2.1.0 a plugin must declare `compatibility { }` for configuration cache and isolated projects (publishing
  without it is a deprecation warning, and once declared it must stay declared). Check `sculk-gradle-plugin` declares it before the
  first publish.
- Do **not** attach the CycloneDX `cyclonedx` JSON classifier artifact to the plugin's publications: the Portal does not accept
  JSON classifiers (cyclonedx-gradle-plugin README).
- Order in the release: Central deployment reaches PUBLISHED first, then `publishPlugins`, so the marker and the implementation
  can never point at an artifact that Central rejected. The Portal is not transactional with Central; a Portal failure after a
  Central success is fixed by re-running `publishPlugins` alone.

### 1.5 Snapshot options

| Option | Cost | Verdict |
| --- | --- | --- |
| Central snapshots (`maven-snapshots/`) via vanniktech or `publishAggregationToCentralSnapshots` | One enable click, 90-day retention, no validation | Recommended. Matches ADR-0015 and the unsigned-snapshot rule already in `sculk.publish-base`. |
| GitHub Packages | Needs a token even for reading public packages; 500 MB shared with artifacts | No. |
| GradleUp snapshots repo (mentioned in the nmcp README) | Third-party hosting | No. |

Snapshot publishing is a `./gradlew assemble` plus upload: estimate 10 to 15 runner minutes on a warm cache, run on demand or
weekly, not per push (the dev-push budget rule stands).

---

## 2. Reproducible builds with Gradle 9.9 and Kotlin 2.4

### 2.1 Settings

Gradle 9 makes every `AbstractArchiveTask` (`Jar`, `Zip`, Shadow's `ShadowJar`) reproducible by default: fixed entry order,
fixed timestamps, directories 0755 and files 0644 (Gradle user guide, "working with files"). `isPreserveFileTimestamps` and
`isReproducibleFileOrder` therefore default to `false` and `true`. Setting them explicitly in the convention plugin costs nothing and
documents intent:

```kotlin
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
```

Shadow 9.6.1 respects these settings (Shadow docs). `reproducibleFileTimestamp` exists for a custom epoch; f §4 called it incubating
and tied it to `SOURCE_DATE_EPOCH`; the page I could read did not confirm the `SOURCE_DATE_EPOCH` link (UNVERIFIED), so do not rely on
it. The default fixed timestamp is enough: only identical inputs must give identical outputs.

### 2.2 What is not covered by the defaults (check each, do not assume)

| Source of difference | Mitigation | Status |
| --- | --- | --- |
| Kotlin compiler output | Kotlin emits deterministic class files for identical inputs; incremental compilation caches are the risk. Release job: `-Pkotlin.incremental=false`, `--no-build-cache`, fresh checkout. | UNVERIFIED for 2.4.21; settled by the double build in §2.3. |
| JDK build differences (25 on Temurin) | Pin the exact JDK patch version in the release job (`setup-java` with a full version) and check the toolchain resolves to it. The JVM 21 bytecode goal (`-Xjdk-release=21`) keeps JDK API signatures out of the output. | Planned. |
| Absolute paths in outputs | Build the second copy in a different directory (for example `/home/runner/work/rebuild/...`) so any embedded path shows up as a diff. | Planned. |
| Dokka javadoc jar (`dokkaGeneratePublicationHtml`) | HTML output may embed ordering or timestamps. UNVERIFIED; I found no authoritative statement. Test first; if it differs, the javadoc jar is the thing to exclude from the strict comparison (Central only requires its presence) rather than a reason to drop reproducibility of code jars. | Open. |
| Sources jar | Gradle archive defaults cover it. | Expected fine. |
| POM and Gradle module metadata (`.module`) | Contain the Gradle version and no timestamp in recent Gradle (UNVERIFIED for `buildId`). Compare them. | Open. |
| Maven plugin (if built by Maven) | `project.build.outputTimestamp` must be set. | Applies only to a Maven-built module; not checked. |
| CRLF and file modes if a Windows machine builds | Release builds only on Linux runners; an optional third rebuild on the Windows dev machine is a cheap extra check. | Optional. |

### 2.3 How to verify (the M7 "second-runner checksum rebuild")

1. Job A (release runner) builds with caching off and records `sha256sum` of every `build/libs/*.jar`, every generated POM and
   every `.module` into `checksums.txt`.
2. Job B rebuilds the same tag in a different directory on a different runner image and produces its own list.
3. A third step diffs them. Any difference fails the release before anything reaches Central. The diff tool for investigation is
   `diffoscope` (GPL-3.0, CLI only, never bundled) or `unzip -l` and `cmp`.
4. After Central reaches PUBLISHED (artifacts become downloadable 10 to 30 minutes later, per the vanniktech docs), a final job
   downloads the published jars from `repo1.maven.org` and compares them to checksum list A. This is the check that answers
   "is the published jar the source".

"Second runner" on GitHub-hosted infrastructure means a different VM and, for meaning, a different image:
`ubuntu-latest` against an older pinned `ubuntu-22.04` image, if that image is still offered (UNVERIFIED on 2026-12-08). Same-image
rebuilds still catch path, timestamp, ordering and parallelism bugs, which are the usual ones.

**reproducible-central** (`jvm-repo-rebuild`, public repo): `rebuild.sh` takes a `.buildspec`, rebuilds in a container and compares
against the artifacts on Central, writing a `.buildcompare` file with `ko=0` for a full match; the content list is per release and
shows a score badge. The page I could read said nothing about Gradle support or how to be listed (UNVERIFIED): treat listing as
a post-6.0 nicety, but write the in-repo check so it could be expressed as a buildspec later (a pure `./gradlew assemble` command
with pinned JDK).

**`reproducible-builds` attestations:** none beyond the provenance in §4; Reproducible Central's own `.buildcompare` is the public
record. No separate attestation type is needed.

**Cost:** one extra full assemble, estimated 15 to 25 minutes on a 2-core runner (UNVERIFIED; the 30 to 40 minute CI build includes
tests on two JDKs, which a rebuild skips). Run it for release candidates and GA only.

---

## 3. CycloneDX SBOM

| Item | Value |
| --- | --- |
| Plugin | `org.cyclonedx.bom` **3.6.1** (2026-11-13), Apache-2.0 |
| Gradle | Needs 8.4+; wrapper in its own repo moved to 9.9.0 in 3.6.1 and it added tests for newer Gradle releases. Gradle 9.9.1 is within that range. |
| Config cache | The README states support for configuration cache, parallel execution, up-to-date checks and build cache. |
| Tasks | `cyclonedxBom` is the **aggregate** SBOM (registered where the plugin is applied, so the root); `cyclonedxDirectBom` is per project. The aggregate fails if an expected direct SBOM is missing, and a project is excluded by `enabled = false` on its `cyclonedxDirectBom`, not `onlyIf`. |
| Output | Aggregate `build/reports/cyclonedx/bom.json` and `.xml`; direct `<project>/build/reports/cyclonedx-direct/bom.json`. Default schema CycloneDX 1.6; 1.7 is selectable. |
| Dependency scope | `includeConfigs`/`skipConfigs` regexes. Publish an SBOM of `runtimeClasspath` (and `compileClasspath` markers) only, so Paper, Velocity and JDBC `compileOnly` APIs appear as declared platform dependencies and test servers do not appear at all. |

Version history worth knowing: 3.5.1 declares every POM as a task input; 3.6.1 fixes stale direct SBOMs by tracking the resolved
graph. Earlier 3.x releases had stale-SBOM bugs, so pin 3.6.1 or newer. (A metadata fetch against the old `org.cyclonedx:cyclonedx-gradle-plugin`
coordinate returned 1.4.0 from 2021; the current plugin id is `org.cyclonedx.bom` on the Plugin Portal.)

**Per module or aggregate?** Both, for different consumers:

- **Per module, attached to each Maven publication** as classifier `cyclonedx`, extension `json` (`<artifact>-<version>-cyclonedx.json`),
  the pattern Maven Central tooling recognises. The README warns this does not sign the SBOM: check that vanniktech's
  `signAllPublications()` covers an artifact added with `artifact(...)` before the signing set is computed; if not, sign it
  explicitly. Central requires every file in a deployment to have an `.asc`, so an unsigned SBOM would fail validation.
  UNVERIFIED until the rehearsal. Not on the Gradle plugin's publications (Portal rejects JSON classifiers).
- **One aggregate `bom.json`** attached to the GitHub release and to the provenance attestation subjects. This is the document a
  user feeds into a scanner.

**Reproducibility of the SBOM:** it holds a serial number and timestamp by default. UNVERIFIED whether the plugin has a switch to
fix them (the README excerpt I read has none). If not, keep the SBOM out of the byte-for-byte comparison and exclude it from the
reproducibility claim, which is about code artifacts.

**Cost:** under 2 minutes for 67 modules on a warm graph (estimate); it re-resolves configurations, so run it once in the release
job, not in every CI build. `REBUILD.md` lists the SBOM as a release blocker, so a `cyclonedxBom` smoke run in the main CI `build`
job at about 1 minute prevents a broken task from being discovered on release day.

---

## 4. Build provenance

| Item | Value |
| --- | --- |
| Action | `actions/attest-build-provenance` v4.2.2 (2026-08-06), commit `4d101475d8b20a2381f78447822ac1eab6504dd8`. Since v4 it is a thin wrapper that its own release notes say to replace with `actions/attest` for new work. |
| Preferred | `actions/attest` **v4.2.2** (2026-08-04), commit `1e69f48acb82d1966a394da916b4c1698aa569d6`. Inputs: `subject-path` (glob, newline-separated), `sbom-path` for an SBOM attestation. Permissions `id-token: write`, `contents: read`, `attestations: write`. |
| Verification | `gh attestation verify <file> -R SculkStudios/<repo>` (the docs page I read only mentions the command; flags UNVERIFIED). Provenance is on GitHub, not in the Maven repository. |
| SLSA level | Attestations alone are documented as SLSA v1.0 **Build L2**. L3 needs the build to run in a reusable workflow so the caller cannot influence the build. |
| Private repo | Not available on Free, Pro or Team (finding 1). Public repos use the Sigstore Public Good Instance with a public transparency log; private ones use GitHub's own instance with no transparency log and federation only with GitHub Actions. |
| Cost | The attest step itself is seconds. Hashing 67 jars plus sources and javadoc is under a minute. The cost is the extra build the job sits next to, not the attestation. |

**Plan for a private to public repo:**

1. The visibility flip comes first: an audit of history (secrets, internal URLs, large blobs, author identities) with gitleaks 8.30.1
   (MIT) over the full history, then flip, then enable attestations. The repo being private since 2026-12-07 means the pre-flip
   history scan is part of M7, not an afterthought.
2. Do not generate attestations with `skip-write` from the private repo to look finished; they cannot be verified.
3. L3 is reachable by calling a reusable `release-build.yml` from the thin `release.yml`; the reusable workflow lives in the same
   repository. Whether GitHub accepts same-repo reusable workflows as the isolation boundary for SLSA L3 is UNVERIFIED (the L3
   guidance talks about workflows shared across repositories), so claim **Build L2** in the docs unless the L3 how-to is
   checked line by line.
4. Pin `actions/attest` and `actions/checkout` by SHA like the rest of `ci.yml`.
5. Attest the jars, the aggregate SBOM and a `checksums.txt`; a second `sbom-path` attestation links each jar to its SBOM.

---

## 5. Leak and concurrency testing

### 5.1 Concurrency

| Tool | Version | Licence | Fit |
| --- | --- | --- | --- |
| **Lincheck** (JetBrains) | **4.0** (2026-11-27), `org.jetbrains.lincheck:lincheck:4.0` on Central | MPL-2.0 | Right tool for the Kotlin data structures and coroutine code: stress mode on real threads and bounded model checking of interleavings; JUnit `@Test` plus `StressOptions().check(...)` / `ModelCheckingOptions().check(...)`, and `Lincheck.runConcurrentTest { }` for arbitrary code since 3.0. JDK and Kotlin requirements and any `--add-opens` flags are not on the README page (UNVERIFIED): confirm on JDK 21 and 25 before adopting, because unit tests run on both. |
| **JCStress** (OpenJDK) | 0.16 (Maven Central `lastUpdated` 2023-02-27; GitHub last push 2025-06-19, no GitHub releases) | **GPL-2.0** (CPE only on some Oracle-headed files) | Tests JVM memory-model behaviour on low-level primitives. Sculk has none (it uses `java.util.concurrent` and coroutines). Skip. If ever used, keep it out of every published module. |
| kotlinx-coroutines-test | catalog `coroutines = 1.11.0` | Apache-2.0 | Already available; `runTest` for deterministic scope tests. |

Candidates for Lincheck, by the release blocker "a coroutine outlives its scope" and the threading contract: the stampede-protected
cache load, the placeholder invalidation graph, region batching and merge, network correlation-ID expiry and reply routing, the
config reload swap (readers see old or new, never a mix), `SculkScope` cancellation ordering. Cost: model checking is CPU-heavy but
bounded per test (seconds each if scenarios stay small); put the suite in the normal unit-test task so it runs on both JDKs, and
budget about 2 to 5 added minutes in the 30 to 40 minute build (estimate). A longer nightly configuration is a local job.

Coroutine leaks: after a plugin disable, assert that no coroutine and no thread created by the framework is alive. `kotlinx-coroutines`
`DebugProbes` (artifact `kotlinx-coroutines-debug`, UNVERIFIED for 1.11.0) gives a coroutine dump; a simpler check that needs no
extra dependency is a registry of live scopes inside `sculk-coroutines` that tests can inspect (fits "No `runBlocking`, no
`GlobalScope`" and the testkit rule that every consumer-called interface ships a fake).

### 5.2 Class loader leaks on plugin disable and reload (real Paper)

Paper does not support in-place plugin reload, so the realistic scenario is enable, use, disable, and prove the plugin's class
loader can be collected. Add an integration suite `integration-tests/leaks` (same shape as `threading`):

1. A *watcher* plugin (separate jar, never disabled) holds a `WeakReference<ClassLoader>` to the test plugin's loader.
2. The test plugin exercises everything a real plugin does: commands, listeners, menus, a HUD, a scene, an NPC, placeholders,
   the embedded resource-pack host, a repository on SQLite, caches, network transport, and a coroutine scope.
3. `PluginManager.disablePlugin(plugin)` (Paper closes the plugin loader on disable: UNVERIFIED for Paper's `PaperPluginClassLoader`
   in 26.3; read the source on the pinned build), drop every local reference, then loop up to about 30 seconds: `System.gc()`,
   `Thread.sleep(200)`, until the weak reference clears. HotSpot unloads classes only on a real collection, which is why a loop
   and a deadline are needed. The OpenJDK's own `LeakTest` and `LoaderLeakTest` use exactly this pattern (they note several
   `System.gc()` calls may be needed).
4. Assert in the same run that no live thread has a framework name or the plugin's loader as context loader, no scheduled task
   remains, no listener or command from the plugin remains registered, and no `java.sql.Driver` from the plugin's loader is in
   `DriverManager`. Specific suspects for this codebase: JDBC driver registration and HikariCP threads, Ktor CIO selector and
   worker threads (`sculk-web-ktor`, `sculk-resourcepack-ktor`), JDA/OkHttp dispatcher threads, Caffeine's use of the common
   ForkJoin pool, Lettuce event loops (`sculk-cache-valkey`, `sculk-network-valkey`), `ThreadLocal`s on pooled threads, JVM
   shutdown hooks, and MiniMessage/Adventure caches keyed by plugin classes.
5. On failure, write a heap dump with `HotSpotDiagnosticMXBean.dumpHeap(path, true)` (live objects only, so the file is smaller),
   compress it, and upload it. The artifact quota is 500 MB shared with Packages on the Free plan, so upload on failure only and
   keep a retention of one day. Analysis is local with Eclipse MAT (EPL-2.0, tool only) "path to GC roots" for the loader. In CI
   a JFR recording with `jdk.OldObjectSample` and path-to-GC-roots is a built-in alternative with no extra tool; its exact
   settings are UNVERIFIED here.

Cost: one server boot plus the scenario, estimate 4 to 6 minutes per server; run on the oldest Paper anchor, the newest, and
Folia, about 15 minutes total as one more `servers` matrix entry for PRs into `main`. Caveat from research: HPROF dumps sometimes
lack data needed to find a loader leak (a MAT mailing-list report tied it to a JDK caller-cache bug), so the weak-reference test
is the gate and the heap dump is only a diagnosis aid.

---

## 6. Macro benchmarks

**Where things stand.** `PERFORMANCE.md` already defines the micro suite: JMH 1.37 through kotlinx-benchmark 0.5.0 in `benchmarks/`,
baselines under `benchmarks/baselines/` recorded on the maintainer's Ryzen 7 9850X3D with JDK 25.0.4, compiled (not run) by CI. Five
benchmarks have baselines; compiling Paper and Velocity trees, glyph measurement and a 500-line config are listed as not measured
yet. The macro table (animated sidebar at 100 and 500 viewers, menu storm at 100, 50 emitters, 1,000 virtual entities, 1,000
commands per second, repository saturation, Paper to Velocity round trips) has **no harness in the repository** (no `macro` module
in `integration-tests/`). JMH is GPL-2.0 and stays in the never-published `benchmarks` module.

**Why not on GitHub-hosted runners.** Two shared cores, noisy neighbours and a 2,000-minute budget make timing numbers there
useless for a 5% regression and 500 simulated viewers infeasible. Comparable macro numbers need a fixed machine.

**Recommendation.**

- Run the timed macro suite **locally on the maintainer machine** (the same machine as the micro baselines), by a Gradle task such as
  `:integration-tests:macro:runMacro` that boots the pinned Paper 26.3 build with fixed flags (fixed heap, one GC, `-XX:+AlwaysPreTouch`),
  warms up 60 seconds, measures 5 minutes, repeats 5 times, reports the median and records commit, JDK, CPU model and the
  baseline run from the *same session* (A/B the previous release tag, do not compare against a number from another day).
  Results go to `benchmarks/baselines/macro/` like the micro ones.
- **Simulated viewers:** the repo already has `integration-tests/bot` and `bot-driver` on MCProtocolLib 26.3-4 (catalog), which is how
  the real-client suites work. Reuse it: N bots join, and each bot counts packets received and timestamps the update it was waiting
  for. That gives packets sent, and p50, p95 and p99 latency from trigger to observed change, with HdrHistogram-style bucketing
  (HdrHistogram is BSD-2 and CC0 dual-licensed to my knowledge, UNVERIFIED) or a plain sorted array for these sizes.
- **Tick cost (MSPT):** Paper API `ServerTickEndEvent#getTickDuration()` in a harness plugin on Paper (UNVERIFIED on 26.3 and not
  available on Folia; macro runs target Paper only). The plugin also reads spark's API for CPU and MSPT percentiles through
  `sculk-spark`'s existing adapter (the `spark-api` artifact is pinned by timestamp in the catalog). **spark itself is GPL-3.0**: it
  runs on the benchmark server as a separate plugin, is never bundled, and the existing integration suite already treats it that way
  (`LICENSING.md`).
- **CPU and allocation:** JFR (built into the JDK, `jdk.CPULoad`, `jdk.ThreadAllocationStatistics`, `jdk.GCHeapSummary`,
  `jdk.GCPhasePause`): no new dependency. spark's profiler (async-profiler based) is for diagnosis, not for numbers.
- **CI part:** a 60 to 90 second smoke with 10 bots that asserts *deterministic* budgets from `PERFORMANCE.md` instead of timings:
  zero packets when nothing is dirty, per-viewer particle packets under budget, idle framework tick cost "zero scheduled work"
  (count scheduled tasks), no thread growth. One more entry in the `servers` matrix, about 5 to 8 minutes, PRs into `main` only.

---

## 7. Security audit

### 7.1 Method

`SECURITY.md` already states the rule "each row must have at least one test that demonstrates the attack failing". The audit is
therefore (a) walk every row of the threat table, find its test, fail the audit if none exists, (b) add fuzzing and negative tests
where the input is binary or structured, and (c) review what the table does not list. Tooling is a supplement, because none of
the available static analysers understands the framework's own trust boundaries (trusted template versus untrusted value).

### 7.2 What to look at beyond the existing rows

| Area | Checks |
| --- | --- |
| MiniMessage injection | Every call site that builds a `Component` from player-reachable text: the `Template` API shape (no overload that takes a pre-built string template with values already substituted), PlaceholderAPI and MiniPlaceholders results, item names and lore from PDC or config, chat relay in `sculk-discord`, `<click:run_command>` and `<hover>` from a value, translatable arguments, and nested placeholders. Test: render a value carrying `<red>`, `<click:run_command:/op x>` and `<insert>`, assert literal text. |
| Deserialisation | No Java serialisation anywhere (grep `ObjectInputStream`). CBOR and JSON through kotlinx.serialization only, with polymorphism restricted to sealed classes; reject unknown class discriminators; a maximum nesting depth and string length. snakeyaml-engine: confirm `LoadSettings` disables recursive keys and caps aliases and code points, and that no custom constructor tags resolve arbitrary classes. |
| SQL | Identifier quoting per dialect (a plugin-supplied table prefix from config is an injection point), JDBC URL parameters assembled from config (MySQL `allowMultiQueries`, `allowLoadLocalInfile`; MariaDB and PostgreSQL equivalents; SQLite `ATTACH DATABASE` and loadable extensions), batch and `LIKE` escape helpers, and the raw SQL escape hatch's naming. Migrations: the migration table cannot be made to run a file outside the migrations directory. |
| HTTP server (`sculk-web`, `sculk-web-ktor`, `sculk-resourcepack-ktor`) | The Ktor CIO engine on an internet-facing port: request-line and header size limits, slow-loris timeouts, `Host` header trust, `X-Forwarded-For` spoofing against the per-client rate limiter, percent-encoded `..%2f`, double encoding, NUL, backslash and Unicode normalisation in paths, symlink escape (`toRealPath` against `FileRoot`, and the TOCTOU between check and open), range requests, HEAD and `OPTIONS` behaviour, CORS defaults, error bodies. Constant-time comparison is stated; verify it compares equal-length digests and that a missing header takes the same branch. |
| Signed network frames (`sculk-network`) | HMAC key size and source (`Secret`), constant-time verify, the MAC covers magic, version, channel, origin, correlation ID and length (no unauthenticated field that is later trusted), length is checked against the hard maximum before allocation, replay window and clock handling, key rotation (two keys accepted during rotation), domain separation between channels, and that an unsigned mode is a loud opt-in. Fuzz the decoder. |
| Resource-pack hosting | SHA-1 is the content address and ETag; fine for the plugin's own packs but note it is not collision resistant against an attacker who controls pack content. ZIP reader limits (65,536 entries, 1 GiB) are stated; verify they count *compressed ratio* and nested archives, entry names with Windows reserved names and alternate data streams (`name::$DATA`), trailing dots and spaces, and absolute drive paths. `ExternalPackHost.fetch`: stated DNS-rebinding caveat is honest; consider pinning the resolved address for the connection. |
| Discord | Token and webhook URL are secrets (a webhook URL is a bearer credential): both typed `Secret`, never in logs or exception messages; allowed mentions default none; 429 handling; no `@everyone` from relayed text; embeds built from values escaped. JDA gateway only: no inbound HTTP interactions endpoint, so no signature verification to review. |
| File paths | One `SafePath` implementation used by config, packs, datapacks, web, watchers; Windows reserved device names (`CON`, `NUL`, `AUX`), 8.3 short names, trailing dots and spaces, `\\?\` prefixes, case-insensitive escape on macOS and Windows. Operators run Windows servers, so test there too. |
| Build and supply chain | `release.yml` permissions, secrets scope, the GitHub environment (finding 2), pinned action SHAs, `pull_request_target` absence, script injection through `${{ }}` in `run:`, the `servers.json` download hosts, wrapper validation. `zizmor` (v1.33.1, MIT) lints workflows; run it once locally. |
| Gradle and Maven plugins | They run on consumer machines: no network at configuration time, downloads verified by SHA-256 (already how `ServerMatrix` works), no `Runtime.exec` of values from project files without quoting. |

### 7.3 Tooling

| Tool | Version | Licence | Free on a private repo? | Verdict |
| --- | --- | --- | --- | --- |
| **GitHub CodeQL** | CodeQL bundle 2.27.6 (2026-11-24); supports Kotlin 1.8.0 to "2.4.2x" (the page's text was garbled, UNVERIFIED that 2.4.21 is covered) and Java 7 to 26 | CodeQL CLI terms (not an OSI licence); code scanning is free for public repos | **No**, needs GitHub Code Security | After the repo is public: enable with `build-mode: manual` or autobuild, because `none` skips Kotlin and analyses Java only. Cost about one build per scan (estimate 35 to 45 minutes), so run weekly and on the release branch, not per push. Public repos pay no Actions minutes on hosted runners, so after the flip the budget concern largely disappears. |
| **osv-scanner** | 2.7.1 (2026-11-09) | Apache-2.0 | Yes (runs anywhere) | Recommended. Its docs list `gradle.lockfile` and `gradle/verification-metadata.xml` as supported inputs; this repo has the latter and deliberately no lockfiles. SBOM input is supported in my memory but the docs page read today did not confirm it (UNVERIFIED; run `osv-scanner --help`). Needs no API key; about 1 minute. Caveat: verification-metadata lists test and tool dependencies too, so triage by whether the artifact reaches a published `runtimeClasspath` (the SBOM answers that). |
| **OWASP dependency-check** | 13.0.0 (2026-08-03) core and Gradle plugin | Apache-2.0 | Yes | Optional second opinion. Needs an NVD API key and a cached database (first run slow), and CPE matching produces false positives on Kotlin and JVM library names. Estimate 5 to 10 minutes. Skip unless osv-scanner proves too thin. |
| **Dependabot alerts** | n/a | n/a | **Yes**, dependency graph and alerts are included in all plans on private repos | Free and continuous. Needs the dependency graph populated for Gradle: `gradle/actions/dependency-submission` on pushes to `dev`, which needs `contents: write`. |
| GitHub dependency review action | n/a | n/a | No (Code Security) | Not available. |
| GitHub secret scanning and push protection | n/a | n/a | No on private (Secret Protection) | Use **gitleaks** 8.30.1 (MIT) locally and in CI on the full history; mandatory before the visibility flip. |
| Semgrep CE | 1.188.0 | LGPL-2.1 engine; the registry rules have their own non-OSI licence (UNVERIFIED) | Yes | Optional. Kotlin rule coverage and the rules licence need checking before relying on it. Not recommended for M7. |
| SpotBugs and find-sec-bugs | SpotBugs 4.10.5 (LGPL-2.1); find-sec-bugs 1.14.0 (LGPL-3.0, last release 2025-06-17) | LGPL | Yes | Works on bytecode but is tuned for Java idioms and will be noisy on Kotlin; tool-only if tried. Not recommended. |
| detekt | 1.23.8 (2025-02-21) | Apache-2.0 | Yes | Last release is from February 2025; compatibility with Kotlin 2.4 is UNVERIFIED. ktlint is already the style gate. Skip. |
| **Jazzer** (fuzzing) | 0.30.0 (2026-02-24) | Apache-2.0 | Yes | JUnit 5 `@FuzzTest` for the network frame decoder, ZIP entry validator, `SafePath`, YAML and config loaders, MiniMessage value escaping. In normal test runs it replays a seed corpus (seconds); active fuzzing is a local overnight run. JDK 25 support UNVERIFIED. Recommended for the five binary or structured inputs. |

Gradle dependency verification is already in force (M3): SHA-256 and PGP with the keyring in `gradle/`. The M7 additions are the
scanner above and a check that the release job fails if `verification-metadata.xml` contains an `origin="Generated by Gradle"`
entry for any artifact that reaches `runtimeClasspath`.

---

## 8. Cost summary (GitHub Free private-repo budget, about 2,000 Linux 2-core minutes a month)

All figures are estimates except those quoted from `ci.yml`. Public repositories do not draw on this budget for hosted runners
(UNVERIFIED for 2026; the long-standing GitHub rule), so everything after the flip is cheaper, which is one more reason to flip
before the RC stage.

| Item | Trigger | Minutes per run | Notes |
| --- | --- | --- | --- |
| Existing CI build job | every `dev` push | 30 to 40 (measured by the repo) | Add a 1 minute `cyclonedxBom` smoke. |
| Concurrency (Lincheck) in unit tests | every build | +2 to +5 | Both JDKs. |
| Leak suite on three servers | PR to `main`, release | about 15 | Parallel matrix jobs, so wall time about 5 but billed minutes add up. |
| Macro smoke (10 bots) | PR to `main`, release | 5 to 8 | Timed macro suite is local, 0 minutes. |
| Snapshot publish | weekly or on demand | 10 to 15 | |
| Release build, sign, upload (job A) | RC and GA tags | 25 to 35 | Caching off, assemble only; tests proved green on the same SHA by CI status, not re-run. |
| Second-runner rebuild and compare (job B) | RC and GA tags | 15 to 25 | |
| Post-publish comparison against `repo1.maven.org` | after Portal PUBLISHED | 3 to 5 | Wait for 10 to 30 minutes of sync; do not poll in a billed job. Re-trigger with `workflow_dispatch` instead. |
| Attestation, SBOM, checksums, release notes | release | 3 | |
| CodeQL | weekly after flip | 35 to 45 | Free on public repos. |
| osv-scanner | weekly and on dependency PRs | 1 to 2 | |
| **One release candidate end to end** | | **about 50 to 75** | Three RCs plus GA is roughly 200 to 300, about 10 to 15 percent of one month. |

---

## 9. Sources (all read 2026-12-08)

- Maven Central metadata: `repo1.maven.org/maven2/com/vanniktech/gradle-maven-publish-plugin/maven-metadata.xml` (0.37.0),
  `.../com/gradleup/nmcp/nmcp/maven-metadata.xml` (1.6.2), `.../org/jetbrains/lincheck/lincheck/maven-metadata.xml` (4.0),
  `.../org/openjdk/jcstress/jcstress-core/maven-metadata.xml` (0.16, 2023-02-27); Plugin Portal
  `plugins.gradle.org/m2/org/cyclonedx/bom/org.cyclonedx.bom.gradle.plugin/maven-metadata.xml` (3.6.1) and
  `.../com/gradle/publish/plugin-publish-plugin/maven-metadata.xml` (2.2.1).
- GitHub API: releases, licences and tag commits for `vanniktech/gradle-maven-publish-plugin`, `GradleUp/nmcp`,
  `CycloneDX/cyclonedx-gradle-plugin`, `actions/attest`, `actions/attest-build-provenance`, `JetBrains/lincheck`, `openjdk/jcstress`,
  `openjdk/jmh`, `jreleaser/jreleaser`, `google/osv-scanner`, `dependency-check/dependency-check-gradle`,
  `CodeIntelligenceTesting/jazzer`, `gitleaks/gitleaks`, `zizmorcore/zizmor`, `spotbugs/spotbugs`, `find-sec-bugs/find-sec-bugs`,
  `semgrep/semgrep`, `detekt/detekt`, `lucko/spark`, `github/codeql-action`, `gradle/actions`.
- https://central.sonatype.org/pages/ossrh-eol/ (OSSRH end of life 2025-06-30)
- https://central.sonatype.org/publish/publish-portal-api/ (Publisher API)
- https://central.sonatype.org/publish/publish-portal-snapshots/ (snapshots, 90-day retention)
- https://vanniktech.github.io/gradle-maven-publish-plugin/central/ and its CHANGELOG (0.35.0 to 0.37.0)
- https://github.com/GradleUp/nmcp and https://gradleup.com/nmcp/ (settings plugin 1.6.2, aggregation tasks)
- https://github.com/CycloneDX/cyclonedx-gradle-plugin (README and 3.5.0 to 3.6.1 release notes)
- https://docs.gradle.org/current/userguide/working_with_files.html (reproducible archives) and
  https://docs.gradle.org/current/userguide/publishing_gradle_plugins.html (Plugin Portal credentials, approval, compatibility block)
- https://github.com/GradleUp/shadow (reproducible builds page)
- https://github.com/jvm-repo-rebuild/reproducible-central and its `doc/TOOLS.md` (rebuild and compare)
- https://docs.github.com/en/actions/concepts/security/artifact-attestations (Build L2, Sigstore instances) and the artifact
  attestations how-to; plan limits from a search summary of the docs and the `actions/attest` README (UNVERIFIED against the
  primary page)
- https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments (Free-plan environments)
- https://docs.github.com/en/code-security/code-scanning/introduction-to-code-scanning/about-code-scanning and
  `.../about-github-advanced-security` (CodeQL, secret scanning, dependency review: licence required on private repos; Dependabot alerts free)
- https://docs.github.com/en/code-security/code-scanning/creating-an-advanced-setup-for-code-scanning/codeql-code-scanning-for-compiled-languages
  and https://codeql.github.com/docs/codeql-overview/supported-languages-and-frameworks/ (Kotlin needs a build; supported versions)
- https://docs.github.com/en/billing/concepts/product-billing/github-actions (Free tier: $12 compute, 500 MB, 10 GB cache)
- https://google.github.io/osv-scanner/supported-languages-and-lockfiles/ (Gradle inputs)
- https://github.com/gradle/actions (v6 Enhanced Caching is proprietary, basic is MIT; dependency submission)
- https://github.com/JetBrains/lincheck (4.0, MPL-2.0) and https://raw.githubusercontent.com/openjdk/jcstress/master/LICENSE (GPL-2.0)
- OpenJDK `LeakTest` and `LoaderLeakTest` (weak-reference collection pattern), via sources.debian.org; Eclipse MAT mailing list
  (HPROF caveat)
- Repo files: `REBUILD.md`, `docs/adr/0015-distribution-and-publishing.md`, `docs/research/f-build-distribution.md` §4 to §5,
  `PERFORMANCE.md`, `SECURITY.md`, `.github/workflows/ci.yml`, `canary.yml`, `build-logic/.../sculk.publish*.gradle.kts`,
  `gradle/libs.versions.toml`, `gradle.properties`.
- Not reachable today: spark's API docs pages (404), so spark API details are from the repo's existing adapter, not re-verified.

---

## 10. Recommendations

1. **Flip the repository to public before the first RC**, after a gitleaks full-history scan and a licence and content review.
   It unlocks attestations, environments with required reviewers, CodeQL and free hosted minutes at once. If the flip cannot happen,
   the provenance and signing-environment blockers cannot be met as written; say so in `REBUILD.md` rather than shipping
   `skip-write` attestations.
2. **Publishing:** vanniktech 0.37.0 for POM and signing (as now) plus nmcp 1.6.2 for one atomic upload; `USER_MANAGED` for RCs and
   the first GA rehearsal; Central snapshots enabled for `studio.sculk`; `publishPlugins` (plugin-publish 2.2.1) after Central
   reaches PUBLISHED; verify the `compatibility` block on `sculk-gradle-plugin`. Rehearse the whole flow with a `6.0.0-rc.1` to
   measure bundle size and to learn whether nmcp consumes vanniktech's signed publications.
3. **Reproducibility:** keep Gradle 9's defaults and add the two explicit settings in the convention plugin; release job with
   caching off, `kotlin.incremental=false`, exact JDK patch pinned; job B rebuilds in a different directory on a different image;
   compare jars, POMs and `.module` files, never `.asc`; add a final comparison against `repo1.maven.org`. First action: build twice
   locally and diff to learn whether Dokka's javadoc jar and the `.module` files are deterministic.
4. **SBOM:** `org.cyclonedx.bom` 3.6.1, runtime classpath only; per-module `cyclonedx` JSON attached to Maven publications (and
   signed) except the Gradle plugin; one aggregate `bom.json` on the GitHub release; a `cyclonedxBom` smoke in CI.
5. **Provenance:** `actions/attest` v4.2.2 pinned to `1e69f48acb82d1966a394da916b4c1698aa569d6` for jars, `checksums.txt` and the
   SBOM; claim SLSA Build L2; `gh attestation verify` documented in the docs; do not claim L3 without reading its how-to against a
   same-repo reusable workflow.
6. **Concurrency and leaks:** Lincheck 4.0 (MPL-2.0, test scope) on the six concurrency-critical components after confirming JDK 21
   and 25; skip JCStress (GPL-2.0, no use case); add `integration-tests/leaks` with the weak-reference class loader test and the
   thread and registration assertions, plus a heap dump on failure.
7. **Macro benchmarks:** build the macro suite on top of `bot`/`bot-driver`, run timed scenarios locally on the baseline machine,
   keep spark (GPL-3.0) as an external plugin only, and put deterministic budget assertions in a CI smoke.
8. **Security audit:** walk the `SECURITY.md` table for missing tests, add Jazzer fuzz tests for frames, ZIP entries, paths and config
   loaders, review the extra areas in §7.2, scan dependencies with osv-scanner on `verification-metadata.xml` plus Dependabot alerts,
   and enable CodeQL after the flip. Skip OWASP dependency-check, SpotBugs, find-sec-bugs, Semgrep and detekt unless a gap appears.
9. **Licence flags to record in `LICENSING.md`:** Enhanced Caching in `gradle/actions` v6 (proprietary, free preview on private
   repos; use `cache-provider: basic` if the repo stays private), and the tool-only entries in finding 6. None of them ships.
10. **Open items to resolve with a rehearsal, not by reading:** vanniktech and nmcp interplay and bundle size limit; whether the
    added SBOM artifact is signed; Dokka and `.module` determinism; Lincheck on JDK 25; Paper disable closing the plugin loader;
    `ServerTickEndEvent` on 26.3; the organisation's GitHub plan.
