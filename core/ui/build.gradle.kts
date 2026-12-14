plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "asia.iceleo.study.core.ui"
    buildFeatures.compose = true
}

dependencies {
    api(project(":core:data"))
    api(project(":core:designsystem"))
}
