plugins { alias(libs.plugins.android.application) }

// The single place where the version lives. Tag a release as v<appVersion>.
val appVersion = "2.1.1"
val (major, minor, patch) = appVersion.split(".").map { it.toInt() }

// The signing key is never in the repository; it arrives through the environment.
val keystorePath: String? = System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() && file(it).exists() }

/** Android itself, for the unit tests. */
val testAndroidJars = listOf("16-robolectric-13921718-2-i7", "13-robolectric-9030017-i7", "11-robolectric-6757853-i7").map { version ->
    // One configuration each, because Gradle keeps only the newest version within one.
    configurations.create("testAndroid" + version.substringBefore('-')) {
        isTransitive = false
        dependencies.add(project.dependencies.create("org.robolectric:android-all-instrumented:$version"))
    }
}
val testAndroid = tasks.register<Sync>("testAndroid") {
    from(testAndroidJars)
    into(layout.buildDirectory.dir("test-android"))
}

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
    packaging {
        // Signatures and data of the full cryptography library, of which the app uses a few ciphers.
        resources.excludes += listOf("META-INF/versions/**", "META-INF/LICENSE*", "META-INF/*.kotlin_module", "org/bouncycastle/pqc/**", "org/bouncycastle/x509/**")
    }
    androidResources { localeFilters += listOf("en") }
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro")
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
            it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
            it.environment("LC_ALL", "C.UTF-8") // For files with Hebrew names.
            // Robolectric would fetch these by itself, past Gradle's verification.
            it.dependsOn(testAndroid)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", testAndroid.get().destinationDir.path)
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
    implementation(libs.zxing)
    implementation(libs.smbj)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.test.core)
}
