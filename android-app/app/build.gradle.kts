import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

val mlContractDir = rootProject.file("../ml-contract")
val generatedMlAssetsDir = layout.buildDirectory.dir("generated/mlAssets")
val robolectricDepsDir = layout.buildDirectory.dir("robolectric-deps")
val robolectricSdk34 by configurations.creating
val robolectricSdk35 by configurations.creating

val prepareRobolectricSdk by tasks.registering(Sync::class) {
    description = "Copies Robolectric pre-instrumented Android SDK 34/35 jars resolved by Gradle for offline unit tests"
    from(robolectricSdk34)
    from(robolectricSdk35)
    into(robolectricDepsDir)
}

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

kotlin {
    jvmToolchain(17)
    compilerOptions {
        allWarningsAsErrors = true
    }
}

ktlint {
    android.set(true)
    ignoreFailures.set(false)
    filter {
        exclude("**/generated/**")
        exclude("**/build/**")
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    source.setFrom(
        "src/main/java",
        "src/test/java",
        "src/androidTest/java"
    )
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

    buildFeatures {
        compose = true
        buildConfig = true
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
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            test.systemProperty("robolectric.offline", "true")
            test.systemProperty("robolectric.dependency.dir", robolectricDepsDir.get().asFile.absolutePath)
        }
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricSdk)
}

dependencies {
    robolectricSdk34(libs.robolectric.sdk.u)
    robolectricSdk35(libs.robolectric.sdk.v)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.litert)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
