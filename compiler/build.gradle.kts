plugins {
    alias(libs.plugins.kotlin.jvm)
    id("publishing-convention")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi",
            "-opt-in=org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI",
            // We intentionally inspect only user-written declarations (e.g. to detect a
            // hand-rolled Impl), which is exactly what direct access provides.
            "-opt-in=org.jetbrains.kotlin.fir.declarations.DirectDeclarationsAccess",
            // The IR phase reports errors with a source location, which needs the message
            // collector itself; CompilerConfiguration.report has no location parameter.
            "-opt-in=org.jetbrains.kotlin.config.MessageCollectorAccess",
        )
    }
}

dependencies {
    compileOnly(libs.kotlin.compiler.embeddable)
}
