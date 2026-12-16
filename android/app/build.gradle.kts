import com.android.build.api.artifact.SingleArtifact
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

plugins { id("com.android.application") }

// Release signing: a properties file kept by the maintainer, never in the repo.
//   storeFile=/path/to/ark-release.jks  storePassword=...  keyAlias=...  keyPassword=...
// Path: -ParkSigning=FILE, or $ARK_SIGNING, or ~/.estudely/ark-release.properties.
// Without it, assembleRelease produces unsigned APKs.
val signingFile = file(
    (findProperty("arkSigning") as String?) ?: System.getenv("ARK_SIGNING")
        ?: "${System.getProperty("user.home")}/.estudely/ark-release.properties"
)
val signingProps = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use { load(it) } }
val building = gradle.startParameter.taskNames.joinToString(" ")
val releaseBuild = building.contains("Release", ignoreCase = true)

// Version codes: base * 10 + ABI (1 armeabi-v7a, 2 arm64-v8a, 3 x86_64; 0 universal and debug).
val baseVersionCode = 311
val abiCodes = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)

// Only these signed files belong in the APK, never unrelated test fixtures.
abstract class TargetManifest : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val signedFiles: ConfigurableFileCollection
    @get:OutputDirectory abstract val assets: DirectoryProperty
    @TaskAction fun copyFiles() {
        signedFiles.forEach { it.copyTo(assets.file(it.name).get().asFile, overwrite = true) }
    }
}

// AGP only warns when it cannot strip an AAR. Verify what actually ships, including the Play
// bundle, against the reviewed outputs of the pinned NDK. Diagnostic symbols are not install data.
abstract class CheckNativePackages : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val checksums: RegularFileProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val packages: ConfigurableFileCollection

    @TaskAction fun verify() {
        val expected = checksums.get().asFile.readLines().associate { it.substringAfter("  ") to it.substringBefore("  ") }
        val abis = expected.keys.map { it.split('/')[1] }.toSet()
        val variants = mutableSetOf<Set<String>>()
        val archives = packages.asFileTree.files.filter { it.extension == "apk" || it.extension == "aab" }
        check(archives.isNotEmpty()) { "No Android release packages found" }
        for (file in archives) ZipFile(file).use { zip ->
            val native = zip.entries().asSequence().filter { it.name.endsWith(".so") }.toList()
            val paths = native.map { it.name.removePrefix("base/") }
            val included = paths.map { it.split('/')[1] }.toSet()
            check(included == abis || (file.extension == "apk" && included.size == 1 && abis.containsAll(included)))
            check(variants.add(included) && paths.sorted() == expected.keys.filter { it.split('/')[1] in included }.sorted()) {
                "Unexpected ABI or native library list in ${file.name}"
            }
            for ((entry, path) in native.zip(paths)) {
                val digest = MessageDigest.getInstance("SHA-256")
                zip.getInputStream(entry).use { stream ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                check(digest.digest().toHexString() == expected[path]) {
                    "$path differs from the stripped release binary. Check the NDK and dependency pins."
                }
            }
            if (file.extension == "apk") check(file.length() - native.sumOf { it.compressedSize } <= 9_000_000L) {
                "Non-native APK payload exceeds the 9 MB budget in ${file.name}"
            }
        }
        if (archives.first().extension == "apk") check(variants == abis.map { setOf(it) }.toSet() + setOf(abis)) {
            "Expected the universal installer and a standalone APK for each supported ABI"
        }
    }
}

android {
    namespace = "cc.esdy.ark"
    compileSdk = 36
    // Pin the strip tool used on the JNI libraries supplied by the ZIM and torrent AARs.
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "cc.esdy.ark"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "cc.esdy.ark.ArkInstrumentation"
        versionCode = baseVersionCode * 10
        versionName = "3.1.1"
    }
    signingConfigs {
        if (signingProps.getProperty("storeFile") != null) create("release") {
            storeFile = file(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") } // phones and the x86_64 emulator; quicker builds
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    splits {
        abi {
            isEnable = releaseBuild
            reset()
            include(*abiCodes.keys.toTypedArray())
            isUniversalApk = true // one APK for every phone, to pass around offline
        }
    }
    // Both languages must work offline, including for visitors using the other language.
    bundle { language { enableSplit = false } }
    // libkiwix also ships 32-bit x86; libtorrent4j doesn't, so that ABI could never run. Leave it out.
    packaging {
        jniLibs {
            excludes += "lib/x86/**"
            // The app uses libzim directly. Its JNI wrapper does not depend on libkiwix.
            excludes += setOf("**/libkiwix.so", "**/libkiwix_wrapper.so")
        }
        resources {
            // The three Bouncy Castle artifacts contain the same licence and JVM-only OSGi metadata.
            pickFirsts += "META-INF/LICENSE.md"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
    // Calls newer than minSdk crashed 2.0/2.0.1 at launch on Android 8-12. Make that a release-build error.
    lint { fatal += "NewApi"; checkReleaseBuilds = true }
    buildFeatures { buildConfig = true }
    // The signed target file list lets the edition importer work on an empty, offline phone.
    sourceSets.getByName("androidTest").assets.srcDir("src/test/resources")
    androidResources { localeFilters += setOf("en", "hi") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val apk = variant.artifacts.get(SingleArtifact.APK)
        val bundle = variant.artifacts.get(SingleArtifact.BUNDLE)
        for (name in listOf("assembleRelease", "bundleRelease")) {
            val verify = tasks.register<CheckNativePackages>("check${name.replaceFirstChar { it.uppercase() }}Native") {
                checksums.set(rootProject.layout.projectDirectory.file("gradle/release-native.sha256"))
                packages.from(if (name == "assembleRelease") apk else bundle)
            }
            tasks.matching { it.name == name }.configureEach { dependsOn(verify) }
        }
    }
    onVariants { variant ->
        val manifest = tasks.register<TargetManifest>("copy${variant.name.replaceFirstChar { it.uppercase() }}TargetManifest") {
            signedFiles.from("src/test/resources/MANIFEST.tsv", "src/test/resources/MANIFEST.tsv.sig")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(manifest, TargetManifest::assets)
        variant.outputs.forEach { out ->
            val abi = out.filters.find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }?.identifier
            out.versionCode.set(baseVersionCode * 10 + (abiCodes[abi] ?: 0))
        }
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.4")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("org.bouncycastle:bcprov-jdk18on:1.86")
    // Use a single BC version throughout, rather than the port's older jdk15to18 jars.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.86")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") { isTransitive = false }
    implementation("org.kiwix:libkiwix:2.7.0")
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-39")
    testImplementation("junit:junit:4.13.2")
}
