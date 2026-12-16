# ADR-0039: Packets over PacketEvents and ProtocolLib

**Status**: Accepted · **Date**: 2026-12-07 · **Supersedes**: —

## Context

`MODULES.md` plans `sculk-packets-api` with a PacketEvents backend and a best-effort ProtocolLib
backend, both `compileOnly` and never bundled (`LICENSING.md`). Scenes, NPCs, effects and the planned
`sculk-presentation-packets` need per-viewer blocks and entities, and plugins need to watch and
change what crosses the wire. What was established for this decision (2026-12-07):

- **PacketEvents 2.14.0** (GPL-3.0) is published to CodeMC, not Maven Central, and supports 1.21.4
  to 26.3. Its wrappers model every packet used here; `javap` over `packetevents-api` and
  `packetevents-spigot` confirmed each constructor and accessor.
- **ProtocolLib 5.4.0** is on Maven Central and supports 1.21.4. Its 26.x support exists only as the
  rolling `dev-build` GitHub release asset (5.5.0-SNAPSHOT-974db12, uploaded 2026-11-26). The release
  notes say later development builds move back to Jenkins. Its licence is GPL-2.0, and the source
  headers read "or (at your option) any later version", so it is GPL-2.0-or-later.
- ProtocolLib reads fields by type and position. On 26.3 its development build cannot wrap the
  interact packet's action (26.1 removed it from `ServerboundInteractPacket`), and 5.4.0 has no
  wrapper for the teleport packet's `PositionMoveRotation`.
- Paper has native per-viewer block changes (`Player.sendBlockChange`), the entity id counter
  (`UnsafeValues.nextEntityId()`, per world as `nextEntityId(World)` from 26.2) and
  `PlayerChunkLoadEvent` after a chunk is queued for a player, on every anchor.
- The client forgets a chunk's blocks and entities when the chunk leaves its view, and gets the real
  ones again when it returns.

## Decision

- **A neutral API, a backend SPI.** `sculk-packets-api` imports no platform types: viewers are UUIDs,
  worlds `WorldKey`s, blocks `PacketBlock` state strings, text Adventure components. Packets are a
  sealed, typed model of the few kinds Sculk needs: block and multi-block changes, entity spawn,
  metadata, teleport and destroy, chat commands and entity interactions. It does not model chunk or
  light data. Bundles are left as the server built them; a handler sees their packets one by one.
- **Backends loaded by name** (ADR-0028). `Packets(runtime)` tries `PacketBackends.DEFAULT`
  (PacketEvents, then ProtocolLib). Each provider links only Paper, checks that its plugin is enabled,
  and loads its backend class by name. With neither installed the answer is `UnsupportedCapability`,
  listing why each candidate failed.
- **Observe and guard.** Guards run in priority order and may cancel. They may replace the packet
  only for rewritable kinds (block changes, entity metadata with merge semantics, unsigned commands);
  a signed command cannot be changed without breaking its signature. Observers run after every guard
  and see the outcome without changing it. A failing guard passes or drops the packet as it chose,
  never half-changed, and is detached after `maxFailures` failures in a row. Handlers run on the
  backend's network or main thread and must not touch the world; the guide says so.
- **Client blocks and virtual entities owned by scopes.** Client blocks guard the server's own updates
  at their positions, resend after a chunk is sent and restore the real block on clear or close.
  Virtual entities take ids from Paper's counter, so they never collide with real entities; they
  spawn, update, move and destroy per viewer, return after their chunk is sent again, and route a
  click to the viewer's own entity context, consuming the packet.
- **One line per connection.** Both are sent by the thread that owns the viewer, the only one that
  moves them to another world. Work from another thread waits in a line that belongs to one connection
  and exists only while something waits. What is about a world is checked against the viewer's world
  where it is sent, and client blocks are read there, so what waits is never outdated. Changes take
  their place in the line under their own lock and are sent after it is released.
- **Metadata by field, not by index.** `EntityField`s are mapped to wire indices by an internal
  layout checked on every anchor. Base fields (flags, name, silent, gravity) are stable; the display
  billboard (15) and text (23) are verified by the suite from 1.21.4 to 26.3.
- **PacketEvents primary, ProtocolLib best effort.** PacketEvents decodes every modelled kind.
  ProtocolLib decodes all but teleports; virtual entities there move by spawning again, and
  `Packets.types` says what the backend decodes. A kind ProtocolLib cannot read on a server is
  logged once and passes unseen.
- **A fake that refuses what it cannot model.** `FakePackets` in `sculk-testkit` runs the real engine
  over a recorded connection; asking it for a protocol version it was not given throws.

## Alternatives considered

| Option | Why not |
| --- | --- |
| Netty injection of our own | Tracks every protocol change in Sculk, which `REBUILD.md` rules out, and breaks beside the plugins that already inject. |
| Exposing PacketEvents or ProtocolLib types | Ties consumers to one GPL backend and its release cadence; the neutral model lets either serve. |
| One artifact with both backends | Their licences differ (GPL-3.0, GPL-2.0-or-later) and either may be absent; separate `compileOnly` artifacts keep each optional. |
| Raw index metadata | Indices move between versions; fields checked per anchor fail loudly instead of corrupting entities. |
| Chunk rewriting for client blocks | Heavy, version-specific and out of scope; a resend after the chunk is sent is enough for blocks a plugin places. |

## Consequences

Plugins send, watch and guard the modelled packets, show per-viewer blocks and entities, and test
with `FakePackets`, over whichever backend the operator installed. `integration-tests/packets`
proves with two real clients, over PacketEvents 2.14.0 on every Paper anchor, Folia and Canvas and
over ProtocolLib 5.4.0 on 1.21.4 and its 2026-11-26 development build on 26.3: sending, cancelling,
ordered guards, rewritten metadata and commands, contained failures, client blocks, virtual entities
with their data, text, clicks, chunk resends and destruction. The development build is pinned by
SHA-256 and fails its download when upstream replaces it; move the pin, or to a Jenkins build, when
that happens. ProtocolLib on 26.x does not decode attacks, which have their own packet there.
Revisit when ProtocolLib ships a 26.x release, when PacketEvents changes its metadata model, or when
`sculk-presentation-packets` needs more packet kinds.

## Amendment 2026-12-07: scoreboard packets and `sculk-presentation-packets`

- **Scoreboard packets are sent, never decoded.** Objectives, display slots, scores, score resets
  and teams join the model as clientbound packets that change only the client's copy of a
  scoreboard. No backend decodes them and `PacketType.ALL` does not list them, so a handler of their
  types is logged and never registered. Decoding them would only matter for guarding other plugins'
  teams, which TAB already does and which is not Sculk's to arbitrate. PacketEvents builds them with
  its wrappers; ProtocolLib with `WrappedTeamParameters`, `WrappedNumberFormat` and its display-slot
  and render-type modifiers, every field written.
- **A seam, not a fork of the render graph.** `sculk-presentation` gains `HudBoards`, which a `Huds`
  may take to draw its sidebar, nametag and below-name surfaces. The render graph, templates,
  placeholders and diffing stay the same; only the sink changes. `PacketBoards` in
  `sculk-presentation-packets` is the packet implementation, over a `Packets` or found with
  `PacketBoards.find`, which answers `UnsupportedCapability` telling the plugin to keep the native
  surfaces when no backend is installed.
- **Names that cannot meet.** Each `PacketBoards` takes a random six-digit hex id; its sidebar
  objective, below-name objective and teams carry it, and sidebar lines are score owners with a dot,
  which no player name has. The server's scoreboards are never written. A client disconnects when
  told to create an objective or team it already has, so one lock orders every change: a viewer
  receives shared creates only once it was replayed the current state on joining, and a sidebar
  that yields removes its objective before it is ever created again.
- **The same yielding as the native surfaces**, read from the main board, which Folia allows: a
  nametag waits while the player is in a main-board team, a below-name line while a main-board
  objective holds the slot, a sidebar while another plugin has given the player its own board.
  Another plugin's packet teams are invisible to the server; the last to reach a client wins.
- **Nametag and below-name text may differ per viewer.** The render graph renders the template
  once for the target; when that uses a relational placeholder, it renders again for each viewer
  with the pair's resolver, and each client is sent only its own changed text. A relational change
  redraws the target's HUD too. The native path stays the same for every viewer: a team is shared.
- **A server-free constructor**, `PacketBoards(packets, scope)`, is driven by `joined`, `left`
  and `open(viewer, entry)`, so a consumer tests over `FakePackets`.

`integration-tests/packets` shows a packet-drawn HUD to one client and checks with both that only
its player gets the sidebar, everyone gets the nametag and below-name line, a placeholder change
redraws them and closing removes them: over PacketEvents on Paper 1.21.4, 26.3 and Folia 26.3, and
over ProtocolLib on 1.21.4 and 26.3.
