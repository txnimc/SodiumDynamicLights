// Shared build logic for every target's buildscript (build.<toolchain>.gradle.kts): Java versions, metadata values,
// other mods, publishing, the playtest run wiring and the dev/renames.json pass. Plain Kotlin and Gradle API, no
// loader plugins.
plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
    gradlePluginPortal()
}

dependencies {
    // uploads to Modrinth and CurseForge (ModTarget.configurePublishing)
    implementation("me.modmuss50:mod-publish-plugin:2.2.1")
}
