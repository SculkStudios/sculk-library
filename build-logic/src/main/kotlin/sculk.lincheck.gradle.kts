import studio.sculk.gradle.verificationSourceSet
import studio.sculk.gradle.verificationTests

// Lincheck model checking and stress tests of a module's shared concurrent state, in src/lincheckTest. Kept out of
// `test` and `check` because model checking costs seconds per structure: CI runs `lincheckTest lincheckTestJdk25`
// on pull requests and on demand, and `check` only compiles the suite.

plugins {
    id("sculk.jvm")
}

val lincheckTest = verificationSourceSet("lincheckTest", "lincheck")

dependencies {
    lincheckTest.implementationConfigurationName(project(":tooling:lincheck-support"))
}

verificationTests(lincheckTest, "lincheckTest", "Checks the module's concurrent structures with Lincheck") {
    maxHeapSize = "1g"
    // Lincheck instruments loaded classes through an agent it attaches itself; these keep JDK 21+ from warning or refusing.
    jvmArgs(
        "-XX:+EnableDynamicAgentLoading",
        "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-exports=java.base/jdk.internal.util=ALL-UNNAMED",
        "--add-exports=java.base/sun.security.action=ALL-UNNAMED",
    )
}
