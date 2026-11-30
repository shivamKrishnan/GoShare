import java.util.Properties
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val appVersionName = (project.findProperty("goshare.versionName") as String?)
    ?.takeIf { it.isNotBlank() }
    ?: "1.0.0"
val appVersionCode = (project.findProperty("goshare.versionCode") as String?)
    ?.toIntOrNull()
    ?: 1
val configuredAbis = (project.findProperty("goshare.abis") as String?)
    ?.split(",")
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() }
    ?.takeIf { it.isNotEmpty() }
    ?: listOf("arm64-v8a")
val enableUniversalApk = (project.findProperty("goshare.universalApk") as String?)
    ?.toBooleanStrictOrNull()
    ?: false

android {
    namespace = "com.goshare.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.goshare.app"
        minSdk = 24
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val keystorePropertiesFile = rootProject.file("keystore.properties")
    val keystoreProperties = Properties()
    val hasKeystore = keystorePropertiesFile.exists()
    if (hasKeystore) {
        keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
    }

    signingConfigs {
        create("release") {
            if (hasKeystore) {
                storeFile = file(keystoreProperties.getProperty("storeFile") ?: "keystore.jks")
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*configuredAbis.toTypedArray())
            isUniversalApk = enableUniversalApk
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    implementation(libs.kotlinx.coroutines.android)
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    debugImplementation(libs.androidx.ui.tooling)
}

val sharebridgeAar = file("libs/sharebridge.aar")
val repoRootDir = rootProject.projectDir.parentFile
val configuredArchiveRoot = (project.findProperty("goshare.archiveDir") as String?)
    ?: System.getenv("GOSHARE_ARCHIVE_DIR")
    ?: File(repoRootDir, "Releases").absolutePath

tasks.register("ensureSharebridgeAar") {
    description = "Builds android/app/libs/sharebridge.aar via ./build_aar.sh if missing."
    outputs.file(sharebridgeAar)
    onlyIf { !sharebridgeAar.exists() }
    doLast {
        val buildScript = File(repoRootDir, "build_aar.sh")
        if (!buildScript.exists()) {
            throw GradleException(
                "Missing ${sharebridgeAar.absolutePath} and ${buildScript.absolutePath} was not found."
            )
        }
        val osName = System.getProperty("os.name").lowercase(Locale.ROOT)
        if (osName.contains("win")) {
            throw GradleException(
                "Missing ${sharebridgeAar.absolutePath}. Run ./build_aar.sh from WSL or Git Bash with Go and gomobile installed."
            )
        }
        logger.lifecycle("sharebridge.aar not found; building Go bridge via ${buildScript.absolutePath}...")
        val process = ProcessBuilder("bash", buildScript.absolutePath)
            .directory(repoRootDir)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        if (output.isNotBlank()) {
            logger.lifecycle(output)
        }
        if (exitCode != 0 || !sharebridgeAar.exists()) {
            throw GradleException(
                "Failed to build ${sharebridgeAar.absolutePath} (exit=$exitCode). " +
                        "Install Go (1.22+) + gomobile and run './build_aar.sh' from the repository root."
            )
        }
    }
}

tasks.register("archiveDebugApks") {
    val archiveRoot = configuredArchiveRoot
    val debugApkDir = layout.buildDirectory.dir("outputs/apk/debug")
    doLast {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val archiveDir = File(archiveRoot, "GoShare_debug_builds/$timestamp")
        archiveDir.mkdirs()
        val dir = debugApkDir.get().asFile
        if (dir.exists()) {
            dir.listFiles()?.filter { it.extension == "apk" }?.forEach { apk ->
                apk.copyTo(File(archiveDir, apk.name), overwrite = true)
                println("Archived ${apk.name} -> ${archiveDir.absolutePath}")
            }
        }
    }
}

tasks.register("archiveReleaseApks") {
    val archiveRoot = configuredArchiveRoot
    val releaseApkDir = layout.buildDirectory.dir("outputs/apk/release")
    val ver = appVersionName
    doLast {
        val archiveDir = File(archiveRoot, "GoShare")
        archiveDir.mkdirs()
        val dir = releaseApkDir.get().asFile
        if (dir.exists()) {
            val apks = dir.listFiles()?.filter { it.extension == "apk" }.orEmpty()
            apks.forEach { apk ->
                apk.copyTo(File(archiveDir, apk.name), overwrite = true)
                val variant = when {
                    apk.name.contains("armeabi-v7a") -> "armeabi-v7a"
                    apk.name.contains("arm64-v8a") -> "arm64-v8a"
                    apk.name.contains("universal") -> "universal"
                    apk.name.contains("x86_64") -> "x86_64"
                    apk.name.contains("x86") -> "x86"
                    else -> "release"
                }
                val namedApk = File(archiveDir, "GoShare-v$ver-$variant-release.apk")
                apk.copyTo(namedApk, overwrite = true)
                if (variant == "universal" || (apks.size == 1 && variant == "arm64-v8a")) {
                    apk.copyTo(File(archiveDir, "GoShare.apk"), overwrite = true)
                }
                println("Archived ${apk.name} -> ${namedApk.absolutePath}")
            }
        }
    }
}

tasks.named("preBuild") {
    dependsOn("ensureSharebridgeAar")
}

afterEvaluate {
    tasks.findByName("assembleDebug")?.finalizedBy("archiveDebugApks")
    tasks.findByName("assembleRelease")?.finalizedBy("archiveReleaseApks")
}
