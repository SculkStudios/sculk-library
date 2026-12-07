# K — M5 upstreams: packets, integrations and backends

Research date: 2026-12-07. Versions were read from each project's Maven metadata, GitHub releases or
commits, Modrinth and official docs on that date. (U) marks what could not be verified.

## Packets

| Upstream | Latest | Coordinates and repository | Versions | Folia | Licence |
| --- | --- | --- | --- | --- | --- |
| PacketEvents | 2.14.0 (2026-09-23) | `com.github.retrooper:packetevents-spigot` and `packetevents-api` on `repo.codemc.io/repository/maven-releases/`; not on Central | 1.21.4 to 26.3; 26.4 in PR #1643, opened 2026-12-06 | `folia-supported: true`; issue #1458 (client crash entering the Nether on 1.21.8) is still open | GPL-3.0 |
| ProtocolLib | 5.4.0 is the only stable release (2025-08-07, 1.21.4 to 1.21.8) | `net.dmulloy2:ProtocolLib:5.4.0` on Central | 26.x only through GitHub "Development Build" release assets, with no Maven coordinate | `folia-supported: true` | Source headers say GPL-2.0 "or any later version"; `License.txt` is plain GPLv2 |

- PacketEvents ships a minor release 6 to 8 days after each Minecraft drop. ProtocolLib has a single
  maintainer and is still active: its last commit, on 2026-11-26, fixed 26.3.
- Both libraries run listeners on the connection's Netty thread. Paper or Folia state is read only
  after hopping to the owning region or entity.
- Bundle packets arrive as one unit: ProtocolLib #3692 changed how they reach MONITOR listeners. The
  chunk palette changed in 26.3, so raw chunk rewriting stays out of scope.
- Paper already covers per-player entity visibility (`setVisibleByDefault`, `showEntity`), display
  entities, `sendBlockChange(s)`, `sendEquipmentChange`, fake health, experience and effects, and the
  Adventure HUD. Packets are needed only for client-only entities, per-viewer metadata and nametags
  without team collisions, fake tab entries, and inbound or outbound observation.

## Integrations and backends

| Upstream | Latest | Coordinates | Repository | Folia | Licence |
| --- | --- | --- | --- | --- | --- |
| LuckPerms API | 5.5 | `net.luckperms:api:5.5` | Central | yes (`FoliaSchedulerAdapter`) | MIT |
| VaultUnlockedAPI | 2.20 | `net.milkbowl.vault:VaultUnlockedAPI:2.20`; also carries legacy `net.milkbowl.vault` | `repo.codemc.org/repository/maven-public/` | yes | LGPL-3.0 or later |
| PlaceholderAPI | 2.12.3 (2026-07-03) | `me.clip:placeholderapi:2.12.3` | `repo.helpch.at/releases/` | yes | GPL-3.0 |
| MiniPlaceholders | 3.2.0 | `io.github.miniplaceholders:miniplaceholders-api:3.2.0` | Central | (U) | Apache-2.0 |
| Floodgate API | 2.2.5-SNAPSHOT only | `org.geysermc.floodgate:api` | `repo.opencollab.dev/main/` | yes | MIT |
| Nexo | 1.30.2 (26.3 needs 1.29+) | `com.nexomc:nexo:1.30.2` | `repo.nexomc.com/releases` | "tested on Paper and Folia" | proprietary; no API licence published |
| Oraxen | 1.221.0 (2026-11-23) | `io.th0rgal:oraxen:1.221.0` | `repo.oraxen.com/releases` | (U) | Oraxen License 1.0 |
| ItemsAdder API | tags to 4.0.2-beta-release-11 (U) | `com.github.LoneDev6:API-ItemsAdder` | JitPack | (U) | none published |
| CraftEngine | 26.11 | `net.momirealms:craft-engine-core` | `repo.momirealms.net/releases/` | (U) | GPL-3.0 (repository; the API artifact is unchecked) |
| spark-api | 0.1-SNAPSHOT only | `me.lucko:spark-api` | `repo.lucko.me` | (U) | MIT |
| WorldEdit | 7.4.6 (2026-10-15), 26.1 to 26.3 | `com.sk89q.worldedit:worldedit-bukkit`, `worldedit-core` | `maven.enginehub.org/repo/` | yes | GPL-3.0 |
| FastAsyncWorldEdit | 2.16.3 (2026-11-21), 26.1 to 26.3 | `com.fastasyncworldedit:FastAsyncWorldEdit-Core`, `-Bukkit` | Central | (U) | GPL-3.0 |
| ViaVersion API | 5.12.3 (2026-11-24) | `com.viaversion:viaversion-api:5.12.3` | `repo.viaversion.com` | yes | MIT per LICENSING.md (U: `api/LICENSE` unread) |
| Lettuce | 7.9.0.RELEASE (8.0.0.BETA2 is pre-release) | `io.lettuce:lettuce-core` | Central | — | MIT |
| JDA | 6.7.0 (2026-09-20) | `net.dv8tion:JDA` | Central | — | Apache-2.0 |
| Ktor | 3.6.2 (2026-11-26) | `io.ktor:ktor-server-core`, `ktor-server-cio` | Central | — | Apache-2.0 |

- Floodgate and spark-api exist only as snapshots, so a timestamped snapshot cannot be pinned in
  `verification-metadata.xml`. They need the same carve-out as the Paper API snapshots.
- Nexo, Oraxen and ItemsAdder load their items asynchronously. An adapter waits for their
  loaded event (`NexoItemsLoadedEvent`, `OraxenItemsLoadedEvent`, `ItemsAdderLoadDataEvent`) and
  never reads items in `onEnable`.
- Legacy Vault has been dormant since 2024-03. VaultUnlocked is the live fork, and its economy is
  UUID- and `BigDecimal`-based.
- Valkey GLIDE (`io.valkey:valkey-glide`) is the official Valkey client. Only a release candidate
  (2.7.0-rc1) exists, so Lettuce stays the backend.

Sources: Maven metadata on Central, CodeMC, helpch.at, opencollab, EngineHub, ViaVersion, Nexo,
Oraxen, lucko and momirealms; GitHub releases and commits of retrooper/packetevents,
dmulloy2/ProtocolLib, LuckPerms, PlaceholderAPI, Floodgate, WorldEdit, ViaVersion, spark,
craft-engine and oraxen; `docs.packetevents.com/faq`; `docs.nexomc.com`; the Modrinth API.
