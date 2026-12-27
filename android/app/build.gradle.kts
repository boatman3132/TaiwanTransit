import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 路網、時刻表等資料和 iOS 版共用同一份檔案（TaiwanTransit/Resources、Shared/Resources），
// 建置時複製成 assets，不另外存一份，兩個版本才不會各自過期。
val iosRoot: File = rootDir.parentFile
val sharedAssets = layout.buildDirectory.dir("generated/sharedAssets")

val syncSharedAssets by tasks.registering(Sync::class) {
    val resources = File(iosRoot, "TaiwanTransit/Resources")
    val shared = File(iosRoot, "Shared/Resources")
    doFirst {
        check(File(resources, "metro_network.json").exists() && File(shared, "bus_timetable.txt").exists()) {
            "找不到共用資料：android/ 要放在搭車通專案裡（需要 ../TaiwanTransit/Resources 與 ../Shared/Resources）"
        }
    }
    // TRTCAPI.plist（臺北捷運 API 帳密）不進版本控制，有才會包進 App
    from(resources) {
        include("*.json", "TRTCAPI.plist")
        // 公開發佈的安裝檔（tools/android-release/build.sh）不放帳密
        if (project.hasProperty("publicRelease")) exclude("TRTCAPI.plist")
    }
    from(shared) { include("bus_timetable.txt") }
    into(sharedAssets)
}

// 正式版簽章：android/keystore.properties（不進版本控制）；沒有這個檔案時用 debug 簽章，仍可安裝到自己的手機
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "com.louishsueh.taiwantransit"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.louishsueh.taiwantransit"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.0.3"
        // 只有繁體中文
        resourceConfigurations += listOf("zh-rTW")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            // 地圖元件每種處理器各約 13 MB；32 位元 x86 沒有手機在用
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
        )
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    sourceSets["main"].assets.srcDir(sharedAssets)

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // 測試樣本、內建資料都直接讀 iOS 專案的檔案
            it.systemProperty("transit.fixtures", File(iosRoot, "TaiwanTransitTests/Fixtures").absolutePath)
            it.systemProperty("transit.resources", File(iosRoot, "TaiwanTransit/Resources").absolutePath)
            it.systemProperty("transit.shared", File(iosRoot, "Shared/Resources").absolutePath)
            it.systemProperty("file.encoding", "UTF-8")
            it.maxHeapSize = "2g"
        }
    }
}

composeCompiler {
    stabilityConfigurationFile = rootProject.layout.projectDirectory.file("compose-stability.conf")
}

tasks.named("preBuild") { dependsOn(syncSharedAssets) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.customview:customview:1.1.0")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-process:2.8.6")
    implementation("androidx.lifecycle:lifecycle-service:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.work:work-runtime-ktx:2.9.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 地圖：MapLibre（免金鑰），12.x 用 OpenGL ES
    implementation("org.maplibre.gl:android-sdk:12.3.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // 要在手機／模擬器上跑的測試：小工具畫面、操作流程
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
