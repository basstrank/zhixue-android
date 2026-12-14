plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "asia.iceleo.study.feature.wallet"
    buildFeatures.compose = true
}

dependencies {
    implementation(project(":core:ui"))
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
}
