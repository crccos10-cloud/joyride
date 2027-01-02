plugins { id("com.android.application") }

android {
    namespace = "inc.fun.joyride"
    compileSdk = 37
    // F-Droid requires the APK signature block to omit Play dependency metadata.
    dependenciesInfo { includeInApk = false }
    // Package native libraries unchanged so builds match with or without the NDK.
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
    defaultConfig {
        applicationId = "inc.fun.joyride"
        minSdk = 31
        targetSdk = 37
        versionCode = 33
        versionName = "0.1.30-aihub-v3"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.named("main") {
        java.directories.add("../kernel/service/src")
        kotlin.directories.add("../kernel/service/src")
        assets.directories.add("../kernel/runtime")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    val releaseStore = providers.environmentVariable("SKYDROID_STORE").orNull
    if (releaseStore != null) {
        signingConfigs.create("prototype") {
            storeFile = file(releaseStore)
            storePassword = providers.environmentVariable("SKYDROID_PASSWORD").get()
            keyAlias = "skydroid"
            keyPassword = storePassword
        }
    }
    // Fixed signing key from the GitHub Actions secrets (AIHUB_KEYSTORE_BASE64 decoded by the
    // workflow). When present, every debug APK is signed with the same key so it can be installed
    // as an in-place update. Without it the default per-runner debug key is used as before.
    val fixedStore = providers.environmentVariable("AIHUB_KEYSTORE_PATH").orNull
        ?.takeIf { it.isNotBlank() && file(it).exists() }
    if (fixedStore != null) {
        val fixedSigning = signingConfigs.getByName("debug")
        fixedSigning.storeFile = file(fixedStore)
        fixedSigning.storePassword = providers.environmentVariable("AIHUB_KEYSTORE_PASS").orNull.orEmpty()
        fixedSigning.keyAlias = providers.environmentVariable("AIHUB_KEY_ALIAS").orNull
            ?.takeIf { it.isNotBlank() } ?: "aihub"
        fixedSigning.keyPassword = providers.environmentVariable("AIHUB_KEY_PASS").orNull
            ?.takeIf { it.isNotBlank() } ?: fixedSigning.storePassword
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseStore != null) signingConfig = signingConfigs.getByName("prototype")
        }
        debug { applicationIdSuffix = ".debug" }
    }
}

dependencies {
    implementation("androidx.activity:activity:1.13.0")
    implementation("androidx.browser:browser:1.10.0")
    implementation("io.github.dokar3:quickjs-kt-android:1.0.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
