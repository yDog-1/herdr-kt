plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

// Recorded by BUILD-01: the coordinates the project owner chose. Nothing is
// published yet and no repository is configured; RELEASE-02 owns publication.
group = "jp.ydog.herdr-kt"
version = "0.1.0-SNAPSHOT"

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

// The pinned-Core conformance tests need HERDR_CORE_BIN and a real process, so
// they stay out of the default check and fail rather than skip when it is unset.
// No CI job runs jvmCoreTest yet; the README documents the local invocation.
tasks.named<Test>("jvmTest") {
    filter {
        excludeTestsMatching("jp.ydog.herdr.kt.conformance.*")
        isFailOnNoMatchingTests = false
    }
}

tasks.register<Test>("jvmCoreTest") {
    val jvmTest = tasks.named<Test>("jvmTest").get()
    testClassesDirs = jvmTest.testClassesDirs
    classpath = jvmTest.classpath
    filter {
        includeTestsMatching("jp.ydog.herdr.kt.conformance.*")
    }
    environment("HERDR_CORE_BIN", providers.environmentVariable("HERDR_CORE_BIN").getOrElse(""))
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
            "src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt",
        )
    }

tasks.named("check") {
    dependsOn(rpcCodegenTest, verifyRpcContracts)
}
