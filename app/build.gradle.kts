plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android {
    namespace = "com.fire17.livecalltx"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.fire17.livecalltx"
        minSdk = 29; targetSdk = 35
        versionCode = 2; versionName = "0.1.1"
    }
    // No BuildConfig: nothing secret (or anything else) is baked into the APK.
    buildFeatures { buildConfig = false }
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
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real org.json (android.jar's is a stub in JVM tests)
}
