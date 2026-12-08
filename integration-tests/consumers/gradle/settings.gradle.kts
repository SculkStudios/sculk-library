// A plugin author's build, run by :integration-tests:consumers:verifyConsumers against the artifacts this
// checkout just published or a staged release repository. Besides the Sculk plugin in :plugin it uses only
// Gradle's own plugins, so it resolves exactly what a consumer would. The repository written in for
// @SCULK_REPOSITORY@ stands where an author writes mavenCentral(): studio.sculk is not on the Gradle Plugin Portal,
// so its plugin marker must come from the repository that holds the release.
pluginManagement {
    repositories {
        maven("@SCULK_REPOSITORY@")
        gradlePluginPortal()
    }
}

val sculkVersion = providers.gradleProperty("sculk.version").get()
val sculkRepository = providers.gradleProperty("sculk.repository").get()

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        exclusiveContent {
            forRepository { maven(sculkRepository) }
            filter { includeGroup("studio.sculk") }
        }
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/") {
            content {
                includeGroupAndSubgroups("io.papermc")
                includeGroup("net.md-5")
                includeGroup("com.mojang")
            }
        }
    }
    versionCatalogs {
        create("sculkLibs") { from("studio.sculk:sculk-catalog:$sculkVersion") }
    }
}

rootProject.name = "sculk-consumer"

include("bom", "catalog", "java", "kotlin", "paper-all", "plugin")
