package com.example.chilileafdisease.audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guardrail statis kualitas test (bukan test `audit_*`): memastikan 67/67 kontrak audit
 * Issue #30 hadir dan seluruh test bebas sleep, bebas assertion palsu, bebas anotasi pengabaian test, dan bebas PII.
 */
class TestQualityAuditTest {

    private val expectedAuditIds: Set<String> = (
        "AND-01.10,AND-02.10,AND-03.08,AND-03.09,AND-03.10,AND-04.10,AND-05.05,AND-05.06,AND-05.07,AND-05.08," +
            "AND-05.09,AND-05.10,AND-06.05,AND-06.06,AND-06.07,AND-06.08,AND-06.09,AND-07.03,AND-07.04," +
            "AND-07.05,AND-07.06,AND-07.07,AND-07.10,AND-08.02,AND-09.03,AND-09.04,AND-09.07,AND-09.08," +
            "AND-10.06,AND-10.07,AND-10.08,AND-10.09,AND-11.04,AND-11.05,AND-11.06,AND-12.04,AND-12.05,AND-12.06," +
            "AND-12.07,AND-12.08,AND-12.09,AND-13.08,AND-15.06,AND-15.07,AND-15.08,AND-19.05,AND-19.06," +
            "AND-19.07,AND-19.08,AND-20.10,DEV-02.05,DEV-02.07,DEV-02.08,DEV-03.05,DEV-03.06,DEV-03.09," +
            "DEV-04.04,DEV-04.05,DEV-04.06,DEV-04.07,DEV-04.08,DEV-06.09,IMG-02.05,IMG-02.06,IMG-02.07," +
            "IMG-02.08,IMG-03.04,IMG-03.05,IMG-03.06"
        ).split(",").map { "audit_" + it.replace('-', '_').replace('.', '_') }.toSet()

    private val testSources: List<File> by lazy {
        listOf("src/test", "src/androidTest")
            .map { AuditRepoFiles.appFile(it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
    }

    private val mainSources: List<File> by lazy {
        AuditRepoFiles.appFile("src/main").walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .toList()
    }

    private data class TestBody(val file: String, val name: String, val body: String)

    private fun extractTestBodies(): List<TestBody> {
        val result = mutableListOf<TestBody>()
        val testAnnotation = Regex("@Test\\s+fun\\s+(`[^`]+`|[A-Za-z0-9_]+)\\s*\\(")
        for (file in testSources) {
            val text = file.readText()
            for (match in testAnnotation.findAll(text)) {
                val openIdx = text.indexOf('{', match.range.last)
                if (openIdx < 0) continue
                val end = findMatchingBrace(text, openIdx)
                result.add(TestBody(file.name, match.groupValues[1], text.substring(openIdx, end + 1)))
            }
        }
        return result
    }

    /** Mencocokkan kurung kurawal sambil melewati string literal, raw string, char literal, dan komentar. */
    private fun findMatchingBrace(text: String, openIdx: Int): Int {
        var depth = 0
        var i = openIdx
        while (i < text.length) {
            val c = text[i]
            when {
                text.startsWith("\"\"\"", i) -> {
                    val close = text.indexOf("\"\"\"", i + 3)
                    i = if (close < 0) text.length else close + 2
                }
                c == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\\') i++
                        i++
                    }
                }
                c == '\'' -> {
                    val close = text.indexOf('\'', i + if (text.getOrNull(i + 1) == '\\') 3 else 2)
                    if (close > 0 && close - i <= 8) i = close
                }
                text.startsWith("//", i) -> {
                    val nl = text.indexOf('\n', i)
                    i = if (nl < 0) text.length else nl
                }
                c == '{' -> depth++
                c == '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return text.length - 1
    }

    private fun countHits(files: List<File>, needle: String): Int =
        files.sumOf { file -> file.readText().windowed(needle.length, 1).count { it == needle } }

    @Test
    fun auditFunctionsCoverExactly69IssueIndicators() {
        val declared = Regex("fun (audit_[A-Z]*_[0-9]*_[0-9]*)")
            .findAll(testSources.joinToString("\n") { it.readText() })
            .map { it.groupValues[1] }
            .toSet()

        assertEquals(69, expectedAuditIds.size)
        assertEquals(emptySet<String>(), expectedAuditIds - declared)
        assertEquals(emptySet<String>(), declared - expectedAuditIds)
        assertEquals(69, declared.size)
    }

    @Test
    fun testsHaveRealAssertionsAndNoSleepOrIgnore() {
        val bodies = extractTestBodies()
        val withoutAssertion = bodies.filter { !Regex("assert[A-Z][A-Za-z]*\\(").containsMatchIn(it.body) }
        val weakAudit = bodies.filter {
            it.name.startsWith("audit_") && Regex("assert[A-Z][A-Za-z]*\\(").findAll(it.body).count() < 2
        }

        val threadSleep = "Thread" + ".sleep("
        val clockSleep = "SystemClock" + ".sleep("
        val trivialTrue = "assertTrue(" + "true)"
        val ignoreAnnotation = "@" + "Ignore"

        assertTrue(bodies.size >= 67)
        assertEquals(emptyList<String>(), withoutAssertion.map { "${it.file}:${it.name}" })
        assertEquals(emptyList<String>(), weakAudit.map { "${it.file}:${it.name}" })
        assertEquals(0, countHits(testSources, threadSleep))
        assertEquals(0, countHits(testSources, clockSleep))
        assertEquals(0, countHits(testSources, trivialTrue))
        assertEquals(0, countHits(testSources, ignoreAnnotation))
    }

    @Test
    fun sourcesContainNoPiiAndMainHasNoUnsafeConstructs() {
        val emailRegex = Regex("[A-Za-z0-9._%+-]+" + "@" + "[A-Za-z0-9.-]+\\.[a-z]{2,}")
        val phoneRegex = Regex("(\\+62|08)[0-9]{8,}")
        val nikRegex = Regex("\\b\\d{16}\\b")
        val allSources = testSources + mainSources
        val piiHits = allSources.filter { f ->
            val t = f.readText()
            emailRegex.containsMatchIn(t) || phoneRegex.containsMatchIn(t) || nikRegex.containsMatchIn(t)
        }.map { it.name }

        val kotlinMain = mainSources.filter { it.extension == "kt" }
        val manifest = AuditRepoFiles.appFile("src/main/AndroidManifest.xml").readText()

        assertEquals(emptyList<String>(), piiHits)
        assertEquals(0, countHits(kotlinMain, "!" + "!"))
        assertEquals(0, countHits(kotlinMain, "Global" + "Scope"))
        assertEquals(0, countHits(kotlinMain, "run" + "Blocking"))
        assertTrue(!manifest.contains("android.permission." + "INTERNET"))
    }

    @Test
    fun modernKotlinToolchainComposeAndHiltKspAreConfigured() {
        val androidRoot = AuditRepoFiles.repoFile("android-app")
        val appSrcDir = AuditRepoFiles.appFile("src")
        val javaFiles = appSrcDir.walkTopDown().filter { it.isFile && it.extension == "java" }.toList()
        val groovyGradleFiles = androidRoot.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && it.extension == "gradle" }
            .toList()
        val layoutDir = AuditRepoFiles.appFile("src/main/res/layout")
        val layoutXmlFiles = if (layoutDir.isDirectory) {
            layoutDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.toList()
        } else {
            emptyList()
        }
        val kotlinMain = mainSources.filter { it.extension == "kt" }
        val legacyViewTokens = listOf("findView" + "ById(", "setContentView(R." + "layout", "Layout" + "Inflater", "AppCompat" + "Activity")
        val legacyHits = legacyViewTokens.sumOf { countHits(kotlinMain, it) }

        val toml = File(androidRoot, "gradle/libs.versions.toml").readText()
        val appGradle = AuditRepoFiles.appFile("build.gradle.kts").readText()
        val rootGradle = File(androidRoot, "build.gradle.kts").readText()

        val kotlinVersion = Regex("""kotlin\s*=\s*"(\d+)\.(\d+)""").find(toml)
        val agpVersion = Regex("""agp\s*=\s*"(\d+)\.(\d+)""").find(toml)

        assertEquals(emptyList<String>(), javaFiles.map { it.name })
        assertEquals(emptyList<String>(), groovyGradleFiles.map { it.name })
        assertEquals(emptyList<String>(), layoutXmlFiles.map { it.name })
        assertEquals(0, legacyHits)
        assertTrue(kotlinVersion != null && kotlinVersion.groupValues[1].toInt() >= 2)
        assertTrue(
            agpVersion != null &&
                (agpVersion.groupValues[1].toInt() > 8 ||
                    (agpVersion.groupValues[1].toInt() == 8 && agpVersion.groupValues[2].toInt() >= 5))
        )
        assertTrue(appGradle.contains("jvmToolchain(17)") || appGradle.contains("jvmToolchain(21)"))
        assertTrue(!appGradle.contains("JavaVersion.VERSION_11"))
        assertTrue(appGradle.contains("compose = true"))
        assertTrue(toml.contains("com.google.dagger.hilt.android"))
        assertTrue(toml.contains("com.google.devtools.ksp"))
        assertTrue(!appGradle.contains("ka" + "pt") && !rootGradle.contains("ka" + "pt"))
    }

    @Test
    fun ktlintDetektAndAllWarningsAsErrorsAreConfiguredWithoutBaseline() {
        val androidRoot = AuditRepoFiles.repoFile("android-app")
        val toml = File(androidRoot, "gradle/libs.versions.toml").readText()
        val appGradle = AuditRepoFiles.appFile("build.gradle.kts").readText()
        val detektConfig = File(androidRoot, "config/detekt/detekt.yml")
        val baselineFiles = androidRoot.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && it.name.contains("baseline", ignoreCase = true) && it.extension == "xml" }
            .toList()
        val kotlinMain = mainSources.filter { it.extension == "kt" }

        assertTrue(toml.contains("org.jlleitschuh.gradle.ktlint"))
        assertTrue(toml.contains("io.gitlab.arturbosch.detekt"))
        assertTrue(appGradle.contains("allWarningsAsErrors = true"))
        assertTrue(detektConfig.isFile)
        assertEquals(emptyList<String>(), baselineFiles.map { it.name })
        assertEquals(0, countHits(kotlinMain, "!" + "!"))
    }

    @Test
    fun mvvmSixPackagesAndLayerBoundariesAreEnforced() {
        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val requiredPackages = listOf("ui", "domain", "data", "ml", "di", "core")
        val pkgFiles = requiredPackages.associateWith { pkg ->
            File(pkgRoot, pkg).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        for (pkg in requiredPackages) {
            assertTrue("Paket $pkg/ harus non-kosong", pkgFiles[pkg].orEmpty().isNotEmpty())
        }

        fun importsFor(pkg: String): List<String> = pkgFiles[pkg].orEmpty().flatMap { file ->
            file.readLines().filter { it.trim().startsWith("import ") }
        }

        val uiImports = importsFor("ui")
        val domainImports = importsFor("domain")
        val dataImports = importsFor("data")
        val mlImports = importsFor("ml")
        val coreImports = importsFor("core")

        assertTrue(uiImports.none { it.contains(".data.") || it.contains(".ml.") || it.contains("litert") })
        assertTrue(domainImports.none { it.contains(".ui.") || it.contains(".data.") || it.contains(".ml.") || it.contains(".di.") || it.contains("litert") })
        assertTrue(dataImports.none { it.contains(".ui.") || it.contains(".ml.") || it.contains(".di.") })
        assertTrue(mlImports.none { it.contains(".ui.") || it.contains(".data.") || it.contains(".di.") })
        assertTrue(coreImports.none { it.contains(".ui.") || it.contains(".domain.") || it.contains(".data.") || it.contains(".ml.") || it.contains(".di.") })

        val kotlinMain = mainSources.filter { it.extension == "kt" }
        assertEquals(0, countHits(kotlinMain, "mutable" + "StateOf"))

        val uiText = pkgFiles["ui"].orEmpty().joinToString("\n") { it.readText() }
        val viewModels = pkgFiles["ui"].orEmpty().filter { it.name.endsWith("ViewModel.kt") }
        val screens = pkgFiles["ui"].orEmpty().filter { it.name.endsWith("Screen.kt") }
        assertEquals(4, viewModels.size)
        assertEquals(4, screens.size)
        for (vm in viewModels) {
            val content = vm.readText()
            assertTrue(vm.name, content.contains("@HiltViewModel"))
            assertTrue(vm.name, content.contains("StateFlow<"))
            assertTrue(vm.name, !content.contains("android.content.Context"))
            assertTrue(vm.name, !content.contains("android.app.Activity"))
            assertTrue(vm.name, !content.contains("android.view.View"))
        }
        assertTrue(uiText.contains("collectAsStateWithLifecycle()"))
    }

    @Test
    fun repositoriesAreInjectedMainSafeAndUiHasNoStorageImports() {
        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val dataDir = File(pkgRoot, "data")
        val repoFiles = dataDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith("Repository.kt") }
            .toList()
        assertTrue("Minimal 1 *Repository di data/", repoFiles.isNotEmpty())

        val publicFunRegex = Regex("""(?m)^\s*(?:override\s+)?(suspend\s+)?fun\s+([A-Za-z0-9_]+)\s*\([^)]*\)(?:\s*:\s*([^\n{=]+))?""")
        val nonMainSafeFuncs = mutableListOf<String>()
        for (repo in repoFiles) {
            val text = repo.readText()
            assertTrue("${repo.name} wajib @Inject constructor", text.contains("@Inject"))
            assertTrue("${repo.name} dilarang punya fun create(", !text.contains("fun create("))
            for (line in text.lines()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("private ") || trimmed.startsWith("internal ") || trimmed.startsWith("protected ")) {
                    continue
                }
                val match = publicFunRegex.find(trimmed) ?: continue
                val isSuspend = match.groupValues[1].isNotBlank()
                val fnName = match.groupValues[2]
                val returnType = match.groupValues[3]
                val returnsFlow = returnType.contains("Flow<")
                if (!isSuspend && !returnsFlow) {
                    nonMainSafeFuncs.add("${repo.name}:$fnName")
                }
            }
        }
        assertEquals(emptyList<String>(), nonMainSafeFuncs)

        val nonDataMain = pkgRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.path.contains("${File.separator}data${File.separator}") }
            .toList()
        val manualRepoInstantiations = nonDataMain.filter { f ->
            val t = f.readText()
            Regex("""\b\w+Repository(?:\.create)?\s*\(""").containsMatchIn(t)
        }.map { it.name }
        assertEquals(emptyList<String>(), manualRepoInstantiations)

        val uiAndActivities = pkgRoot.walkTopDown()
            .filter {
                it.isFile && it.extension == "kt" &&
                    (it.path.contains("${File.separator}ui${File.separator}") || it.name.endsWith("Activity.kt"))
            }
            .toList()
        val forbiddenStorageImports = listOf(
            "java.io.File",
            "java.io.FileInputStream",
            "java.io.FileOutputStream",
            "java.io.InputStream",
            "java.io.OutputStream",
            "java.nio.file",
            "SharedPreferences",
            "androidx.datastore",
            "androidx.room",
            "android.database",
            "android.os.Environment",
            "ContentResolver",
            "FileProvider"
        )
        val storageImportViolations = uiAndActivities.flatMap { f ->
            f.readLines()
                .filter { it.trim().startsWith("import ") }
                .filter { line -> forbiddenStorageImports.any { line.contains(it) } }
                .map { "${f.name}:$it" }
        }
        assertEquals(emptyList<String>(), storageImportViolations)
    }

    @Test
    fun hiltModulesBindsInjectConstructorsAndDispatcherQualifiersAreEnforced() {
        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val appText = File(pkgRoot, "ChiliLeafApp.kt").readText()
        assertTrue(appText.contains("@HiltAndroidApp"))

        val activities = pkgRoot.listFiles()
            ?.filter { it.isFile && it.name.endsWith("Activity.kt") }
            .orEmpty()
        assertEquals(4, activities.size)
        for (act in activities) {
            assertTrue("${act.name} wajib @AndroidEntryPoint", act.readText().contains("@AndroidEntryPoint"))
        }

        val diText = File(pkgRoot, "di").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }
        assertTrue(diText.contains("@Module"))
        assertTrue(diText.contains("@InstallIn(SingletonComponent::class)"))
        assertTrue(diText.contains("@Binds"))
        assertTrue(diText.contains("@DefaultDispatcher"))
        assertTrue(diText.contains("@IoDispatcher"))

        val domainInterfaces = File(pkgRoot, "domain").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { f ->
                Regex("""(?m)^(?:fun\s+)?interface\s+([A-Za-z0-9_]+)""")
                    .findAll(f.readText())
                    .map { it.groupValues[1] }
                    .toList()
            }
            .toList()
        assertTrue(domainInterfaces.isNotEmpty())
        val unbound = domainInterfaces.filter { iface -> !Regex(""":\s*$iface\b""").containsMatchIn(diText) }
        assertEquals(emptyList<String>(), unbound)

        val qualifiersText = File(pkgRoot, "core/DispatcherQualifiers.kt").readText()
        assertTrue(qualifiersText.contains("@Qualifier"))
        assertTrue(qualifiersText.contains("annotation class DefaultDispatcher"))
        assertTrue(qualifiersText.contains("annotation class IoDispatcher"))

        val nonDiMain = pkgRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.path.contains("${File.separator}di${File.separator}") }
            .toList()
        val hardcodedDispatchers = nonDiMain.filter { f ->
            val t = f.readText()
            t.contains("Dispatchers.IO") || t.contains("Dispatchers.Default") || t.contains("Dispatchers.Main")
        }.map { it.name }
        assertEquals(emptyList<String>(), hardcodedDispatchers)

        val classifierText = File(pkgRoot, "ml/ChiliLeafClassifier.kt").readText()
        assertTrue(Regex("@Inject\\s+constructor").containsMatchIn(classifierText))
        val manualConstruction = nonDiMain.filter { f ->
            f.readText().contains("getOrCreateClassifier(")
        }.map { it.name }
        assertEquals(emptyList<String>(), manualConstruction)
    }

    @Test
    fun coroutinesUseViewModelScopeAndNeverSwallowCancellation() {
        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val kotlinMain = mainSources.filter { it.extension == "kt" }

        assertEquals(0, countHits(kotlinMain, "Global" + "Scope"))
        assertEquals(0, countHits(kotlinMain, "run" + "Blocking"))
        assertEquals(0, countHits(kotlinMain, "Thread" + ".sleep("))
        assertEquals(0, countHits(kotlinMain, "SystemClock" + ".sleep("))
        assertEquals(0, countHits(kotlinMain, "Coroutine" + "Scope("))

        for (vmName in listOf("HomeViewModel.kt", "InspectionViewModel.kt", "HistoryViewModel.kt")) {
            val vmText = File(pkgRoot, "ui/$vmName").readText()
            assertTrue("$vmName wajib menggunakan viewModelScope", vmText.contains("viewModelScope"))
        }

        val inspectionText = File(pkgRoot, "ui/InspectionViewModel.kt").readText()
        val mainActText = File(pkgRoot, "MainActivity.kt").readText()
        val historyRepoText = File(pkgRoot, "data/HistoryRepository.kt").readText()
        assertTrue(inspectionText.contains("catch (ce: CancellationException)"))
        assertTrue(mainActText.contains("catch (ce: CancellationException)"))
        assertTrue(historyRepoText.contains("catch (ce: CancellationException)"))
    }

    @Test
    fun mlClassifierUsesSuspendWithContextOnDefaultDispatcher() {
        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val engineText = File(pkgRoot, "domain/LeafClassifierEngine.kt").readText()
        val classifierText = File(pkgRoot, "ml/ChiliLeafClassifier.kt").readText()

        assertTrue(engineText.contains("suspend fun classify("))
        assertTrue(classifierText.contains("override suspend fun classify("))
        assertTrue(classifierText.contains("withContext(defaultDispatcher)"))
        assertTrue(classifierText.contains("@DefaultDispatcher"))
        assertTrue(Regex("@Inject\\s+constructor").containsMatchIn(classifierText))
        assertTrue(!classifierText.contains("Dispatchers.Default"))
    }

    @Test
    fun manifestAndMergedApkContainOnlyUsedOfflinePermissions() {
        val manifest = AuditRepoFiles.appFile("src/main/AndroidManifest.xml").readText()
        val activePermissions = Regex("""<uses-permission\b[^>]*android:name="([^"]+)"[^>]*>""")
            .findAll(manifest)
            .filterNot { it.value.contains("""tools:node="remove"""") }
            .map { it.groupValues[1] }
            .toList()
        assertEquals(emptyList<String>(), activePermissions)
        assertTrue(!manifest.contains("android.permission." + "INTERNET"))

        val forbiddenMerged = listOf(
            "android.permission." + "INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.WAKE_LOCK",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.WRITE_EXTERNAL_STORAGE"
        )
        val mergedDebug = AuditRepoFiles.appFile(
            "build/intermediates/merged_manifests/debug/processDebugMainManifest/AndroidManifest.xml"
        )
        if (mergedDebug.isFile) {
            val mergedText = mergedDebug.readText()
            val hits = forbiddenMerged.filter { mergedText.contains(it) }
            assertEquals(emptyList<String>(), hits)
        }

        val kotlinMain = mainSources.filter { it.extension == "kt" }
        val httpTokens = listOf("OkHttp", "Retrofit", "HttpURLConnection", "io.ktor")
        val httpHits = httpTokens.sumOf { countHits(kotlinMain, it) }
        assertEquals(0, httpHits)
    }

    @Test
    fun loggingUsesCoreAppLoggerBuildConfigDebugAndProguardAssumeNoSideEffects() {
        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val nonCoreMain = pkgRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.path.contains("${File.separator}core${File.separator}") }
            .toList()
        val forbiddenLogRegex = Regex("""android\.util\.Log|\bLog\.|\bprintln\(|\bprint\(|System\.out|System\.err|printStackTrace""")
        val directLogViolations = nonCoreMain.filter { f ->
            forbiddenLogRegex.containsMatchIn(f.readText())
        }.map { it.name }

        val appLoggerText = File(pkgRoot, "core/AppLogger.kt").readText()
        val proguardText = AuditRepoFiles.appFile("proguard-rules.pro").readText()
        val appGradleText = AuditRepoFiles.appFile("build.gradle.kts").readText()

        assertEquals(emptyList<String>(), directLogViolations)
        assertTrue(appLoggerText.contains("BuildConfig.DEBUG"))
        assertTrue(proguardText.contains("-assumenosideeffects class android.util.Log"))
        assertTrue(appGradleText.contains("buildConfig = true"))
    }

    @Test
    fun mlAdapterSealedResultMetadataBufferAndBoundedDecodeAreEnforced() {
        val pkgRoot = AuditRepoFiles.appFile("src/main/java/com/example/chilileafdisease")
        val kotlinMain = pkgRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

        val sdkImportRegex = Regex("""com\.google\.ai\.edge\.litert|org\.tensorflow\.lite|ai\.onnxruntime""")
        val sdkImporters = kotlinMain.filter { sdkImportRegex.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(listOf("ChiliLeafClassifier.kt"), sdkImporters)

        val classifierText = File(pkgRoot, "ml/ChiliLeafClassifier.kt").readText()
        assertTrue(classifierText.contains("Mutex()"))
        assertTrue(classifierText.contains("override fun close()"))
        assertTrue(classifierText.contains("MANIFEST_FILE"))
        assertTrue(classifierText.contains("computeTensorElementCount"))
        assertTrue(!classifierText.contains("FloatArray(targetSize * targetSize * NUM_CHANNELS)"))
        assertTrue(!classifierText.contains("224 * 224 * 3"))

        val sealedResultText = File(pkgRoot, "domain/ClassificationResult.kt").readText()
        assertTrue(sealedResultText.contains("sealed interface ClassificationResult"))
        val branches = Regex("""data\s+(?:class|object)\s+[A-Za-z0-9_]+""").findAll(sealedResultText).count()
        assertTrue("Sealed ClassificationResult wajib punya >= 3 cabang, ditemukan $branches", branches >= 3)

        val decodeRegex = Regex("""BitmapFactory\.decode(?:Stream|ByteArray|File)\s*\(|ImageDecoder\.decodeBitmap\s*\(""")
        val unguardedDecoders = kotlinMain.filter { f ->
            val text = f.readText()
            decodeRegex.containsMatchIn(text) &&
                (!text.contains("inJustDecodeBounds = true") || !text.contains("validateDimensions(") || !text.contains("computeInSampleSize("))
        }.map { it.name }
        assertEquals(emptyList<String>(), unguardedDecoders)

        val uiFiles = File(pkgRoot, "ui").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val hardcodedUiThresholds = uiFiles.filter { Regex("""\b0\.70?f?\b""").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(emptyList<String>(), hardcodedUiThresholds)

        val libsTomlText = AuditRepoFiles.repoFile("android-app/gradle/libs.versions.toml").readText()
        assertTrue(libsTomlText.contains("litert ="))
    }
}
