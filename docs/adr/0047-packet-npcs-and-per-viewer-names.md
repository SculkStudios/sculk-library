# ADR-0047: Packet NPCs and per-viewer NPC names

**Status**: Proposed · **Date**: 2026-12-07 · **Amends**: ADR-0033, ADR-0039

## Context

ADR-0033 puts NPCs on Paper's mannequin, which does not exist before Minecraft 1.21.9, so `sculk-npcs`
returns `UnsupportedCapability` on 1.21.4. It also gives every NPC one name for everybody, while
plugins want "Hi Steve" for Steve and "Hi Alex" for Alex. Both need packets, which ADR-0039 made
available through PacketEvents or ProtocolLib, and `sculk-npcs` must stay free of them.

A player-shaped entity that exists only on a client needs, in order: a player-list entry carrying the
profile (name and `textures` property), the entity spawn, its metadata and its equipment; and the entry
removed after the entity. The protocol facts were read from the mojmap jars of each anchor with
`javap`, and checked against PacketEvents 2.14.0 and ProtocolLib 5.4.0 and its 26.x development build:

- `ClientboundPlayerInfoUpdatePacket` with `ADD_PLAYER` and `UPDATE_LISTED` adds an entry the tab list
  does not show when `listed` is false, on every anchor; `ClientboundPlayerInfoRemovePacket` removes it.
- From 1.21.9 the player's own data moved into `Avatar`: main hand is index 15 as a `HumanoidArm`,
  skin parts index 16. On 1.21.4 skin parts are index 17 and the main hand index 18, a byte. Pose is
  index 6 everywhere. A client shows no outer skin layer unless skin parts are sent.
- A profile name is at most 16 characters and is the key a team's entries use. The client draws a
  nametag of team prefix, profile name and team suffix.
- A client reads a skin only when an entry is added, so changing it means removing and re-adding the
  entry and the entity.
- From 26.1 a left click on an entity is its own serverbound packet; before, an action of the
  interact packet.

## Decision

- **A seam in `sculk-npcs`, an opt-in packet module.** `Npcs` takes an optional `NpcDrawings`.
  `sculk-npcs-packets` implements it as `PacketNpcs` over the packets API; `PacketNpcs.find(runtime)`
  returns `UnsupportedCapability` naming what to install when no backend is present. Without
  drawings `sculk-npcs` behaves exactly as ADR-0033 says.
- **Packet NPCs where mannequins are missing, mannequins elsewhere by default.** `Npcs` draws with
  packets when the server has no mannequins, or everywhere when the drawings say `replacesMannequins`.
  A drawn `Npc` has no entity (`Npc.entity` is null) and carries its location; the same `NpcSpec`
  works: skin, name, description (a text display above), pose, main hand, equipment, collision,
  click handlers, cooldown, look-at and scope-owned removal.
- **Per-viewer names on every version.** `NpcSpec.nameFor` renders a name per viewer on that
  viewer's thread. On a packet NPC the name is the prefix of a team of its own, and the profile name
  is eight random colour codes: invisible, unique per NPC and impossible for a real player. On a
  mannequin, which stays the default from 1.21.9, a guard at `HIGHEST` priority rewrites the custom
  name in the metadata the server sends to each viewer, after checking the viewer's world because
  entity ids count per world from 26.2. We rewrite rather than switch to a packet NPC because the
  mannequin keeps everything the server does for real entities (collision, tracking, chunk ticketing,
  other plugins seeing it) and the rewrite touches one field of one packet. Asking for `nameFor`
  without drawings fails with `UnsupportedCapability` before anything is spawned.
- **Each viewer decides their own view, on their own thread.** A repeating task per player, on that
  player's entity context, compares their position with each drawn NPC every tick: within the range
  (48 blocks by default) the entry, team, entity, equipment and description are sent; beyond the
  range plus 4 blocks they are taken away; a respawn draws everything again. Head turning is computed
  per viewer from their own eye position. Per-viewer state lives in concurrent maps and per-NPC locks
  in the engine, outside every region, so Folia and Canvas never reach into another region.
- **Clicks through the packets API.** A drawn NPC is a virtual entity, so its clicks arrive through
  the backend's interact handling and run on the clicking player's thread (ADR-0039), then follow the
  spec's handlers and cooldown. The PacketEvents backend now decodes the 26.x attack packet as well.
- **A small packets API addition, sent only, in both backends.** `PlayerInfoAdd` (with
  `ProfileTextures`), `PlayerInfoRemove`, `EntityEquipment` (items as `PacketItem`, an opaque
  platform item), `RotateHead`, `RotateEntity`; entity fields `POSE`, `SKIN_PARTS` and `MAIN_HAND`
  (allowed only on `minecraft:player` and `minecraft:mannequin`); and team name-tag visibility and
  collision on `ScoreboardTeam`. All `@SculkExperimental`.

## Alternatives considered

- **A fake `ServerPlayer`.** Internals, breaks every version, and on Folia a player is owned by a
  region in ways a fake one cannot honour.
- **Packet NPCs on every version.** Loses what a real entity gets for free from 1.21.9; kept as an
  option (`replacesMannequins`), not the default.
- **Per-viewer names by hiding the name and spawning a text display per viewer.** Two entities per
  NPC per viewer, and the display drifts from the head on poses; the rewrite is one field.
- **Tracking through the server's own entity tracker.** There is no entity to track; a per-viewer
  task is cheap (a distance check per drawn NPC per tick) and needs no cross-region reads.

## Consequences

- 1.21.4 gets NPCs when PacketEvents or ProtocolLib is installed; without one it still fails as before.
- Skins on packet NPCs render on a vanilla client only when the textures are Mojang-signed, as they
  are when resolved from a UUID; the suites check that the property arrives, not how it is drawn.
- ProtocolLib on 26.x still decodes no attacks (ADR-0039), so left clicks on packet NPCs there need
  PacketEvents.
- Verified with two real clients: PacketEvents on Paper 1.21.4 and 26.3, Folia 26.3 and Canvas 26.3,
  and ProtocolLib 5.4.0 on Paper 1.21.4 (`verifyNpcsPackets`, `verifyNpcsProtocolLib`).
