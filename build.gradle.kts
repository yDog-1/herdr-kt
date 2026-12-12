plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

kotlin {
    jvmToolchain(17)
    jvm()

    sourceSets {
        jvmMain.dependencies {
            implementation(libs.coroutines.core)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        jvmTest.dependencies {
            implementation(libs.serialization.json)
        }
    }
}

ktlint {
    version.set(libs.versions.ktlint.engine)
}

tasks.named<dev.detekt.gradle.Detekt>("detekt") {
    setSource(fileTree("src") { include("**/*.kt") })
}
