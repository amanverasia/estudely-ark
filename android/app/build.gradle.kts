import java.util.Properties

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
val baseVersionCode = 310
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

android {
    namespace = "cc.esdy.ark"
    compileSdk = 36
    defaultConfig {
        applicationId = "cc.esdy.ark"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "cc.esdy.ark.ArkInstrumentation"
        versionCode = baseVersionCode * 10
        versionName = "3.1"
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
        jniLibs { excludes += "lib/x86/**" }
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
    androidResources { noCompress += listOf("torrent") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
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
