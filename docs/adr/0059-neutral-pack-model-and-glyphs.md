# ADR-0059: A neutral pack model shared by the server and the build, and glyph tags in text

**Status**: Proposed · **Date**: 2026-12-08 · **Supersedes**: —

## Context

W7 of the feature gap plan asks for typed pack pieces (item model definitions, models, atlases, fonts, equipment,
sounds, language files), merging between plugins, version rules for 1.21.4 to 26.4, a pack format table, and
`<glyph>`/`<shift>` tags, usable both by a plugin building a pack at run time and by the Gradle plugin. The research
(`o6` §2a) put the model in `sculk-resourcepack`. That module compiles against Paper and is built at the newest
Kotlin language level; ADR-0051 already refused it as a Gradle plugin dependency for the first reason, and
ADR-0049's language-level limit rules it out for the second. A second model in `sculk-tooling-core` would be the
"second pack model" the research warns against.

## Decision

- **A new neutral module, `sculk-resourcepack-model`**, depending only on `sculk-core` and compiled at language and
  API level 2.2 like `sculk-tooling-core`. It is a library (in the BOM), so plugins use it at run time;
  `sculk-resourcepack` exposes it with `api`, and `sculk-tooling-core` with `api`, so the Gradle and Maven plugins
  reach the same classes. Its whole surface is experimental. `ModuleRules` lists it as neutral and build-tool free.
- **JSON only through a serializer.** The module has its own small JSON tree, writer and strict reader (no new
  dependency, and nothing that needs a newer Kotlin standard library than Gradle ships). Every file is a tree
  written by `toJson`; ids are `ResourceId`, which refuses `..`, empty segments, leading `/` and anything outside
  `[a-z0-9_.-]` / `[a-z0-9_./-]`, so a path built from an id cannot leave its directory. Raw files go through
  `PackLimits.isSafePath`. `PackBuilder.build` caps file count, file size and total size.
- **Merging is Minecraft's own.** `PackMerger` concatenates font providers, unites atlas sources, `sounds.json`
  events and language keys, and treats every other differing file as a conflict; each conflict keeps the earlier
  (higher-priority) contribution and is reported, and `requireNoConflicts` turns any into a failure for a server
  that refuses to guess. `pack.mcmeta` is the server's to write.
- **Rules from data.** `PackFormatTable` is generated from `src/data/pack-formats.tsv` at build time (no class-loader
  resource lookup inside Gradle). Anchored rows come from the pinned server jars and a test fails when
  `gradle/servers.json` pins one the table lacks; other rows come from minecraft.wiki. 26.4 is format 104.0 and not
  anchored until Paper 26.4 is stable. `PackRules` (PR001 to PR014) keys each rule on a row, judges a file inside an
  overlay by the overlay's formats, and returns findings with the Doctor's `Severity`; `sculk-tooling-core`'s
  validator appends them, so a pack fails the Gradle build for an error rule. `PackFormatNumber` in the tooling core
  becomes a type alias of the model's.
- **Glyphs.** `sculk-text` gets `Glyphs`: `<glyph:name>` inserts a glyph's character in its font and `<shift:N>`
  the powers of two of the shared shift font (`sculk:shift`, U+F801 + i back and U+F821 + i forward, i from 0 to
  10, so ±2047). Both are never bold, so `Glyphs.widths()` measures them exactly. Neither throws: unknown names,
  malformed or out-of-range shifts and a missing shift font render a visible fallback (`?`). They are installed by
  `Text.withGlyphs` as template tags, so placeholder values stay unparsed and can never draw one. `sculk-text` does
  not depend on the model; the shift-font layout is duplicated as constants, and a `sculk-resourcepack` test proves
  the font the builder writes measures what `Glyphs` claims, and that the builder's glyph advances equal
  `FontScanner`'s.
- **Gradle.** `sculk { resourcePack { glyph(name, texture, ascent[, height]); shiftFont = true } }` adds the glyph
  font (characters from U+E000 in name order) and the shift font to the source through `PackBuilder`; a declared
  file the source also holds differently fails the build. The jar gets `<pack>.glyphs.json`, which
  `BundledPack.glyphs()` turns into `Glyphs`, and `Assets.GlyphTags` holds each `<glyph:name>` as a constant.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| The model in `sculk-resourcepack` | Compiles against Paper and at the newest Kotlin; Gradle cannot load it (ADR-0049, ADR-0051). |
| The model in `sculk-tooling-core`, used by the runtime | A runtime module would depend on build tooling outside the BOM (ADR-0051). |
| kotlinx-serialization or Gson for JSON | A new dependency on the Gradle class path, compiled against a newer standard library than Gradle's. |
| `sculk-text` depending on the model for the shift layout | Ties every text user to the pack model for eleven constants; a test keeps the two in step instead. |
| Last-writer-wins merging | Silently breaks the plugin that loses; conflicts are reported and the earlier contribution wins. |
| A typed Gradle DSL for every asset kind | A large stable surface for JSON authors already write; glyphs need the build (characters, advances), the rest do not. |

## Consequences

Plugins describe packs in code, merge several plugins' packs into one, and check them against the clients they
claim; the build does the same for the source directory and generates glyph tags. Not proved: that a rendering
client accepts every generated file (the test client checks download and SHA-1 only), rules for versions between
anchors (they come from the wiki), shader rules beyond "keep shaders in an overlay", and the 26.4 rows until Paper
26.4 is stable. Each Minecraft drop needs a row in `pack-formats.tsv` and a review of `PackRules`.
