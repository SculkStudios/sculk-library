// A plugin author's build, run by :integration-tests:consumers:verifyConsumers against the artifacts this
// checkout just published. It uses only Gradle's own plugins, so it resolves exactly what a consumer would.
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
    }
    versionCatalogs {
        create("sculk") { from("studio.sculk:sculk-catalog:$sculkVersion") }
    }
}

rootProject.name = "sculk-consumer"

include("bom", "catalog", "java", "kotlin", "paper-all")
