pluginManagement {
    includeBuild("build-logic")
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

// The third-party Gradle plugins build-logic builds on, at the catalog's versions, on the settings class path, which
// is the parent of every project's. Their task classes then load outside build-logic's class loader, so a change to
// build-logic keeps the build cache keys of every Kotlin compile, ktlint check, Dokka run and shadow jar.
buildscript {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
    val catalog = settingsDir.resolve("gradle/libs.versions.toml").readLines()
    val versions = catalog.mapNotNull { Regex("""^([\w-]+) = "([^"]+)"""").find(it) }.associate { it.groupValues[1] to it.groupValues[2] }
    catalog.mapNotNull { Regex("""^gradle-[\w-]+ = \{ module = "([^"]+)", version\.ref = "([^"]+)" }""").find(it) }.forEach {
        dependencies.classpath("${it.groupValues[1]}:${versions.getValue(it.groupValues[2])}")
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        // Central is asked first and rate-limits CI runners (429), so groups it never hosts must not reach it.
        mavenCentral {
            content {
                excludeGroupAndSubgroups("io.papermc")
                excludeGroupAndSubgroups("io.canvasmc")
                excludeGroup("com.velocitypowered")
                excludeGroupAndSubgroups("org.geysermc")
            }
        }
        maven("https://repo.papermc.io/repository/maven-public/") {
            content {
                includeGroupAndSubgroups("io.papermc")
                includeGroup("net.md-5")
                includeGroup("com.mojang")
                includeGroup("com.velocitypowered")
            }
        }
        maven("https://maven.canvasmc.io/releases") {
            content { includeGroupAndSubgroups("io.canvasmc") }
        }
        // MCProtocolLib and its libraries for the test client (ADR-0029), and the Floodgate API that
        // sculk-floodgate compiles against; neither is ever a published dependency. The hosted releases
        // repository comes first: the `main` group intermittently answers 404 for jars it lists (CI, 2026-12-08).
        maven("https://repo.opencollab.dev/maven-releases/") {
            mavenContent { releasesOnly() }
            content { includeGroupAndSubgroups("org.geysermc") }
        }
        maven("https://repo.opencollab.dev/main/") {
            content {
                includeGroupAndSubgroups("org.geysermc")
                includeGroupAndSubgroups("org.cloudburstmc")
                includeGroup("com.nukkitx.fastutil")
            }
        }
        // The preview test client: MCProtocolLib for a Minecraft release Paper has no stable build of yet,
        // pinned to one timestamped snapshot.
        maven("https://repo.opencollab.dev/maven-snapshots/") {
            mavenContent { snapshotsOnly() }
            content { includeModule("org.geysermc.mcprotocollib", "protocol") }
        }
        // Plugin APIs the integration modules compile against and never publish as dependencies (ADR-0040).
        maven("https://repo.codemc.org/repository/maven-public/") {
            content { includeGroup("net.milkbowl.vault") }
        }
        maven("https://repo.helpch.at/releases/") {
            content { includeGroup("me.clip") }
        }
        maven("https://repo.viaversion.com/") {
            content { includeGroup("com.viaversion") }
        }
        maven("https://repo.lucko.me/") {
            content { includeModule("me.lucko", "spark-api") }
        }
        maven("https://repo.nexomc.com/releases/") {
            content { includeModule("com.nexomc", "nexo") }
        }
        maven("https://repo.oraxen.com/releases/") {
            content { includeModule("io.th0rgal", "oraxen") }
        }
        maven("https://repo.momirealms.net/releases/") {
            content {
                includeModule("net.momirealms", "craft-engine-core")
                includeModule("net.momirealms", "craft-engine-bukkit")
            }
        }
        maven("https://maven.enginehub.org/repo/") {
            content {
                includeGroup("com.sk89q.worldedit")
                // worldedit-core's POM imports this BOM.
                includeModule("org.enginehub.lin-bus", "lin-bus-bom")
            }
        }
        // run-task, which sculk-gradle-plugin wraps, is published to the Gradle Plugin Portal only.
        exclusiveContent {
            forRepository { gradlePluginPortal() }
            filter { includeModule("xyz.jpenilla", "run-task") }
        }
        // PacketEvents is published to CodeMC only (ADR-0023), and nothing else is taken from there.
        exclusiveContent {
            forRepository { maven("https://repo.codemc.io/repository/maven-releases/") }
            filter { includeGroup("com.github.retrooper") }
        }
        // NuVotifier's API is published to JitPack only, and nothing else is taken from there.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.NuVotifier.NuVotifier") }
        }
    }
}

rootProject.name = "sculk-studio"

include(
    ":sculk-core",
    ":sculk-coroutines",
    ":sculk-platform-api",
    ":sculk-text",
    ":sculk-placeholders",
    ":sculk-config",
    ":sculk-events",
    ":sculk-permissions",
    ":sculk-commands",
    ":sculk-commands-paper",
    ":sculk-commands-velocity",
    ":sculk-testkit",
    ":sculk-testkit-paper",
    ":sculk-paper",
    ":sculk-canvas",
    ":sculk-velocity",
    ":sculk-velocity-runtime",
    ":sculk-items",
    ":sculk-registry",
    ":sculk-recipes",
    ":sculk-loot",
    ":sculk-advancements",
    ":sculk-inventory",
    ":sculk-dialogs",
    ":sculk-chat",
    ":sculk-presentation",
    ":sculk-presentation-packets",
    ":sculk-scenes",
    ":sculk-scenes-packets",
    ":sculk-world",
    ":sculk-regions",
    ":sculk-config-admin",
    ":sculk-prompts",
    ":sculk-npcs",
    ":sculk-npcs-packets",
    ":sculk-effects",
    ":sculk-effects-packets",
    ":sculk-data",
    ":sculk-data-sqlite",
    ":sculk-data-mysql",
    ":sculk-data-mariadb",
    ":sculk-data-postgres",
    ":sculk-cache",
    ":sculk-cache-caffeine",
    ":sculk-valkey",
    ":sculk-cache-valkey",
    ":sculk-network",
    ":sculk-network-valkey",
    ":sculk-web",
    ":sculk-web-ktor",
    ":sculk-resourcepack-model",
    ":sculk-resourcepack",
    ":sculk-resourcepack-ktor",
    ":sculk-resourcepack-velocity",
    ":sculk-discord",
    ":sculk-discord-jda",
    ":sculk-entity",
    ":sculk-luckperms",
    ":sculk-vault",
    ":sculk-placeholderapi",
    ":sculk-miniplaceholders",
    ":sculk-floodgate",
    ":sculk-prompts-floodgate",
    ":sculk-viaversion",
    ":sculk-spark",
    ":sculk-nexo",
    ":sculk-oraxen",
    ":sculk-itemsadder",
    ":sculk-craftengine",
    ":sculk-worldedit",
    ":sculk-votifier",
    ":sculk-votifier-paper",
    ":sculk-votifier-velocity",
    ":sculk-packets-api",
    ":sculk-packets-paper",
    ":sculk-packets-packetevents",
    ":sculk-packets-protocollib",
    ":sculk-doctor",
    ":sculk-doctor-paper",
    ":sculk-doctor-velocity",
    ":sculk-connection",
    ":sculk-connection-paper",
    ":sculk-connection-velocity",
    ":sculk-licensing",
    ":sculk-updates",
    ":sculk-updates-paper",
    ":sculk-playerdata",
    ":sculk-playerdata-paper",
    ":sculk-playerdata-velocity",
    ":sculk-profiles",
    ":sculk-profiles-paper",
    ":sculk-leaderboards",
    ":sculk-leaderboards-valkey",
    ":sculk-games",
    ":sculk-games-paper",
    ":sculk-codegen-annotations",
)

// Published, generated from the modules above (ADR-0048); they carry no code.
include(":sculk-bom", ":sculk-catalog", ":sculk-paper-all")

// Published author tooling (ADR-0049, ADR-0050); none is a library, so none is in the BOM.
include(":sculk-tooling-core", ":sculk-gradle-plugin", ":sculk-maven-plugin", ":sculk-codegen-ksp")

// Never published. Each proves something about the published modules on a real server.
include(
    ":benchmarks",
    ":examples:economy",
    ":examples:hud",
    ":examples:staff",
    ":examples:shop",
    ":examples:network",
    ":examples:lobby",
    ":integration-tests:authoring",
    ":integration-tests:bot",
    ":integration-tests:bot-driver",
    ":integration-tests:boot",
    ":integration-tests:chat",
    ":integration-tests:client",
    ":integration-tests:codegen",
    ":integration-tests:commands",
    ":integration-tests:config-admin",
    ":integration-tests:consumers",
    ":integration-tests:databases",
    ":integration-tests:dialogs",
    ":integration-tests:doctor",
    ":integration-tests:effects",
    ":integration-tests:entity",
    ":integration-tests:games",
    ":integration-tests:hud",
    ":integration-tests:integrations",
    ":integration-tests:examples",
    ":integration-tests:harness",
    ":integration-tests:items",
    ":integration-tests:leaks",
    ":integration-tests:leaks-subject",
    ":integration-tests:library-loader",
    ":integration-tests:macro",
    ":integration-tests:menus",
    ":integration-tests:npcs",
    ":integration-tests:packets",
    ":integration-tests:recipes",
    ":integration-tests:registry",
    ":integration-tests:resourcepacks",
    ":integration-tests:connection",
    ":integration-tests:scenes",
    ":integration-tests:startup",
    ":integration-tests:world",
    ":integration-tests:threading",
    ":integration-tests:tutorial",
    ":integration-tests:valkey",
    ":integration-tests:velocity",
    ":integration-tests:velocity-backend",
    ":integration-tests:velocity-runtime",
)

// Build tooling that is not itself a Gradle plugin.
include(
    ":tooling:compatibility",
    ":tooling:maven-descriptor",
    ":tooling:fuzz-support",
    ":tooling:lincheck-support",
    ":tooling:docs-snippets",
)
