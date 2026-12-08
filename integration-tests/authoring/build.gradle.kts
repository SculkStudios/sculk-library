import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":integration-tests:bot-driver"))
}

// What plugin authors build on, on a real server with a real client: one-shot and expiring handlers,
// per-player scopes, the ServicesManager, live inspection and the development thread checker.
registerServerSuite(
    "verifyAuthoring",
    "Checks events.next, expiring handlers, player scopes, published services, inspection and the thread checker on Paper and Folia.",
    serverMatrix().paperAndFolia,
    runPrefix = "authoring",
    firstPort = 26101,
    resultsPath = "plugins/SculkAuthoring/results.properties",
    client = true,
    required = listOf(
        "next-returns-the-players-next-chat-message-in-the-callers-context",
        "next-returns-null-after-its-timeout-and-leaves-no-handler",
        "an-expiring-handler-runs-for-its-calls-and-unregisters",
        "a-published-service-is-found-and-gone-when-its-scope-closes",
        "player-scope-handlers-see-only-their-player-and-end-on-quit",
        "entity-metadata-is-cleared-when-the-player-quits",
        "the-thread-checker-names-the-call-site-and-the-fix",
        "inspect-lists-handlers-with-where-they-were-registered",
    ),
)
