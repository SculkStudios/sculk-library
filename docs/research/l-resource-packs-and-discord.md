# L — Resource packs and Discord

Research date: 2026-12-07. Sources are Paper and Velocity Javadoc for 26.3 and 3.4.0, the Paper 1.21.7
announcement, minecraft.wiki (Pack format), JDA releases and docs, and the Discord developer change log.
(U) marks what could not be verified.

## Resource packs

- **Adventure types.** Paper implements `ResourcePackRequest` and `ResourcePackInfo` (id, URI, SHA-1
  hash, prompt, required) through `Audience`. Velocity's `ResourcePackInfo` is a `ResourcePackRequestLike`,
  so the types are shared. Several packs per player are allowed since 1.20.3, and the single-pack
  getters return only the last pack.
- **Status events.** `PlayerResourcePackStatusEvent.Status` on 26.3 has eight values. `ACCEPTED` and
  `DOWNLOADED` are intermediate. `SUCCESSFULLY_LOADED`, `DECLINED`, `FAILED_DOWNLOAD`, `INVALID_URL`,
  `FAILED_RELOAD` and `DISCARDED` are terminal.
- **Configuration phase.** It arrived in Paper 1.21.7 with `AsyncPlayerConnectionConfigureEvent`.
  - The connection waits until the handler returns, so a pack can be sent and awaited before the
    loading screen ends.
  - `PlayerConfigurationConnection.getAudience()` sends packs.
  - Whether `PlayerResourcePackStatusEvent` fires during configuration is (U). A real-server check has
    to settle it, or the pack's UUID has to be correlated some other way.
  - 1.21.4 has no configuration hook: send on join and hold the player until the status is terminal.
- **Velocity.**
  - `Player.sendResourcePackOffer(ResourcePackInfo)` sends a pack, built with
    `ProxyServer.createResourcePackBuilder`.
  - `getAppliedResourcePacks()` and `getPendingResourcePacks()` read what a player has.
  - `ResourcePackInfo.getOrigin()` tells a plugin's pack from a backend's.
  - Backend packs can be rewritten in `ServerResourcePackSendEvent`.
  - Use distinct UUIDs for proxy and backend packs.
- **Pack formats.**

  | Version | Format |
  | --- | --- |
  | 1.21.4 | 46 |
  | 1.21.9 and 1.21.10 | 69.0 |
  | 1.21.11 | 75.0 |
  | 26.1 | 84.0 |
  | 26.2 | 88.0 |
  | 26.3 | 97.1 |
  | 26.4 | (U) |

  Since 1.21.9, `pack.mcmeta` declares `min_format` and `max_format` (major.minor) instead of
  `pack_format`. Overlays carry the same range. Formats moved between snapshots, so the numbers come
  from each server jar's `version.json`, not from a hand-written table.
- **Glyph metrics.**
  - Font providers are `bitmap` (`file`, `ascent`, `height`, `chars`), `space` (advance per code point;
    negative values give negative space), `ttf`, `unihex` and `reference`.
  - A bitmap glyph's advance comes from the last opaque column of its cell, scaled by
    `height / cellHeight`, plus 1 (U: from vanilla memory; a test against the client's rendering
    settles it).
  - A `ttf` advance needs a rasteriser.
  - ItemsAdder exposes `getWidth()` and pixel offsets. The negative-space convention is: space, content,
    inverse space.
- **Libraries.** `team.unnamed:creative-api` (MIT, 1.7.3 per a third-party index; maintenance is (U))
  models and serialises packs, and its sibling `creative-central` merges and hosts them. Polymer is
  Fabric only.

## Discord

- **JDA.**
  - JDA 6.7.0 (20 September) is the newest release. It is Apache-2.0 and reaches LGPL-2.1 through
    `trove4j` and `jna`.
  - Components V2 (`Container`, `Section`, `TextDisplay`, `MediaGallery`, `Separator`, `FileDisplay`)
    arrived in JDA in July 2025. A message opts in with `useComponentsV2()`.
  - 6.7.0 delivers interaction channels as snapshots, because of channel obfuscation.
  - Modals have checkbox and radio groups since 6.4.0, and the file size limit is 20 MiB since 6.6.0.
- **Discord API, 2026.**
  - Checkbox and radio groups in modals (February).
  - 15 context menu commands per type (March).
  - Forwarding an unreadable message fails with 160014 (April).
  - `MESSAGE_CONTENT` needs annual re-approval at 10,000 users or more (June).
  - File-type filters (August).
  - The 20 MiB upload limit, including webhooks (September).
  - Component embeds from link previews (October).
  - Channel obfuscation for every bot (16 November): channels a bot cannot view arrive named
    `___hidden___` and flagged `CHANNEL_OBFUSCATED`, and interaction payloads are not obfuscated.
- **Component limits.** The exact Components V2 limits are (U) and must be read from Discord's
  documentation before a validator encodes them.
- **Alternatives.** Discord4J documents Components V2. Kord's 2026 status is (U). Neither replaces JDA as
  the first backend.

## Design implications

- **Pack stack.** Packs are descriptors keyed by UUID and go through offered, accepted, downloaded,
  then loaded or a terminal failure.
  - Paper 1.21.7 and later gate the player in the configuration phase; 1.21.4 holds the player on
    join.
  - The host computes the SHA-1 for every offer.
  - Formats and overlays are generated from version metadata.
  - `GlyphWidths` is fed by a scanner of bitmap PNGs and `space` providers.
- **Discord.**
  - `sculk-discord` is a backend-neutral message tree: sealed Components V2 types, serialised with
    kotlinx-serialization.
  - Webhooks work over plain HTTP without JDA.
  - Limits are validated in the neutral layer.
  - `sculk-discord-jda` maps the tree to JDA and treats gateway channel names as possibly hidden.
