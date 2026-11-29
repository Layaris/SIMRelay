pluginManagement {
    repositories {
        google()
        // Mirror Google di Maven Central (meno soggetto a limiti di frequenza)
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Mirror Google di Maven Central (meno soggetto a limiti di frequenza)
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}
rootProject.name = "SimRelay"
include(":privileged")
include(":poc")
