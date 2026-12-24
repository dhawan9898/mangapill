import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.detekt)
}

// The release key is not in the repository. CI restores it from repository secrets and passes it
// through these variables; for a signed local build, set the same ones. Without them the release
// APK is left unsigned.
val releaseKeystore: String? = System.getenv("KEYSTORE_FILE")
val releaseKeyPassword: String? = System.getenv("KEYSTORE_PASSWORD")
val hasReleaseKey = releaseKeyPassword != null && releaseKeystore?.let { file(it).exists() } == true

android {
    namespace = "com.mangapill.app"
    // Newer Compose needs the 37.1 APIs to compile against. targetSdk below is what decides
    // how the app behaves on a phone, and it has not moved.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.mangapill.app"
        minSdk = 26
        targetSdk = 34
        // CI passes -PversionCode / -PversionName (derived from the release tag) so every release upgrades the last.
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Sign-in and sync (the Supabase project shared with AniStream and CineStream). Both values
        // are public by design; without them the account section stays hidden.
        buildConfigField("String", "SUPABASE_URL", "\"${System.getenv("SUPABASE_URL") ?: ""}\"")
        buildConfigField("String", "SUPABASE_KEY", "\"${System.getenv("SUPABASE_ANON_KEY") ?: ""}\"")
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Every release is signed with the same key, so each new APK installs over the previous one.
    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(releaseKeystore!!)
                storePassword = releaseKeyPassword
                keyAlias = System.getenv("KEY_ALIAS") ?: "mangapill"
                keyPassword = System.getenv("KEY_PASSWORD") ?: releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // Unused code and resources are dropped; see proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        // android.* calls that are not mocked return defaults instead of throwing.
        unitTests.isReturnDefaultValues = true
        // Database and screen tests run on Robolectric.
        unitTests.isIncludeAndroidResources = true
    }
    lint {
        // Dependabot already proposes upgrades; new releases must not change what CI reports.
        disable += setOf("GradleDependency")
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Static analysis. The baseline holds what existed when detekt was added, so only new findings fail.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    baseline = rootProject.file("config/detekt/baseline.xml")
    source.setFrom("src/main/java", "src/test/java", "src/testDebug/java")
}

tasks.withType<Test>().configureEach {
    // A stuck test fails the run instead of holding it for hours.
    timeout.set(Duration.ofMinutes(20))
    // Robolectric downloads Android itself from Maven Central; MAVEN_REPO_URL points it at a mirror.
    System.getenv("MAVEN_REPO_URL")?.let { systemProperty("robolectric.dependency.repo.url", it) }
    // ScreenshotsTest only runs when SCREENSHOTS=1, and needs more memory than the other tests.
    inputs.property("screenshots", System.getenv("SCREENSHOTS") ?: "")
    if (System.getenv("SCREENSHOTS") == "1") {
        systemProperty("roborazzi.test.record", "true")
        systemProperty("robolectric.pixelCopyRenderMode", "hardware")
        maxHeapSize = "3g"
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    // Background downloads
    implementation(libs.androidx.work.runtime.ktx)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Networking & HTML Scraping
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.jsoup)

    // Image Loading
    implementation(libs.coil.compose)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)

    // JVM unit tests (parsers run on plain Jsoup/JSON, no device needed).
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in unit tests; the real library stands in for it.
    testImplementation("org.json:json:20240303")
    // Android and Compose tests on the JVM, no emulator needed.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.roborazzi)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.okhttp.mockwebserver)
}
