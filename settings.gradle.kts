// A template file (dev/template.json): only the `mod:begin` ... `mod:end` part is this mod's own.
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForged" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie" }
        // Fletching Table (mixin registration, access widener conversion) is published here, with fixed versions
        maven("https://maven.kikugie.dev/snapshots") { name = "KikuGie Snapshots" }
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.9.8"
    // Downloads the JDKs the targets need (17 for 1.20.1, 21 for 1.21.x, 25 for 26.x) when they're not installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// mod:begin targets
// Every Minecraft version x loader this mod builds for: one Gradle project per entry, named <mc>-<loader>,
// configured by versions/<mc>-<loader>/gradle.properties. Add or remove entries here; the folder must exist.
val targets = listOf(
    "26.4.1-fabric", "26.4.1-neoforge",
    "26.3-fabric", "26.3-neoforge",
    "26.2-fabric", "26.2-neoforge",
    "26.1.2-fabric", "26.1.2-neoforge",
    "1.21.1-fabric", "1.21.1-neoforge",
    "1.20.1-fabric", "1.20.1-forge",
)
// The target the shared src/ is written for when it is committed (the same as `stonecutter active`).
val vcsTarget = "26.4.1-fabric"
// mod:end targets

/**
 * Which toolchain builds a target. 26.x is unobfuscated (mojmap at runtime, no remapping); 1.x Fabric ships
 * intermediary names (Loom remap); Forge 1.20.1 ships SRG names (ModDevGradle Legacy reobf + mixin refmap).
 * Forge is only set up for 1.20.1 and older: use NeoForge for every later version.
 */
fun buildscriptFor(mc: String, loader: String): String = when (loader) {
    "fabric" -> if (mc.startsWith("1.")) "build.fabric-remap.gradle.kts" else "build.fabric.gradle.kts"
    "neoforge" -> "build.neoforge.gradle.kts"
    "forge" -> if (mc.startsWith("1.20") || mc.startsWith("1.1")) "build.forge-legacy.gradle.kts"
        else error("Forge after 1.20.1 isn't set up ($mc-forge): use $mc-neoforge")
    else -> error("unknown loader '$loader' in target list")
}

stonecutter {
    create(rootProject) {
        for (target in targets) {
            val mc = target.substringBeforeLast('-')
            val loader = target.substringAfterLast('-')
            version(target, mc).buildscript = buildscriptFor(mc, loader)
        }
        vcsVersion = vcsTarget
    }
}

rootProject.name = providers.gradleProperty("mod.id").get()
