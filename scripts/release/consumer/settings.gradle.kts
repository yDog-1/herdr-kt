pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("releaseRepository").get()) } }
            filter { includeGroup("jp.ydog.herdr-kt") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "release-consumer"
