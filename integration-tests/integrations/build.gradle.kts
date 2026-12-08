import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-luckperms"))
    implementation(project(":sculk-vault"))
    implementation(project(":sculk-placeholderapi"))
    implementation(project(":sculk-miniplaceholders"))
    implementation(project(":sculk-floodgate"))
    implementation(project(":sculk-prompts-floodgate"))
    implementation(project(":sculk-viaversion"))
    implementation(project(":sculk-spark"))
    implementation(project(":sculk-craftengine"))
    implementation(project(":sculk-worldedit"))
    // The plugins installed beside this one provide these at runtime; the checks set up state through them.
    compileOnly(libs.luckperms.api)
    compileOnly(libs.vaultunlocked.api)
    compileOnly(libs.placeholderapi) { isTransitive = false }
    compileOnly(libs.miniplaceholders.api) { isTransitive = false }
}

// Each integration module against the real plugin it adapts (ADR-0040), on the oldest and newest
// Paper anchors and Folia; every plugin installed here declares Folia support. Each jar is pinned
// by URL and SHA-256 in gradle/servers.json. No client joins: nothing here depends on a player.
val matrix = serverMatrix()
// MiniPlaceholders 3.2 requires Java 25, so servers on Java 21 run 3.1, the newest release for it.
// WorldEdit 7.4 is built for Java 25 too; servers on Java 21 run FastAsyncWorldEdit, the other
// engine sculk-worldedit supports. Nexo, Oraxen and ItemsAdder are paid and never downloaded.
// A pre-release anchor is left out until the plugins support it: on Paper 26.4-rc-2, CraftEngine 26.11 and
// Floodgate 2.2.5 fail to initialise and ViaVersion 5.12 does not know the protocol.
val runs = matrix.paperAndFolia.filterNot { it.isPreRelease }.mapIndexed { index, server ->
    val miniPlaceholders = if (server.java < 25) "MiniPlaceholders-Java21" else "MiniPlaceholders"
    val worldEdit = if (server.java < 25) "FastAsyncWorldEdit" else "WorldEdit"
    server.label to registerServerRun(
        "integrations${server.id}",
        server,
        tasks.shadowJar.flatMap { it.archiveFile },
        port = 25841 + index,
        pinnedPlugins = listOf("LuckPerms", "VaultUnlocked", "PlaceholderAPI", miniPlaceholders, "Floodgate", "ViaVersion", "CraftEngine", worldEdit),
    )
}

registerResultsVerification(
    "verifyIntegrations",
    "Runs LuckPerms, VaultUnlocked, PlaceholderAPI, MiniPlaceholders, Floodgate, ViaVersion, spark, CraftEngine and " +
        "WorldEdit or FastAsyncWorldEdit through Sculk on Paper 1.21.4, 26.3 and Folia.",
    runs,
    resultsPath = "plugins/SculkIntegrations/results.properties",
    required = listOf(
        "luckperms-ran-to-the-end",
        "luckperms-loads-an-offline-user-and-resumes-on-the-caller",
        "luckperms-node-values-follow-contexts",
        "luckperms-meta-prefix-and-groups",
        "luckperms-unset-descriptor-uses-its-default",
        "luckperms-offline-player-has-no-live-contexts",
        "vault-ran-to-the-end",
        "vault-with-no-provider-is-unsupported",
        "vault-legacy-provider-is-the-fallback",
        "vault-legacy-refuses-a-second-currency",
        "vault-blocking-calls-run-on-the-global-thread",
        "vault-unlocked-is-preferred-with-currencies",
        "vault-refusal-carries-the-provider-reason",
        "vault-legacy-can-be-chosen-explicitly",
        "placeholderapi-ran-to-the-end",
        "placeholderapi-values-are-inserted-never-parsed",
        "placeholderapi-serves-exported-sculk-placeholders",
        "placeholderapi-refuses-a-taken-identifier",
        "placeholderapi-closing-unregisters",
        "miniplaceholders-ran-to-the-end",
        "miniplaceholders-serves-exported-sculk-placeholders",
        "miniplaceholders-expansions-resolve-in-sculk-templates",
        "miniplaceholders-closing-unregisters",
        "floodgate-ran-to-the-end",
        "floodgate-a-java-or-unknown-player-is-not-bedrock",
        "floodgate-prompt-forms-build-against-the-installed-cumulus",
        "viaversion-ran-to-the-end",
        "viaversion-reports-the-server-protocol",
        "viaversion-a-player-not-connected-is-refused",
        "spark-ran-to-the-end",
        "spark-reports-tps-tick-times-and-cpu",
        "craftengine-ran-to-the-end",
        "craftengine-items-appear-once-its-load-event-fired",
        "craftengine-an-item-is-created-and-identified-by-its-own-id",
        "craftengine-a-vanilla-reference-stays-vanilla",
        "craftengine-an-unknown-id-is-invalid-input",
        "craftengine-a-block-is-placed-identified-and-removed",
        "craftengine-furniture-is-placed-identified-and-removed",
        "worldedit-ran-to-the-end",
        "worldedit-reports-its-engine",
        "worldedit-fills-a-cuboid",
        "worldedit-saves-and-loads-a-schematic",
        "worldedit-pastes-turned-within-the-reported-bounds",
        "worldedit-an-unknown-format-is-invalid-input",
        "worldedit-a-folia-edit-across-regions-is-refused",
    ),
)
