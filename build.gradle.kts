plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

kotlin {
    jvmToolchain(17)
    jvm()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.coroutines.core)
            api(libs.serialization.json)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        jvmMain.dependencies {
            implementation(libs.jsch)
        }

        jvmTest.dependencies {
            implementation(kotlin("reflect"))
            implementation(libs.sshd.core)
        }
    }
}

ktlint {
    version.set(libs.versions.ktlint.engine)
}

tasks.named<dev.detekt.gradle.Detekt>("detekt") {
    setSource(fileTree("src") { include("**/*.kt") })
}

val rpcPython = providers.gradleProperty("rpcPython").orElse("python3")

val rpcCodegenTest =
    tasks.register<Exec>("rpcCodegenTest") {
        commandLine(rpcPython.get(), "-m", "unittest", "scripts.test_rpc_codegen")
    }

val verifyRpcContracts =
    tasks.register<Exec>("verifyRpcContracts") {
        commandLine(
            rpcPython.get(),
            "scripts/rpc_codegen.py",
            "--check",
            "--kotlin-output",
            "src/commonMain/kotlin/dev/herdr/sdk/rpc/generated/TemplatesRpc.kt",
        )
    }

tasks.named("check") {
    dependsOn(rpcCodegenTest, verifyRpcContracts)
}
