// Fabric on Minecraft 26.x: unobfuscated game, so no mappings and no remapping (Loom "no-remap").
plugins {
    id("net.fabricmc.fabric-loom")
    id("dev.kikugie.fletching-table.mixin")
}

val t = ModTarget(project, stonecutter.current.version, "fabric")
t.configureCommon()

dependencies {
    minecraft("com.mojang:minecraft:${t.mc}")
    implementation("net.fabricmc:fabric-loader:${t.prop("deps.fabric_loader")}")
}

loom {
    // src/main/resources/<mod id>.accesswidener, when the mod has one (ModTarget.accessWidener)
    t.accessWidener?.let { accessWidenerPath.set(it) }
    // the playtest checks (src/playtest) are part of the mod in dev runs
    t.playtestSources?.let { playtest ->
        mods {
            register(t.modId) {
                sourceSet(sourceSets["main"])
                sourceSet(playtest)
            }
        }
    }
    runs {
        named("client") {
            client()
            t.playtestSources?.let { source(it) }
            runDir = "run"
            programArgs(t.playtest.clientArgs)
            t.playtest.systemProperties.forEach { (k, v) -> property(k, v) }
        }
        named("server") {
            server()
            t.playtestSources?.let { source(it) }
            runDir = "run"
            programArgs(t.playtest.serverArgs)
            t.playtest.systemProperties.forEach { (k, v) -> property(k, v) }
        }
    }
}

// @Mixin classes are registered in the mixin config at build time (ModTarget.mixinPackage)
t.mixinPackage?.let {
    fletchingTable {
        mixins.configure(sourceSets.main) {
            mixin("${t.modId}.mixins.json") {
                env("CLIENT", *t.mixinClientPackages)
            }
        }
    }
}

t.applyModHook()
