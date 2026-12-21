import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.maven.publish)
}

group = providers.gradleProperty("GROUP").get()
version = providers.gradleProperty("VERSION_NAME").get()

android {
    namespace = "com.rxscale.patient.video"
    compileSdk = 36
    resourcePrefix = "rx_video_"

    defaultConfig {
        minSdk = 26
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        // Dependency upgrades are deliberate: the build is pinned to Gradle 8.14 and the plugin line that runs on it.
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
        optIn.add("com.rxscale.patient.core.RxScaleInternalApi")
    }
}

// The screenshot tests compare against the images in src/test/snapshots on every `./gradlew test`
// (roborazzi.test.verify in gradle.properties). After a deliberate change to the screens, record
// new images with `./gradlew :video:recordRoborazziDebug` and commit them.
roborazzi {
    outputDir.set(file("src/test/snapshots"))
}

dependencies {
    api(project(":core"))
    api(project(":ui"))
    // The waiting room's status updates are a Flow.
    api(libs.kotlinx.coroutines.core)
    implementation(libs.jitsi.meet.sdk)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.localbroadcastmanager)
    implementation(libs.androidx.startup.runtime)
    implementation(libs.timber)
    // The versions of the Compose libraries, also in the published POM.
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
}
