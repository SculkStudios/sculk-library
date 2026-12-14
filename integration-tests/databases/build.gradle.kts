import javax.xml.parsers.DocumentBuilderFactory

// The dialect suite and the leaderboard stores on real SQLite, MySQL, MariaDB and PostgreSQL (ADR-0014).
// Docker runs the servers through Testcontainers, so it is a task of its own rather than part of build. Never published.

plugins {
    id("sculk.jvm")
    kotlin("plugin.serialization")
}

val databaseTest: SourceSet = sourceSets.create("databaseTest")

configurations[databaseTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[databaseTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    "databaseTestImplementation"(project(":sculk-data-sqlite"))
    "databaseTestImplementation"(project(":sculk-testkit"))
    "databaseTestImplementation"(project(":sculk-data-mysql"))
    "databaseTestImplementation"(project(":sculk-data-mariadb"))
    "databaseTestImplementation"(project(":sculk-data-postgres"))
    "databaseTestImplementation"(project(":sculk-leaderboards"))
    "databaseTestImplementation"(testFixtures(project(":sculk-leaderboards")))
    "databaseTestImplementation"(libs.coroutines.test)
    "databaseTestImplementation"(libs.testcontainers.mysql)
    "databaseTestImplementation"(libs.testcontainers.mariadb)
    "databaseTestImplementation"(libs.testcontainers.postgresql)
    "databaseTestRuntimeOnly"(libs.sqlite.jdbc)
    "databaseTestRuntimeOnly"(libs.mysql.connector)
    "databaseTestRuntimeOnly"(libs.mariadb.jdbc)
    "databaseTestRuntimeOnly"(libs.postgresql)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

tasks.register<Test>("verifyDatabases") {
    // One test class per engine. A class that ran nothing, or skipped anything, fails the suite: an engine
    // that silently did not run would make the dialect matrix claim coverage it does not have.
    val engines = listOf(
        "SqliteTest", "MySqlTest", "MariaDbTest", "PostgresTest",
        "SqliteLeaderboardTest", "MySqlLeaderboardTest", "MariaDbLeaderboardTest", "PostgresLeaderboardTest",
    )
    description = "Runs the repository and leaderboard suites on real SQLite, MySQL, MariaDB and PostgreSQL; fails if any engine was skipped."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = databaseTest.output.classesDirs
    classpath = databaseTest.runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    testLogging { events("passed", "skipped", "failed") }
    val results = reports.junitXml.outputLocation
    doFirst { results.get().asFile.deleteRecursively() }
    doLast {
        val counts = results.get().asFile.listFiles { file -> file.extension == "xml" }.orEmpty().map { file ->
            val suite = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
            suite.getAttribute("name").substringAfterLast('.') to
                (suite.getAttribute("tests").toInt() to suite.getAttribute("skipped").toInt())
        }.toMap()
        val broken = engines.filter { engine -> (counts[engine]?.first ?: 0) == 0 || (counts[engine]?.second ?: 0) > 0 }
        if (broken.isNotEmpty()) throw GradleException("Engines that did not run in full: $broken (ran: $counts).")
        logger.lifecycle(engines.joinToString("\n") { "$it: ${counts[it]?.first} tests" })
    }
}
