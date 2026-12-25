plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // Unlike the README's `id("com.adkhambek.ktor.kit") version "<latest-version>"`, the
    // version is deliberately omitted: settings.gradle.kts supplies it from the root
    // build's VERSION_NAME. A real build needs the explicit version.
    id("com.adkhambek.ktor.kit")
}

kotlin {
    jvmToolchain(21)
}

// Note: no explicit KtorKIT runtime dependency. The Gradle plugin is responsible for
// adding it to the main source set — that is precisely what this build verifies.
dependencies {
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnitPlatform()
}
