import javax.xml.parsers.DocumentBuilderFactory

// The Valkey transport, the shared cache and the leaderboard store on a real Valkey server. Docker runs it
// through Testcontainers, so this is a task of its own rather than part of build. Never published.

plugins {
    id("sculk.jvm")
    kotlin("plugin.serialization")
}

val valkeyTest: SourceSet = sourceSets.create("valkeyTest")

configurations[valkeyTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[valkeyTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    "valkeyTestImplementation"(project(":sculk-network-valkey"))
    "valkeyTestImplementation"(project(":sculk-cache-valkey"))
    "valkeyTestImplementation"(testFixtures(project(":sculk-cache")))
    "valkeyTestImplementation"(project(":sculk-leaderboards-valkey"))
    "valkeyTestImplementation"(testFixtures(project(":sculk-leaderboards")))
    "valkeyTestImplementation"(project(":sculk-testkit"))
    "valkeyTestImplementation"(libs.lettuce)
    "valkeyTestImplementation"(libs.testcontainers.core)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }
}

tasks.register<Test>("verifyValkey") {
    // A class that ran nothing, or skipped anything, fails the suite, so a silent Docker problem cannot pass.
    val suites = listOf(
        "ValkeyTransportTest", "ValkeyCacheContractTest", "ValkeyCacheSharingTest", "ValkeyKeysTest", "ValkeyLeaderboardContractTest",
    )
    description = "Runs the Valkey transport, the shared cache, keys and locks, and the leaderboard store against a real Valkey; " +
        "fails if any suite was skipped."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = valkeyTest.output.classesDirs
    classpath = valkeyTest.runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    testLogging { events("skipped", "failed") }
    val results = reports.junitXml.outputLocation
    doFirst { results.get().asFile.deleteRecursively() }
    doLast {
        val counts = results.get().asFile.listFiles { file -> file.extension == "xml" }.orEmpty().map { file ->
            val suite = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
            suite.getAttribute("name").substringAfterLast('.') to
                (suite.getAttribute("tests").toInt() to suite.getAttribute("skipped").toInt())
        }.toMap()
        val broken = suites.filter { suite -> (counts[suite]?.first ?: 0) == 0 || (counts[suite]?.second ?: 0) > 0 }
        if (broken.isNotEmpty()) throw GradleException("Suites that did not run in full: $broken (ran: $counts).")
        logger.lifecycle(suites.joinToString("\n") { "$it: ${counts[it]?.first} tests" })
    }
}
