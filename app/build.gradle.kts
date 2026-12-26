plugins { alias(libs.plugins.android.application) }

// The single place where the version lives. Tag a release as v<appVersion>.
val appVersion = "1.0.0"
val (major, minor, patch) = appVersion.split(".").map { it.toInt() }

// The signing key is never in the repository; it arrives through the environment.
val keystorePath: String? = System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() && file(it).exists() }

android {
    namespace = "io.github.yayaya142.photoframe"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.yayaya142.photoframe"
        minSdk = 30
        targetSdk = 37
        versionCode = major * 10000 + minor * 100 + patch
        versionName = appVersion
        buildConfigField("String", "UPDATE_REPO", "\"yayaya142/photo-frame-app\"")
    }
    androidResources { localeFilters += listOf("en", "iw") }
    buildFeatures { buildConfig = true }

    signingConfigs {
        if (keystorePath != null) create("release") {
            storeFile = file(keystorePath)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "photoframe"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        abortOnError = true
        checkDependencies = false
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
            it.testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
        }
    }
}

dependencies {
    implementation(libs.core)
    implementation(libs.activity)
    implementation(libs.work)
    implementation(libs.coroutines)
    implementation(libs.exif)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.test.core)
}
