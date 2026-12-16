import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-commands-paper"))
    implementation(project(":integration-tests:bot-driver"))
}

registerServerSuite(
    "verifyCommands",
    "Runs the command conformance suite on Paper and Folia and checks every result.",
    serverMatrix().paperAndFolia,
    runPrefix = "commands",
    firstPort = 25621,
    resultsPath = "plugins/SculkCommands/results.properties",
    client = true,
    required = listOf(
        "commands-first-asked-for-after-enabling-say-what-to-do",
        "paper-and-interpreter-agree",
        "written-profile-names-resolve-off-thread-and-run-on-the-senders-thread",
        "a-gated-command-runs-nothing-until-its-gate-opens-after-the-tree-is-built",
        "help-for-a-command-lists-its-forms-with-descriptions",
        "a-suspending-provider-reaches-the-client-with-its-tooltips",
        "a-case-sensitive-choice-reaches-the-client-as-literals-it-checks",
        "a-refused-value-is-explained-while-it-is-typed",
        "a-refused-value-is-marked-where-it-starts",
        "help-pages-reach-the-client",
        "a-misspelt-command-name-is-corrected",
        "a-player-body-gets-the-player-without-a-cast",
        "a-command-added-at-run-time-reaches-the-client",
        "a-success-reaches-the-sender-as-vanilla-feedback",
        "a-privileged-command-is-restricted-for-the-client",
    ),
)
