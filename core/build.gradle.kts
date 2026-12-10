plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.nightowl.core"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api("androidx.core:core-ktx:1.16.0")
    api("androidx.media3:media3-exoplayer:1.7.1")
    api("androidx.media3:media3-session:1.7.1")
    api("androidx.media3:media3-datasource:1.7.1")
    api("androidx.media3:media3-database:1.7.1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
