pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Zhixue"
include(
    ":app",
    ":core:data",
    ":core:database",
    ":core:designsystem",
    ":core:ui",
    ":feature:account",
    ":feature:home",
    ":feature:learning",
    ":feature:task",
    ":feature:wallet",
)
