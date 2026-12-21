pluginManagement {
    repositories {
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // The Jitsi Meet SDK of the video module, and the React Native modules it is built with.
        maven("https://raw.githubusercontent.com/jitsi/jitsi-maven-repository/master/releases") {
            content {
                includeGroup("org.jitsi")
                includeGroup("org.jitsi.react")
                includeVersionByRegex("com\\.facebook\\.react", ".*", ".*-jitsi-.*")
            }
        }
    }
}

rootProject.name = "rxscale-patient-android"

include(":core")
include(":ui")
include(":scheduling")
include(":video")
include(":questionnaire")
include(":chat")
include(":storefront")
