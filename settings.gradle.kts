import java.util.Properties

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

rootProject.name = "share-to-capacities"

// :app needs the Android SDK. Without one, only :core is configured, so its tests run anywhere
// and no Android artifact is resolved. -PincludeApp=true|false overrides the detection.
val localProperties = Properties().apply {
    val file = rootDir.resolve("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val includeApp = providers.gradleProperty("includeApp").orNull?.toBoolean()
    ?: (System.getenv("ANDROID_HOME") != null ||
        System.getenv("ANDROID_SDK_ROOT") != null ||
        localProperties.containsKey("sdk.dir"))

include(":core")
if (includeApp) include(":app")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        if (includeApp) google()
    }
}
