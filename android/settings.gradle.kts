pluginManagement {
    repositories {
        maven { url = uri("file:///home/hatch/m2-local") }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("file:///home/hatch/m2-local") }
    }
}
rootProject.name = "VWE"
include(":app")
