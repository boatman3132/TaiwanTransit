plugins {
    id("com.android.test")
    id("org.jetbrains.kotlin.android")
}

// 端對端操作測試：在自己的程序裡操作 App（同 iOS 的 TaiwanTransitUITests），每項測試都能把 App 關掉重開
android {
    namespace = "com.louishsueh.taiwantransit.uitest"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
        targetSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("junit:junit:4.13.2")
    implementation("androidx.test:runner:1.6.2")
    implementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
