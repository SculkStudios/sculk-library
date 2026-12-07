val expectedPaperAll = providers.gradleProperty("sculk.paperAll").map { it.split(',').toSortedSet() }

subprojects {
    apply(plugin = "java-library")
    extensions.configure<JavaPluginExtension> {
        // Sculk is JVM 21 bytecode; a consumer on the Java 21 floor must link against it.
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    tasks.withType<JavaCompile>().configureEach { options.release = 21 }
}

// sculk-paper-all must bring exactly its members, so a module added to or dropped from the rule shows here.
project(":paper-all") {
    val classpath = configurations.named("runtimeClasspath")
    val expected = expectedPaperAll
    tasks.register("checkPaperAll") {
        val resolved = classpath.map { config ->
            config.incoming.resolutionResult.allComponents.mapNotNull { it.moduleVersion }
                .filter { it.group == "studio.sculk" }.map { it.name }.toSortedSet()
        }
        doLast {
            val actual = resolved.get() - setOf("sculk-paper-all", "sculk-bom")
            val want = expected.get()
            if (actual != want) {
                throw GradleException("sculk-paper-all resolved ${actual - want} too many and ${want - actual} missing.")
            }
            logger.lifecycle("sculk-paper-all resolved its ${actual.size} members.")
        }
    }
    tasks.named("build") { dependsOn("checkPaperAll") }
}
