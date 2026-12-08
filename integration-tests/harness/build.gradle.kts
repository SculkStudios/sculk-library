// What every server suite shares: scenario verdicts, the results file the build verifies, and polling.
// Shaded into each suite's plugin; never published.

plugins {
    id("sculk.jvm")
}

dependencies {
    // Only the suspending helpers use coroutines; every suite that calls them already ships its own copy.
    compileOnly(libs.coroutines.core)
    testImplementation(libs.coroutines.core)
}

// As on a server, which runs without -ea: recovery would add a copy of each failure to its cause chain.
tasks.withType<Test>().configureEach {
    systemProperty("kotlinx.coroutines.stacktrace.recovery", "false")
}
