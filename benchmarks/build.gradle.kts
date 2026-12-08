import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("sculk.benchmark")
    id("sculk.serialization")
}

description = "JMH baselines for Sculk's hot paths; never published."

// Modules whose hot path is internal: the render graph, the menu diff and the packet engine. The
// benchmarks compile as their friends so they measure that code itself, not a copy of it.
val friends = listOf("sculk-presentation", "sculk-inventory", "sculk-packets-api", "sculk-scenes")

dependencies {
    implementation(project(":sculk-text"))
    implementation(project(":sculk-config"))
    implementation(project(":sculk-commands"))
    implementation(project(":sculk-placeholders"))
    implementation(project(":sculk-items"))
    implementation(project(":sculk-chat"))
    implementation(project(":sculk-cache"))
    implementation(project(":sculk-cache-caffeine"))
    friends.forEach { implementation(project(":$it")) }
    implementation(project(":sculk-testkit"))
    implementation(libs.paper.api.floor)
    implementation(libs.coroutines.core)
}

kotlin {
    compilerOptions {
        // Benchmarks measure experimental and internal code as it is; they are no consumer to protect.
        optIn.addAll("studio.sculk.annotation.SculkExperimental", "studio.sculk.annotation.SculkInternal")
    }
}

tasks.named<KotlinCompile>("compileKotlin") {
    // A project dependency reaches the compile classpath as its class directories. Only those: a jar no task
    // dependency builds first would exist or not depending on task order, and the cache key with it.
    friendPaths.from(friends.map { module -> rootProject.layout.projectDirectory.dir("$module/build/classes/kotlin/main") })
}
