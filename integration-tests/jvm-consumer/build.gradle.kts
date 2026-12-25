import java.util.zip.ZipFile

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
val proguard = configurations.create("proguard")

dependencies {
    // In main, not test: the ProGuard smoke program under src/main drives a MockEngine.
    implementation(libs.ktor.client.mock)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
    proguard(libs.proguard.base)
}

tasks.test {
    useJUnitPlatform()
}

// ---- ProGuard smoke test -------------------------------------------------------------
// Shrinks and obfuscates src/main together with its whole runtime classpath, then runs
// the result. It applies the rules libraries ship under META-INF/proguard/ (KtorKIT's
// runtime among them), the way R8 and the Android Gradle Plugin do, plus
// src/proguard/smoke.pro, which keeps nothing but the entry point.

abstract class ProguardJar : DefaultTask() {
    @get:Classpath abstract val proguardClasspath: ConfigurableFileCollection
    @get:Classpath abstract val programClasspath: ConfigurableFileCollection
    @get:InputFile abstract val applicationRules: RegularFileProperty
    @get:Internal abstract val javaHome: Property<String>
    @get:OutputDirectory abstract val workDir: DirectoryProperty
    @get:Inject abstract val execOperations: ExecOperations

    @TaskAction
    fun run() {
        val work = workDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val outJar = File(work, "smoke-min.jar")
        val mapping = File(work, "mapping.txt")

        // Consumer rules shipped inside the jars on the classpath.
        val shippedRules = programClasspath.files.filter { it.isFile }.flatMap { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence()
                    .filter { it.name.startsWith("META-INF/proguard/") && it.name.endsWith(".pro") }
                    .map { entry ->
                        File(work, "rules/${jar.nameWithoutExtension}/${entry.name.substringAfterLast('/')}").apply {
                            parentFile.mkdirs()
                            writeBytes(zip.getInputStream(entry).use { it.readBytes() })
                        }
                    }
                    .toList()
            }
        }
        check(shippedRules.any { it.name == "ktorkit.pro" }) {
            "The KtorKIT runtime jar ships no META-INF/proguard/ktorkit.pro"
        }

        val config = File(work, "proguard.pro")
        config.writeText(buildString {
            val filter = "(!META-INF/MANIFEST.MF,!META-INF/versions/**,!META-INF/proguard/**,!**/module-info.class)"
            programClasspath.files.filter { it.exists() }.forEach { appendLine("-injars '$it'$filter") }
            appendLine("-outjars '$outJar'")
            File(javaHome.get(), "jmods").listFiles { f -> f.extension == "jmod" }.orEmpty().sorted().forEach {
                appendLine("-libraryjars '$it'(!**.jar;!module-info.class)")
            }
            appendLine("-printmapping '$mapping'")
            (shippedRules + applicationRules.get().asFile).forEach { appendLine("-include '$it'") }
        })

        execOperations.javaexec {
            executable = File(javaHome.get(), "bin/java").path
            classpath = proguardClasspath
            mainClass.set("proguard.ProGuard")
            args("@$config")
        }

        // Guard against a vacuous pass: the runtime must really have been renamed.
        check(mapping.readLines().none { it.startsWith("com.adkhambek.ktor.kit.RequestBuilder -> com.adkhambek.ktor.kit.RequestBuilder:") }) {
            "ProGuard did not obfuscate the KtorKIT runtime; the smoke test would prove nothing"
        }
    }
}

val toolchainHome = javaToolchains.launcherFor(java.toolchain)
    .map { it.metadata.installationPath.asFile.absolutePath }

val proguardJar = tasks.register<ProguardJar>("proguardJar") {
    proguardClasspath.from(proguard)
    programClasspath.from(sourceSets.main.map { it.output }, configurations.runtimeClasspath)
    applicationRules.set(layout.projectDirectory.file("src/proguard/smoke.pro"))
    javaHome.set(toolchainHome)
    workDir.set(layout.buildDirectory.dir("proguard"))
}

val proguardSmokeTest = tasks.register<JavaExec>("proguardSmokeTest") {
    description = "Runs the smoke program from the shrunk and obfuscated jar."
    group = "verification"
    classpath(proguardJar.map { it.workDir.file("smoke-min.jar") })
    mainClass.set("smoke.SmokeKt")
}

tasks.check {
    dependsOn(proguardSmokeTest)
}
