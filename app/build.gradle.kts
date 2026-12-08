plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android {
    namespace = "com.fire17.livecalltx"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.fire17.livecalltx"
        minSdk = 29; targetSdk = 35
        versionCode = 1; versionName = "0.1.0"
    }
    // No BuildConfig: nothing secret (or anything else) is baked into the APK.
    buildFeatures { buildConfig = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // Debug signing: the default AGP debug keystore, generated fresh on each CI runner (the signer changes per build,
    // so an update may need an uninstall). Owner-approved hook, NOT active yet:
    // val ksB64 = System.getenv("LCTX_KEYSTORE_B64")         // decoded by apk.yml into $RUNNER_TEMP, path in LCTX_KEYSTORE_FILE
    // val ksFile = System.getenv("LCTX_KEYSTORE_FILE"); val ksPass = System.getenv("LCTX_KEYSTORE_PASSWORD")
    // signingConfigs {
    //     if (!ksFile.isNullOrBlank() && !ksPass.isNullOrBlank()) create("lctx") {
    //         storeFile = file(ksFile); storePassword = ksPass; keyAlias = "lctx"; keyPassword = ksPass; storeType = "PKCS12"
    //     }
    // }
    // buildTypes { getByName("debug") { signingConfigs.findByName("lctx")?.let { signingConfig = it } } }
    buildTypes { getByName("release") { isMinifyEnabled = false } }
    lint { abortOnError = false; checkReleaseBuilds = false }
    testOptions { unitTests.isReturnDefaultValues = true }
}
tasks.withType<Test>().configureEach { systemProperty("lctx.project", projectDir.absolutePath) }
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real org.json (android.jar's is a stub in JVM tests)
}
