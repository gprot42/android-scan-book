import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version comes from version.md at the repo root: first MAJOR.MINOR.PATCH found.
val appVersion: String = rootProject.file("version.md").readText()
    .let { Regex("""\b(\d+)\.(\d+)\.(\d+)\b""").find(it) }
    ?.value ?: error("version.md must contain a version like 1.2.3")
val appVersionCode: Int = appVersion.split('.').map(String::toInt)
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

android {
    namespace = "dev.scanbook"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.scanbook"
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        // x86_64 is only for emulators; every supported phone is arm64.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

/** Fetches the offline speech model (Apache 2.0) once, checks its hash, and unpacks it into the assets. */
abstract class SpeechModelTask : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Internal abstract val zipFile: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations
    @get:Inject abstract val archives: ArchiveOperations

    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction fun run() {
        val zip = zipFile.get().asFile
        if (!zip.exists() || hash(zip) != sha256.get()) {
            zip.parentFile.mkdirs()
            logger.lifecycle("Downloading speech model (40 MB)...")
            URI(url.get()).toURL().openStream().use { i -> zip.outputStream().use { i.copyTo(it) } }
            val got = hash(zip)
            check(got == sha256.get()) { "Speech model hash mismatch: $got" }
        }
        fs.sync {
            from(archives.zipTree(zip)) {
                eachFile { path = "speech-model/" + path.substringAfter('/') }
                includeEmptyDirs = false
            }
            into(outputDir)
        }
    }
}

val speechModel = tasks.register<SpeechModelTask>("speechModel") {
    url.set("https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip")
    sha256.set("30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498")
    zipFile.set(rootProject.layout.projectDirectory.file(".model-cache/vosk-model-small-en-us-0.15.zip"))
}
androidComponents.onVariants { v ->
    v.sources.assets?.addGeneratedSourceDirectory(speechModel, SpeechModelTask::outputDir)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.01.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")

    val camerax = "1.6.2"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
}
