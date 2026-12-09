pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "livecalltx"
include(":app")
include(":cryptoprobe")
include(":dialertest")
