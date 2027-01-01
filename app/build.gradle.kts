import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifactsLoader
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.File
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register

plugins {
  alias(libs.plugins.chaquopy) apply false
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
  alias(libs.plugins.firebase.crashlytics)
  alias(libs.plugins.kover)
}

// Pure JVM tests compile YtDlpProbe against the Java API, but never package
// Python. Keep the full plugin for Android, IDE sync and mixed task graphs.
val pureJvmOnly = gradle.startParameter.taskNames
  .filterNot { it == "--rerun" }
  .map { it.removePrefix(":").removePrefix("app:") }
  .let { names ->
    "testPureJvm" in names && names.all { it == "testPureJvm" || it == "validateTestPartitions" }
  }
if (!pureJvmOnly) {
  pluginManager.apply("com.chaquo.python")
}

fun intProperty(name: String): Int? = providers.gradleProperty(name).orNull?.toIntOrNull()

val sdk36PreflightXml = providers.gradleProperty("router.sdk36PreflightXml").orNull
kover {
  reports {
    total {
      html { onCheck = false }
      xml { onCheck = true }
      verify {
        rule {
          minBound(intProperty("kover.instructionThreshold") ?: 80)
        }
        rule {
          minBound(intProperty("kover.branchThreshold") ?: 70, coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.BRANCH)
        }
      }
    }
  }
}

// The Kover JVM agent rewrites every class a test JVM loads. Robolectric loads
// the Android framework and the Room cohorts fork a fresh JVM per class, so
// local test loops pay that instrumentation tax for a binary report only CI
// consumes. Keep coverage in CI and for invocations that explicitly ask for a
// Kover task; ordinary local test and build runs skip it.
val coverageRequested =
  !System.getenv("CI").isNullOrEmpty() ||
    gradle.startParameter.taskNames.any { it.contains("kover", ignoreCase = true) }
// Kover excludes its test tasks and their default binary reports when
// instrumentation is disabled. Preflight reads only the additional report.
if (!coverageRequested || sdk36PreflightXml != null) {
  kover {
    currentProject {
      instrumentation {
        disabledForAll = true
      }
    }
  }
}
if (sdk36PreflightXml != null) {
  gradle.taskGraph.whenReady {
    check(allTasks.none { it is Test }) { "SDK 36 Kover preflight must not run tests" }
  }
}

// wayfinder #47: export Room schemas into the repo so future migrations are
// reviewable and verifiable. KSP writes the JSON for the current database
// version on every build.
ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}

android {
  namespace = "com.slukhayka.audiobooks"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.slukhayka.audiobooks"
    // Play builds opt in with -PplayDistribution=true; GitHub releases keep APK updates.
    val playDistribution = providers.gradleProperty("playDistribution").orElse("false").get()
    require(playDistribution == "true" || playDistribution == "false") {
      "playDistribution must be true or false"
    }
    buildConfigField("boolean", "PLAY_DISTRIBUTION", playDistribution)
    // Empty until a reviewed public graph is published. Never points at a listener endpoint.
    val graphUrl = providers.gradleProperty("recommendation.graphUrl").orElse("").get()
    require(graphUrl.isEmpty() || graphUrl.startsWith("https://"))
    require(graphUrl.none { it == '"' || it == '\\' || it.isISOControl() })
    // Base64 of the ECDSA P-256 public key (X.509 SubjectPublicKeyInfo). The
    // delivery process holds the private key; the app only pins the public one.
    val graphPublicKey = providers.gradleProperty("recommendation.graphPublicKey").orElse("").get()
    require(graphPublicKey.isEmpty() || graphPublicKey.matches(Regex("[A-Za-z0-9+/=]{1,400}")))
    require(graphUrl.isEmpty() || graphPublicKey.isNotEmpty()) {
      "recommendation.graphUrl requires recommendation.graphPublicKey: unsigned graphs are refused"
    }
    buildConfigField("String", "RECOMMENDATION_GRAPH_URL", "\"$graphUrl\"")
    buildConfigField("String", "RECOMMENDATION_GRAPH_PUBLIC_KEY", "\"$graphPublicKey\"")
    minSdk = 24
    // #779 — Chaquopy ships native CPython per ABI, so an explicit list is required.
    ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    targetSdk = 36
    // spec-29 T1 (#210): first release under the permanent applicationId.
    // versionCode grows monotonically across the Слухайка line (v1.0 was 1).
    versionCode = 37
    versionName = "1.7"

    // Device tests run against their OWN database file (see the runner):
    // a test that wipes and reseeds the database for determinism must never
    // wipe the listener's library on a real phone.
    testInstrumentationRunner = "com.slukhayka.audiobooks.IsolatedDatabaseTestRunner"
  }

  signingConfigs {
    create("release") {
      // CI (release.yml) passes KEYSTORE_PATH/STORE_PASSWORD/KEY_PASSWORD as
      // env vars — those win. Locally we fall back to a gitignored
      // keystore.properties (generated by scripts/generate-keystore.sh), so
      // `./gradlew :app:assembleRelease` works with no env setup.
      val propsFile = rootProject.file("keystore.properties")
      val props = Properties().apply {
        if (propsFile.exists()) propsFile.inputStream().use { load(it) }
      }
      val keystorePath = System.getenv("KEYSTORE_PATH")
        ?: props.getProperty("keystorePath")
        ?: "my-upload-key.jks"
      // Resolve relative paths against the repo root (the signing config
      // lives in the :app module, whose own dir is app/).
      storeFile = rootProject.file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD") ?: props.getProperty("storePassword")
      keyAlias = System.getenv("KEY_ALIAS") ?: props.getProperty("keyAlias") ?: "upload"
      keyPassword = System.getenv("KEY_PASSWORD") ?: props.getProperty("keyPassword")
    }
  }

  buildTypes {
    debug {
      // Install developer builds next to the signed release app so on-device
      // testing never requires uninstalling (and losing) the listener's data.
      applicationIdSuffix = ".debug"
      buildConfigField("boolean", "CRASH_REPORTING_ENABLED", "false")
    }
    release {
      buildConfigField("boolean", "CRASH_REPORTING_ENABLED", "true")
      // PNG crunching has been off since the project skeleton; it is a
      // packaging preference, not part of the R8 decision. Keep it off so the
      // release APK's image bytes match what the app was smoke-tested with.
      isCrunchPngs = false
      // #1702: the proguardFiles below used to be dead because minification
      // was off. R8 now runs with the rules exercised by minifiedDebug.
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }

    // #1702: the installable R8 canary. It is the debug app (same package
    // suffix, same debug key), but it runs the exact release minification and
    // resource shrinking, so a keep-rule regression shows up on a phone
    // without the release key and without touching the signed release app.
    create("minifiedDebug") {
      initWith(getByName("debug"))
      applicationIdSuffix = ".debug"
      // AGP disables optimization and obfuscation for debuggable build types,
      // even when minification is on. The canary must exercise the real release
      // pipeline, so it is not debuggable; it stays installable because it is
      // signed with the debug key (and keeps its own .debug application id).
      isDebuggable = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += listOf("debug")
    }
    // Debug uses AGP's default debug signing (auto-generated ~/.android/debug.keystore).
    // A custom signingConfig pointing at a gitignored ${rootDir}/debug.keystore was
    // removed — it broke every fresh checkout and CI run at :app:validateSigningDebug.
  }
  compileOptions {
    // Java 17, not 11: AGP turns on D8 global synthetics for debuggable builds
    // only when the language level is 14+ (ENABLE_API_MODELING_AND_GLOBAL_SYNTHETICS
    // defaults to getDebuggable() && source/target >= 14). NewPipeExtractor
    // v0.27.1 contains two Java records (SubscriptionItem, Description); with a
    // 11 level D8 fails `:app:mergeExtDexDebug` with "Attempt to create a global
    // synthetic for 'Record desugaring' without a global-synthetics consumer".
    // The release R8 build already handled them; this keeps debug/emulator builds
    // working with the canary-green extractor.
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    // minSdk is 24 and java.time/Base64 arrived in API 26, so on API 24-25 the
    // app died with NoClassDefFoundError. Core library desugaring backports
    // those stdlib classes (lint: "requires API level 26, or core library
    // desugaring"); the dependency lives in `dependencies` below.
    isCoreLibraryDesugaringEnabled = true
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        // Robolectric's NATIVE graphics runtime (the roborazzi snapshots) loads
        // a JNI library; on a modern JDK the load fails unless native access is
        // granted explicitly. Without this the snapshot tests die in
        // DefaultNativeRuntimeLoader instead of comparing images.
        it.jvmArgs("--enable-native-access=ALL-UNNAMED")
      }
    }
  }
  lint {
    // #386 — the inherited lint debt is accepted as a checked-in baseline so
    // `lintDebug` passes and CI can adopt it. The app UI is intentionally
    // Ukrainian (CONTEXT.md) and `values-pl` is only a partial Material3
    // override for TalkBack, so MissingTranslation there is a false positive;
    // the remaining UnsafeOptInUsageError/NewApi entries are pinned for a
    // separate cleanup. A NEW issue outside the baseline still fails.
    baseline = file("lint-baseline.xml")
  }
}

// spec-29 T1 (#210): the release artifact carries the version in its name
// (slukhayka-v1.1.apk, v1.2, v1.3, ...) so downloads are unambiguous across
// releases (US-13). AGP 9 removed the old outputFileName hook, so this reacts
// to SingleArtifact.APK creation with the public Variant API (the documented
// listenToArtifacts replacement) and copies the built APK to the versioned
// name under app/build/outputs/renamed_apks/release/. The name comes from the
// APK's own metadata (BuiltArtifact.versionName), so it can never drift from
// what is actually inside the file. Debug keeps its AGP default name.
androidComponents {
  onVariants(selector().withBuildType("release")) { variant ->
    val renameTask = tasks.register<RenameReleaseApk>("renameReleaseApk") {
      output.set(layout.buildDirectory.dir("outputs/renamed_apks/release"))
      builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
    }
    variant.artifacts.use(renameTask).wiredWith { it.input }.toListenTo(SingleArtifact.APK)
  }
}

// Copies the built release APK to slukhayka-v<versionName>.apk. The input is
// the directory AGP publishes for SingleArtifact.APK; the loader enumerates
// the APKs inside it with their metadata (single APK in our case — no splits).
abstract class RenameReleaseApk : DefaultTask() {
  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val input: DirectoryProperty

  @get:OutputDirectory
  abstract val output: DirectoryProperty

  @get:Internal
  abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

  @TaskAction
  fun rename() {
    val builtArtifacts = builtArtifactsLoader.get().load(input.get())
      ?: throw GradleException("Cannot load built APKs from ${input.get()}")
    builtArtifacts.elements.forEach { artifact ->
      val targetName = "slukhayka-v${artifact.versionName}.apk"
      File(artifact.outputFile).copyTo(output.get().file(targetName).asFile, overwrite = true)
    }
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  // Spec 2026-08-26: ONE protobuf runtime in the APK — protobuf-javalite
  // 3.25.5, the version Firestore's protolite codegen pairs with and the
  // version the JVM probe verified NewPipeExtractor extracts fully on.
  // Three artifacts were fighting over com.google.protobuf classes —
  // Firebase's protolite (old, stripped: NewPipe died invisibly on its
  // missing InvalidProtocolBufferException), NewPipe's javalite 4.35.1, and
  // Firestore's transitive javalite 3.25.1 — and the APK build refuses
  // duplicates. protolite is excluded entirely; its NON-protobuf half (the
  // googleapis common protos Firestore decodes — com.google.type.LatLng et
  // al., without which GeoPoint/WriteBatch crash) ships as the surgical
  // app/libs/protolite-googleapis.jar with com/google/protobuf stripped.
  configurations.all {
    exclude(group = "com.google.firebase", module = "protolite-well-known-types")
    resolutionStrategy {
      force("com.google.protobuf:protobuf-javalite:3.25.5")
    }
  }
  implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))
  // The java.time/Base64 backport for API 24-25 that
  // `isCoreLibraryDesugaringEnabled` above is inert without. Note it is a
  // desugaring input, not a runtime dependency of the app's own classpath.
  // desugar_jdk_libs 2.1.5 does NOT cover java.net.URLEncoder, so
  // NetworkRoute.kt uses the API-1 `encode(String, String)` overload instead
  // of the Charset one — there is no baseline entry left to hide behind.
  coreLibraryDesugaring(libs.desugar.jdk.libs)
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.documentfile)
  implementation(libs.androidx.glance.appwidget)
  implementation(libs.androidx.glance.material3)
  // Spec-38 T3 (#255): the official webkit controller rides the privacy route
  // (ProxyController) and the document-start sensor lockdown (WebViewCompat).
  implementation(libs.androidx.webkit)
  implementation(libs.androidx.work.runtime)
  // Spec-40 #276 (t2): the BiometricPrompt gate for «Код відновлення профілю».
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.media3.exoplayer)
  // #516 — playback data source on the shared OkHttp engine (app DNS/DoH,
  // privacy route, one identity). The DefaultHttpDataSource resolved names
  // through the system resolver and could not ride the route.
  implementation(libs.androidx.media3.datasource.okhttp)
  implementation(libs.androidx.media3.session)
  // ADR-0024: CastPlayer swaps in behind the MediaSession player seam while
  // casting; the receiver itself never touches the network (phone proxy).
  implementation(libs.androidx.media3.cast)
  implementation(libs.play.services.cast.framework)
  implementation(libs.nanohttpd)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  // Spec-23 T4: the endless merged catalogue feed (Paging 3).
  implementation(libs.androidx.paging.runtime)
  implementation(libs.androidx.paging.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // Room's PagingSource DAO support (spec-23 T4 endless feed).
  implementation(libs.androidx.room.paging)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  implementation(libs.firebase.crashlytics)
  // Spec-26 T5: the shared universe-knowledge base (Firestore free tier).
  // Requires a local (gitignored) google-services.json — without it the
  // shared layer is simply absent and the app works as before.
  // Spec-40 #275 (t1): the silent listener identity — Anonymous Auth
  // immediately elevated with generated credentials. Without Firebase keys
  // the identity degrades to the local-only profile.
  implementation(libs.firebase.auth)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // spec-26 T1 (#175): on-device title translation for the Wikidata search
  // fallback — free, no API key, models download once per language pair.
  implementation(libs.mlkit.translate)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // Spec 2026-08-26: YouTube stream extraction for audio-less 4read pages —
  // the watch URL resolves to a progressive audio stream at play/download
  // time. Distribution is JitPack; rhino (deobfuscation) needs keep rules
  // under minification (see proguard-rules.pro).
  implementation(libs.newpipe.extractor)
  implementation(libs.firebase.firestore)

  // spec-38 T4 (#256): the RFC-8484 DoH resolver behind the privacy door —
  // same OkHttp version, one small artifact.
  implementation(libs.okhttp.dnsoverhttps)
  // Spec #361 («Проксі відтворення»): the embedded HTTP server inside the
  // playback proxy — plain sockets on one jar, no other surface.
  implementation(libs.nanohttpd)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  // spec-19 T3: on-device ONNX inference for the recommendation embedder
  // (ai.onnxruntime API). The Android artifact ships the model runner into
  // the app. The desktop (JVM) artifact is deliberately NOT a test
  // dependency — both jars contain the same ai.onnxruntime classes, so a
  // duplicate on the unit-test classpath would be ambiguous. The eval gate
  // script gets the desktop jar via its own configuration below.
  implementation(libs.onnxruntime.android)
  // ADR-0050 / #829 — the Telegram MTProto engine (TDLib), a PINNED prebuilt
  // AAR. It is fetched by downloadTdlib (version + sha256 pinned there) and
  // never committed; preBuild depends on that task so a clean checkout builds.
  implementation(files("libs/tdlib-1.8.67-d1085f9.aar"))

// spec-19 T3: the reproducible eval gate — runRecommendationEval. A host
// JVM script (test sources, so it reuses the fixtures + RecommendationEval)
// that loads the downloaded ONNX model and prints recall@20/NDCG@20 for
// baseline vs semantic, writing the report. The desktop onnxruntime jar
// (with host natives) comes only from this configuration; the android AAR
// is filtered out of the script's classpath.
val evalRuntime: Configuration by configurations.creating

dependencies {
  add("evalRuntime", libs.onnxruntime.jvm)
}

// spec-19 T3: fetches the ONNX model (int8 multilingual-e5-small, ~118 MB)
// into app/src/main/assets/models/e5/. Not committed (GitHub's 100 MB
// file limit); the embedder degrades to the keyword baseline when absent.
val downloadE5Model by tasks.registering(Exec::class) {
  group = "verification"
  description = "Downloads the multilingual-e5-small int8 ONNX model + tokenizer into app/src/main/assets/models/e5"
  commandLine("bash", rootProject.file("scripts/e5-assets.sh"), "download")
}

// spec-26 T4: the residual-measurement gate — runUniverseResidualEval. A
// host JVM script (test sources, reusing the catalog fixture) that runs the
// fixed Wikidata provider against the live API with the real transport and
// classifies the misses by cause, writing the report. ML Kit (T1) is
// device-only, so the harness runs without the translator and says so.
val runUniverseResidualEval by tasks.registering(JavaExec::class) {
  group = "verification"
  description = "Runs the spec-26 T4 residual measurement over the catalog sample with the live Wikidata API; writes the report. Overrides via --args=\"path delayMs limit\"."
  mainClass.set("com.slukhayka.audiobooks.data.universe.RunUniverseResidualEval")
  dependsOn("compileDebugUnitTestKotlin", "processDebugUnitTestJavaRes")
  val compileTask = project.tasks.named("compileDebugUnitTestKotlin")
  val testOutput = (compileTask.get() as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).destinationDirectory
  val resourcesOutput = project.layout.buildDirectory.dir("intermediates/java_res/debugUnitTest/processDebugUnitTestJavaRes/out")
  val testCp = project.configurations.getByName("debugUnitTestRuntimeClasspath")
  classpath = project.files(
    testOutput,
    resourcesOutput
  ) + project.files(testCp)
  args("${projectDir}/docs/specs/2026-08-16-universe-residual-report.md")
  isIgnoreExitValue = false
}

val runRecommendationEval by tasks.registering(JavaExec::class) {
  group = "verification"
  description = "Runs the spec-19 leave-one-out eval gate on saved fixtures with the real ONNX model; prints recall@20 / NDCG@20 and the GO/NO-GO decision."
  mainClass.set("com.slukhayka.audiobooks.data.recommend.RunRecommendationEval")
  // Classpath: test+main outputs, the desktop onnxruntime jar, and the
  // test runtime minus the android AAR (whose ai.onnxruntime classes share
  // the package — the desktop jar must win so its host natives load).
  // Compile the unit tests first (RunRecommendationEval lives in test
  // sources); its output dir carries the main class. The android onnxruntime
  // AAR is excluded from the runtime classpath so the desktop jar (with
  // host natives) resolves the ai.onnxruntime API.
  dependsOn("compileDebugKotlin", "compileDebugUnitTestKotlin", "processDebugUnitTestJavaRes")
  val mainCompileTask = project.tasks.named("compileDebugKotlin")
  val mainOutput = (mainCompileTask.get() as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).destinationDirectory
  val compileTask = project.tasks.named("compileDebugUnitTestKotlin")
  val testOutput = (compileTask.get() as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).destinationDirectory
  val resourcesOutput = project.layout.buildDirectory.dir("intermediates/java_res/debugUnitTest/processDebugUnitTestJavaRes/out")
  val testCp = project.configurations.getByName("debugUnitTestRuntimeClasspath")
    .files.filter { !it.name.contains("onnxruntime-android") }
  classpath = project.files(
    project.configurations.getByName("evalRuntime"),
    mainOutput,
    testOutput,
    resourcesOutput
  ) + project.files(testCp)
  // The model+tokenizer assets live under app/src/main/assets/models/e5;
  // the script resolves them relative to the project dir.
  args("${projectDir}/src/main/assets/models/e5")
  isIgnoreExitValue = false
}
  testImplementation(platform(libs.androidx.compose.bom))
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
  androidTestImplementation(libs.androidx.compose.ui.test.manifest)
  androidTestImplementation(libs.androidx.core)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  androidTestImplementation(libs.androidx.test.rules)
  androidTestImplementation(libs.kotlinx.coroutines.core)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}

// Compose/Robolectric accessibility suites retain large rendered graphs.
// Keep the CI test worker from exhausting Gradle's default heap mid-suite.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
  maxHeapSize = "2g"
  // A test framework can catch a heap OOM and keep the build slot occupied.
  // Fail the exhausted fork immediately, leaving Gradle to report its exit.
  jvmArgs("-XX:+ExitOnOutOfMemoryError")
}

// #423: one source of truth classifies every JVM test into exactly one public
// verification partition. Gradle and the local changed-test selector both
// consume this CLI, so a new test cannot silently disappear between them.
fun partitionTestClasses(
  partition: String,
  cohort: String = "all",
): List<String> {
  val arguments = mutableListOf(
    rootProject.file("scripts/test_partitions.py").absolutePath,
    "--root",
    rootProject.projectDir.absolutePath,
    "list",
    "--partition",
    partition,
    "--cohort",
    cohort,
  )
  return providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("python3", *arguments.toTypedArray())
  }.standardOutput.asText.get().lineSequence().filter(String::isNotBlank).toList()
}

// The classifier shells out to Python and reads every test source, so resolve
// the lists lazily: a build pays for at most the one partition it runs, and
// non-test invocations (assemble, install, IDE sync) pay nothing at all.
fun partitionClasses(partition: String, cohort: String = "all"): Provider<List<String>> =
  providers.provider { partitionTestClasses(partition, cohort) }

// These aliases reuse AGP's standard Test task. Kover 0.9.9 instruments that
// task and emits one portable testDebugUnitTest.ic report in each CI job.
val partitionAliases = mapOf(
  "testPureJvm" to partitionClasses("pure-jvm"),
  "testRoomRobolectric" to partitionClasses("room-robolectric"),
  "testRoomNativeSdk35" to partitionClasses("room-robolectric", "native-sdk35"),
  "testRoomNativeSdk36" to partitionClasses("room-robolectric", "native-sdk36"),
  "testRoomNativeDefault" to partitionClasses("room-robolectric", "native-default"),
  "testRoomRobolectricOnly" to partitionClasses("room-robolectric", "non-native"),
  "testComposeRoborazzi" to partitionClasses("compose-roborazzi"),
)
val requestedPartitionAliases = gradle.startParameter.taskNames
  .map { it.substringAfterLast(':') }
  .filter(partitionAliases::containsKey)
  .distinct()
if (requestedPartitionAliases.size > 1) {
  throw GradleException("Run JVM test partitions separately, or use scripts/test-all.sh")
}

afterEvaluate {
  val baseJvmTest = tasks.named<org.gradle.api.tasks.testing.Test>("testDebugUnitTest")
  partitionAliases.forEach { (alias, _) ->
    tasks.register(alias) {
      group = "verification"
      description = when (alias) {
        "testPureJvm" -> "Runs pure JVM tests without Robolectric."
        "testRoomRobolectric" -> "Runs Room and other non-snapshot Robolectric tests."
        "testRoomNativeSdk35" -> "Runs the isolated SDK 35 native Room cohort."
        "testRoomNativeSdk36" -> "Runs the isolated SDK 36 native Room cohort."
        "testRoomNativeDefault" -> "Runs the isolated default-SDK native Room cohort."
        "testRoomRobolectricOnly" -> "Runs Robolectric tests that do not load native Room."
        else -> "Runs Compose and Roborazzi snapshot tests."
      }
      dependsOn(baseJvmTest)
    }
  }
  requestedPartitionAliases.singleOrNull()?.let { requestedAlias ->
    val selectedClasses = providers.gradleProperty("test.selectedClasses").orNull
      ?.split(',')
      ?.filter(String::isNotBlank)
      ?: partitionAliases.getValue(requestedAlias).get()
    baseJvmTest.configure {
      systemProperty("slukhayka.test.workerCohort", requestedAlias)
      if (requestedAlias == "testRoomRobolectric") {
        // A fresh fork per class is intentionally stronger than grouping by
        // today's SDK list: future SDK/native SQLite combinations are isolated
        // automatically, without another hard-coded cohort table.
        maxParallelForks = 1
        forkEvery = 1
      } else if (requestedAlias.startsWith("testRoomNative")) {
        // Native SQLite keeps process-wide state even inside one Robolectric
        // SDK cohort. Reuse can therefore contaminate the next Room class.
        // Four fresh workers at a time match GitHub's public Linux runner and
        // retain isolation without serializing the entire SDK 36 cohort.
        maxParallelForks = 4
        forkEvery = 1
      } else {
        if (requestedAlias == "testPureJvm") {
          // Pure JVM tests do not initialise Android/Robolectric or native
          // SQLite state, so they can safely use the otherwise idle cores.
          // Cap the fan-out to keep local builds responsive and avoid making
          // CI workers contend for memory.
          maxParallelForks = minOf(4, Runtime.getRuntime().availableProcessors())
        } else if (requestedAlias == "testRoomRobolectricOnly") {
          // Only the hosted matrix opts into four 2 GiB heaps.
          // Keep the two-worker ceiling on local and shared build machines.
          val limit = if (providers.gradleProperty("test.hostedRobolectric").orNull == "true") 4 else 2
          maxParallelForks = minOf(limit, Runtime.getRuntime().availableProcessors())
          // Only the plain Application cohort can share an SDK 36 sandbox.
          forkEvery = if (providers.gradleProperty("test.batchSdk36").orNull == "true") 4 else 1
        } else {
          maxParallelForks = 1
        }
      }
      if (requestedAlias.startsWith("testRoomNative")) {
        val workerIdentityFile = layout.buildDirectory.file("test-worker-identities.tsv")
        systemProperty(
          "slukhayka.test.workerIdentityFile",
          workerIdentityFile.get().asFile.absolutePath,
        )
        // The probe is part of the CI contract. Declaring it as task output
        // makes Gradle restore it with a cached test result and rerun the task
        // when the report is absent instead of leaving upload-artifact empty.
        outputs.file(workerIdentityFile).withPropertyName("workerIdentityReport")
        doFirst { workerIdentityFile.get().asFile.delete() }
      }
      filter {
        isFailOnNoMatchingTests = true
        selectedClasses.forEach(::includeTestsMatching)
      }
    }
  }
}

tasks.register<Exec>("validateTestPartitions") {
  group = "verification"
  description = "Checks that every JVM test belongs to exactly one test partition."
  workingDir(rootProject.projectDir)
  commandLine(
    "python3",
    rootProject.file("scripts/test_partitions.py").absolutePath,
    "--root",
    rootProject.projectDir.absolutePath,
    "validate",
  )
}

// A coverage aggregation job downloads the partition IC files here and
// skips testDebugUnitTest while generating reports. Local Kover use continues
// to run the standard full test task as before.
kover {
  reports {
    providers.gradleProperty("kover.additionalBinaryReportsDir").orNull?.let { reportsDir ->
      val binaryReports = fileTree(reportsDir) { include("**/*.ic") }
      if (sdk36PreflightXml != null) {
        // The SDK 36 tests instrument Debug. The preflight does not need
        // compilation for Release or MinifiedDebug to read that report.
        variant("debug") {
          xml { xmlFile.set(file(sdk36PreflightXml)) }
          additionalBinaryReports.addAll(binaryReports)
        }
      } else {
        // Every partition IC comes from testDebugUnitTest, so the aggregate
        // report is the Debug variant. The total report also builds the
        // MinifiedDebug and Release variants: measured 2027-01-01, the two
        // report tasks take ~9 s while that extra compilation fills most of
        // the coverage job's 7m47s. Pin the canonical paths the CI step and
        // verify_partition_coverage.py read.
        variant("debug") {
          xml { xmlFile.set(layout.buildDirectory.file("reports/kover/report.xml")) }
          html { htmlDir.set(layout.buildDirectory.dir("reports/kover/html")) }
          additionalBinaryReports.addAll(binaryReports)
        }
      }
    }
  }
}

// #708 — the live metadata spike is manual only: forward its -D properties
// into the TEST JVM (Gradle CLI -D goes to the Gradle JVM, not the forked test
// JVM, so System.getProperty() in the test saw nothing and the gated test
// silently skipped).
tasks.withType<Test>().configureEach {
    listOf(
        "newpipe.spike", "spike.video", "spike.playlist", "spike.channel",
        // The scheduled YouTube contract canary (YouTubeContractCanaryTest)
        // rides the same forwarding so its gate and probe URL reach the JVM.
        "youtube.canary", "youtube.canary.video",
    ).forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
}

// #772 — test stdout must be visible: silent measurements are worse than none.
tasks.withType<Test>().configureEach {
    testLogging { showStandardStreams = true }
}

// #779 — the in-process Python engine. Version must match buildPython.
if (pureJvmOnly) {
  // Use only the same API jar as the plugin, without its legacy annotations-java5 dependency.
  dependencies.add(
    "implementation",
    "com.chaquo.python.runtime:chaquopy_java:${libs.versions.chaquopy.get()}@jar",
  )
} else {
  extensions.configure<com.chaquo.python.ChaquopyExtension> {
    defaultConfig {
      version = "3.14"
      buildPython("python3.14")
    }
  }
}

// #779 — Chaquopy 17.0.0 cannot live inside a configuration cache entry: the
// plugin starts an external Python process at configuration time and its
// `extract*PythonBuildPackages` task holds non-serializable Gradle internals.
// With the cache ON the build does not merely warn, it FAILS while storing the
// entry — verified 2026-09-13 — so `org.gradle.configuration-cache.problems=warn`
// does not help (that flag downgrades reported problems, not a store failure).
//
// `notCompatibleWithConfigurationCache` is Gradle's sanctioned escape hatch:
// instead of failing, Gradle disables the cache for the builds that touch these
// tasks and says so. Only Chaquopy's own tasks are marked, so the rest of the
// project keeps the cache everywhere it holds today.
tasks.matching { it.javaClass.name.startsWith("com.chaquo.python") }
    .configureEach {
        notCompatibleWithConfigurationCache(
            "Chaquopy 17 starts an external Python process and is not configuration-cache serializable"
        )
    }

// #487 — a RELEASE build must never ship without the E5 model: a missing asset
// is a build failure, not a silent keyword-only APK. `downloadE5Model` is the
// only supported way to produce the assets, and this task is wired into the
// release pipeline so the failure is mechanical instead of invisible.
val verifyE5ModelAssets = tasks.register<Exec>("verifyE5ModelAssets") {
    group = "verification"
    description = "Checks both release E5 assets against their pinned SHA-256 digests"
    mustRunAfter("downloadE5Model")
    commandLine("bash", rootProject.file("scripts/e5-assets.sh"), "verify")
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyE5ModelAssets)
}

// #829 — the Telegram MTProto engine (TDLib) as a PINNED prebuilt AAR.
// Maven Central's only artifact is `ca.denisab85:tdlib` 1.8.8 (2022-11-12), so
// the maintained prebuilt release is the source. The AAR is never committed
// (40 MB); the version AND its sha256 are pinned here, and a mismatch fails the
// download instead of silently building against a different binary — the same
// discipline as downloadE5Model.
val downloadTdlib by tasks.registering(Exec::class) {
  group = "verification"
  description = "Downloads the pinned TDLib 1.8.67-d1085f9 AAR (sha256-verified) into app/libs"
  val libsDir = file("libs")
  val aarFile = libsDir.resolve("tdlib-1.8.67-d1085f9.aar")
  doFirst {
    libsDir.mkdirs()
    if (aarFile.exists()) logger.lifecycle("tdlib AAR already present — skipping download")
  }
  commandLine(
    "bash", "-c",
    """
      set -euo pipefail
      mkdir -p "${'$'}(pwd)/libs"
      target="libs/tdlib-1.8.67-d1085f9.aar"
      if [ -f "${'$'}target" ]; then exit 0; fi
      url="https://github.com/FaiBah/TDLibAndroidPrebuilt/releases/download/v1.8.67-d1085f9-Java/tdlib.aar"
      expected="d54097da1ff2d8ed32cbf2dbe42ef4ce59b14d0bb7d4561d267a968d63135c91"
      tmp="${'$'}(mktemp)"
      curl -sL --max-time 1200 -o "${'$'}tmp" "${'$'}url"
      actual="${'$'}(sha256sum "${'$'}tmp" | awk '{print ${'$'}1}')"
      if [ "${'$'}actual" != "${'$'}expected" ]; then
        echo "TDLib AAR sha256 mismatch: got ${'$'}actual, expected ${'$'}expected" >&2
        rm -f "${'$'}tmp"
        exit 1
      fi
      mv "${'$'}tmp" "${'$'}target"
      echo "TDLib AAR verified (${'$'}expected)"
    """.trimIndent()
  )
}

// #829 — the AAR is a compile dependency, so the pinned artifact must exist
// before any build; the download task is the only supported producer.
tasks.named("preBuild") { dependsOn(downloadTdlib) }

// #1702 — the minified canary deliberately ships without google-services.json:
// it is an installable keep-rule check, not a Firebase release. The Crashlytics
// mapping upload therefore has no app id (gmpAppId/minifiedDebug.txt) and would
// fail assembleMinifiedDebug. Release still uploads its mapping in CI.
tasks.matching { it.name == "uploadCrashlyticsMappingFileMinifiedDebug" }
    .configureEach { enabled = false }
