// Standalone build on purpose: it consumes KtorKIT the way a real user does, from a
// repository, rather than as a project dependency. Run `publishToMavenLocal` in the root
// build first. Deliberately NOT included in the root settings.gradle.kts.
rootProject.name = "kmp-consumer"

pluginManagement {
    // Track whatever VERSION_NAME the root build is on, so this always exercises the
    // version just published locally. Hardcoding it meant that after a version bump the
    // plugin resolved the previous release from Maven Central and silently tested that
    // instead.
    //
    // The root build reads VERSION_NAME as a Gradle property, so -PVERSION_NAME=... and
    // ORG_GRADLE_PROJECT_VERSION_NAME override its gradle.properties. Honour the same
    // overrides here (pass the same -P to this build), and only then fall back to the file.
    val ktorkitVersion: String = providers.gradleProperty("VERSION_NAME").orNull
        ?: java.util.Properties().run {
            File(settingsDir, "../../gradle.properties").inputStream().use { load(it) }
            requireNotNull(getProperty("VERSION_NAME")) {
                "VERSION_NAME not found in ../../gradle.properties"
            }
        }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.adkhambek.ktor.kit") useVersion(ktorkitVersion)
        }
    }
    repositories {
        // KtorKIT itself may come from Maven local only. With a plain mavenLocal() first,
        // a missing or failed publishToMavenLocal fell through to the release on Maven
        // Central and the build went green without testing the working tree.
        exclusiveContent {
            forRepository { mavenLocal() }
            filter { includeGroup("com.adkhambek.ktor.kit") }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        // Same pin as above, for the runtime and compiler artifacts the plugin adds.
        exclusiveContent {
            forRepository { mavenLocal() }
            filter { includeGroup("com.adkhambek.ktor.kit") }
        }
        mavenCentral()
    }
    // Kotlin, Ktor and coroutines versions come from the root catalog, so a bump there
    // cannot leave this build compiling against a combination the library was not built for.
    versionCatalogs {
        create("libs") {
            from(files("../../gradle/libs.versions.toml"))
        }
    }
}
