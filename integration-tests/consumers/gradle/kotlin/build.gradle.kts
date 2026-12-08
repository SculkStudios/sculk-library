import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// A Kotlin author on the oldest Kotlin Sculk supports (COMPATIBILITY.md): it reads metadata one version ahead,
// so this fails the day Sculk is compiled with a Kotlin two versions newer than this one.
plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        allWarningsAsErrors = true
    }
}

dependencies {
    "implementation"(platform(sculkLibs.bom))
    "implementation"(sculkLibs.core)
    "implementation"(sculkLibs.config)
}
