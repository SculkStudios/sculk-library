# R10: Sculk 6 on JitPack

Researched 2026-12-08 against docs.jitpack.io, the `jitpack/jitpack.io` issue tracker, real JitPack build logs and
served POM/module files, and this checkout. Nothing was built or published for this note. Each claim is marked
**verified** (read in a source or a served file), **inferred** (follows from verified facts) or **unverified**
(needs a trial build; section 8 lists the trial).

## 0. Verdict

JitPack can host the 6.0 jars, but it cannot give `studio.sculk:sculk-core:6.0.0`. JitPack always chooses the
groupId itself, and a custom domain only changes the prefix, so a consumer sees either
`com.github.SculkStudios.sculk-library:sculk-core:6.0.0` or, with DNS, `studio.sculk.sculk-library:sculk-core:6.0.0`
(section 2). Four things in this repo also assume `studio.sculk`/Central and break on JitPack until changed
(section 7). The 15-minute build limit is the largest risk: the repo's own rehearsal workflow says two full
assembles take 40 to 50 runner minutes (about 20 to 25 for one, Dokka included, on a 4-core runner).

Recommendation: treat JitPack as a "6.0 preview for Gradle library consumers who shade" channel, ship it only
after a rehearsal build passes inside 15 minutes (section 8), and do not buy the custom domain for it. ADR-0015
("Remove JitPack", `docs/adr/0015-distribution-and-publishing.md`) would need an amendment. If the rehearsal
fails, the fallback is a static Maven repository of the CI staging output, which keeps `studio.sculk` exactly
(section 9).

## 1. JDK, `jitpack.yml`, limits

| Question | Finding | Status |
| --- | --- | --- |
| Default JDK | OpenJDK 8: "JitPack compiles projects using OpenJDK Java 8 by default". Docs name `openjdk17` and SDKMAN `21-open` only; no list. | verified, [building](https://docs.jitpack.io/building/) |
| Is `jdk: openjdk25` supported? | No evidence. [Issue 7547](https://github.com/jitpack/jitpack.io/issues/7547) (Oct 2025): `jdk: [openjdk25]` ran Java 8 ([log](https://jitpack.io/com/github/NeuroMachinesLab/perceptron/a35c67ce9d/build.log)). Closed as stale, never answered. | verified |
| What `jdk: openjdk21` does | JitPack runs `sdk install java 21.0.2-open; sdk use java 21.0.2-open` (SDKMAN) ([log](https://jitpack.io/com/github/holepunchto/compact-encoding-kotlin/ca92e13823/build.log)). So `jdk:` is a mapping onto SDKMAN, not a fixed image list. | verified |
| JDK 25 workaround | `before_install: sdk install java 25-open; sdk use java 25-open` built a Maven project on JDK 25 ([issue 7547 comment](https://github.com/jitpack/jitpack.io/issues/7547), [log](https://jitpack.io/com/github/NeuroMachinesLab/perceptron/d13b289234/build.log)). SDKMAN today offers `25.0.2.0+10-open` and Temurin `25.0.5.1+2-tem` (its default) ([SDKMAN API](https://api.sdkman.io/2/candidates/java/linuxx64/versions/list?current=&installed=)). | verified |
| System JDK in the image | `/usr/lib/jvm/java-21-openjdk-amd64` (Ubuntu 21.0.10) exists in the 2026 "latest" image ([log](https://jitpack.io/com/github/holepunchto/compact-encoding-kotlin/ca92e13823/build.log)). Java 8 is also there. | verified |
| JDK 22+ is flaky on some hosts | [Issue 8096](https://github.com/jitpack/jitpack.io/issues/8096): SDKMAN JDK 21.0.2 and JDK 25 fail with `unexpected error ... while trying to open file ... gradle-wrapper.jar`, on some builds of the same tree and not others. The same issue switched to the image's JDK 21 and passed. A build log shows a host on `Linux 4.10.0-28-generic` ([log](https://jitpack.io/com/github/NeuroMachinesLab/perceptron/a35c67ce9d/build.log)) and another on 4.18. A comment on the issue attributes it to the `statx` syscall (JDK-8316304/8337966), which Linux below 4.11 lacks and old Docker seccomp blocks. That diagnosis is an unreviewed comment. | failures verified; cause unverified |
| Build time limit | "How long can builds take? Up to 15 minutes" ([FAQ](https://docs.jitpack.io/faq/)). Docs state no memory or CPU limit and no paid-plan change. | verified; memory undocumented |
| Network | Every build runs in its own Docker container "that only has access to the project's source code" ([FAQ](https://docs.jitpack.io/faq/)); logs show it downloading the Gradle distribution, Android SDK packages and (issues 8006, 8018) JDKs from `api.foojay.io`. Outbound HTTPS works. `JAVA_TOOL_OPTIONS=-Dfile.encoding=UTF-8 -Dhttps.protocols=TLSv1.2` is injected into every JVM. | verified; a TLS 1.3-only repository would fail (unverified) |
| `jitpack.yml` must exist at the built commit | Older tags or commits without it fail ([cicirello](https://dev.to/cicirello/how-to-configure-jitpack-for-recent-jdk-versions-4pek)). Also [issue 8056](https://github.com/jitpack/jitpack.io/issues/8056): JitCI (jitci.com) ignored `jitpack.yml`; JitPack proper reads it. | verified |
| Foojay toolchain download on JitPack | Gradle reached `api.foojay.io` from the builder (issues [8006](https://github.com/jitpack/jitpack.io/issues/8006), [8018](https://github.com/jitpack/jitpack.io/issues/8018)); those failed only on a JetBrains JDK archive. Without a resolver plugin Gradle says "No defined toolchain download url" ([7897](https://github.com/jitpack/jitpack.io/issues/7897)); we have the foojay resolver in `settings.gradle.kts`. No report of a Temurin 25 download. | reachability verified; success for Temurin 25 unverified |

### What follows for us

- Do not rely on the foojay download for JDK 25: it is a second network dependency inside a 15-minute budget.
  Install JDK 25 with SDKMAN and make it the JVM Gradle runs on. Gradle then finds JDK 25 as the current JVM,
  so `jvmToolchain(25)` needs no download. The JDK 21 toolchain is only used by `javaToolchains.launcherFor`
  for the test tasks, which `publishToMavenLocal` does not run.
- Using the image's JDK 21 as the Gradle JVM and 25 only as toolchain would avoid the wrapper failure but still
  needs 25 discovered or downloaded, so use SDKMAN 25 for everything and accept the host lottery above. Whether
  a failed tag can be rebuilt on another host is unverified (section 5: failed tags stay `Error`).
- Pin the SDKMAN identifier and expect it to rot: SDKMAN prunes old patch releases. `25-open` worked in Oct 2025;
  the 2026 reports use `25.0.2-open`. Run `sdk update` first (the log asks for it).

## 2. Coordinates: what consumers see

JitPack picks the groupId. Maintainer in [issue 2160](https://github.com/jitpack/jitpack.io/issues/2160): "On JitPack groupId is always automatic to avoid clashes. If we take groupId from your build file then it would be easy to publish library with someone else's domain." (maintainer, issue 2160; verified).

Verified from served files: a project that sets `group = "com.github.holepunchto"` is served as
`com.github.holepunchto.compact-encoding-kotlin:<module>:<version>`. The POM `<groupId>`, the Gradle `.module`
`available-at` group, and inter-module `<dependency>` groups are rewritten
([POM](https://jitpack.io/com/github/holepunchto/compact-encoding-kotlin/compact-encoding-kotlin/ca92e13823/compact-encoding-kotlin-ca92e13823.pom),
[module](https://jitpack.io/com/github/holepunchto/compact-encoding-kotlin/compact-encoding-kotlin-jvm/ca92e13823/compact-encoding-kotlin-jvm-ca92e13823.module)).
The repository-name artifact is an aggregate: "It will also generate a module that includes all of repository's
modules as dependencies" ([building](https://docs.jitpack.io/building/)).

| Setup | Consumer coordinates | Status |
| --- | --- | --- |
| Default | `com.github.SculkStudios.sculk-library:sculk-core:6.0.0`; aggregate `com.github.SculkStudios:sculk-library:6.0.0` (the repo name as a single artifact) | verified pattern ([README](https://github.com/jitpack/jitpack.io/blob/master/README.md): `com.github.USER.REPO:MODULE:VERSION`) |
| Custom domain `sculk.studio` | `studio.sculk.sculk-library:sculk-core:6.0.0`; aggregate `studio.sculk:sculk-library:6.0.0` | verified pattern, see below |

Custom domain, exactly ([docs private page](https://docs.jitpack.io/private/), [FAQ](https://docs.jitpack.io/faq/)):

1. DNS TXT record `git.sculk.studio` with value `https://github.com/SculkStudios` (the organisation, not the repo).
   Check: `nslookup -type=TXT git.sculk.studio`. Today it does not exist (checked 2026-12-08).
2. Look up `studio.sculk/sculk-library` at `https://jitpack.io/#studio.sculk/sculk-library`. The domain is read
   reversed (`git.unicitylabs.org` gives `org.unicitylabs`, [issue 7494](https://github.com/jitpack/jitpack.io/issues/7494);
   propagation can be slow).
3. Subdomains as groups (`net.a.b.c`) are not supported ([issue 3781](https://github.com/jitpack/jitpack.io/issues/3781), maintainer, old).

The multi-module group under a custom domain is **domain + repo name**, not the bare domain. Evidence: Javacord
uses `org.javacord` over repo `javacord`; the served aggregate POM is `org.javacord:javacord:3.8.0` and its
dependencies are `org.javacord.javacord:javacord-api:3.8.0` and `...:javacord-core:3.8.0`
([POM](https://jitpack.io/org/javacord/javacord/3.8.0/javacord-3.8.0.pom)). In
[issue 2457](https://github.com/jitpack/jitpack.io/issues/2457) the Javacord maintainer wanted `org.javacord:javacord-core`
(the Central form) and got `org.javacord.javacord:javacord-core`. It applies per module, because every module of
the repo shares the repo-name infix.

So the stated goal, the same `studio.sculk:sculk-core:6.0.0` coordinates as on Central, cannot be met by JitPack.
The one untested idea: a TXT value pointing at the repository URL instead of the organisation, to see whether
the infix goes away. Issue 5389 asks exactly this and was never answered. Do not plan on it.

Other custom-domain facts: JitPack treats `com.github.*` and the custom group as distinct, so each is built
separately and the GitHub webhook only triggers the `com.github` one
([cicirello](https://dev.to/cicirello/ahead-of-time-jitpack-builds-with-custom-groupid-via-github-actions-55cp),
[issue 5153](https://github.com/jitpack/jitpack.io/issues/5153)). Triggering a build is a plain `curl -m 30
https://jitpack.io/studio/sculk/sculk-library/6.0.0/ || true` from a release workflow.

Existing state: `com.github.SculkStudios:sculk-library` already has JitPack builds for `v1.0.0`, `1.0.0`, `2.0`,
`4.0`, `5.0.0`, `5.1.0`, `5.2.0`, `5.5` and a few branch builds
([API](https://jitpack.io/api/builds/com.github.SculkStudios/sculk-library)). Tags there are inconsistent
(`v1.0.0` and `1.0.0`). JitPack's version is the tag verbatim, so 6 must be tagged `6.0.0`, never `v6.0.0`,
or consumers write `v6.0.0`.

## 3. Gradle plugins from JitPack

The `plugins { id("studio.sculk") version "6.0.0" }` form does not work on its own. Gradle looks for the marker
`studio.sculk:studio.sculk.gradle.plugin:6.0.0` ([Gradle docs](https://docs.gradle.org/current/userguide/plugins_intermediate.html):
"Gradle will look for a Plugin Marker Artifact with the coordinates `plugin.id:plugin.id.gradle.plugin:plugin.version`").
JitPack serves artifacts under its own group, and a marker's group is the plugin id, not the project group, so
JitPack has no `studio.sculk` group to serve (inferred; whether JitPack indexes the marker POMs at all is
unverified). The documented fix is a resolution rule mapping the id to the implementation module, the pattern
used for JitPack plugins in practice ([jvt.me](https://jvt.me/posts/2021/10/27/gradle-plugin-jitpack),
[xvik/gradle-java-lib-plugin](https://github.com/xvik/gradle-java-lib-plugin)). The `useModule` form is
documented in the Gradle page above.

Consumer snippet (the version in `plugins {}` is still required by Gradle and is passed to `useModule`):

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        maven("https://jitpack.io") { content { includeGroupAndSubgroups("com.github.SculkStudios") } }
        gradlePluginPortal() // Shadow and run-task, which the plugin depends on
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "studio.sculk" || requested.id.id == "studio.sculk.init") {
                useModule("com.github.SculkStudios.sculk-library:sculk-gradle-plugin:${requested.version}")
            }
        }
    }
}
```

```kotlin
// build.gradle.kts
plugins { id("studio.sculk") version "6.0.0" }
```

Not enough by itself: `SculkPlugin.kt:146,154,158` adds `platform("studio.sculk:sculk-bom:<v>")` and
`studio.sculk:<module>` with a hard-coded group (`PluginLayout.SCULK_GROUP`), so the plugin would then ask
JitPack for a group it does not have. See section 7, change 4. Until that exists the consumer needs, in
`build.gradle.kts`:

```kotlin
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "studio.sculk") {
            useTarget("com.github.SculkStudios.sculk-library:${requested.name}:${requested.version}")
        }
    }
}
```

Two more limits of JitPack for the plugin (verified from the source):

- The default `LIBRARY_LOADER` packaging writes `libraries:` into `plugin.yml` or a `MavenLibraryResolver` loader
  that reads Maven Central (`gradle-plugin.mdx`, "How Sculk reaches the server"). JitPack coordinates are not on
  Central, so on JitPack only `packaging = SHADE` works, or the `PAPER` flavour with
  `libraryRepository("jitpack", "https://jitpack.io")` and JitPack group names. A generated `sculkInit` project
  uses `LIBRARY_LOADER`, so the generator's output would not run on a server without edits.
- `sculk-maven-plugin` embeds `groupId` from `project.group` into `plugin.xml` at compile time
  (`sculk-maven-plugin/build.gradle.kts`), and JitPack rewrites the group afterwards. Maven checks a plugin
  descriptor against the plugin's coordinates (unverified for the group). Do not offer the Maven plugin on
  JitPack in 6.0; Maven users can use the BOM and library jars.

## 4. BOM and version catalog

**BOM** (`sculk-bom`, java-platform). Consumers use
`implementation(platform("com.github.SculkStudios.sculk-library:sculk-bom:6.0.0"))`. JitPack rewrites
`<dependencies>` groups (verified), but nothing I found shows it rewriting `<dependencyManagement>` entries or the
`constraints` in a platform `.module`. If it does not, the BOM manages versions for a group nobody requests and
every module needs an explicit version. Unverified; part of the trial. Build-logic builds the BOM constraints
from `project(...)`, so they carry whatever `project.group` is at build time (section 7, change 2).

**Version catalog** (`sculk-catalog`). Build-logic writes the literal group `"studio.sculk"` into the TOML for the
BOM, `sculk-paper-all`, the plugin alias and every module. JitPack rewrites POMs and `.module` files, not a TOML,
so the catalog served from JitPack would list `studio.sculk:*` coordinates that do not exist there. `versionCatalogs
{ create("sculk") { from("com.github.SculkStudios.sculk-library:sculk-catalog:6.0.0") } }` would resolve the
catalog file, and then every alias would fail. It works only after section 7, change 2. The catalog is published
by `version-catalog` as a `.toml` artifact; whether JitPack's "Found artifact" scan even picks up a POM-less
`.toml` module is unverified.

## 5. Versions, tags, snapshots

- JitPack's default Gradle command passes both properties: `./gradlew -Pgroup=com.github.<Owner> -Pversion=<tag>
  publishToMavenLocal` ([log, issue 8018](https://github.com/jitpack/jitpack.io/issues/8018)). The docs list the
  environment variables `GROUP`, `ARTIFACT` (repository name) and `VERSION` ("a tag or commit"), `JITPACK=true`,
  `GIT_COMMIT`, `GIT_BRANCH`, `GIT_DESCRIBE` ([building](https://docs.jitpack.io/building/)). A custom `install:`
  command does not get the `-P` flags (the holepunchto log runs a bare `./gradlew publishToMavenLocal` and its
  build script reads `System.getenv("VERSION")`), so our install line passes `-Pversion="$VERSION"` itself.
- Gradle gives a `-P` flag the highest precedence over any `gradle.properties`
  ([Gradle docs](https://docs.gradle.org/current/userguide/build_environment.html)), so
  `version=6.0.0-SNAPSHOT` in `gradle.properties` is overridden. The release rehearsal workflow already does the same
  with `-Pversion="$STAGED_VERSION"`.
- Relation: keep `6.0.0-SNAPSHOT` in `gradle.properties` on `dev`; the tag `6.0.0` is the release. JitPack builds
  the tagged commit with `-Pversion=6.0.0`, so the plugin's `defaults.properties` (`sculk.version`), the module
  markers, the catalog `version("sculk", ...)` and the BOM all get `6.0.0` with no commit that bumps the
  property. Consequence: `gradle.properties` on the tag still says `-SNAPSHOT`, which is how Central releases
  would also work with `-Pversion`.
- Without signing keys a non-SNAPSHOT version is fine for `publishToMavenLocal`: `sculk.publish-base` only throws
  in tasks whose name contains `MavenCentral` and only signs when `signingInMemoryKey` is present.
- Snapshots: `dev-SNAPSHOT` (`<branch>-SNAPSHOT`) builds the branch head ([FAQ](https://docs.jitpack.io/faq/),
  FAQ calls it fine for development only; `PR<N>-SNAPSHOT` for pull requests per the main docs). What `VERSION`
  holds for a branch build is not documented (the builds list shows entries such as `main-337fe0cc16-1`);
  unverified. `-SNAPSHOT` consumers need a Gradle cache policy
  (`resolutionStrategy.cacheChangingModulesFor(0, "seconds")`), and a snapshot build takes the same 15-minute limit.
- Immutability: "Public repository artifacts on JitPack are immutable after 7 days of publishing"
  ([README](https://github.com/jitpack/jitpack.io/blob/master/README.md)); to redo a release "create a new
  version" ([FAQ](https://docs.jitpack.io/faq/)). A tag that failed to build stays `Error`
  ([API](https://jitpack.io/api/builds/com.github.SculkStudios/sculk-library) shows `v1.0.1`, `1.0` as Error). Rehearse
  on a commit hash or branch, never on a release tag.
- Artifact signing: "not yet available" ([FAQ](https://docs.jitpack.io/faq/)). JitPack publishes checksums only.

## 6. Hazards in this build

| Hazard | Detail | Action |
| --- | --- | --- |
| Build time | See section 0. Dokka alone is about 5 minutes for 79 modules. Cold JDK/Gradle/dependency downloads, compile of about 80 Kotlin modules with warnings as errors, SBOM per module and the licence gate also count. | Switch javadoc to an empty jar on JitPack (section 7, change 1); `--no-configuration-cache`. If a rehearsal still exceeds 15 minutes, JitPack is not viable for the whole repo. |
| Licence gate | `tasks.withType<AbstractPublishToMaven> { dependsOn("checkLicense") }` in `sculk.publish-kotlin`, so `publishToMavenLocal` runs `checkLicense` in every module. It is not configuration-cache compatible. | Keep it (a published artifact should be gated); it is cheap next to Dokka. Drop with `-x checkLicense` only if the rehearsal needs the minutes. |
| Signing | Only active when `signingInMemoryKey` is set; absent on JitPack. `verifyCentralBundle` is not part of `publishToMavenLocal`. | None. |
| SBOM | `cyclonedxDirectBom` is attached to the `maven` publication (classifier `cyclonedx`, `builtBy`), so it cannot be excluded without breaking publication. `failOnUnresolvedDependencies = true`. | Leave. |
| Reproducibility | Archive tasks already drop timestamps and fix file order; JitPack does not need more. `kotlin.incremental` and the build cache do not matter in a fresh container. | None. |
| Configuration cache | `org.gradle.configuration-cache=true`: a one-shot container never reuses an entry, and storing one costs time and heap (the log shows "Configuration cache entry stored"). | Pass `--no-configuration-cache`. |
| Memory / CPU | JitPack documents neither. `gradle.properties` asks for `-Xmx4g` Gradle plus `-Xmx3g` Kotlin daemon plus up to 1g metaspace, which can exceed a small container. Unknown. | Cap workers and heaps in the install line (below) and read the first rehearsal log. The numbers are a starting point, not measured. |
| Git | Logs show `fatal: detected dubious ownership` for git inside the build directory. No build-logic or root script shells out to git (grepped). | None, keep it that way. |
| Repositories | `settings.gradle.kts` reads about a dozen third-party repositories (papermc, codemc, helpch, viaversion, lucko, nexomc, oraxen, momirealms, enginehub, opencollab, canvasmc). All must be reachable from JitPack; JitPack injects `-Dhttps.protocols=TLSv1.2`. | Rehearsal shows it. |
| Gradle wrapper | `networkTimeout=10000`, `retries=0` in `gradle-wrapper.properties`. Other builds download their Gradle distribution on JitPack fine. | None. |
| Gradle on JDK 25 | Gradle 9.9.3 supports running on 25 and its daemon JVM is the SDKMAN one. Hazard in section 1 (kernel 4.10 hosts). | Re-request on failure. |

## 7. Build-logic and plugin changes needed (described, not applied)

1. **Empty javadoc jar on JitPack** (`build-logic/src/main/kotlin/sculk.publish-kotlin.gradle.kts`). The last block
   `configure(KotlinJvm(javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"), ...))` becomes
   `JavadocJar.Empty()` when `System.getenv("JITPACK") == "true"` (read with
   `providers.environmentVariable("JITPACK")`). `JavadocJar.Empty()` is documented: "publish an empty jar"
   ([vanniktech docs](https://vanniktech.github.io/gradle-maven-publish-plugin/what/)). No Dokka task enters the
   graph, so the 5 minutes disappear. The `dokka { ... }` block can stay: it is only configuration.
   Javadoc then does not ship from JitPack; consumers read docs.sculk.studio.
2. **Publication group follows the build, not a literal** (`sculk-catalog/build.gradle.kts`). Replace the literal
   `"studio.sculk"` in each `library(...)` call by a `val sculkGroup` that is `project.group.toString()`
   on a normal build and, under JitPack, the group JitPack will serve:
   `"${System.getenv("GROUP")}.${System.getenv("ARTIFACT")}"` (`GROUP` and `ARTIFACT` are documented; their exact
   values, whether `GROUP` already includes the owner dots only, are unverified: print them in the rehearsal).
   Keep `-Pgroup` as JitPack passes it so JitPack's own rewrite still applies to POMs and `.module` files
   (setting the group to its final value in the build risks a doubled repo infix, unverified). Same literal in
   `sculk-bom` is not present (it uses `project(...)`), but its constraints then carry the pre-rewrite group, so
   the BOM trial in section 8 decides.
3. **`jitpack.yml` and the install line** as in the next section. No other `build.gradle.kts` changes.
4. **Gradle plugin coordinates** (`sculk-gradle-plugin`, `sculk-tooling-core`). `generateDefaults` already writes
   `sculk.version` into `defaults.properties`; add `sculk.group` there (the publication group, `studio.sculk`
   by default) and read it where `SCULK_GROUP` is used:
   `SculkPlugin.kt` lines 146, 154, 158 and 357, `ResolvedLibrary.SCULK_GROUP`,
   `BuildChecks.kt:157`. Leave `RELOCATED_PACKAGES` alone: those are package names. The migration table's
   `GROUP_6` stays `studio.sculk`. Without this the Gradle plugin from JitPack needs the consumer-side
   `eachDependency` rule in section 3, and `LIBRARY_LOADER` still cannot work.
5. **Docs and ADR.** `docs/adr/0015` ("Remove JitPack") needs an amendment or a new ADR;
   `README.md` (Install), `installation.mdx`, `gradle-plugin.mdx`, `new-project.mdx` currently say "The 5.x JitPack
   coordinates do not apply to Sculk 6" and use `mavenLocal()`. The `sculkInit` template
   `sculk-tooling-core/src/main/resources/studio/sculk/tooling/init/templates/settings.gradle.kts.tmpl` has an
   `exclusiveContent` for `mavenLocal()` that would need a JitPack twin.

## 8. Draft `jitpack.yml` and rehearsal

```yaml
# jitpack.yml (repository root; must be on the commit being built)
before_install:
  - sdk update
  - sdk install java 25.0.5.1+2-tem
  - sdk use java 25.0.5.1+2-tem
  - java -version
  - env | grep -E '^(GROUP|ARTIFACT|VERSION|JITPACK|GIT_BRANCH|GIT_DESCRIBE)='
install:
  - >-
    ./gradlew --no-daemon --no-configuration-cache --console=plain --max-workers=2
    -Dorg.gradle.jvmargs="-Xmx3g -XX:MaxMetaspaceSize=768m"
    -Pkotlin.daemon.jvmargs=-Xmx2g
    -Pversion="$VERSION"
    publishToMavenLocal
```

Notes on each line:

- `jdk:` is deliberately absent: `jdk: openjdk25` is unsupported, and `openjdk21` would run SDKMAN 21.0.2 before
  our `before_install`. `sdk use` applies to the shell of the `install` step (as in the working
  [log](https://jitpack.io/com/github/NeuroMachinesLab/perceptron/d13b289234/build.log)); if the rehearsal shows the
  `install` step running on another JVM, move `sdk use` into the `install` command with `&&`.
- `--no-daemon`: one build per container. `--max-workers=2` and the heap numbers are unmeasured precautions.
- `-Pgroup` is not passed by us. Because our custom `install` replaces JitPack's default command, JitPack does not
  add `-Pgroup=...` (see section 5); `studio.sculk` from `gradle.properties` would then be what the POMs carry.
  JitPack still rewrites to `com.github.SculkStudios.sculk-library` (verified for another project with its own
  group, section 2). If the rehearsal shows otherwise, add `-Pgroup="$GROUP"`.
- The env dump line exists to settle the unverified `GROUP`/`ARTIFACT`/`VERSION` values in section 7.

Rehearsal (cheap, avoids burning a tag): put the file on a branch such as `jitpack-rehearsal`, request
`https://jitpack.io/com/github/SculkStudios/sculk-library/<commit-sha>/` (a commit hash builds exactly that
commit; commit hashes are listed in the builds API), read `build.log`, and check:

1. total time against 15 minutes (hard fail);
2. JDK 25 launched and the Gradle daemon survived (kernel 4.10 hosts);
3. the env dump;
4. served POM and `.module` of `sculk-paper`: `studio.sculk` replaced everywhere, including in
   `<dependencyManagement>` of `sculk-bom` and the platform `.module` constraints;
5. the catalog `.toml` is reachable and its group is right (needs change 2);
6. the marker POM `studio.sculk.gradle.plugin` is or is not listed;
7. a clean consumer project (Gradle and Maven) builds from the served files (snippets below).

## 9. Consumer snippets (once the above passes)

Gradle Kotlin DSL, libraries:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        maven("https://jitpack.io") { content { includeGroupAndSubgroups("com.github.SculkStudios") } }
        mavenCentral()
    }
}
// build.gradle.kts
dependencies {
    implementation(platform("com.github.SculkStudios.sculk-library:sculk-bom:6.0.0"))
    implementation("com.github.SculkStudios.sculk-library:sculk-paper")
}
```

Version catalog (needs change 2):

```kotlin
dependencyResolutionManagement {
    versionCatalogs {
        create("sculk") { from("com.github.SculkStudios.sculk-library:sculk-catalog:6.0.0") }
    }
}
```

Maven:

```xml
<repositories>
  <repository><id>jitpack.io</id><url>https://jitpack.io</url></repository>
</repositories>
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>com.github.SculkStudios.sculk-library</groupId>
      <artifactId>sculk-bom</artifactId>
      <version>6.0.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
<dependencies>
  <dependency>
    <groupId>com.github.SculkStudios.sculk-library</groupId>
    <artifactId>sculk-paper</artifactId>
  </dependency>
</dependencies>
```

If the BOM turns out not to be rewritten (section 4), write the explicit `<version>6.0.0</version>` on every
dependency. The Gradle plugin snippet is in section 3.

Not-JitPack fallback worth a decision: CI already stages every module with `studio.sculk` coordinates. Serving
that staging directory as a static Maven repository (for example from Cloudflare R2 behind a Worker, or GitHub
Pages) gives consumers `studio.sculk:sculk-core:6.0.0` and working plugin markers
(`pluginManagement { repositories { maven("https://maven.sculk.studio") } }`), with no 15-minute limit, no JDK 25
lottery and no group rewriting; the later move to Central then changes only the repository line. It costs unsigned
artifacts (as does JitPack) and hosting. This is an alternative I did not research further.

## 10. Open questions for the maintainer

1. Is a JitPack channel wanted at all, given ADR-0015 chose Central and the plugin's default `LIBRARY_LOADER`
   packaging needs Central? If yes, accept `com.github.SculkStudios.sculk-library:*` coordinates, SHADE only, no
   Maven plugin.
2. Custom domain: add `git.sculk.studio` TXT `https://github.com/SculkStudios` in the DNS zone? Verdict here: no,
   it yields `studio.sculk.sculk-library:*`, a third coordinate set, a separate build per version and a webhook
   that does not fire for it. Only worth it if you want the shorter `studio.sculk` prefix.
3. Tag format: `6.0.0` (no `v`), decided before the first tag. The repo already has `v5.x` and `5.x` tags.
4. Is a failed rehearsal over 15 minutes an automatic "fall back to a self-hosted static Maven repository"?
5. Which SDKMAN JDK 25 distribution (Temurin 25.0.5.1+2-tem here)? Pin and refresh it at each release.
6. May the rehearsal build run on JitPack against the public repository (it creates build records and
   `Error` entries for the commit)?

## Sources

- JitPack docs: [home](https://docs.jitpack.io/), [building](https://docs.jitpack.io/building/),
  [FAQ](https://docs.jitpack.io/faq/), [private repositories and custom domain](https://docs.jitpack.io/private/),
  [README](https://github.com/jitpack/jitpack.io/blob/master/README.md)
- JitPack issues: [7547](https://github.com/jitpack/jitpack.io/issues/7547) Java 25,
  [8096](https://github.com/jitpack/jitpack.io/issues/8096) JDK 22+ file-open failures,
  [8056](https://github.com/jitpack/jitpack.io/issues/8056), [8006](https://github.com/jitpack/jitpack.io/issues/8006),
  [8018](https://github.com/jitpack/jitpack.io/issues/8018), [7897](https://github.com/jitpack/jitpack.io/issues/7897)
  toolchains, [2160](https://github.com/jitpack/jitpack.io/issues/2160) groupId and `-Pgroup`,
  [2457](https://github.com/jitpack/jitpack.io/issues/2457) multi-module custom domain,
  [3781](https://github.com/jitpack/jitpack.io/issues/3781), [5153](https://github.com/jitpack/jitpack.io/issues/5153),
  [5389](https://github.com/jitpack/jitpack.io/issues/5389), [7494](https://github.com/jitpack/jitpack.io/issues/7494)
- Served files and logs: the holepunchto and NeuroMachinesLab build logs and the Javacord POM linked inline;
  [JitPack builds API for SculkStudios/sculk-library](https://jitpack.io/api/builds/com.github.SculkStudios/sculk-library)
- Gradle: [plugins](https://docs.gradle.org/current/userguide/plugins_intermediate.html),
  [property precedence](https://docs.gradle.org/current/userguide/build_environment.html)
- [vanniktech maven-publish, what to publish](https://vanniktech.github.io/gradle-maven-publish-plugin/what/)
- Third-party write-ups: [cicirello, recent JDKs](https://dev.to/cicirello/how-to-configure-jitpack-for-recent-jdk-versions-4pek),
  [cicirello, custom groupId builds](https://dev.to/cicirello/ahead-of-time-jitpack-builds-with-custom-groupid-via-github-actions-55cp),
  [jvt.me, Gradle plugins from JitPack](https://jvt.me/posts/2021/10/27/gradle-plugin-jitpack)
- [SDKMAN candidates API](https://api.sdkman.io/2/candidates/java/linuxx64/versions/list?current=&installed=)
- This repo: `build-logic/src/main/kotlin/sculk.publish*.gradle.kts`, `sculk.release.gradle.kts`,
  `sculk-catalog/build.gradle.kts`, `sculk-bom/build.gradle.kts`, `sculk-gradle-plugin/build.gradle.kts`,
  `sculk-gradle-plugin/src/main/kotlin/studio/sculk/gradle/SculkPlugin.kt`, `.github/workflows/ci.yml`,
  `.github/workflows/release-rehearsal.yml`, `docs/adr/0015-distribution-and-publishing.md`, `LICENSING.md`
