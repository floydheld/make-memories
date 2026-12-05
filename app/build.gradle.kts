plugins {
    alias(libs.plugins.android.application)
}

// The app's own key, for published releases. It and its password stay on the computer that builds releases, outside the project: there
// ~/.gradle/gradle.properties says where it is (makememories.storeFile, an absolute path) and its password (makememories.storePassword; with
// makememories.keyPassword too when the key's own differs). Elsewhere (a sandbox, F-Droid's build server) release builds come out unsigned,
// to be signed by whoever builds them, and debug builds take that machine's debug key.
val signing = (findProperty("makememories.storeFile") as String?)?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "io.github.floydheld.makememories"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "io.github.floydheld.makememories"
        minSdk = 36
        targetSdk = 37
        // raised for each release by release.sh
        versionCode = 11
        versionName = "1.1-beta10"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // signed with the app's own key (see signing)
    signingConfigs {
        if (signing != null) create("app") {
            storeFile = signing
            storePassword = findProperty("makememories.storePassword") as String?
            keyAlias = "release"
            keyPassword = (findProperty("makememories.keyPassword") ?: findProperty("makememories.storePassword")) as String?
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
            // what the app reaches only by name (see proguard-rules.pro)
            proguardFiles("proguard-rules.pro")
            if (signing != null) signingConfig = signingConfigs.getByName("app")
        }
    }
    // no dependency list in the APK: it is encrypted for Google Play only, and F-Droid and IzzyOnDroid don't take APKs with it
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    // the unit tests (see src/test) reach code whose files also use Android's classes, which do nothing there
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        // duplicate metadata files from smbj's crypto dependencies
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.smbj)
    implementation(libs.androidx.exifinterface)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.work.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}