plugins {
    kotlin("multiplatform") version "2.4.21"
    id("com.android.kotlin.multiplatform.library") version "9.2.0" apply false
}

val androidEnabled = providers.gradleProperty("android").map(String::toBoolean).getOrElse(false)
if (androidEnabled) apply(plugin = "com.android.kotlin.multiplatform.library")

kotlin {
    jvmToolchain(17)
    jvm()
    if (androidEnabled) {
        extensions.configure<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>("android") {
            namespace = "example.consumer"
            compileSdk = 36
            minSdk = 26
            withDeviceTest {
                instrumentationRunner = "example.consumer.ReleaseInstrumentation"
            }
        }
    }
    sourceSets.commonMain.dependencies {
        implementation("jp.ydog.herdr-kt:herdr-kt:${providers.gradleProperty("releaseVersion").getOrElse("0.1.0-SNAPSHOT")}")
    }
    sourceSets.jvmMain.dependencies {
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    }
    if (androidEnabled) {
        sourceSets.getByName("androidDeviceTest").dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
    }
}

if (androidEnabled) {
    tasks.register("verifyAndroidArtifact") {
        doLast {
            val artifacts = configurations.getByName("androidCompileClasspath").incoming.artifacts.artifacts
            val sdk = artifacts.filter {
                val component = it.id.componentIdentifier
                component is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                    component.group == "jp.ydog.herdr-kt"
            }
            check(sdk.any {
                val component = it.id.componentIdentifier as org.gradle.api.artifacts.component.ModuleComponentIdentifier
                component.module == "herdr-kt-android" && it.file.extension == "aar" &&
                    it.variant.attributes.getAttribute(org.gradle.api.attributes.Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java)) == "androidJvm"
            }) { "Android consumer did not resolve the herdr-kt-android AAR with an Android variant: $sdk" }
        }
    }
}

tasks.register<Sync>("usageSampleDistribution") {
    val target = kotlin.targets.getByName<org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget>("jvm")
    val compilation = target.compilations.getByName("main")
    dependsOn(compilation.compileTaskProvider)
    from(compilation.output.allOutputs) { into("classes") }
    from(compilation.runtimeDependencyFiles) { into("lib") }
    into(layout.buildDirectory.dir("usage-sample"))
}

tasks.register<JavaExec>("runSample") {
    val target = kotlin.targets.getByName<org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget>("jvm")
    val compilation = target.compilations.getByName("main")
    dependsOn(compilation.compileTaskProvider)
    classpath = files(compilation.output.allOutputs, compilation.runtimeDependencyFiles)
    mainClass = "MainKt"
}
