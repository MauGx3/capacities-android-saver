// All build plugins go on one classpath here, so that the Kotlin and Android plugins can see each
// other. The Android ones are added only when :app is part of the build (see settings.gradle.kts).
buildscript {
    val withApp = findProject(":app") != null
    repositories {
        mavenCentral()
        gradlePluginPortal()
        if (withApp) google()
    }
    dependencies {
        val kotlin = "2.2.21"
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlin")
        classpath("org.jetbrains.kotlin:kotlin-serialization:$kotlin")
        if (withApp) {
            classpath("com.android.tools.build:gradle:8.13.2")
            classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$kotlin")
        }
    }
}
