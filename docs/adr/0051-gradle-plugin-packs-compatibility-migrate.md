# ADR-0051: Resource packs, the compatibility report and Migrate in the Gradle plugin

**Status**: Proposed · **Date**: 2026-12-08 · **Supersedes**: —

## Context

ADR-0049 left three seams in `studio.sculk`: the pack compiler ADR-0013 promised (validation, typed keys, a
deterministic zip with its SHA-1), the compatibility report `COMPATIBILITY.md` plans on top of the Paper API scan,
and the `sculkMigrate` task `MIGRATION_5_TO_6.md` names. All three must work without the network where they run,
with the configuration cache and Isolated Projects, and share their logic with the Maven plugin through
`sculk-tooling-core`. ADR-0025 decided Sculk owns a narrow pack model; ADR-0043 gave the runtime a pack metadata
writer, a zip writer and SHA-1 descriptors, but no way to find a pack the build made.

## Decision

- **Packs in the tooling core.** `studio.sculk.tooling.pack` reads `src/main/resourcepack`, validates it, writes
  a `pack.mcmeta` when there is none and zips it with entries sorted and timestamps fixed, the algorithm of
  `sculk-resourcepack`'s `PackFiles.toZip`, which a test in that module proves byte for byte. The runtime module
  is not a dependency: it compiles against Paper. Validation is strict JSON (Minecraft reads leniently; the build
  does not), resource-location namespaces and paths, the textures and parents models name, the models item model
  definitions name, bitmap files fonts name, sound files `sounds.json` names, PNG signatures, an 8 MiB per-file
  limit (configurable) and the client's 250 MiB pack limit. References into `minecraft:` are not checked; the
  vanilla assets are not available to the build.
- **Pack formats.** The format range defaults to the `apiVersion`'s format up to the newest anchor's, from a table
  of the pinned anchors read from `version.json` in the pinned server jars on 2026-12-08 (46, 75.0, 84.0, 88.0,
  97.1); a version between anchors takes the anchor below. A tooling-core test fails when `gradle/servers.json`
  pins an anchor the table lacks. A `pack.mcmeta` the author wrote is kept and warned about if it claims less
  than the plugin.
- **Embedding.** `PackEmbedding.ZIP` (default) puts the zip and `<name>.properties` (name, SHA-1, size, file)
  under `META-INF/sculk/resourcepacks/`; `HASH_AND_URL` puts only the properties with a URL, in which `{sha1}` is
  replaced, for packs uploaded by CI; `NONE` only writes `build/sculk/resourcepack/<name>.zip` and `.sha1`. The
  runtime reads them with the new `BundledPack` (experimental), which checks the SHA-1 and publishes through a
  `PackHost` or becomes a `HostedPack`.
- **Typed assets** are a generated Kotlin `object` (default `<main package>.Assets`) with nested `Sounds`, `Fonts`,
  `Glyphs` and `ItemModels`, each `public const val NAME: String`. Strings, not Adventure `Key`s: they are
  constants, usable in annotations, and independent of the Adventure 4 or 5 a server ships. Names are the asset
  path in upper snake case, prefixed by namespace only when a category spans several, with `_2`, `_3` for clashes
  in path order; glyphs take their font and bitmap file name. The file carries no stability marker, since it is
  the author's code, and compiles in explicit API mode. The objects are always present, so the shape is stable.
  Glyph widths are not generated: `FontScanner` measures them at run time.
- **Compatibility.** `scanPaperApi` also writes `paper-api-index.tsv`: per anchor, every public class not on every
  anchor or experimental on one, and every public member, of every class, whose presence differs from its class's
  or that is experimental (about 4 200 rows, 330 KB). `tooling/compatibility` exposes it as a consumable
  configuration; `sculk-tooling-core` embeds it, so the report needs no network. `sculkCompatibility` scans the
  plugin's own classes (the plain jar, never shaded libraries) with ASM for class, method and field references,
  resolves members through the hierarchy of the Paper API jar the plugin compiles against, and reports per anchor
  `TOO_NEW` (missing on a claimed anchor, present later), `REMOVED` (missing on the newest), `UNVERIFIED` (an
  `apiVersion` between anchors whose anchor below lacks it) and `EXPERIMENTAL`. Reports go to
  `build/reports/sculk/compatibility.txt` and `.json`. ASM 9.11.1 (BSD-3-Clause) becomes a tooling-core
  dependency; Shadow already brings ASM to the plugin's class path.
- **Doctor.** Two checks over the same analysis join the catalogue: SD007 `api-version-below-usage` (error: the
  `apiVersion` is lower than the oldest anchor that has everything used) and SD008 `paper-api-at-risk` (warning:
  removed, unverified or experimental). `sculk { compatibility { ignore(...) } }` leaves out guarded classes,
  packages or members.
- **Migrate.** `studio.sculk.tooling.migrate.MigrationTable` holds the 5.2 artifacts and their 6 replacements,
  the classes whose 6 name was checked against the 6 sources, the 5 packages that no longer exist, and usage
  patterns that need a person. `sculkMigrate` is a dry run; `--apply` writes. It rewrites only JitPack
  coordinates (to `studio.sculk` at the plugin's Sculk version), catalog `sculk*` versions, imports of moved
  classes and a renamed class's uses in the same file. Anything else a 5 package names, a split artifact
  (`sculk-integrations`) and shape changes (`setup()` to `start()`, `SculkResult.failure`, unary-plus
  registration, the scheduler) are reported with file and line. Running it twice changes nothing.
- **DSL.** `resourcePack { }` and `compatibility { }` are `Action` blocks of properties under `sculk { }`, with the
  tasks `sculkResourcePack`, `generateSculkAssets`, `sculkCompatibility` and `sculkMigrate`; all stable, like the
  rest of the block, and configuration-cache and Isolated Projects compatible.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Depend on `sculk-resourcepack` for the zip | It compiles against Paper and would drag the platform onto the Gradle plugin's class path. |
| Move `PackFiles` into the tooling core and depend on it from the runtime | A runtime module would depend on a build-tool module that is not in the BOM. |
| Read pack formats from a server jar at build time | Hundreds of MB per anchor for five numbers; the table is checked against the pinned anchors instead. |
| Adventure `Key` constants | Not `const`, and they tie generated code to one Adventure major. |
| Ship only the existing class-level scan | Most breakage is a member added to an existing class (`Bukkit.forcesDefaultGameMode`, 1.21.11). |
| Ship every anchor's full member list | Megabytes per release; the differences are what matter. |
| Scan the shaded jar | Sculk's own modules reference newer API behind capability probes and would always fail SD007. |
| Rewrite every 5.x symbol with a best guess | The 6 API changed shape on purpose (ADR-0017); a wrong rewrite compiles less helpfully than a note. |

## Consequences

A plugin's pack is checked, built and bundled by `./gradlew build`, and its code names assets through constants.
The functional tests prove a byte-identical rebuild, typed assets compiling in explicit API mode, a jar carrying
the pack, a broken pack failing with every problem, SD007 failing a plugin that calls 1.21.11 API with
`apiVersion` 1.21.4 (and passing once raised), and Migrate on a 5.x tree, on Gradle 9.7.0 and 9.9.1 with the
configuration cache. Not proved: that a vanilla client accepts the generated `pack.mcmeta` for every format
(ADR-0043's caveat stands), deflate output across zlib builds (one machine is byte-stable; two may differ),
member moves between supertypes across anchors (the hierarchy is the compile-time jar's), and Adventure or
Brigadier differences between anchors, which the index does not cover. Each Minecraft drop needs a row in the
pack-format table and a fresh `scanPaperApi`; both are enforced by tests.
