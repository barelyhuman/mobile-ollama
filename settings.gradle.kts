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
rootProject.name = "mobile-ollama"
include(":agent", ":runner", ":bootstrap", ":evals")
// The runner image builds without an Android SDK.
if (System.getenv("NO_ANDROID") == null) include(":app")
