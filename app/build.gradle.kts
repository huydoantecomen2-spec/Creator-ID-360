plugins {
    id("com.android.application") // phiên bản đặt ở build gốc (buildscript)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "vn.netanh.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "vn.netanh.app"
        minSdk = 29 // Android 10: lưu ảnh qua MediaStore không cần quyền bộ nhớ
        targetSdk = 35
        versionCode = 21
        versionName = "0.12.1"
    }

    // OpenCV + ONNX Runtime nặng (~255 MB nếu gộp mọi kiến trúc) → mỗi kiến trúc một APK.
    // Điện thoại đời mới (2017 trở lại đây) dùng bản arm64-v8a.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            if (project.hasProperty("x86")) include("x86_64") // chỉ để chụp màn hình trên máy ảo (workflow ui-shots)
            isUniversalApk = false
        }
    }

    // Khoá ký cố định (khoá debug, không bí mật): mọi bản build từ 0.9.0 cùng chữ ký nên cài đè được, giữ lịch sử,
    // preset, ghép nối. Bản 0.8.1 trở về trước ký bằng khoá ngẫu nhiên của máy build nên phải gỡ một lần.
    signingConfigs {
        getByName("debug") {
            storeFile = file("beautyhdr-debug.keystore")
            storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging { jniLibs { useLegacyPackaging = true } } // nén thư viện .so → APK nhẹ hơn nhiều
    androidResources { noCompress += "onnx" }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(libs.opencv.android)
    implementation(libs.onnxruntime.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.compose.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.exifinterface)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
}
