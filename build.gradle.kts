import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication

plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.maven.publish) apply false
    alias(libs.plugins.dokka) apply false
}

// A test that hangs fails its module's test task after 10 minutes, which names the task, instead
// of running on until the build is stopped. The slowest test task takes under two minutes.
subprojects {
    tasks.withType<Test>().configureEach {
        timeout.set(java.time.Duration.ofMinutes(10))
    }
}

// What each module's page on Maven Central says about it.
val moduleDescriptions = mapOf(
    "core" to "RxScale, its configuration, token handling, errors and logging. No UI dependencies.",
    "ui" to "The Compose theme the RxScale patient SDK's screens share.",
    "scheduling" to "Appointment booking without UI: appointment types, free slots, hold, confirm, cancel, rebook and join.",
    "video" to "The video consultation as a Jetpack Compose screen, and the on-demand waiting room.",
    "questionnaire" to "RxScale questionnaires as a Jetpack Compose screen, and without UI.",
    "chat" to "The chat between a patient and their doctor as a Jetpack Compose screen, and without UI.",
    "storefront" to "Requests for a doctor's review through a storefront, as a Jetpack Compose flow and without UI.",
)

// Every module is published as com.rxscale.patient:<module>:<VERSION_NAME>, with its sources and
// Javadoc, signed, through the Maven Central Portal (./gradlew publishToMavenCentral).
subprojects {
    pluginManager.withPlugin("com.vanniktech.maven.publish.base") {
        pluginManager.apply("org.jetbrains.dokka")
        val javadocJar = tasks.register<Jar>("dokkaJavadocJar") {
            description = "The module's API documentation, generated from its KDoc, as the Javadoc JAR."
            archiveClassifier.set("javadoc")
            from(tasks.named("dokkaGeneratePublicationHtml"))
        }
        // ui has no API for apps, so Dokka documents nothing in it: its Javadoc JAR carries a README
        // that says so, rather than no file at all.
        if (project.name == "ui") {
            val readmeText = "RxScale Patient SDK: ui\n\n${moduleDescriptions.getValue("ui")} It has no API for " +
                "apps: you set your theme with RxTheme in com.rxscale.patient:core, whose Javadoc documents it.\n\n" +
                "https://github.com/rxscale/rxscale-kotlin-sdk\n"
            val readme = tasks.register("javadocReadme") {
                description = "Writes the README of the module's Javadoc JAR."
                val readmeDir = layout.buildDirectory.dir("javadoc-readme")
                inputs.property("text", readmeText)
                outputs.dir(readmeDir)
                doLast {
                    readmeDir.get().file("README.txt").asFile.writeText(readmeText)
                }
            }
            javadocJar.configure {
                from(readme)
            }
        }
        extensions.configure<PublishingExtension> {
            publications.withType<MavenPublication>().configureEach {
                artifact(javadocJar)
                // Every dependency in the POM names the version the release build resolved, also
                // one whose version comes from a BOM.
                versionMapping {
                    allVariants {
                        fromResolutionOf("releaseRuntimeClasspath")
                    }
                }
            }
        }
        extensions.configure<MavenPublishBaseExtension> {
            configure(AndroidSingleVariantLibrary(variant = "release", sourcesJar = true, publishJavadocJar = false))
            publishToMavenCentral(automaticRelease = true)
            // Maven Central takes only signed artifacts; without a key (a fork's local publish, say)
            // nothing is signed, and Central would refuse the upload.
            if (providers.gradleProperty("signingInMemoryKey").isPresent) {
                signAllPublications()
            }
            coordinates(
                providers.gradleProperty("GROUP").get(),
                project.name,
                providers.gradleProperty("VERSION_NAME").get(),
            )
            pom {
                name.set("RxScale Patient SDK: ${project.name}")
                description.set(moduleDescriptions.getValue(project.name))
                url.set("https://github.com/rxscale/rxscale-kotlin-sdk")
                inceptionYear.set("2026")
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer {
                        id.set("rxscale")
                        name.set("RxScale")
                        url.set("https://rxscale.com")
                    }
                }
                scm {
                    url.set("https://github.com/rxscale/rxscale-kotlin-sdk")
                    connection.set("scm:git:https://github.com/rxscale/rxscale-kotlin-sdk.git")
                    developerConnection.set("scm:git:ssh://git@github.com/rxscale/rxscale-kotlin-sdk.git")
                }
            }
        }
    }
}
