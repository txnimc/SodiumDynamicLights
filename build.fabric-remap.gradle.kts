// Fabric on Minecraft 1.x: the game ships intermediary names, so the mod is built against Mojang mappings and
// remapped to intermediary (remapJar). Mixins get a refmap from the legacy annotation processor.
plugins {
    id("net.fabricmc.fabric-loom-remap")
}

val t = ModTarget(project, stonecutter.current.version, "fabric")
t.configureCommon()

dependencies {
    minecraft("com.mojang:minecraft:${t.mc}")
    mappings(loom.officialMojangMappings())
    annotationProcessor("net.fabricmc:sponge-mixin:${t.prop("deps.fabric_mixin_ap")}")
    modImplementation("net.fabricmc:fabric-loader:${t.prop("deps.fabric_loader")}")
}

loom {
    mixin.useLegacyMixinAp = true
    runs {
        named("client") {
            client()
            runDir = "run"
            programArgs(t.playtest.clientArgs)
            t.playtest.systemProperties.forEach { (k, v) -> property(k, v) }
        }
        named("server") {
            server()
            runDir = "run"
            programArgs(t.playtest.serverArgs)
            t.playtest.systemProperties.forEach { (k, v) -> property(k, v) }
        }
    }
}

t.applyModHook()
