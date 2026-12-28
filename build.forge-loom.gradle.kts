// Forge 1.16.5 with Architectury Loom (ModDevGradle Legacy starts at 1.17): developed against Mojang names, shipped
// remapped to SRG (remapJar) with a mixin refmap, and downgraded to Java 8 (ModTarget.downgradeJava).
// versions/<target>/gradle.properties needs loom.platform=forge.
plugins {
    id("dev.architectury.loom-remap")
    id("dev.kikugie.fletching-table.mixin")
}

val t = ModTarget(project, stonecutter.current.version, "forge")
t.configureCommon()

dependencies {
    minecraft("com.mojang:minecraft:${t.mc}")
    mappings(loom.officialMojangMappings())
    "forge"("net.minecraftforge:forge:${t.mc}-${t.prop("deps.forge")}")
}

loom {
    // src/main/resources/<mod id>.accesswidener becomes META-INF/accesstransformer.cfg with SRG names
    t.accessWidener?.let { accessWidenerPath.set(it) }
    forge {
        convertAccessWideners = t.accessWidener != null
        // MixinConfigs in the manifest, and --mixin.config in dev runs
        t.mixinConfig?.let { mixinConfig(it) }
    }
    // the playtest checks (src/playtest) are part of the mod in dev runs. In Loom's own "main" group: with a second group
    // Forge finds the mod twice and may take the one without them
    mods {
        maybeCreate("main").apply {
            t.playtestSources?.let { sourceSet(it) }
        }
    }
    mixin.useLegacyMixinAp = true
    mixin.defaultRefmapName = "${t.modId}.refmap.json"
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
