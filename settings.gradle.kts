// -PcoreOnly không cần kho Google (máy bị chặn dl.google.com vẫn build/test được core)
val coreOnly = providers.gradleProperty("coreOnly").isPresent
pluginManagement {
    repositories {
        if (!providers.gradleProperty("coreOnly").isPresent) google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (!coreOnly) google()
        mavenCentral()
    }
}

rootProject.name = "NetAnh"
include(":core")
// -PcoreOnly: chỉ build và test phần thuật toán trên JVM, không cần Android SDK
if (!coreOnly) include(":app")
