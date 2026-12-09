// SYNTHETIC-ONLY crypto probe module. Separate applicationId, no dependency on :app, no signing config
// (debug builds use the build machine's throwaway debug key, never the production signer).
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android {
    namespace = "com.fire17.livecalltx.cryptoprobe"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.fire17.livecalltx.cryptoprobe"
        minSdk = 29; targetSdk = 35
        versionCode = 1; versionName = "0.0.1-synthetic"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { buildConfig = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // The synthetic sealer + shared contract cases run on BOTH the JVM (software RSA) and the device (AndroidKeyStore).
    sourceSets {
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest").java.srcDir("src/sharedTest/java")
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
}
tasks.withType<Test>().configureEach { testLogging { events("passed", "failed", "skipped"); showStandardStreams = true } }
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // real org.json for JVM tests (android.jar's is a stub)
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
