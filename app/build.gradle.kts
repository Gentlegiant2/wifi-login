plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = System.getenv("BUILD_NUMBER")?.toInt() ?: 1

android {
    namespace = "com.gentlegiant2.wifilogin"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.gentlegiant2.wifilogin"
        minSdk = 31
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.$buildNumber"
    }
    signingConfigs {
        // Throwaway test key, public on purpose. Replace with repo secrets before sharing the app.
        create("release") {
            storeFile = file("test-key.p12")
            storePassword = "android"
            keyAlias = "app"
            keyPassword = "android"
        }
    }
    buildTypes { release { signingConfig = signingConfigs.getByName("release") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

// Only for the unit tests; the app itself has no libraries.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
