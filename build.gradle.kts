// Plugin Kotlin khai báo chung ở gốc (apply false) để Gradle nạp một classpath; AGP để ở app (máy không có Android SDK vẫn test được core)
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}
