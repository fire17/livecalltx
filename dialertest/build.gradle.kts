// DIALER TEST module (breakthrough-mining H1/H2/H3). Separate applicationId, no dependency on :app,
// no signing config (debug builds use the build machine's throwaway debug key, never the production signer).
// No libraries at all: framework views only, so nothing extra can phone home.
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android {
    namespace = "com.fire17.livecalltx.dialertest"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.fire17.livecalltx.dialertest"
        minSdk = 29; targetSdk = 35
        versionCode = 1; versionName = "0.0.1-dialertest"
    }
    buildFeatures { buildConfig = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { abortOnError = false; checkReleaseBuilds = false }
    testOptions { unitTests.isReturnDefaultValues = true }
}
tasks.withType<Test>().configureEach {
    systemProperty("dialertest.project", projectDir.absolutePath)
    testLogging { events("passed", "failed", "skipped") }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
}
