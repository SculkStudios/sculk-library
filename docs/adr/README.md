# Architecture Decision Records

One file per decision, numbered in the order the decision was made. A record is never edited
after acceptance; a later decision that changes it is a new record that marks the old one
`Superseded`.

| Status | Meaning |
| --- | --- |
| Proposed | Written, not yet reviewed. |
| Accepted | In force. |
| Superseded by ADR-NNNN | Replaced. Kept for history. |
| Rejected | Considered and declined, with the reason. |

Start from `0000-template.md`. Keep each record under two screens: the context and the
consequences matter more than exhaustive option surveys.

## Index

| ADR | Title | Status |
| --- | --- | --- |
| 0000 | Template | — |
| 0001 | [Target Paper, not Bukkit or Spigot](0001-paper-not-bukkit.md) | Accepted |
| 0002 | [Compatibility strategy for Paper 1.21.4 to 26.3](0002-compatibility-strategy.md) | Accepted |
| 0003 | [Build on JDK 25, publish JVM 21 bytecode](0003-java-bytecode-target.md) | Accepted |
| 0004 | [Capability system](0004-capability-system.md) | Accepted |
| 0005 | [Execution ownership](0005-execution-ownership.md) | Accepted |
| 0006 | [Canvas as a first-class platform](0006-canvas.md) | Accepted |
| 0007 | [Where Minecraft internals are permitted](0007-internals-tier.md) | Accepted |
| 0008 | [Paper plugins, Bukkit-style plugins and the Sculk lifecycle](0008-plugin-flavours-and-lifecycle.md) | Accepted |
| 0009 | [Command model](0009-command-model.md) | Superseded by ADR-0022 |
| 0010 | [DSL first, compile-time annotations second](0010-dsl-and-codegen.md) | Accepted |
| 0011 | [Configuration serialisation](0011-config-serialization.md) | Superseded by ADR-0021 |
| 0012 | [Packet backend strategy](0012-packet-backend.md) | Superseded by ADR-0023 |
| 0013 | [Resource-pack architecture](0013-resource-packs.md) | Accepted |
| 0014 | [Persistence architecture](0014-persistence.md) | Accepted |
| 0015 | [Distribution and publishing](0015-distribution-and-publishing.md) | Accepted; amended by ADR-0062 |
| 0016 | [Documentation platform](0016-docs-platform.md) | Superseded by ADR-0031 |
| 0017 | [No Sculk 5 compatibility facade](0017-no-v5-compatibility-facade.md) | Accepted |
| 0018 | [Repository and branches](0018-repository-and-branches.md) | Superseded by ADR-0020 |
| 0019 | [Event handler semantics](0019-event-handler-semantics.md) | Accepted |
| 0020 | [Two branches, main and dev](0020-two-branches.md) | Accepted |
| 0021 | [Configuration codec on snakeyaml-engine](0021-config-codec.md) | Accepted |
| 0022 | [Commands on the platforms' Brigadier](0022-commands-on-platform-brigadier.md) | Accepted |
| 0023 | [Packet backends and scoreboard surfaces on Folia](0023-packet-backends-and-folia-hud.md) | Accepted |
| 0024 | [Translations on Adventure's translation stores](0024-translations-on-adventure-stores.md) | Accepted |
| 0025 | [Resource-pack model: own, shaped after creative](0025-resource-pack-model.md) | Accepted |
| 0026 | [Placeholders as typed tag resolvers with refresh policies](0026-placeholders.md) | Accepted |
| 0027 | [Permissions as descriptors over each platform's native system](0027-permissions.md) | Accepted |
| 0028 | [Adapters compiled against the newest anchor](0028-adapters-compiled-against-the-newest-anchor.md) | Accepted |
| 0029 | [A real client in the server suites](0029-a-real-client-in-the-server-suites.md) | Accepted |
| 0030 | [Presentation as a per-player render graph with scoreboard leases](0030-presentation-render-graph-and-scoreboard-leases.md) | Accepted |
| 0031 | [A custom documentation site on Astro, without Starlight](0031-a-custom-docs-site-on-astro.md) | Accepted |
| 0032 | [Scenes over display entities](0032-scenes-over-display-entities.md) | Accepted |
| 0033 | [NPCs on Paper's mannequins](0033-npcs-on-mannequins.md) | Accepted |
| 0034 | [Game rules, world clocks and timelines in sculk-world](0034-world-rules-clocks-and-timelines.md) | Accepted |
| 0035 | [Effects: animation, particles, sounds, post effects and waypoints](0035-effects.md) | Accepted |
| 0036 | [Repositories, transactions and the data fake](0036-repositories-transactions-and-the-data-fake.md) | Accepted |
| 0037 | [One cache contract, with shared loads coordinated above the backends](0037-cache-contract-and-shared-loads.md) | Accepted |
| 0038 | [Entity specs and handles in sculk-entity](0038-entity-specs-and-handles.md) | Accepted |
| 0039 | [Packets over PacketEvents and ProtocolLib](0039-packets.md) | Accepted |
| 0040 | [Plugin integrations: activation, licensing boundary and snapshot APIs](0040-plugin-integrations.md) | Accepted |
| 0041 | [Network messages in signed frames over pluggable transports](0041-network-frames-security-and-transports.md) | Accepted |
| 0042 | [A small embedded web server on Ktor CIO](0042-embedded-web-server.md) | Accepted |
| 0043 | [Resource packs: stacks, configuration-phase delivery and glyph metrics](0043-resource-packs.md) | Accepted |
| 0044 | [Discord as a validated Components V2 tree, webhooks over HTTP and a JDA backend](0044-discord.md) | Accepted |
| 0045 | [Region batches, chunk tickets, world keys, borders, rays and world lifecycle in sculk-world](0045-world-batches-tickets-keys-borders-rays-lifecycle.md) | Accepted |
| 0046 | [Scene interactions and animation, per-viewer text for everyone, and positional waypoints](0046-scene-interaction-animation-per-viewer-text-and-positional-waypoints.md) | Accepted |
| 0047 | [Packet NPCs and per-viewer NPC names](0047-packet-npcs-and-per-viewer-names.md) | Accepted |
| 0048 | [The BOM, the version catalog and sculk-paper-all, generated from one module list](0048-bom-catalog-and-paper-all.md) | Accepted |
| 0049 | [The Sculk Gradle plugin, its shared tooling core and the Doctor](0049-gradle-plugin.md) | Accepted |
| 0050 | [The Sculk Maven plugin and its descriptor processor](0050-maven-plugin.md) | Accepted |
| 0051 | [Resource packs, the compatibility report and Migrate in the Gradle plugin](0051-gradle-plugin-packs-compatibility-migrate.md) | Accepted |
| 0052 | [The runtime Doctor and the shared finding model](0052-runtime-doctor.md) | Accepted |
| 0053 | [Item component coverage, the raw hatch and specs read from stacks](0053-item-component-coverage.md) | Accepted |
| 0054 | [Chat over the renderer, checked click actions and scope-owned callbacks](0054-chat-and-click-actions.md) | Accepted |
| 0055 | [Connection-level APIs: login gates, steps, cookies, transfers, links and pings](0055-connections.md) | Accepted |
| 0056 | [Toasts as transient client-side advancements](0056-toasts-as-transient-client-advancements.md) | Accepted |
| 0057 | [Registry content as checked specs at bootstrap, loot on copies, advancements as a generated datapack](0057-registry-content.md) | Accepted |
| 0058 | Not used: the number was skipped and no record was ever written under it. | — |
| 0059 | [A neutral pack model shared by the server and the build, and glyph tags in text](0059-neutral-pack-model-and-glyphs.md) | Accepted |
| 0060 | [The project generator, Modrinth and Hangar publishing, and opt-in update checks](0060-project-generator-publishing-and-update-checks.md) | Accepted; its metrics bullet superseded by ADR-0061 |
| 0061 | [bStats as a build feature of the Gradle plugin](0061-bstats-as-a-build-feature.md) | Proposed |
| 0062 | [Releases on Maven Central and repo.sculk.studio](0062-maven-central-and-repo-sculk-studio.md) | Accepted |
| 0063 | [A shared Sculk runtime plugin for Velocity](0063-shared-velocity-runtime-plugin.md) | Accepted |
| 0064 | [Annotation frontends for commands and listeners, compiled by KSP](0064-annotation-codegen.md) | Accepted |
| 0065 | [A licence client for paid plugins](0065-licence-client.md) | Proposed |
