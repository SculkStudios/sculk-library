# ADR-0046: Scene interactions and animation, per-viewer text for everyone, and positional waypoints

**Status**: Accepted · **Date**: 2026-12-07 · **Amends**: ADR-0032, ADR-0035, ADR-0039

## Context

ADR-0032 left three things for later: interaction entities in scenes, animation driven by
`sculk-effects`, and per-viewer text shown to everyone, which it refused because Paper sends one
entity's metadata to every tracker at once. ADR-0035 shows waypoints only on entities, through Paper's
attributes. A waypoint at a place has no entity, so it can only be sent as a packet. Both of these need
`sculk-packets-api` (ADR-0039), which has now landed.

## Decision

- **Interaction nodes.** `InteractionNode(id, width, height, responsive, offset)` spawns a
  non-persistent `org.bukkit.entity.Interaction` at the anchor plus `offset`. It cannot rotate or scale,
  so a scene transform moves it by its translation alone. `Scene.onClick(node, handler)` delivers a
  `SceneClick` (ATTACK or INTERACT, player, hand) **on the clicking player's thread**, the thread the
  event fires on. A hit comes from `PrePlayerAttackEntityEvent`, which Paper fires already cancelled for
  an interaction, so that listener does not ignore cancelled events. A use comes from
  `PlayerInteractAtEntityEvent` and `PlayerInteractEntityEvent`. Each has its own handler list and one
  right click fires both, so they are merged when the same player, entity and hand repeat within 50 ms.
  Both events exist in the 1.21.4 and 26.3 `paper-api` jars (checked with javap).
- **Animation by tracks.** `Scene.animate(node, Track<Transform>, stepTicks = 2)` returns a
  `SceneAnimation` handle. It is driven by one coroutine on `ExecutionContext.Async`, which hands each
  write to the scene's driver; the driver then writes on the entity's thread.
  - When the track blends with `Transform.INTERPOLATOR` (lerp of translation and scale, slerp of both
    rotations) and a segment's easing is linear, the scene writes **one transform per segment**. The
    client interpolates over the segment's ticks, as it would itself.
  - Every other segment is sampled every `stepTicks`.
  - Each write sets the interpolation duration, then a delay of 0, which makes the client start a new
    interpolation, then the transformation. Every segment ends exactly on its keyframe's value.
  - A repeating track that ends where it did not start snaps back with a 0-tick write.
  - While an animation runs it owns the node's transform and timing, so a spec update changes the
    node's other parts only. A new animation of a node replaces the old one. Closing the handle slides
    the node back to its spec transform.
- **Per-viewer text for everyone, through a seam.** `sculk-scenes` gains `ViewerTexts`, an
  experimental interface: `attach(world, entityId, render)` returns a `ViewerText` with `viewers` and
  `send(viewer, text)`. `Scenes(plugin, scope, placeholders, text, texts)` takes one optionally. When it
  is given, `SceneRules.check` accepts per-viewer text for `Visibility.Everyone`. That node then needs
  **one shared display**, which holds the constant text `Component.space()`. A placeholder change
  re-renders only the viewers it can alter (`SceneRules.affected`).
- **`sculk-scenes-packets` implements the seam** with `PacketSceneTexts`, over whichever packet
  backend is installed.
  - A LOWEST-priority guard on `ENTITY_METADATA` writes each viewer's text into every metadata packet
    the server sends for an attached entity. Placing it in every packet costs one component, and it
    means the server's own resend on tracking can never show the shared text.
  - The module learns who has the entity from those packets. A viewer leaves that set on an observed
    `DESTROY_ENTITIES` and on quit.
  - Updates are sent silently (`packets.send(..., silently = true)`), only when the text changed, and
    only to viewers whose client has the entity.
  - Entity ids can be per world from 26.2. When two attached entities share an id, the viewer's current
    world decides which one applies.
  - All of its state is in concurrent maps read on netty threads. Nothing touches the world, so it is
    safe on Folia and Canvas outside any region.
  - Renders on a netty thread rely on the placeholder contract that resolvers are thread-safe.
  - `PacketSceneTexts.find` returns `UnsupportedCapability` without a backend.
- **Positional waypoints in `sculk-effects-packets`.** `PositionalWaypoints.show(location,
  WaypointSpec, viewers)` returns a `PositionalWaypoint`, which supports `show`, `hide`, `move` and
  `close`.
  - Each viewer has a coroutine that reads their position **on their own entity thread** every 10
    ticks. It sends TRACK on entering `WaypointSpec.range` in the same world, UNTRACK on leaving, and
    TRACK again after a world change, because the client drops waypoints with its level.
  - The style comes from `WaypointStyle.key`, the colour from `Color.asRGB()`. The waypoint points at
    the location's block.
  - The module lives beside `sculk-effects`, not in `sculk-scenes-packets`. `WaypointSpec` belongs to
    effects, and a plugin that wants a locator-bar marker should not need scenes.
  - When the backend cannot send waypoints, `show` and `find` return `UnsupportedCapability`.
- **Packets API additions, all `@SculkExperimental` and implemented in both backends:**
  - **`TrackedWaypoint`**: a clientbound, sent-only packet with action, UUID, style, optional RGB and
    optional block position.
  - **`PacketType.TRACKED_WAYPOINT`**: not rewritable and not in `PacketType.ALL`.
  - **`Packets.canSend(type)`**: `send` fails with `UnsupportedCapability` for any type it refuses.
  - **SPI default `PacketBackend.sends(type)`**: true except for waypoints.
  - **`spi.WaypointWire`**: the protocol encoding of the packet.
  - **The PacketEvents backend** builds `WrapperPlayServerWaypoint` from 1.21.6.
  - **The ProtocolLib backend** writes `WaypointWire` bytes into a server buffer and has the server's
    codec read them (`PacketContainer.deserializeFromBuffer`). It can do this only when
    `PacketType.Play.Server.TRACKED_WAYPOINT` exists: the 26.x development build has it, 5.4.0 does not.
  - **The wire layout:** varint operation; an either (true, then the UUID as two longs); the style
    identifier; an optional colour as **three bytes** of red, green and blue (`ByteBufCodecs.RGB_COLOR`);
    a varint type; for a block, three varints.
  - **`FakePackets`** sends every clientbound type.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| One display per online player for per-viewer text to everyone | One entity per player per node: thousands of entities on a busy server, each with its own tracking. |
| Per-viewer text by virtual (packet-only) displays | Loses Paper's tracking, chunk handling and the scene's own lifecycle; the guard keeps the real entity and changes only its text. |
| Rewrite the text only in the server's first metadata packet | The server resends all fields on some updates; a viewer would briefly see the shared text. |
| Animate by writing the transform every tick | Twenty packets a second per node per viewer; the client already interpolates linear segments. |
| `PlayerInteractEntityEvent` alone for clicks | Clicks that aim at a point on the entity fire only `PlayerInteractAtEntityEvent`. |
| Positional waypoints in `sculk-scenes-packets` | Waypoints are an effects concept; the scene module would pull in display entities for a marker. |
| Build the ProtocolLib waypoint through its structure modifiers | The development build exposes no typed accessors for the waypoint record; the server's own codec reads the bytes exactly as it reads a client's. |

## Consequences

Scenes gain click boxes and smooth animation at about one packet per segment. With
`sculk-scenes-packets` and a packet backend, per-viewer text reaches everyone on one entity. Without
them, `Visibility.only` remains the server-free way. Waypoints at a place work from 1.21.6 over
PacketEvents and over ProtocolLib's development build. On 1.21.4, and over ProtocolLib 5.4.0, they
answer `UnsupportedCapability`.

The guard adds one component to every metadata packet of an attached display: a cost per transform
update, not per tick. `WaypointWire` repeats Minecraft's layout and must follow it if Mojang changes the
packet. The ProtocolLib path depends on a rolling development build (ADR-0039).

Tested with two real clients:

- **Scenes suite:** Paper 1.21.4, Paper 26.3, Folia 26.3 and Canvas 26.3. It checks the animation as
  one write per linear segment, and hits and uses each delivered once on the player's thread.
- **Packets suite:** PacketEvents on Paper 1.21.4, Paper 26.3, Folia 26.3 and Canvas 26.3, and
  ProtocolLib on 1.21.4 and 26.3. It checks one shared display with each client's own text and its
  update, and a waypoint at a block reaching only its viewer and leaving on close, skipped on 1.21.4.

Revisit if Paper gains per-viewer entity metadata, or if ProtocolLib releases waypoint support.
