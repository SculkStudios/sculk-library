# ADR-0062: Releases on Maven Central and repo.sculk.studio

**Status**: Accepted · **Date**: 2026-12-08 · **Supersedes**: the Plugin Portal, review-by-hand and release-job parts of ADR-0015

## Context

ADR-0015 chose Maven Central through the Central Portal, a Gradle Plugin Portal listing for the Gradle plugin, and
a deployment released by hand in the Portal. On 2026-12-08 the `studio.sculk` namespace was verified on Central by a
DNS TXT record, a Central Portal user token and an RSA 4096 signing key (fingerprint
`6F128C3A9B1013A0D311202DD1CB3D94A75B9306`, "Sculk Studios Releases", expiring 2029-12-07, on keys.openpgp.org)
were stored as secrets of `SculkStudios/sculk-library`, and the static repository `SculkStudios/maven` was set up
on GitHub Pages (`sculkstudios.github.io/maven`) under the custom domain `repo.sculk.studio`, with a deploy key
that can push to it. The Plugin Portal group `studio.sculk` is not approved.

JitPack was considered as a stopgap and rejected (`docs/research/r10-jitpack.md`): it always picks the groupId
itself, so consumers would see `com.github.SculkStudios.sculk-library:sculk-core` (or `studio.sculk.sculk-library`
with a DNS record), which breaks the BOM, the version catalog, `sculk-paper-all` and the plugin markers that all
name `studio.sculk`. Its 15-minute build limit is also below one full assemble of this repository.

## Decision

Publish every release, signed, to Maven Central and to `https://repo.sculk.studio` with identical coordinates
`studio.sculk:<module>:<version>` and identical files. The tag `v<version>` runs `.github/workflows/release.yml`:
it builds and checks as CI does on main, signs once, publishes into a checkout of `SculkStudios/maven` as a Gradle
file repository (so `maven-metadata.xml` is merged and every file gets md5, sha1, sha256 and sha512), checks that
checkout against the Central bundle byte for byte, uploads the bundle to the Central Portal with publishing type
`AUTOMATIC` and waits for validation, and only then pushes the repository commit "release: Sculk Studio
<version>" and creates the GitHub Release from the CHANGELOG section. A version already in the repository is
refused, and the repository never holds a snapshot.

The Gradle plugin is not on the Plugin Portal. Its markers, `studio.sculk:studio.sculk.gradle.plugin` and
`studio.sculk.init:studio.sculk.init.gradle.plugin`, are in the Central bundle, so consumers add `mavenCentral()`
to `pluginManagement`. repo.sculk.studio mirrors the same files for anyone who cannot reach Central or wants a
release before Central's mirrors catch up; a server's library loader keeps using Paper's Central mirror.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| JitPack | Rewrites the group, so the BOM, catalog, `sculk-paper-all` and plugin markers break; 15-minute limit (`r10-jitpack.md`). |
| repo.sculk.studio only | Every consumer would need an extra repository, and the Bukkit `libraries:` list can only reach Central. |
| Central only | The repository was free to keep as a mirror, and one push keeps it current. |
| `USER_MANAGED` deployments | The workflow's own checks (bundle contents, POM metadata, signatures, consumers) already gate the upload; a person releasing in the Portal adds a step without a check. |
| nmcp's upload task in the build job | Puts the Central token into the job that runs every test and third-party build plugin; the workflow uploads the checked zip from a job that runs no build. |

## Consequences

Consumers need no repository beyond Central, except `mavenCentral()` in `pluginManagement` for the Gradle plugin,
and Maven users need none at all. Releases are immutable on both: a mistake is fixed by a new version. The
signing key, the Central token and the deploy key are secrets of the `release` environment's jobs; adding required
reviewers to that environment gates the upload. GitHub Pages has a soft bandwidth limit of 100 GB a month, which
repo.sculk.studio could reach only if it became the main source; if it does, it moves to a CDN. Listing the plugin
on the Plugin Portal later only adds a second source for the markers and changes no coordinates.

## Amendment, 2026-12-15: the generated Paper loader also asks repo.sculk.studio

Paper's Central mirror can trail Central by a day or more after a release, and a plugin built against a new Sculk
then failed to start on every server that had not cached it. The loader the Gradle and Maven plugins generate for a
`PAPER` plugin now adds `https://repo.sculk.studio` last when a listed library is Sculk's own. The server still asks
the mirror first, so the repository serves only what the mirror lacks, which keeps it inside the bandwidth limit
above. A `BUKKIT` plugin's `libraries:` list can name no repository and still waits for the mirror.
