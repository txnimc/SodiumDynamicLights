// Forge 1.20.1 (and older) with ModDevGradle Legacy: developed against Mojang names, shipped reobfuscated to SRG.
// The reobfuscated jar lands in build/libs (the dev jar in build/devlibs); mixins need the refmap made here.
// Forge 1.20.1 jars also load on NeoForge 1.20.1 (47.1.x).
plugins {
    id("net.neoforged.moddev.legacyforge")
    id("dev.kikugie.fletching-table.mixin")
    id("dev.kikugie.fletching-table.neoforge")
}

val t = ModTarget(project, stonecutter.current.version, "forge")
t.configureCommon()

legacyForge {
    version = "${t.mc}-${t.prop("deps.forge")}"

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

mixin {
    add(sourceSets["main"], "${t.modId}.refmap.json")
    config("${t.modId}.mixins.json")
}

dependencies {
    annotationProcessor("org.spongepowered:mixin:${t.prop("deps.mixin_ap")}:processor")
}

// a mod without mixins (yet): the annotation processor writes no mappings, and reobfJar fails without the file
tasks.compileJava {
    val mixinMappings = layout.buildDirectory.file("mixin/${t.modId}.refmap.json.mappings.tsrg")
    doLast {
        val file = mixinMappings.get().asFile
        if (!file.exists()) { file.parentFile.mkdirs(); file.writeText("") }
    }
}

tasks.named<Jar>("jar") {
    manifest.attributes["MixinConfigs"] = "${t.modId}.mixins.json"
}

tasks.processResources {
    // SRG at runtime: point the mixin config at the refmap the annotation processor writes
    filesMatching("${t.modId}.mixins.json") {
        filter { it.replace(Regex("(\"required\"[ ]*:[ ]*(true|false)[ ]*,)"), "$1 \"refmap\": \"${t.modId}.refmap.json\",") }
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

// the access widener (ModTarget.accessWidener) becomes META-INF/accesstransformer.cfg, with the SRG names Forge needs
t.accessWidener?.let { widener ->
    fletchingTable {
        neoforge.configure(sourceSets.main) {}
    }
    val srgMappings = t.srgMappingFiles()
    val generated = tasks.named<dev.kikugie.fletching_table.FTAccessTransformerTask>("generateAccessTransformers")
    // Fletching Table only hooks itself into the NeoForge plugin: hand the result to the Forge one here
    legacyForge.accessTransformers.from(generated.flatMap { it.accessTransformerFile })
    generated.configure {
        accessWideners.setFrom(widener)
        inputs.files(srgMappings)
        doLast {
            val files = srgMappings.files
            val missing = SrgNames.remap(accessTransformerFile.get().asFile,
                files.first { it.name.endsWith(".txt") }, files.first { it.name.endsWith(".zip") })
            if (missing.isNotEmpty()) throw GradleException("Access widener entries not found in Minecraft ${t.mc}: $missing")
        }
    }
}

t.applyModHook()
