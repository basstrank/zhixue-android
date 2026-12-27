import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

val releaseProperties = Properties().apply {
    providers.fileContents(rootProject.layout.projectDirectory.file("local.properties"))
        .asText.orNull?.let { load(it.reader()) }
}
val releaseSigningKeys = mapOf(
    "ZHIXUE_RELEASE_STORE_FILE" to "zhixue.release.storeFile",
    "ZHIXUE_RELEASE_STORE_PASSWORD" to "zhixue.release.storePassword",
    "ZHIXUE_RELEASE_KEY_ALIAS" to "zhixue.release.keyAlias",
    "ZHIXUE_RELEASE_KEY_PASSWORD" to "zhixue.release.keyPassword",
)
val releaseSigningValues = releaseSigningKeys.mapValues { (environment, property) ->
    providers.environmentVariable(environment).orNull?.takeUnless(String::isBlank)
        ?: releaseProperties.getProperty(property)?.takeUnless(String::isBlank)
}
val updateSigningSha256 = (providers.environmentVariable("ZHIXUE_UPDATE_SIGNER_SHA256").orNull
    ?: releaseProperties.getProperty("zhixue.update.signerSha256")).orEmpty().trim().lowercase()
require(updateSigningSha256.isEmpty() || updateSigningSha256.matches(Regex("[0-9a-f]{64}"))) {
    "ZHIXUE_UPDATE_SIGNER_SHA256 must be a SHA-256 certificate fingerprint in hexadecimal."
}
val missingReleaseSigningKeys = releaseSigningValues.filterValues { it == null }.keys
val releaseSigningProblems = buildList {
    if (missingReleaseSigningKeys.isNotEmpty()) {
        add("missing " + missingReleaseSigningKeys.joinToString { "$it (${releaseSigningKeys.getValue(it)})" })
    }
    if (updateSigningSha256.isEmpty()) {
        add("missing ZHIXUE_UPDATE_SIGNER_SHA256 (zhixue.update.signerSha256)")
    }
}
val validateReleaseSigning = tasks.register("validateZhixueReleaseSigning") {
    doLast {
        if (releaseSigningProblems.isNotEmpty()) {
            throw GradleException(
                "Zhixue release signing is not ready: ${releaseSigningProblems.joinToString("; ")}",
            )
        }
    }
}
tasks.configureEach {
    if (name == "packageRelease" || name == "packageReleaseBundle") {
        dependsOn(validateReleaseSigning)
    }
}

android {
    namespace = "asia.iceleo.study"
    compileSdk = 35

    defaultConfig {
        applicationId = "asia.iceleo.study"
        minSdk = 26
        targetSdk = 35
        versionCode = 30
        versionName = "0.2.15"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (missingReleaseSigningKeys.isEmpty()) {
            create("release") {
                storeFile = rootProject.file(requireNotNull(releaseSigningValues.getValue("ZHIXUE_RELEASE_STORE_FILE")))
                storePassword = releaseSigningValues.getValue("ZHIXUE_RELEASE_STORE_PASSWORD")
                keyAlias = releaseSigningValues.getValue("ZHIXUE_RELEASE_KEY_ALIAS")
                keyPassword = releaseSigningValues.getValue("ZHIXUE_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Keep local Debug update checks working with the installed debug certificate.
            buildConfigField("String", "UPDATE_SIGNER_SHA256", "\"\"")
        }
        release {
            buildConfigField("String", "UPDATE_SIGNER_SHA256", "\"$updateSigningSha256\"")
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:database"))
    implementation(project(":core:ui"))
    implementation(project(":feature:account"))
    implementation(project(":feature:home"))
    implementation(project(":feature:learning"))
    implementation(project(":feature:task"))
    implementation(project(":feature:wallet"))
    implementation("com.google.dagger:hilt-android:2.56.2")
    ksp("com.google.dagger:hilt-compiler:2.56.2")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
