import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-luckperms"))
    implementation(project(":sculk-vault"))
    implementation(project(":sculk-placeholderapi"))
    implementation(project(":sculk-miniplaceholders"))
    implementation(project(":sculk-floodgate"))
    implementation(project(":sculk-viaversion"))
    implementation(project(":sculk-spark"))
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
val runs = matrix.paperAndFolia.mapIndexed { index, server ->
    val miniPlaceholders = if (server.java < 25) "MiniPlaceholders-Java21" else "MiniPlaceholders"
    server.label to registerServerRun(
        "integrations${server.id}",
        server,
        tasks.shadowJar.flatMap { it.archiveFile },
        port = 25841 + index,
        pinnedPlugins = listOf("LuckPerms", "VaultUnlocked", "PlaceholderAPI", miniPlaceholders, "Floodgate", "ViaVersion"),
    )
}

registerResultsVerification(
    "verifyIntegrations",
    "Runs LuckPerms, VaultUnlocked, PlaceholderAPI, MiniPlaceholders, Floodgate, ViaVersion and spark through Sculk on Paper 1.21.4, 26.3 and Folia.",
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
        "viaversion-ran-to-the-end",
        "viaversion-reports-the-server-protocol",
        "viaversion-a-player-not-connected-is-refused",
        "spark-ran-to-the-end",
        "spark-reports-tps-tick-times-and-cpu",
    ),
)
