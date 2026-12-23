plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.local.filemanager"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.local.filemanager"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "0.7.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            ndk {
                abiFilters += listOf("armeabi-v7a", "arm64-v8a")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        // 单元测试跑在 JVM 上，android.util.Log 需要返回默认值而不是抛异常
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // 覆盖 libvlc-all 传递引入的旧版 fragment，满足 ActivityResult Lint 检查
    implementation("androidx.fragment:fragment:1.8.5")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("org.videolan.android:libvlc-all:3.6.0")

    // 局域网文件共享（HTTP + WebSocket 单端口服务）
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}
