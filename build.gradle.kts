import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

kotlin {
    jvmToolchain(17)
    jvm()

    android {
        namespace = "dev.herdr.sdk"
        compileSdk = 36
        minSdk = 26
        withHostTest {}
    }

    applyDefaultHierarchyTemplate {
        common {
            group("jvmAndroid") {
                withJvm()
                withCompilations { it.target.platformType == KotlinPlatformType.androidJvm }
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.coroutines.core)
            api(libs.serialization.json)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        getByName("jvmAndroidMain").dependencies {
            implementation(libs.jsch)
        }

        getByName("jvmAndroidTest").dependencies {
            implementation(libs.sshd.core)
        }

        jvmTest.dependencies {
            implementation(kotlin("reflect"))
        }
    }
}

ktlint {
    version.set(libs.versions.ktlint.engine)
}

tasks.named<dev.detekt.gradle.Detekt>("detekt") {
    setSource(fileTree("src") { include("**/*.kt") })
    // Detekt's default config excludes only the standard test directory names such as jvmTest, so the shared
    // JVM/Android test directories need the same exclusion or style rules fire on test fixtures.
    exclude("**/jvmAndroidTest/**", "**/androidHostTest/**")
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
