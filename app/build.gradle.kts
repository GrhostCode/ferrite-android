import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersion = providers.gradleProperty("ferrite.version").get()
// 1.2.3 -> 10203. Monotonic as long as minor/patch stay below 100.
val versionCodeFromName = appVersion.split(".").map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c }

// Release signing comes from ~/.local/share/ferrite/android/signing.properties
// (written by scripts/make-keystore.sh). Never committed.
val signingProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".local/share/ferrite/android/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.ferrite.android"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.ferrite.android"
        minSdk = 26
        targetSdk = 36
        versionCode = versionCodeFromName
        versionName = appVersion
        buildConfigField("String", "UPDATE_REPO", "\"GrhostCode/ferrite-android\"")
    }

    signingConfigs {
        if (signingProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    // One APK per ABI keeps GeckoView's native libraries from bloating every download.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    // Compress native libraries: GeckoView's libxul is ~150 MB uncompressed, ~55 MB compressed.
    // Costs a little install-time extraction, saves most of the download.
    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.mozilla.geckoview:geckoview:160.0.20261104181552")
    implementation("info.guardianproject:tor-android:0.4.9.17")
    implementation("info.guardianproject:jtorctl:0.4.5.7")
    // 0.32 restores CommonMark's support for Android API 24–29.
    val commonMark = "0.32.0"
    implementation("org.commonmark:commonmark:$commonMark")
    implementation("org.commonmark:commonmark-ext-gfm-tables:$commonMark")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:$commonMark")
    implementation("org.commonmark:commonmark-ext-task-list-items:$commonMark")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
