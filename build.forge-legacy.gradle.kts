// Forge 1.20.1 (and older) with ModDevGradle Legacy: developed against Mojang names, shipped reobfuscated to SRG.
// The reobfuscated jar lands in build/libs (the dev jar in build/devlibs); mixins need the refmap made here.
// Forge 1.20.1 jars also load on NeoForge 1.20.1 (47.1.x).
plugins {
    id("net.neoforged.moddev.legacyforge")
}

val t = ModTarget(project, stonecutter.current.version, "forge")
t.configureCommon()

legacyForge {
    version = "${t.mc}-${t.prop("deps.forge")}"

    runs {
        register("client") {
            client()
            gameDirectory = file("run/")
            programArguments.addAll(t.playtest.clientArgs)
            t.playtest.systemProperties.forEach { (k, v) -> systemProperty(k, v) }
        }
        register("server") {
            server()
            gameDirectory = file("run/")
            programArguments.addAll(t.playtest.serverArgs)
            t.playtest.systemProperties.forEach { (k, v) -> systemProperty(k, v) }
        }
    }

    mods {
        register(t.modId) {
            sourceSet(sourceSets["main"])
        }
    }
}

mixin {
    add(sourceSets["main"], "${t.modId}.refmap.json")
    config("${t.modId}.mixins.json")
}

dependencies {
    annotationProcessor("org.spongepowered:mixin:${t.prop("deps.mixin_ap")}:processor")
}

tasks.named<Jar>("jar") {
    manifest.attributes["MixinConfigs"] = "${t.modId}.mixins.json"
}

tasks.processResources {
    // SRG at runtime: point the mixin config at the refmap the annotation processor writes
    filesMatching("${t.modId}.mixins.json") {
        filter { it.replace("\"required\": true,", "\"required\": true,\n  \"refmap\": \"${t.modId}.refmap.json\",") }
    }
}

t.applyModHook()
