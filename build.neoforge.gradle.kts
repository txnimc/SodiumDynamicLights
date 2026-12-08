// NeoForge (1.20.5+ and 26.x) with ModDevGradle. Mojang names at runtime: nothing to remap.
plugins {
    id("net.neoforged.moddev")
    id("dev.kikugie.fletching-table.neoforge")
    id("dev.kikugie.fletching-table.mixin")
}

val t = ModTarget(project, stonecutter.current.version, "neoforge")
t.configureCommon()

neoForge {
    version = t.prop("deps.neoforge")

    runs {
        register("client") {
            client()
            t.playtestSources?.let { sourceSet = it }
            gameDirectory = file("run/")
            programArguments.addAll(t.playtest.clientArgs)
            t.playtest.systemProperties.forEach { (k, v) -> systemProperty(k, v) }
        }
        register("server") {
            server()
            t.playtestSources?.let { sourceSet = it }
            gameDirectory = file("run/")
            programArguments.addAll(t.playtest.serverArgs)
            t.playtest.systemProperties.forEach { (k, v) -> systemProperty(k, v) }
        }
    }

    mods {
        register(t.modId) {
            sourceSet(sourceSets["main"])
            // the playtest checks (src/playtest) are part of the mod in dev runs
            t.playtestSources?.let { sourceSet(it) }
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

// the access widener (ModTarget.accessWidener) becomes META-INF/accesstransformer.cfg, and the game is built with it
t.accessWidener?.let { widener ->
    fletchingTable {
        neoforge.configure(sourceSets.main) {}
    }
    tasks.named<dev.kikugie.fletching_table.FTAccessTransformerTask>("generateAccessTransformers") {
        accessWideners.setFrom(widener)
    }
}

t.applyModHook()
