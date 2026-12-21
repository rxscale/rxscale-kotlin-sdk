import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.maven.publish)
}

group = providers.gradleProperty("GROUP").get()
version = providers.gradleProperty("VERSION_NAME").get()

android {
    namespace = "com.rxscale.patient.core"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        buildConfigField("String", "SDK_VERSION", "\"$version\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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

dependencies {
    api(libs.androidx.annotation)
    api(libs.kotlinx.serialization.json)
    // The foreground flow and the polling helpers the feature modules share are Flows.
    api(libs.kotlinx.coroutines.core)
    // Whether the app is in the foreground, for every module that polls.
    api(libs.androidx.lifecycle.process)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
