// AGP và plugin Kotlin phải nằm chung một classpath ở gốc. AGP nạp qua buildscript để -PcoreOnly (máy bị chặn
// dl.google.com) bỏ được nó mà vẫn build/test core.
buildscript {
    val coreOnly = gradle.startParameter.projectProperties.containsKey("coreOnly")
    repositories {
        if (!coreOnly) google()
        mavenCentral()
    }
    dependencies {
        if (!coreOnly) classpath("com.android.tools.build:gradle:${libs.versions.agp.get()}")
    }
}
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}
