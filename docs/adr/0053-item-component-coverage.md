# ADR-0053: Item component coverage, the raw hatch and specs read from stacks

**Status**: Proposed · **Date**: 2026-12-08 · **Supersedes**: —

## Context

`ItemSpec` wrote fourteen data components plus the 1.21.11 combat set. Plugins hand-roll the rest
(`docs/research/o3-items-components-registries.md` §1, `o2-paper-api-gaps.md` item 4): food and
consumables, equipment, tools, attribute modifiers, heads, potions, books and containers. Three
things make this more than adding fields. A few members differ across the 1.21.4 → 26.3 range
(`o3` §3: `ItemUseAnimation.SPEAR` means the trident on 1.21.4 and the spear from 1.21.11,
`DamageResistant` switches from `TagKey` to `RegistryKeySet` in 26.1, `MAP_COLOR` is gone in 26.3,
`Equippable` and `Tool` gain fields). Several values can produce an item a client refuses (book page
counts, huge nested contents, NaN). And plugins need to edit items that other plugins made, such as
Nexo or ItemsAdder items whose identity lives in `custom_data` outside Bukkit's persistent data,
which Paper does not expose as a component at all.

## Decision

- **Every component is a typed, immutable value on `ItemSpec`**, keyed by `Key` where it names a
  registry entry so a spec stays server-free data; `check()` confirms each entry is registered.
  Everything is `@SculkExperimental`.
- **Members that differ are probed by name and either mapped or refused, never dropped.** The
  trident animation and the damage-resistance factory are mapped to whatever the server has; the
  spear animation, the newer `Equippable`/`Tool` fields set away from their defaults and `mapColor`
  on 26.3 are `UnsupportedCapability` from `check()`, as the combat set already is. A field left at
  its default needs nothing newer, so older servers accept it. The handful of differing members
  are reached by reflection in `NewerApi` rather than an adapter class: ADR-0028 allows handles
  where there are a few calls.
- **Limits are enforced where a value is built.** Minecraft's own (stack size, lore lines, string
  length, enchantment and amplifier levels, book pages and titles, container size) plus Sculk's
  where Minecraft has none but a client still disconnects: 262144 JSON characters per signed book,
  64 stacks per bundle, 3 crossbow projectiles, 1024 items inside one item at any depth. Signed
  books are written resolved, so the server never runs a page's selector or NBT components.
- **A raw hatch takes Paper's own types**: `component(DataComponentType.Valued<T>, T)`,
  `component(NonValued)` and `remove(type)`, written after every modelled component. Sculk checks
  nothing about raw values and says so.
- **`ItemSpec.from(stack)` keeps the stack itself as the spec's base**, and `create()` starts from
  a copy of it instead of a fresh stack; the spec's properties start unset and change the item on
  top. Reading back into typed properties is a separate view, `ItemComponents.of(stack)`.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Decode a stack into the spec's typed properties, carrying the rest as raw components | Loses what Paper does not expose (`custom_data` outside persistent data, some block and entity data), which is exactly what identifies other plugins' items; names and lore would have to become MiniMessage templates, which are trusted, from untrusted stack text. |
| Silently skip a newer field on an older server | Hands players a different item than the spec describes; the combat set already refuses for this reason. |
| An adapter class for the newer members | Five reflective calls with fallbacks are smaller than a second adapter interface and its loader. |
| Pages as MiniMessage templates like `name` and `lore` | Books are often built from player text; components avoid ever parsing it, and the JSON limit is checkable at build time. |

## Consequences

Plugins write one spec for every supported server, and a spec from configuration fails `check()`
rather than producing a broken item. A spec read from a stack compares by the stack it came from,
so two specs from equal stacks are equal. Sculk's own size limits may refuse an item vanilla would
accept; they are constants a later release can raise. The raw hatch makes it possible to write
anything Paper allows, including values that break clients, which is the price of an escape hatch.
`integration-tests/items` proves each component, mapping and refusal on Paper 1.21.4, 1.21.11 and 26.3.
