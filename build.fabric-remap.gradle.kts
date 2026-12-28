// Fabric on Minecraft 1.x (Architectury Loom, which works like Fabric Loom here): the game ships intermediary names, so the mod is built against Mojang mappings and
// remapped to intermediary (remapJar). Mixins get a refmap from the legacy annotation processor.
plugins {
    id("dev.architectury.loom-remap")
    id("dev.kikugie.fletching-table.mixin")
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
    mixin.useLegacyMixinAp = true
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

t.downgradeJava()
t.applyModHook()
