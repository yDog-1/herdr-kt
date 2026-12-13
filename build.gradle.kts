plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

kotlin {
    jvmToolchain(17)
    jvm()

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        jvmTest.dependencies {
            implementation(libs.serialization.json)
        }
    }
}

// The pinned-Core conformance tests need HERDR_CORE_BIN and a real process, so
// they stay out of the default check. CI must run jvmCoreTest in its integration job.
tasks.named<Test>("jvmTest") {
    filter {
        excludeTestsMatching("dev.herdr.sdk.conformance.*")
        isFailOnNoMatchingTests = false
    }
}

tasks.register<Test>("jvmCoreTest") {
    val jvmTest = tasks.named<Test>("jvmTest").get()
    testClassesDirs = jvmTest.testClassesDirs
    classpath = jvmTest.classpath
    filter {
        includeTestsMatching("dev.herdr.sdk.conformance.*")
    }
    environment("HERDR_CORE_BIN", providers.environmentVariable("HERDR_CORE_BIN").getOrElse(""))
}

ktlint {
    version.set(libs.versions.ktlint.engine)
}

tasks.named<dev.detekt.gradle.Detekt>("detekt") {
    setSource(fileTree("src") { include("**/*.kt") })
}
