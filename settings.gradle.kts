// A template file (dev/template.json): only the `mod:begin` ... `mod:end` part is this mod's own.
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForged" }
        maven("https://maven.architectury.dev/") { name = "Architectury" }
        maven("https://maven.minecraftforge.net/") { name = "Forge" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie" }
        // Fletching Table (mixin registration, access widener conversion) is published here, with fixed versions
        maven("https://maven.kikugie.dev/snapshots") { name = "KikuGie Snapshots" }
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.9.8"
    // Downloads the JDKs the targets need (17 to build, 8 to run 1.16.5) when they're not installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// mod:begin targets
// Every Minecraft version x loader this mod builds for: one Gradle project per entry, named <mc>-<loader>,
// configured by versions/<mc>-<loader>/gradle.properties. Add or remove entries here; the folder must exist.
val targets = listOf(
    "1.19.2-fabric", "1.19.2-forge",
    "1.18.2-fabric", "1.18.2-forge",
    "1.16.5-fabric", "1.16.5-forge",
)
// The target the shared src/ is written for when it is committed (the same as `stonecutter active`).
val vcsTarget = "1.19.2-fabric"
// mod:end targets

/**
 * Which toolchain builds a target (the legacy branch: Minecraft 1.16.5 to 1.19.2). Fabric ships intermediary names
 * (Architectury Loom, the same as Fabric Loom there); Forge 1.17 and later ModDevGradle Legacy (SRG names, reobf and
 * refmap); Forge 1.16.5 Architectury Loom, because ModDevGradle Legacy starts at 1.17.
 */
fun buildscriptFor(mc: String, loader: String): String = when (loader) {
    "fabric" -> "build.fabric-remap.gradle.kts"
    "forge" -> if (mc.startsWith("1.16")) "build.forge-loom.gradle.kts" else "build.forge-legacy.gradle.kts"
    else -> error("unknown loader '$loader' in target list (the legacy branch has fabric and forge)")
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
