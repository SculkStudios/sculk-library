import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-dialogs"))
    implementation(project(":sculk-prompts"))
    implementation(project(":integration-tests:bot-driver"))
}

// Dialogs exist from 1.21.7: the newer anchors show them to a real client, 1.21.4 proves the fallback.
val matrix = serverMatrix()
registerServerSuite(
    "verifyDialogs",
    "Shows dialogs to a real client on every Paper anchor, Folia and Canvas, or their fallback where dialogs do not exist.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "dialogs",
    firstPort = 25711,
    resultsPath = "plugins/SculkDialogs/results.properties",
    client = true,
    required = listOf(
        "dialog-or-fallback-shows",
        "typed-answers-on-the-players-thread",
        "invalid-answers-read-as-null",
        "registered-dialogs-show-and-answer",
        "ask-returns-the-pressed-button-and-why-not",
        "new-dialog-types-fall-back-like-every-dialog",
        "a-dialog-list-answers-once-through-its-entries",
        "server-links-dialog-shows-and-exits",
        "item-body-and-base-fields-reach-the-client",
        "link-copy-and-command-buttons-stay-on-the-client",
        "a-wizard-goes-back-and-refuses-a-forged-earlier-press",
        "a-text-prompt-asks-on-the-best-surface-and-refuses-what-its-check-refuses",
        "a-long-text-prompt-skips-the-anvil",
        "a-choice-prompt-answers-the-option-picked",
        "a-chat-answer-is-never-broadcast-and-the-cancel-word-cancels",
        "a-chat-choice-answers-by-click",
    ),
)
