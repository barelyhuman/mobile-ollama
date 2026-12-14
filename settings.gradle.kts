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
rootProject.name = "kamal"
include(":assistant", ":models")
// The runner image builds without an Android SDK.
if (System.getenv("NO_ANDROID") == null) include(":engine", ":app")
