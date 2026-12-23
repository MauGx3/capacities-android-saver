import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

apply(plugin = "org.jetbrains.kotlin.jvm")
apply(plugin = "org.jetbrains.kotlin.plugin.serialization")
apply(plugin = "java-library")

configure<JavaPluginExtension> {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

dependencies {
    "api"("com.squareup.okhttp3:okhttp:5.1.0")
    "api"("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    "implementation"("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    "testImplementation"("junit:junit:4.13.2")
    "testImplementation"("com.squareup.okhttp3:mockwebserver3:5.1.0")
}

tasks.withType<Test>().configureEach {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
