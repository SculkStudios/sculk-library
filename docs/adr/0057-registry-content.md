# ADR-0057: Registry content as checked specs at bootstrap, loot on copies, advancements as a generated datapack

**Status**: Accepted · **Date**: 2026-12-08 · **Supersedes**: —

## Context

Workstream W5 of the feature gap plan (`docs/research/p-feature-gap-plan.md`, sources `o3` 5–6 and 8,
`o2` 5–7 and 9) asks for custom enchantments, damage types, songs, horns, trims, tags, loot changes,
advancements and data-driven brewing. Paper offers each through a different mechanism with different
version floors (`tooling/compatibility` data): writable registries arrive per registry between 1.21
and 26.3, take entries only during bootstrap, and change their event at 1.21.11 (freeze to compose,
ADR-0028). Loot tables have no writable registry on any anchor. Advancements can be added through a
datapack or through the deprecated `UnsafeValues.loadAdvancement`. `BrewingRecipe` exists only on
26.3, where `PotionBrewer` is deprecated. The traps are the same everywhere: a missing tag or an
invalid datapack file stops the server at load, a renamed vanilla item matches an ingredient that
only compares names, and changing Paper's loot list in place shares stacks between containers.

## Decision

- **Typed specs, registered at bootstrap, refused where absent.** Each kind of content is a value
  class in `sculk-registry` (`EnchantmentSpec`, `DamageTypeSpec`, `JukeboxSongSpec`, `InstrumentSpec`,
  `TrimMaterialSpec`, `TrimPatternSpec`, `BannerPatternSpec`, `PaintingVariantSpec`) that checks
  Minecraft's limits in its constructor, and a `BootstrapContext.register*` function that returns a
  `SculkResult`: `UnsupportedCapability` when the server's registry takes no entries, `InvalidInput`
  for the `minecraft` namespace. Registries that only some anchors have go through the 26.3-compiled
  `ModernContentAdapter` (ADR-0028), loaded by name after a probe of `RegistryEvents`. Only a
  `paper-plugin.yml` plugin has a bootstrap; this is documented, and runtime lookups of a missing
  custom key say so in their hint. Paper exposes no enchantment effects, so effects stay plugin code.
  Mob variants (cat, wolf, frog, pig, cow, chicken, zombie nautilus) and sound variants have specs
  too, registered through `registerMobVariant` and `registerMobSoundVariant` and returning the plain
  key `sculk-entity`'s `setVariant` and `setSoundVariant` take, because most of their registry types
  are missing from the 1.21.4 floor. Sound variants are writable from Paper 26.4 only, through
  `RegistryEvents.compose(RegistryKey)`, and are reached reflectively until 26.4 is the compile anchor
  (amended 2026-12-08, R7).
- **Tags through `LifecycleEvents.TAGS` pre-flatten.** `registerTags` adds optional entries and
  included tags, creating a tag no datapack defines, so a missing key is skipped instead of breaking
  a vanilla tag. Content specs reference tags through the compose event's `getOrCreateTag`, which the
  registry adapters now pass to their callback.
- **Loot in its own module, on copies.** `sculk-loot` applies `LootRule`s on `LootGenerateEvent`,
  copying the event's list and creating every added stack from its spec, with the roll's luck, looter
  and killer offered to the rule and plugin-made rolls left alone by default. New loot tables are
  datapacks (`discoverDatapack`); there is no loot builder because Paper has nothing to register it
  with.
- **Advancements as a generated datapack.** `sculk-advancements` writes the specs to a datapack in the
  plugin's data folder during bootstrap and has Paper discover it. Each has a single
  `minecraft:impossible` criterion, so only `Advancements.grant` completes it. The JSON follows the
  server: a background texture path on 1.21.4, an asset id from 1.21.5 (probed by class). Visible roots
  without a background, duplicate keys and missing parents are refused before the file is written,
  because Minecraft rejects the whole pack, and the world with it. `loadAdvancement` is not used: it is
  unsupported and lost on reload.
- **Brewing follows the server.** `Recipes` builds a `BrewingRecipe` through a constructor handle on
  26.3 and a `PotionMix` before. An exact ingredient whose spec a player could reproduce (only a custom
  name, enchantments, damage or dye on a vanilla item) is refused at registration.
- Every consumer-facing interface has a fake in its module's `testing` package (`FakeLoot`,
  `FakeAdvancements`); registry content is bootstrap-only and has no runtime interface to fake.

## Consequences

- One spec registers on every anchor that has the registry and is refused, not crashed, on one that
  does not; plugins branch on the result.
- `plugin.yml` plugins cannot add registry content or advancements. They can still use loot rules,
  grant advancements a datapack defines, and read tags.
- Two new published modules, both experimental and depending only on `sculk-items`, so the BOM,
  catalog and `sculk-paper-all` include them.
- The proof is `integration-tests/registry` (now a paper-plugin with a bootstrap and a real client)
  and `integration-tests/recipes` (a real brewing stand), run on Paper 1.21.4, 1.21.11 and 26.3 and on
  Folia 26.3.

## Number

0055 and 0056 are held by workstreams running at the same time; this ADR takes 0057.
