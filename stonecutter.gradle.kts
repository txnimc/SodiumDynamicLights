// A template file (dev/template.json): only the `mod:begin` ... `mod:end` part is this mod's own.
plugins {
    id("dev.kikugie.stonecutter")
    id("net.fabricmc.fabric-loom") version "1.19.7" apply false
    id("net.fabricmc.fabric-loom-remap") version "1.19.7" apply false
    id("net.neoforged.moddev") version "2.0.150" apply false
    id("net.neoforged.moddev.legacyforge") version "2.0.150" apply false
    id("dev.kikugie.fletching-table.mixin") version "0.2.0-beta.3" apply false
    id("dev.kikugie.fletching-table.neoforge") version "0.2.0-beta.3" apply false
}

// The target the shared src/ currently represents. Switch with `./gradlew "Set active project to <target>"`
// (or the Stonecutter IDE buttons); always switch back before committing.
// mod:begin active
stonecutter active "26.4.1-fabric"
// mod:end active

stonecutter parameters {
    // `//? fabric {`, `//? neoforge {`, `//? forge {` blocks in the source, and `//? if forge && >=26.1 {` combos.
    constants.match(current.project.substringAfterLast('-'), "fabric", "neoforge", "forge")
}

val modId = property("mod.id") as String

tasks.register<Copy>("dist") {
    group = "build"
    description = "Builds every target and copies the release jars into dist/ (-Pdist.skip=forge,1.20.1-fabric to leave some out)"
    val skip = providers.gradleProperty("dist.skip").orNull?.split(',')?.map { it.trim() }.orEmpty()
    stonecutter.versions.filter { v -> skip.none { v.project.endsWith("-$it") || v.project == it } }.forEach { v ->
        val p = project(":${v.project}")
        dependsOn(p.tasks.named("build"))
        from(p.layout.buildDirectory.dir("libs")) {
            include("$modId-*.jar")
            exclude("*-sources.jar", "*-dev.jar", "*-slim.jar")
        }
    }
    into(layout.projectDirectory.dir("dist"))
    doFirst { delete(layout.projectDirectory.dir("dist")) }
}

// Uploads every target to Modrinth / CurseForge (ModTarget.configurePublishing in buildSrc). Does nothing until
// gradle.properties has publish.modrinth or publish.curseforge.
tasks.register("publishMods") {
    group = "publishing"
    description = "Publishes every target's release jar (a dry run without MODRINTH_TOKEN / CURSEFORGE_TOKEN or with -Ppublish.dry=true)"
    stonecutter.versions.forEach { v ->
        dependsOn(project(":${v.project}").tasks.matching { it.name == "publishMods" })
    }
}

// Compile-time stand-ins for optional mods' classes (dev/stubs, see dev/stubs/README.md). Every target adds the output
// as compileOnly; nothing here is ever shipped. Java 17 class files, so the oldest target can read them too.
tasks.register<JavaCompile>("compatStubs") {
    source(fileTree("dev/stubs") { include("**/*.java") })
    classpath = files()
    destinationDirectory = layout.buildDirectory.dir("compat-stubs")
    options.release = 17
}
