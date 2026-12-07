// Fabric on Minecraft 26.x: unobfuscated game, so no mappings and no remapping (Loom "no-remap").
plugins {
    id("net.fabricmc.fabric-loom")
}

val t = ModTarget(project, stonecutter.current.version, "fabric")
t.configureCommon()

dependencies {
    minecraft("com.mojang:minecraft:${t.mc}")
    implementation("net.fabricmc:fabric-loader:${t.prop("deps.fabric_loader")}")
}

loom {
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
