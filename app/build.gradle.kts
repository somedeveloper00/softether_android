import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.kotlin.kapt") version "2.0.21"
}

fun gitOutput(vararg args: String): String? = runCatching {
    val git = providers.exec {
        workingDir(rootProject.projectDir)
        commandLine("git", "--no-optional-locks", *args)
        isIgnoreExitValue = true
    }
    if (git.result.get().exitValue == 0) git.standardOutput.asText.get().trim() else null
}.getOrNull()

val buildCommit = gitOutput("rev-parse", "--short=12", "HEAD")
    ?.takeIf { it.matches(Regex("[0-9a-f]{12,64}")) }
val hasLocalChanges = buildCommit != null &&
    gitOutput("status", "--porcelain", "--untracked-files=normal")?.isNotEmpty() == true
val compactNative = providers.gradleProperty("compactNative").orNull == "true"
val nativeAssets = rootProject.layout.buildDirectory.dir("softether")
val compactAssets = rootProject.layout.buildDirectory.dir("softether-compact")

android {
    namespace = "org.softether.android"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    ndkPath = providers.gradleProperty("androidNdkPath").orNull
    externalNativeBuild.ndkBuild.path = file("src/main/jni/Android.mk")
    defaultConfig {
        applicationId = "com.saeedbarari.softethergate"
        minSdk = 29
        targetSdk = 35
        versionCode = 68
        versionName = "0.1.67"
        buildConfigField("String", "GIT_COMMIT", "\"" + buildCommit.orEmpty() + "\"")
        buildConfigField("boolean", "GIT_DIRTY", hasLocalChanges.toString())
        buildConfigField("boolean", "COMPACT_NATIVE", "false")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        debug { ndk.abiFilters.addAll(supportedAbis) }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (compactNative) {
                ndk.abiFilters.add("arm64-v8a")
                buildConfigField("boolean", "COMPACT_NATIVE", "true")
            } else {
                ndk.abiFilters.addAll(supportedAbis)
            }
        }
    }
    sourceSets[if (compactNative) "debug" else "main"].apply {
        jniLibs.srcDir(nativeAssets.map { it.dir("jniLibs") })
        assets.srcDir(nativeAssets.map { it.dir("assets") })
    }
    if (compactNative) sourceSets["release"].assets.srcDir(compactAssets)
}

androidComponents {
    onVariants(selector().withBuildType("release")) {
        it.packaging.dex.useLegacyPackaging.set(true)
        it.packaging.jniLibs.useLegacyPackaging.set(true)
    }
}

kotlin { jvmToolchain(21) }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.tukaani:xz:1.10")
    testImplementation("junit:junit:4.13.2")
}

// The native core, JNI adapter, and hamcore come from the same upstream release.
// The Kotlin JNI class retains upstream's package name to preserve its ABI.
val softEtherVersion = "5.2.5191"
val softEtherApks = mapOf(
    "arm64-v8a" to "2ebd6cdda04f90e64666b3bc3acf7c08782b601bdb3e1f9bb5d4741321a6ea4b",
    "armeabi-v7a" to "c7649df11433d3c49f5021f169478b65d79fab4e1acc7e5da2e14f6979119133",
    "x86_64" to "a89017e5b594ae1aff9bf8ac73c80958492545d8ba336a893bee166c28b27238",
)
val prepareSoftEther by tasks.registering {
    inputs.property("version", softEtherVersion)
    inputs.property("apkDigests", softEtherApks)
    outputs.dir(nativeAssets)
    doLast {
        val output = nativeAssets.get().asFile
        val downloads = rootProject.file(".downloads").apply { mkdirs() }
        val libraries = listOf("libsoftether.so", "libcedar.so", "libmayaqua.so")
        for ((abi, sha256) in softEtherApks) {
            val asset = "softether-vpnclient-android-$softEtherVersion-$abi.apk"
            val apk = downloads.resolve(asset)
            fun digest(file: File): String {
                val hash = MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count == -1) break
                        hash.update(buffer, 0, count)
                    }
                }
                return hash.digest().joinToString("") { "%02x".format(it) }
            }
            if (!apk.isFile || digest(apk) != sha256) {
                val temp = downloads.resolve("$asset.part")
                val url = URI("https://github.com/SoftEtherVPN/SoftEtherVPN/releases/download/$softEtherVersion/$asset")
                val connection = url.toURL().openConnection().apply {
                    connectTimeout = 30_000
                    readTimeout = 60_000
                }
                connection.getInputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
                check(digest(temp) == sha256) { "SoftEther APK digest mismatch for $abi" }
                temp.copyTo(apk, overwrite = true)
                temp.delete()
            }
            ZipFile(apk).use { zip ->
                fun extract(entry: String, destination: File) {
                    destination.parentFile.mkdirs()
                    val source = checkNotNull(zip.getEntry(entry)) { "SoftEther APK is missing $entry" }
                    zip.getInputStream(source).use { input ->
                        destination.outputStream().use { input.copyTo(it) }
                    }
                }
                for (library in libraries) extract("lib/$abi/$library", output.resolve("jniLibs/$abi/$library"))
                if (abi == "arm64-v8a") extract("assets/hamcore.se2", output.resolve("assets/hamcore.se2"))
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(prepareSoftEther) }

if (compactNative) {
    val packer = rootProject.file("tools/pack_softether.py")
    val prepareCompactSoftEther by tasks.registering(Exec::class) {
        dependsOn(prepareSoftEther)
        inputs.file(packer)
        inputs.dir(nativeAssets)
        outputs.dir(compactAssets)
        val python = providers.gradleProperty("compactPython")
            .orElse(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3")
        commandLine(python.get(), packer, nativeAssets.get().asFile, compactAssets.get().asFile)
    }
    tasks.named("preBuild") { dependsOn(prepareCompactSoftEther) }
}
