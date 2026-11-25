// Thuật toán thuần Kotlin + OpenCV Java API. Không phụ thuộc Android nên test được trên JVM.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // Trên Android, app cung cấp org.opencv:opencv (cùng package org.opencv.*)
    compileOnly(libs.opencv.jvm)
    compileOnly(libs.onnxruntime.jvm) // trên Android: onnxruntime-android, cùng API ai.onnxruntime
    testImplementation(libs.opencv.jvm)
    testImplementation(libs.onnxruntime.jvm)
    testImplementation(libs.junit)
}

tasks.test {
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
