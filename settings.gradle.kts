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

rootProject.name = "NetAnh"
include(":core")
// -PcoreOnly: chỉ build và test phần thuật toán trên JVM, không cần Android SDK
if (!providers.gradleProperty("coreOnly").isPresent) include(":app")
