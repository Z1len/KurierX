pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "KurierX"
include(":app")

// Opt in only when building the separate, offline portal test APK.
if (providers.gradleProperty("portalPreview").isPresent) include(":portal-preview")
