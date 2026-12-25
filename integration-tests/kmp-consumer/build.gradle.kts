plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    // Unlike the README's `id("com.adkhambek.ktor.kit") version "<latest-version>"`, the
    // version is deliberately omitted: settings.gradle.kts supplies it from the root
    // build's VERSION_NAME. A real build needs the explicit version.
    id("com.adkhambek.ktor.kit")
}

kotlin {
    jvmToolchain(21)
    jvm()
    js(IR) { nodejs() }

    sourceSets {
        // Note: no explicit KtorKIT runtime dependency. The Gradle plugin is responsible
        // for adding it to commonMain — that is precisely what this build verifies.
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
