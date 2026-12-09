pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "livecalltx"
include(":app")
include(":cryptoprobe")
include(":dialertest")
// Compile-time-only stubs for hidden framework types (copied from ShizuCallRecorder; never packaged).
include(":android-framework-hidden-stubs")
