// From ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder, GPLv3+ with Section 7 terms, see LICENSE).
// Modified by fire17/livecalltx, 2026-12-09: namespace renamed; compileSdk 35 + minSdk 29 to match :app; Java 17 set via
// android.compileOptions (AGP 8.9 here) instead of the top-level java {} block.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.fire17.livecalltx.hidden_api_stubs"
    // Make this match our app module one
    compileSdk = 35
    defaultConfig { minSdk = 29 }
    compileOptions {
        // Make those value match the app module one
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
