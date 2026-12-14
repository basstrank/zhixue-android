plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "asia.iceleo.study.core.designsystem"
    buildFeatures.compose = true
}

dependencies {
    api(platform("androidx.compose:compose-bom:2025.04.01"))
    api("androidx.compose.material3:material3")
    api("androidx.compose.material:material-icons-core:1.7.8")
}
