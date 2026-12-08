plugins {
    id("com.android.application") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.10" apply false
}
// Build outputs live under out/<module> (CI paths: out/app/outputs/apk/debug/app-debug.apk).
allprojects { layout.buildDirectory.set(rootProject.layout.projectDirectory.dir("out/${project.name}")) }
