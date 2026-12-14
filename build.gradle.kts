import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

plugins {
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.dokka)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
    `maven-publish`
}

val androidEnabled = providers.gradleProperty("android").map(String::toBoolean).getOrElse(false)
if (androidEnabled) apply(plugin = "com.android.kotlin.multiplatform.library")

group = "jp.ydog.herdr-kt"
version = "0.1.0-SNAPSHOT"

providers.gradleProperty("releaseBuildDir").orNull?.let { layout.buildDirectory.set(file(it)) }
publishing {
    providers.gradleProperty("releaseRepository").orNull?.let { repositoryPath ->
        repositories {
            maven {
                name = "releaseTest"
                url = uri(file(repositoryPath))
            }
        }
    }
}

@OptIn(ExperimentalKotlinGradlePluginApi::class)
kotlin {
    jvmToolchain(17)
    jvm()

    if (androidEnabled) {
        extensions.configure<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>("android") {
            namespace = "jp.ydog.herdr.kt"
            compileSdk = 36
            minSdk = 26
            withHostTest {}
            withDeviceTest {
                instrumentationRunner = "jp.ydog.herdr.kt.AndroidSshInstrumentation"
            }
        }
    }

    applyDefaultHierarchyTemplate {
        common {
            group("jvmAndroid") {
                withJvm()
                withCompilations { it.target.platformType == KotlinPlatformType.androidJvm && it.name != "deviceTest" }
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

// Render one JVM reference, including the common and JVM/Android shared sources.
// Dokka 2.1.0 generates invalid Inheritors anchors between these source sets.
dokka {
    val shared = listOf("commonMain", "jvmAndroidMain")
    dokkaSourceSets.configureEach {
        if (name in shared) suppress.set(true)
    }
    dokkaSourceSets.named("jvmMain") {
        dependentSourceSets.clear()
        for (sourceSet in shared) {
            sourceRoots.from(kotlin.sourceSets.named(sourceSet).map { it.kotlin.srcDirs })
        }
        reportUndocumented.set(providers.gradleProperty("docsReportUndocumented").map(String::toBoolean).orElse(false))
    }
}

// The pinned-Core conformance tests need HERDR_CORE_BIN and a real process, so
// they stay out of the default check and fail rather than skip when it is unset.
tasks.named<Test>("jvmTest") {
    doFirst { systemProperty("herdr.test.classpath", classpath.asPath) }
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
        includeTestsMatching("jp.ydog.herdr.kt.protocol.BinaryFrameCodecTest")
    }
    environment("HERDR_CORE_BIN", providers.environmentVariable("HERDR_CORE_BIN").getOrElse(""))
}

ktlint {
    version.set(libs.versions.ktlint.engine)
}

tasks.named<dev.detekt.gradle.Detekt>("detekt") {
    setSource(fileTree("src") { include("**/*.kt") })
    exclude("**/jvmAndroidTest/**", "**/androidHostTest/**", "**/androidDeviceTest/**")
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
