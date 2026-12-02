pluginManagement {
    repositories {
        google()
        if (providers.gradleProperty("useMavenCentralMirror").orNull == "true") {
            maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        } else {
            mavenCentral()
        }
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (providers.gradleProperty("useMavenCentralMirror").orNull == "true") {
            maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        } else {
            mavenCentral()
        }
    }
}
rootProject.name = "SoftEtherGate"
include(":app")
