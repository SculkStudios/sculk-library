// A Paper plugin that runs one integration suite on real servers: compiled against the floor Paper API,
// with the shared harness that records its scenarios. Register its runs with registerServerSuite. Never published.

plugins {
    id("sculk.test-plugin")
}

val libs = versionCatalogs.named("libs")

dependencies {
    "compileOnly"(libs.findLibrary("paper-api-floor").get())
    "implementation"(project(":integration-tests:harness"))
}
