import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "cloud.trotter.log.strength"
    compileSdk = 37

    defaultConfig {
        applicationId = "cloud.trotter.log.strength"
        minSdk = 26
        targetSdk = 37
        // CI supplies these from the release tag (publish-internal.yml);
        // absent, local builds keep the dev defaults. Phone takes the code,
        // :wear code + 1. Every upload needs a distinct, increasing code.
        versionCode = providers.gradleProperty("STRENGTHLOG_VERSION_CODE").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("STRENGTHLOG_VERSION_NAME").orNull ?: "0.1"
    }

    // The release signing key is user-held and never enters this repo (public
    // repo, CLAUDE.md data principles) — these four values only exist as
    // Gradle properties supplied locally (~/.gradle/gradle.properties, a
    // -P flag, or an ORG_GRADLE_PROJECT_ env var), never as project files.
    // Absent (the common case: CI, or any non-signing dev build), the
    // release build type is simply left unsigned — see docs/RELEASE.md.
    val releaseStoreFile = providers.gradleProperty("STRENGTHLOG_RELEASE_STORE_FILE")
    signingConfigs {
        create("release") {
            releaseStoreFile.orNull?.let { storeFile = file(it) }
            providers.gradleProperty("STRENGTHLOG_RELEASE_STORE_PASSWORD").orNull?.let { storePassword = it }
            providers.gradleProperty("STRENGTHLOG_RELEASE_KEY_ALIAS").orNull?.let { keyAlias = it }
            providers.gradleProperty("STRENGTHLOG_RELEASE_KEY_PASSWORD").orNull?.let { keyPassword = it }
        }
    }

    buildTypes {
        release {
            // R8 on for the shipping build (PLAN.md A9);
            // :wear shrinks too.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // AndroidX ships two native libs (graphics.path, datastore); the
            // symbol table rides inside the bundle so Play can symbolicate
            // their crash frames — no separate symbols upload.
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
            if (releaseStoreFile.isPresent) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    sourceSets.getByName("test").kotlin.srcDir("../data/src/testFixtures/kotlin")

    lint {
        ignoreTestSources = true
    }

    testOptions {
        val gcLogDir = layout.buildDirectory.dir("test-gc").get().asFile
        val recordStoreShots = providers.gradleProperty("storeShots").orNull == "true"
        val recordUiAudit = providers.gradleProperty("uiAudit").orNull == "true"
        val harnessTests = providers.gradleProperty("harnessTests").orNull == "true"
        val playtestScript = providers.gradleProperty("playtest").orNull
        val playtestDir = layout.buildDirectory.dir("outputs/playtest").get().asFile
        val uiAuditDir = layout.buildDirectory.dir("outputs/ui-audit").get().asFile
        val previewShotsDir = layout.buildDirectory.dir("outputs/preview").get().asFile
        val storeShotsDir = layout.buildDirectory.dir("outputs/store").get().asFile
        val listingImagesDir = layout.buildDirectory.dir("outputs/listing").get().asFile
        unitTests.all {
            it.doFirst { gcLogDir.mkdirs() }
            it.jvmArgs("-Xlog:gc:file=${gcLogDir.absolutePath}/gc-%p.log")
            it.useJUnitPlatform()
            it.systemProperty("storeShots.dir", storeShotsDir.absolutePath)
            it.systemProperty("previewShots.dir", previewShotsDir.absolutePath)
            it.systemProperty("listingImages.dir", listingImagesDir.absolutePath)
            it.systemProperty("listing.dir", rootProject.file("play/listing/en-US").absolutePath)
            it.systemProperty("uiAudit.record", recordUiAudit.toString())
            it.systemProperty("uiAudit.dir", uiAuditDir.absolutePath)
            it.systemProperty("playtest.script", playtestScript ?: "")
            it.systemProperty("playtest.dir", playtestDir.absolutePath)
            it.systemProperty("playtest.captureFrom", providers.gradleProperty("playtestCaptureFrom").orNull ?: "0")
            it.systemProperty("roborazzi.test.record", (recordStoreShots || recordUiAudit || playtestScript != null).toString())
            // A stall uploads this GC log with the test reports (#607).
            it.maxHeapSize = "3g"
            it.maxParallelForks = 2
            // An exhausted heap fails the task at once with its error instead of stalling into the job timeout.
            it.jvmArgs("-XX:+ExitOnOutOfMemoryError")
            if (playtestScript != null) {
                it.outputs.dir(playtestDir)
                it.outputs.upToDateWhen { false }
                it.outputs.cacheIf { false }
            } else {
                it.exclude("cloud/trotter/log/strength/playtest/PlaytestReplayTest.class")
                if (!harnessTests) {
                    it.exclude("cloud/trotter/log/strength/playtest/**")
                }
            }
            if (recordUiAudit) {
                it.outputs.dir(uiAuditDir)
                it.outputs.upToDateWhen { false }
                it.outputs.cacheIf { false }
            } else {
                it.exclude("cloud/trotter/log/strength/audit/**")
            }
            if (recordStoreShots) {
                // A cached test task must never stand in for a render.
                it.outputs.dir(storeShotsDir)
                it.outputs.dir(previewShotsDir)
                it.outputs.dir(listingImagesDir)
                it.outputs.upToDateWhen { false }
                it.outputs.cacheIf { false }
            } else {
                it.exclude("cloud/trotter/log/strength/store/**")
            }
            // A hung test fails in minutes and, on CI, names itself instead of
            // holding the job to GitHub's six-hour limit (#310).
            it.timeout.set(Duration.ofMinutes(20))
            if (providers.environmentVariable("CI").isPresent) {
                it.testLogging.events("started", "failed")
                // A timed-out task writes no XML report, so the log is the only place a failure's message survives.
                it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
        unitTests.isIncludeAndroidResources = true // Robolectric
    }
}

// The baselineprofile plugin adds two more release variants to this module
// (`nonMinifiedRelease`, which the generator runs against, and
// `benchmarkRelease`, for macrobenchmarks this repo doesn't have). `assemble`
// would build both on every CI run and every `./gradlew build` here, for a
// profile that is generated a handful of times a year — so they only exist when
// asked for. Consuming the profile needs none of this: the release build reads
// the checked-in `src/release/generated/baselineProfiles` either way.
androidComponents {
    val generatingProfile = providers.gradleProperty("baselineProfileGeneration").orNull == "true"
    beforeVariants(selector().withBuildType("nonMinifiedRelease")) { it.enable = generatingProfile }
    beforeVariants(selector().withBuildType("benchmarkRelease")) { it.enable = false }
}

// The disabled variants above are deliberate (the beforeVariants block is the
// mechanism the warning suggests checking), so the configure-time notice is
// suppressed rather than repeated on every build.
baselineProfile {
    warnings {
        disabledVariants = false
    }
}

kotlin {
    jvmToolchain(17)
}

// Recomposition hygiene evidence: `./gradlew :app:compileDebugKotlin
// -PcomposeMetrics=true` writes the stability/skippability reports to
// app/build/compose-metrics. Off by default — the reports cost a full
// non-incremental Kotlin compile, and nothing in a normal build reads them.
composeCompiler {
    if (providers.gradleProperty("composeMetrics").orNull == "true") {
        val dir = layout.buildDirectory.dir("compose-metrics")
        reportsDestination = dir
        metricsDestination = dir
    }
}

// Run all Hilt processing through KSP. Hilt's separate javac aggregating task
// bundles a kotlin-metadata reader that can't parse Kotlin 2.4's class metadata;
// disabling it keeps Hilt on KSP, which handles the current metadata version.
hilt {
    enableAggregatingTask = false
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":data"))
    // BackupService/CsvHistoryService (:transfer's Uri-free core, D9) — the
    // Data/Backup screen supplies the SAF Uri->stream plumbing on top.
    implementation(project(":transfer"))

    // Installs the baseline profile below on first run for devices that don't
    // get it from Play's cloud profiles (sideloads, and the release APK
    // docs/RELEASE.md builds).
    implementation(libs.androidx.profileinstaller)
    // The generator module's output, compiled AOT into the release build.
    baselineProfile(project(":baselineprofile"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.ui.tooling.preview)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.kotlinx.coroutines.core)
    // Wear Data Layer: publish snapshots + receive set-edit deltas. The
    // play-services adapter gives Task.await() so the flow pipeline stays suspend.
    implementation(libs.play.services.wearable)
    implementation(libs.play.services.location)
    implementation(libs.kotlinx.coroutines.play.services)
    // DataModule constructs the Room DB and Preferences DataStore, so the app
    // module depends on them directly (they are not part of :data's API).
    implementation(libs.room.runtime)
    implementation(libs.androidx.datastore.preferences)
    // Quiet, deferrable daily SAF backups.
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.documentfile)

    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
    implementation(libs.kotlinx.serialization.json)
    // The null Health Connect provider's SAM return type is not exposed by :transfer.
    testImplementation(libs.androidx.health.connect.client)
    // Robolectric (JUnit4, run via the vintage engine under the JUnit platform)
    // for ViewModel wiring tests against a real in-memory Room DB.
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.junit4)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.navigation.testing)
    testRuntimeOnly(libs.junit.vintage.engine)
    // compose-ui-test on Robolectric (A7): semantics smoke tests for the
    // TalkBack-facing content descriptions/state without a device.
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
