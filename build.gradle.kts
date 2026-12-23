import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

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
version = providers.gradleProperty("releaseVersion").getOrElse("0.1.0-SNAPSHOT")

providers.gradleProperty("releaseBuildDir").orNull?.let { layout.buildDirectory.set(file(it)) }
val releaseDocs = providers.gradleProperty("releaseDocs").map(String::toBoolean).getOrElse(false)

tasks
    .withType<Zip>()
    .matching {
        it is Jar || it.name.endsWith("sourcesJar", ignoreCase = true)
    }.configureEach {
        from(rootProject.files("LICENSE", "NOTICE")) {
            into("META-INF")
        }
    }

if (androidEnabled) {
    extensions.configure<com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension> {
        onVariants { variant ->
            val notices =
                tasks.register<AarNotices>("add${variant.name.replaceFirstChar { it.uppercase() }}AarNotices") {
                    licenseFiles.from(rootProject.files("LICENSE", "NOTICE"))
                }
            variant.artifacts
                .use(notices)
                .wiredWithFiles(AarNotices::inputArchive, AarNotices::outputArchive)
                .toTransform(com.android.build.api.artifact.SingleArtifact.AAR)
        }
    }
}
dokka {
    pluginsConfiguration.html {
        templatesDir.set(layout.projectDirectory.dir("gradle/api-docs/templates"))
        customStyleSheets.from(layout.projectDirectory.file("gradle/api-docs/reference.css"))
    }
}

val releaseJavadoc =
    tasks.register<Jar>("releaseJavadocJar") {
        archiveClassifier.set("javadoc")
        from(tasks.named("dokkaGeneratePublicationHtml")) {
            include("index.html", "herdr-kt/**/*.html", "herdr-kt/package-list", "styles/reference.css")
            includeEmptyDirs = false
        }
    }

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("herdr-kt")
            description.set("Unofficial Kotlin SDK for Herdr-core.")
            url.set("https://github.com/yDog-1/herdr-kt")
            licenses {
                license {
                    name.set("Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                }
            }
            scm {
                url.set("https://github.com/yDog-1/herdr-kt")
                connection.set("scm:git:https://github.com/yDog-1/herdr-kt.git")
                developerConnection.set("scm:git:ssh://git@github.com/yDog-1/herdr-kt.git")
            }
            developers {
                developer {
                    id.set("yDog-1")
                    name.set("yDog")
                    url.set("https://github.com/yDog-1")
                }
            }
        }
        if (releaseDocs) artifact(releaseJavadoc)
    }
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

if (!androidEnabled) {
    tasks.named<org.gradle.jvm.tasks.Jar>("sourcesJar") {
        from(kotlin.sourceSets.getByName("commonMain").kotlin) { into("commonMain") }
    }
}

// The pinned-Core conformance tests need HERDR_CORE_BIN and a real process, so
// they stay out of the default check and fail rather than skip when it is unset.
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

val verifyPreviewRpcContracts =
    tasks.register<Exec>("verifyPreviewRpcContracts") {
        commandLine(rpcPython.get(), "scripts/rpc_codegen.py", "--preview", "--check")
    }

val checkLayerDependencies =
    tasks.register<Exec>("checkLayerDependencies") {
        commandLine(rpcPython.get(), "-m", "unittest", "scripts.test_layer_dependencies")
    }

tasks.named("check") {
    dependsOn(checkLayerDependencies, rpcCodegenTest, verifyRpcContracts, verifyPreviewRpcContracts)
}

abstract class AarNotices : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputArchive: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val licenseFiles: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputArchive: RegularFileProperty

    @TaskAction
    fun addNotices() {
        ZipFile(inputArchive.get().asFile).use { input ->
            ZipOutputStream(outputArchive.get().asFile.outputStream()).use { output ->
                input.entries().asSequence().forEach { entry ->
                    require(entry.name != "LICENSE" && entry.name != "NOTICE") { "AAR already contains ${entry.name}" }
                    output.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                    input.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
                licenseFiles.files.sortedBy { it.name }.forEach { file ->
                    output.putNextEntry(ZipEntry(file.name).apply { time = 0L })
                    file.inputStream().use { it.copyTo(output) }
                    output.closeEntry()
                }
            }
        }
    }
}
