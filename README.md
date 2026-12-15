# Sculk Studio

> Write a Minecraft server plugin once in Kotlin. It runs on Paper, Folia, Canvas and Velocity, and every
> task runs on the thread that owns what it touches.

[![CI](https://github.com/SculkStudios/sculk-library/actions/workflows/ci.yml/badge.svg?branch=dev)](https://github.com/SculkStudios/sculk-library/actions/workflows/ci.yml)
[![Docs](https://img.shields.io/badge/docs-docs.sculk.studio-5b4bdb)](https://docs.sculk.studio)
[![Platforms](https://img.shields.io/badge/Paper%20%7C%20Folia%20%7C%20Canvas%20%7C%20Velocity-1.21.4%20to%2026.4%20(RC)-2b9348)](COMPATIBILITY.md)
[![Java](https://img.shields.io/badge/Java-21%20%7C%2025-e76f00)](COMPATIBILITY.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

```kotlin
import studio.sculk.command.command
import studio.sculk.command.paper.commands
import studio.sculk.command.paper.onlinePlayer
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.paper.withEntity
import studio.sculk.text.Text

class WavePlugin : SculkPaperPlugin() {
    override suspend fun start() {
        sculk.commands().register(
            command("wave") {
                val target = onlinePlayer("player")    // parsed and tab-completed by the client
                executes {
                    val friend = this[target]
                    withEntity(friend) {               // on the friend's own thread, Folia included
                        friend.sendMessage(Text.DEFAULT.render("<primary><from> waves at you.", "from" to source.name))
                    }
                    reply("<success>You waved at <name>.", "name" to friend.name)
                }
            },
        )
    }
}
```

That is a whole plugin: a Brigadier command with a typed argument, a message to another player sent from
the thread that owns them, and names inserted as plain text, so a player called `<red>Steve` cannot inject
formatting. The same jar runs on Paper, on Folia's region threads and on Canvas.

Sculk 6 is a ground-up rewrite of Sculk 5, and 6.0.0 is its first release. [`MIGRATION_5_TO_6.md`](MIGRATION_5_TO_6.md)
covers the move from 5.x.

## Why Sculk

- **Folia without the rewrite.** Code says what it touches (a player, a block, the world, nothing) and
  Sculk runs it on the thread that owns it: the main thread on Paper, the right region on Folia and Canvas.
- **One plugin, many server versions.** Paper 1.21.4 to 26.3, and 26.4 from Paper's alpha channel, from one
  jar. Each feature reports whether the running server supports it, so your code never compares version
  numbers. Item, sound, particle and effect names from any version resolve through tables generated from
  every supported server, so XSeries is not needed.
- **Commands the client checks.** Brigadier trees with typed arguments, suggestions with tooltips, errors
  that point at the mistake, help, cooldowns and replies in each player's language.
- **The parts every plugin rebuilds.** Menus, configs, scoreboards and HUDs, placeholders, storage, items,
  dialogs, prompts that ask on the best surface the client has (a Bedrock form included), a cross-server
  network, Discord and a web server, as separate modules: depend on one or all. 6.2 adds player data,
  regions, minigames, leaderboards, Mojang profiles and votes, with warmups, countdowns and shared boss bars.
- **Safe by default.** Player text never parses as MiniMessage, menus are locked against item theft, and
  the listeners, tasks, menus and connections a plugin creates through Sculk close when it disables.
- **Testable without a server.** Commands, menus, items and HUD layouts are values, and every interface
  ships a fake for tests.
- **Made for coding assistants too.** Every docs page is also plain Markdown, with an
  [`llms.txt`](https://docs.sculk.studio/llms.txt) index and an [API index](https://docs.sculk.studio/api-index.txt)
  of every signature. Generated projects carry an `AGENTS.md` with the rules an assistant gets wrong most.

Sculk is written for Kotlin. A Java plugin can attach the runtime, but the rest needs Kotlin; see
[Using Sculk from Java](https://docs.sculk.studio/start/java/).

## Platforms

| Platform | Versions | Java |
| --- | --- | --- |
| Paper | 1.21.4, 1.21.11, 26.1.2, 26.2, 26.3, 26.4 (alpha channel) | 21 for 1.21.x, 25 for 26.x |
| Folia | 26.3 (no 26.4 build yet), 26.2 (beta), 26.1.2, 1.21.11, 1.21.8, 1.21.6, 1.21.5, 1.21.4 | as Paper |
| Canvas | 26.3 (no 26.4 build yet), 26.2, 26.1.2, 1.21.11, 1.21.8 | 25 |
| Velocity | 4.3 (tested on 4.3.2-SNAPSHOT, which 26.4 clients need) | 25 |

Canvas is a Folia fork. Minecraft 26.x is the year-based numbering that follows 1.21. Sculk's jars are
Java 21 bytecode, so one plugin jar runs on both Java generations. Details in
[`COMPATIBILITY.md`](COMPATIBILITY.md).

## Install

Sculk 6 is on Maven Central as `studio.sculk:<module>:6.3.0`, mirrored at `https://repo.sculk.studio`. The
Gradle plugins are on Central too, not on the Gradle Plugin Portal, so `pluginManagement` lists `mavenCentral()`.

To start a new project, write a `settings.gradle.kts` in an empty directory:

```kotlin title="settings.gradle.kts"
pluginManagement {
    repositories {
        mavenCentral() // studio.sculk and studio.sculk.init
        gradlePluginPortal()
    }
}

plugins {
    id("studio.sculk.init") version "6.3.0"
}
```

and run the generator with Gradle 9.7 or newer:

```
gradle sculkInit --name=MyPlugin --group=com.example
./gradlew build      # compiles, runs the generated test and the Doctor
./gradlew runServer  # starts a Paper test server with the plugin
```

In an existing Gradle build, add the plugin the same way, or depend on modules through the BOM:

```kotlin title="build.gradle.kts"
plugins {
    id("studio.sculk") version "6.3.0" // with mavenCentral() in pluginManagement, as above
}

// Or, without the plugin, with mavenCentral() in repositories:
dependencies {
    implementation(platform("studio.sculk:sculk-bom:6.3.0"))
    implementation("studio.sculk:sculk-paper")
}
```

Maven reads Central with no configuration:

```xml title="pom.xml"
<dependency>
  <groupId>studio.sculk</groupId>
  <artifactId>sculk-paper</artifactId>
  <version>6.3.0</version>
</dependency>
```

The project uses the `studio.sculk` Gradle plugin, which writes `paper-plugin.yml` from a `sculk { }` block
and loads or shades Sculk for you. To add Sculk to a build you already have, see
[Add Sculk to an existing project](https://docs.sculk.studio/start/installation/).

## Learn

- [Where to start](https://docs.sculk.studio/start/where-to-start/): every module by what it does, with the
  artifact, the first call and the guide.
- [Create a project](https://docs.sculk.studio/start/new-project/): every generator option.
- [Your first plugin](https://docs.sculk.studio/start/first-plugin/): a warps plugin built step by step, with a
  command, a config and its reload, a menu, a sidebar and a database.
- [Cheat sheet](https://docs.sculk.studio/reference/cheat-sheet/) and
  [common mistakes](https://docs.sculk.studio/reference/common-mistakes/).
- [Bukkit to Sculk](https://docs.sculk.studio/reference/bukkit-to-sculk/) and the
  [migration guides](https://docs.sculk.studio/migrate/overview/) from ACF, InvUI, FastBoard, Configurate, FoliaLib
  and XSeries.
- [Examples](examples/): economy, HUD, shop, staff tools, a Paper and Velocity network, and a lobby built on
  the 6.2 modules.

The plan and the status of each milestone are in [`REBUILD.md`](REBUILD.md), the modules in
[`MODULES.md`](MODULES.md), and the decisions in [`docs/adr`](docs/adr). To build Sculk itself or contribute,
read [`CONTRIBUTING.md`](CONTRIBUTING.md).

## Licence

MIT. Optional adapters for GPL libraries compile against them without bundling them; see
[`LICENSING.md`](LICENSING.md).
