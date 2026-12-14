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
        }
    }
    sourceSets.commonMain.dependencies {
        implementation("jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT")
    }
}

tasks.register<JavaExec>("runSample") {
    val target = kotlin.targets.getByName<org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget>("jvm")
    val compilation = target.compilations.getByName("main")
    dependsOn(compilation.compileTaskProvider)
    classpath = files(compilation.output.allOutputs, compilation.runtimeDependencyFiles)
    mainClass = "MainKt"
}
