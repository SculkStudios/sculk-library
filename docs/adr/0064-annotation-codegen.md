# ADR-0064: Annotation frontends for commands and listeners, compiled by KSP

**Status**: Accepted · **Date**: 2026-12-14

## Context

ADR-0010 made the Kotlin DSL the complete API and annotations optional sugar that KSP compiles into exactly
the specs the DSL builds, with no runtime scanning and errors at build time. 6.0 shipped the DSL only and left
`sculk-codegen-annotations` and `sculk-codegen-ksp` for later (REBUILD.md, 2026-12-08). Authors moving from
annotation-based command libraries (ACF, Lamp, Cloud's annotations) still ask for the style.

KSP 2.3.15 is versioned apart from Kotlin and runs on Kotlin 2.5.0: its Gradle plugin and its in-process API
(`KotlinSymbolProcessing`, `symbol-processing-aa-embeddable`) both read Sculk's 2.5 metadata. Maven has no
maintained KSP plugin.

## Decision

Two modules, both `@SculkExperimental` in 6.1:

- `sculk-codegen-annotations`, neutral and in the BOM: `@Command`, `@Executes`, `@Subcommand`, `@Permission`,
  `@Cooldown`, `@Arg`, `@Range`, `@Word`, `@Quotable`, `@Greedy`, `@Flag`, `@Listen` with `ListenPriority`, and
  `@Observe`. Every annotation has `SOURCE` retention, so nothing of the module is needed at run time and the
  Gradle plugin adds it as `compileOnly`.
- `sculk-codegen-ksp`, published but not in the BOM, a build-time tool like `sculk-tooling-core`: a
  `SymbolProcessorProvider` that writes, per class, `sculkCommand(handler)` or `sculkListeners(events, handler)`,
  and once per compilation `generatedCommands(...)` and `generatedListeners(events, ...)` in the package the
  annotated classes share or the one `sculk.codegen.package` names.

The generated code is the public DSL: `command(...) { literal(...); word(...); player { } }` and
`events.listen(E::class, priority, includeCancelled) { }`, with fully qualified names, readable and checked in
tests against hand-written DSL twins for the same tree, help, suggestions and dispatch. A parameter's type picks
the argument (neutral types, enums, and the Paper and Velocity types the platform command modules read); the
first parameter may be the context, which picks the sender kind. Functions that share a path merge into one
chain, as two bodies in one DSL block do.

Everything the DSL would refuse at startup, or that would build a different command from the one declared,
is a KSP error on the symbol: visibility, unsupported types, argument order, names, permission nodes,
cooldowns, label and alias clashes, merged chains that disagree, and a suspending `@Listen` (ADR-0019).
`sculk.codegen.requirePermission=true` makes a missing `@Permission` an error.

The Gradle plugin's `sculk { codegen() }` adds the annotations to `compileOnly` and the processor to `ksp` at
the Sculk version, and fails the build with the plugin id to add when KSP is not applied. The author applies
KSP at the version the docs name; Sculk does not apply it, so the author's Kotlin and KSP stay theirs to align.
The Doctor's SD003 ignores both modules, which are never loaded on a server, and `SculkModules` refuses them
as `modules(...)` entries with a pointer to `codegen()`.

Configs and menus get no annotations: their DSLs are data already (`@Serializable` settings, menu builders),
and an annotation frontend would add a second spelling without removing any code.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Runtime reflection | Rejected by ADR-0010: startup cost, `kotlin-reflect`, late errors. |
| A processor that builds `CommandNode` trees directly | A second engine to keep equal to the DSL; generating DSL calls makes equality structural. |
| Applying KSP from `codegen()` | Ties the author's Kotlin version to Sculk's choice of KSP; an explicit plugin keeps the pairing visible. |
| Maven support through the community KSP plugin | Not proved end to end; ADR-0010 keeps it documented as unavailable. |

## Consequences

The processor's tests compile real sources through KSP2 in process: exact generated output, and one test per
build-time error. `integration-tests/codegen` builds annotated commands and listeners through the Gradle KSP
plugin and compares them with DSL twins on the fakes. The Gradle plugin's functional test builds a Paper plugin
with `codegen()` on every supported Gradle version. The docs-snippets build applies the processor, so the guide's
example compiles against what it generates. A KSP release that breaks the pairing with Sculk's Kotlin fails these
builds before a release does.
