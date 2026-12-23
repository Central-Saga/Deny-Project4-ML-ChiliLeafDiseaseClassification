import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

val mlContractDir = rootProject.file("../ml-contract")
val generatedMlAssetsDir = layout.buildDirectory.dir("generated/mlAssets")

val syncMlAssets by tasks.registering(Sync::class) {
    description = "Syncs ML contract artifacts (model.tflite, model_manifest.json, labels.txt, normalization.json) from ml-contract/ into generated assets with SHA-256 verification"
    from(mlContractDir) {
        include("model.tflite", "model_manifest.json", "labels.txt", "normalization.json")
    }
    into(generatedMlAssetsDir)

    doLast {
        val outDir = generatedMlAssetsDir.get().asFile
        val manifestFile = File(outDir, "model_manifest.json")
        if (!manifestFile.isFile) {
            throw GradleException("Missing model_manifest.json in ${outDir.absolutePath}")
        }
        val manifestText = manifestFile.readText(Charsets.UTF_8)
        val shaRegex = Regex(""""model_sha256"\s*:\s*"([0-9a-fA-F]{64})"""")
        val expectedSha = shaRegex.find(manifestText)?.groupValues?.get(1)?.lowercase(Locale.US)
            ?: throw GradleException("model_sha256 not found in model_manifest.json")

        val modelFile = File(outDir, "model.tflite")
        if (!modelFile.isFile) {
            throw GradleException("Synced model.tflite not found at ${modelFile.absolutePath}")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        modelFile.inputStream().use { input ->
            val buf = ByteArray(65536)
            var r: Int
            while (input.read(buf).also { r = it } > 0) {
                digest.update(buf, 0, r)
            }
        }
        val actualSha = digest.digest().joinToString("") { b ->
            String.format(Locale.US, "%02x", b)
        }
        if (actualSha != expectedSha) {
            throw GradleException("SHA-256 mismatch for synced model.tflite! Expected $expectedSha, got $actualSha")
        }
        logger.lifecycle("Synced ml-contract assets into ${outDir.absolutePath} (model.tflite SHA-256: $actualSha)")
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(syncMlAssets)
}

android {
    namespace = "com.example.chilileafdisease"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.chilileafdisease"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists() && keystoreProperties.containsKey("storeFile")) {
                val storePath = keystoreProperties.getProperty("storeFile")
                val storeCandidateRoot = rootProject.file(storePath)
                val storeCandidateApp = file(storePath)
                val resolvedStoreFile = when {
                    File(storePath).isAbsolute -> File(storePath)
                    storeCandidateRoot.exists() -> storeCandidateRoot
                    storeCandidateApp.exists() -> storeCandidateApp
                    else -> storeCandidateRoot
                }.absoluteFile
                storeFile = resolvedStoreFile
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            } else {
                val debugConfig = getByName("debug")
                storeFile = debugConfig.storeFile
                storePassword = debugConfig.storePassword
                keyAlias = debugConfig.keyAlias
                keyPassword = debugConfig.keyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    androidResources {
        noCompress += listOf("tflite")
    }

    sourceSets {
        getByName("main") {
            assets.directories.add(generatedMlAssetsDir.get().asFile.absolutePath)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    implementation(libs.litert)
}
