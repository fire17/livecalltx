plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.parcelize") }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android {
    namespace = "com.fire17.livecalltx"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.fire17.livecalltx.shield"
        minSdk = 29; targetSdk = 35
        versionCode = 109; versionName = "0.4.0-b10"
        // iroh-android ships native code; Tami's phone is arm64 (same filter as Storage Genie).
        ndk { abiFilters += "arm64-v8a" }
    }
    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
            // REQUIRED: iroh-ffi ships JNA desktop binaries inside the AAR that Android never loads.
            excludes += setOf(
                "/win32-x86-64/**", "/win32-x86/**",
                "/darwin-aarch64/**", "/darwin-x86-64/**", "/darwin/**",
                "/linux-x86-64/**", "/linux-aarch64/**", "/linux-arm/**",
            )
        }
    }
    // No BuildConfig: nothing secret (or anything else) is baked into the APK.
    // aidl: the Shizuku shell-service interface ported from ShizuCallRecorder (capture start/stop only).
    buildFeatures { buildConfig = false; aidl = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // One app-only signer approved by the owner. CI restores it outside the checkout.
    // No credential values in Gradle properties, command arguments or BuildConfig.
    val ksFile = System.getenv("LCTX_KEYSTORE_FILE")
    val ksPass = System.getenv("LCTX_KEYSTORE_PASSWORD")
    signingConfigs {
        if (!ksFile.isNullOrBlank() && !ksPass.isNullOrBlank()) create("livecalltx") {
            storeFile = file(ksFile); storePassword = ksPass
            keyAlias = "livecalltx-debug"; keyPassword = ksPass; storeType = "PKCS12"
        }
    }
    buildTypes { getByName("release") {
        isMinifyEnabled = false
        signingConfigs.findByName("livecalltx")?.let { signingConfig = it }
    } }
    lint { abortOnError = false; checkReleaseBuilds = false }
    testOptions { unitTests.isReturnDefaultValues = true }
}
tasks.withType<Test>().configureEach { systemProperty("lctx.project", projectDir.absolutePath) }
dependencies {
    // Read-only Genie Link (copied from Storage Genie, proven on a real phone).
    implementation("computer.iroh:iroh-android:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // v0.2.0: ShizuCallRecorder capture port (GPLv3+, see LICENSE and NOTICE). Same Shizuku versions as upstream.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("androidx.annotation:annotation:1.9.1")
    // v0.3.5: Live 1.1 over WebRTC. Exact pin from Maven Central (BSD-3-Clause; AAR sha256
    // fc7c8d027eb33860ccbb7847988f7f942d44a92d1f575348bba6c0250cde4071). Its manifest declares no permissions.
    implementation("io.github.webrtc-sdk:android:144.7559.15")
    // Compile-time only (hidden IContentProvider); the real framework class is used at runtime, never packaged.
    compileOnly(project(":android-framework-hidden-stubs"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real org.json (android.jar's is a stub in JVM tests)
}
