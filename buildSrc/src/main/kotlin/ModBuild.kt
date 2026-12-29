import me.modmuss50.mpp.ModPublishExtension
import me.modmuss50.mpp.PublishModTask
import me.modmuss50.mpp.ReleaseType
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.plugins.BasePluginExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Property
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.language.jvm.tasks.ProcessResources

/**
 * One build target (a Stonecutter version project, `<mc>-<loader>`): what every buildscript needs to know about it.
 * Create it first thing in a build.<toolchain>.gradle.kts with `val t = ModTarget(project, stonecutter.current.version, "<loader>")`.
 */
class ModTarget(val project: Project, val mc: String, val loader: String) {
    val modId: String = prop("mod.id")
    /** The Java this Minecraft version runs on (8 for 1.16.5). */
    val runtimeJava: Int = McVersions.javaFor(mc)
    /** The Java the source is written in and compiled with: 17 at least, see [downgradeJava]. */
    val java: Int = maxOf(17, runtimeJava)
    val playtest = PlaytestRun(project, modId, mc, loader)

    /**
     * Comparator, the playtest harness mod (`deps.comparator=<version>` in gradle.properties): present in dev runs
     * only, from the local Maven repository (`./gradlew publishToMavenLocal` in the comparator project). Null when the
     * property is not set (and in Comparator itself): then there are no playtests.
     */
    val comparator: String? = optional("deps.comparator")?.takeIf { modId != "comparator" }?.let { "ol1v3:comparator-$mc-$loader:$it" }

    /**
     * The `playtest` source set (src/playtest/java, src/playtest/resources): this mod's own playtest checks. It sees
     * the mod's code and Comparator's API, is part of runClient / runServer, and is never in the release jar. Null
     * without [comparator]. Set by [configureCommon].
     */
    var playtestSources: SourceSet? = null
        private set

    fun prop(name: String): String = project.property(name) as String
    fun optional(name: String): String? = (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
    /** A comma separated property as a list (empty when it is not set). */
    fun list(name: String): List<String> = optional(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    init {
        // for mod.gradle.kts (the per-mod hook): `val t = extra["target"] as ModTarget`
        project.extensions.extraProperties["target"] = this
    }

    /**
     * The package of this mod's mixins (`"package"` in src/main/resources/<mod id>.mixins.json), or null when the mod
     * has no mixin config or turned the automatic registration off with `mixins.auto=false` in gradle.properties.
     * The buildscripts hand it to Fletching Table, which fills the config's lists at build time from the classes
     * annotated with @Mixin that exist on this target: `<package>.client..` goes to "client", the rest to "mixins".
     * A class Stonecutter comments out on a target is not registered there, so one config serves every target. Keep
     * a mixin out of the lists (one that a mixin plugin adds itself) with
     * `@dev.kikugie.fletching_table.mixin.MixinIgnore`.
     */
    val mixinPackage: String? = project.rootProject.file("src/main/resources/$modId.mixins.json")
        .takeIf { it.isFile && optional("mixins.auto") != "false" }
        ?.let { Regex("\"package\"\\s*:\\s*\"([^\"]+)\"").find(it.readText())?.groupValues?.get(1) }

    /** `<mod id>.mixins.json` when the mod has one, or null. */
    val mixinConfig: String? = "$modId.mixins.json".takeIf { project.rootProject.file("src/main/resources/$it").isFile }

    /**
     * The packages whose mixins are client-only: `<mixin package>.client`, or every sub-package named in
     * `mixins.client` (gradle.properties, comma separated, e.g. `client,net.minecraft.client`; `*` for a client-only
     * mod: every mixin). A single class
     * elsewhere is marked with `@dev.kikugie.fletching_table.mixin.MixinEnvironment(type = MixinEnvironment.Env.CLIENT)`.
     */
    val mixinClientPackages: Array<String> = list("mixins.client").ifEmpty { listOf("client") }
        .map { if (it == "*") "$mixinPackage" else "$mixinPackage.$it" }.toTypedArray()

    private val accessWidenerSource: java.io.File? = listOf(project.file("src/main/resources/$modId.accesswidener"),
        project.rootProject.file("src/main/resources/$modId.accesswidener")).firstOrNull { it.isFile }

    /**
     * This target's access widener, or null. The mod writes one file, `src/main/resources/<mod id>.accesswidener`, in
     * Fabric's format with Mojang names (`accessWidener v2 named`); entries only some targets have go between
     * `#? if <1.21 {` and `#?}` lines (version predicates and loader names, joined with `&&`). This is that file as
     * this target needs it (build/generated/accesswidener): its own entries, and the namespace Fabric expects here
     * (26.x has no mappings: `official`). Fabric uses it directly; on NeoForge and Forge it is converted to
     * META-INF/accesstransformer.cfg. Null when the mod has no access widener or nothing in it is for this target.
     */
    val accessWidener: java.io.File? = accessWidenerSource?.let { source ->
        val namespace = if (mc.startsWith("1.")) "named" else "official"
        val out = ArrayList<String>()
        var keep = true
        var entries = 0
        for (raw in source.readLines()) {
            val line = raw.trim()
            if (line.startsWith("#?")) {
                val directive = line.removePrefix("#?").trim()
                keep = when {
                    directive.startsWith("if ") -> directive.removePrefix("if ").removeSuffix("{").trim().split("&&").all {
                        val part = it.trim()
                        if (part in setOf("fabric", "neoforge", "forge")) part == loader else matches(part)
                    }
                    directive.startsWith("}") -> true
                    else -> error("${source.name}: expected '#? if <condition> {' or '#?}', found: $line")
                }
            } else if (line.startsWith("accessWidener") || line.startsWith("classTweaker")) {
                out += line.replace(Regex(" (named|official|intermediary)$"), " $namespace")
            } else if (keep) {
                out += raw
                if (line.isNotEmpty() && !line.startsWith("#")) entries++
            }
        }
        val copy = project.layout.buildDirectory.file("generated/accesswidener/$modId.accesswidener").get().asFile
        val text = out.joinToString("\n") + "\n"
        if (entries > 0 && (!copy.isFile || copy.readText() != text)) { copy.parentFile.mkdirs(); copy.writeText(text) }
        copy.takeIf { entries > 0 }
    }

    /**
     * Forge 1.20.1 only: Mojang's official mappings and MCPConfig, for [SrgNames] (access transformers there name
     * fields and methods by their SRG names).
     */
    fun srgMappingFiles(): org.gradle.api.file.FileCollection {
        val p = project
        val (mcpConfig, mojang) = when (mc) {
            "1.20.1" -> "1.20.1-20230612.114412" to "6c48521eed01fe2e8ecdadbd5ae348415f3c47da"
            "1.19.2" -> "1.19.2-20220805.130853" to "8e8c9be5dc27802caba47053d4fdea328f7f89bd"
            "1.18.2" -> "1.18.2-20220404.173914" to "a661c6a55a0600bd391bdbbd6827654c05b2109c"
            else -> error("No SRG mappings known for Minecraft $mc: add them to ModTarget.srgMappingFiles")
        }
        p.repositories.exclusiveContent {
            forRepository {
                p.repositories.ivy {
                    name = "MojangMappings"; setUrl("https://piston-data.mojang.com/v1/objects")
                    patternLayout { artifact("[revision]/[artifact].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeGroup("mojang.mappings") }
        }
        p.repositories.exclusiveContent {
            forRepository { p.repositories.maven { name = "ForgeMcpConfig"; setUrl("https://maven.minecraftforge.net") } }
            filter { includeModule("de.oceanlabs.mcp", "mcp_config") }
        }
        return p.configurations.detachedConfiguration(
            p.dependencies.create("mojang.mappings:client:$mojang@txt"),
            p.dependencies.create("de.oceanlabs.mcp:mcp_config:$mcpConfig@zip"),
        ).apply { isTransitive = false }
    }

    /** True where other mods' published jars don't have the names the dev environment uses (Fabric 1.x, Forge). */
    val remapsMods: Boolean = loader == "forge" || (loader == "fabric" && mc.startsWith("1."))

    /**
     * The configuration for another mod on this target: `modConfiguration("compileOnly")` is `modCompileOnly` where
     * mods are remapped (Fabric 1.x, Forge 1.20.1) and `compileOnly` elsewhere. Also "implementation", "runtimeOnly", "api".
     */
    fun modConfiguration(kind: String): String = if (remapsMods) "mod" + kind.replaceFirstChar { it.uppercase() } else kind

    /** The jar-in-jar configuration: Loom's `include` on Fabric, ModDevGradle's `jarJar` on NeoForge and Forge. */
    val includeConfiguration: String = if (loader == "fabric") "include" else "jarJar"

    /**
     * Other mods this target compiles against (`deps.compile_mods` in versions/<target>/gradle.properties, same format
     * as `deps.dev_mods`). Compile-only: the shipped mod must not need them unless its metadata says so.
     */
    val compileMods: List<String> = list("deps.compile_mods")

    /**
     * Other mods for this target's dev runs (`deps.dev_mods` in versions/<target>/gradle.properties: maven coordinates,
     * comma separated, e.g. `maven.modrinth:sodium:mc26.3-0.9.3-fabric`). Empty with `-Pdev.mods=false`.
     */
    val devMods: List<String> = list("deps.dev_mods") + listOfNotNull(comparator)
    /** The same for mods that only exist on the client (Sodium): in runClient, never in runServer. */
    val clientDevMods: List<String> = list("deps.dev_mods_client").let { own ->
        // what a playtest asks for on top (-Pplaytest.spark=1, -Pplaytest.sodium=1), unless the mod lists its own version
        fun slug(coordinate: String) = coordinate.split(":").getOrNull(1)
        val listed = (own + devMods).mapNotNull { slug(it) }.toSet()
        fun asked(name: String) = project.providers.gradleProperty("playtest.$name").orNull == "1"
        val extra = (if (asked("spark")) PlaytestMods.spark(mc, loader) else emptyList()) +
            (if (asked("sodium")) PlaytestMods.sodium(mc, loader) else emptyList())
        own + extra.filter { slug(it) !in listed }
    }
    val devModsOn: Boolean = project.providers.gradleProperty("dev.mods").orNull != "false"

    /**
     * Puts the [devMods] jars (and for runClient the [clientDevMods]), as published, in run/mods before runClient /
     * runServer, like in a real install; with `-Pdev.mods=false` (or once they leave the lists) they are removed again. Jars you drop into run/mods
     * yourself are left alone. Not on the dev classpath, because that breaks real mods: NeoForge takes a jar-in-jar
     * loader shell (Sodium's) for the mod and drops the real one nested in it, and Loom's remapping (Fabric 1.x)
     * strips the Fabric API modules nested in a jar. In run/mods the loader handles both, as it does for players.
     * Forge 1.20.1 is the exception: its dev runs use official names and a published jar has SRG names, so there the
     * mods go on `modRuntimeOnly`, which ModDevGradle Legacy remaps.
     * To also compile against one, list it in `deps.compile_mods`.
     */
    /**
     * The jars run/mods holds for runClient and for runServer (not on Forge, see [configureDevMods]). The playtest
     * launch files carry them: the runner prepares both sides with one Gradle call and puts the right jars in place
     * itself before each game.
     */
    private val devModJars = mutableMapOf<String, org.gradle.api.file.FileCollection>()

    private fun configureDevMods() {
        val p = project
        val modsDir = p.file("run/mods")
        // the jars these tasks put there, so that taking a mod off the lists (or running the other side) removes it again
        val placed = modsDir.resolve(".dev-mods")
        if (loader == "forge") {
            // one runtime classpath for both runs there: a client-only mod has to cope with the server itself
            if (devModsOn) (devMods + clientDevMods).forEach { p.dependencies.add("modRuntimeOnly", it) }
            return
        }
        if (devMods.isEmpty() && clientDevMods.isEmpty() && !placed.isFile) return
        fun place(taskName: String, runTask: String, coords: List<String>) {
            val on = devModsOn && coords.isNotEmpty()
            val jars = p.configurations.detachedConfiguration(*coords.map { p.dependencies.create(it) }.toTypedArray())
                .apply { isTransitive = false }
            devModJars[runTask] = if (on) jars else p.files()
            val task = p.tasks.register(taskName) {
                if (on) inputs.files(jars)
                inputs.property("on", on)
                outputs.upToDateWhen { false }
                doLast {
                    val want = if (on) jars.files else emptySet()
                    if (placed.isFile) placed.readLines().filter { it.isNotBlank() && want.none { f -> f.name == it } }
                        .forEach { modsDir.resolve(it).delete() }
                    modsDir.mkdirs()
                    want.forEach { it.copyTo(modsDir.resolve(it.name), overwrite = true) }
                    if (want.isEmpty()) placed.delete() else placed.writeText(want.joinToString("\n") { it.name })
                }
            }
            p.tasks.matching { it.name == runTask }.configureEach { dependsOn(task) }
        }
        place("devMods", "runClient", devMods + clientDevMods)
        place("devModsServer", "runServer", devMods)
    }

    /**
     * Adds the [compileMods] to the compile classpath. A NeoForge jar can be only a loader shell around the real mod
     * jar nested in META-INF/jarjar (Sodium's is): javac finds no classes in the shell, so nested jars are unpacked
     * and added too.
     */
    private fun configureCompileMods() {
        if (compileMods.isEmpty()) return
        val p = project
        val configuration = modConfiguration("compileOnly")
        compileMods.forEach { p.dependencies.add(configuration, it) }
        if (loader != "neoforge") return
        val outer = p.configurations.detachedConfiguration(*compileMods.map { p.dependencies.create(it) }.toTypedArray())
            .apply { isTransitive = false }
        val nested = p.layout.buildDirectory.dir("compile-mods")
        val unpack = p.tasks.register("unpackCompileMods", Sync::class.java) {
            from(p.provider { outer.files.map { p.zipTree(it) } }) {
                include("META-INF/jarjar/*.jar")
                eachFile { path = name }
            }
            includeEmptyDirs = false
            into(nested)
        }
        p.dependencies.add("compileOnly", p.fileTree(nested).builtBy(unpack))
    }

    /**
     * Applies mod.gradle.kts from the project root, if there is one: the place for everything only this mod's build
     * needs (extra repositories, jar-in-jar libraries, a dependency only some targets have, custom tasks). The
     * buildscripts call this last, so the hook sees the configured project. The other build files are the template's
     * (dev/template.json) and are overwritten by a template sync.
     */
    fun applyModHook() {
        val hook = project.rootProject.file("mod.gradle.kts")
        if (hook.isFile) project.apply(mapOf("from" to hook))
    }

    /** Same predicate syntax as the `//? if` comments: `atLeast("1.21.5")`, `matches(">=1.21 <26.1")`. */
    fun matches(predicate: String): Boolean = McVersions.matches(mc, predicate)

    /** Placeholders for fabric.mod.json, META-INF/mods.toml, META-INF/neoforge.mods.toml and pack.mcmeta. */
    fun metadata(): Map<String, String> {
        val pack = optional("deps.pack_format") ?: error("versions/${project.name}/gradle.properties needs deps.pack_format")
        return mapOf(
            "id" to modId,
            "name" to prop("mod.name"),
            "version" to project.version.toString(),
            "description" to prop("mod.description"),
            "author" to prop("mod.author"),
            "homepage" to prop("mod.homepage"),
            "license" to prop("mod.license"),
            "mc" to mc,
            "mc_next" to McVersions.nextMinor(mc),
            "mc_range" to (optional("deps.mc_range") ?: "~$mc"),
            "fabric_loader" to (optional("deps.fabric_loader") ?: "0"),
            "java" to runtimeJava.toString(),
            "loader" to loader,
            // 1.21.9 replaced pack_format with a supported range
            "pack" to if (matches(">=1.21.9")) "\"min_format\": $pack, \"max_format\": $pack" else "\"pack_format\": $pack",
            // NeoForge for 26.3 deprecates logoFile (a load warning, which shows a warning screen) for bannerFile /
            // iconFile (square icons, like ours); older NeoForge only knows logoFile
            "icon_key" to if (matches(">=26.3")) "iconFile" else "logoFile",
        )
    }

    /** Everything that is the same for every toolchain. Call it after the loader plugin is applied. */
    fun configureCommon() {
        val p = project
        p.version = "${prop("mod.version")}+$mc-$loader"
        p.group = prop("mod.group")
        p.extensions.getByType(BasePluginExtension::class.java).archivesName.set(modId)
        p.extensions.getByType(JavaPluginExtension::class.java).apply {
            toolchain.languageVersion.set(JavaLanguageVersion.of(java))
            withSourcesJar()
        }
        p.tasks.withType(JavaCompile::class.java).configureEach {
            options.release.set(java)
            options.encoding = "UTF-8"
        }

        val otherMetadata = when (loader) {
            "fabric" -> listOf("META-INF/mods.toml", "META-INF/neoforge.mods.toml")
            "neoforge" -> listOf("fabric.mod.json", "META-INF/mods.toml")
            else -> listOf("fabric.mod.json", "META-INF/neoforge.mods.toml")
        }
        p.tasks.named("processResources", ProcessResources::class.java).configure {
            exclude(otherMetadata)
            val props = metadata()
            inputs.properties(props)
            filesMatching(listOf("fabric.mod.json", "META-INF/mods.toml", "META-INF/neoforge.mods.toml", "pack.mcmeta")) { expand(props) }
            // mixins may not ask for a newer Java than the game runs on
            inputs.property("mixinJava", runtimeJava)
            filesMatching("*.mixins.json") { filter { it.replace(Regex("\"JAVA_[0-9]+\""), "\"JAVA_$runtimeJava\"") } }
            // the access widener goes in as this target needs it (ModTarget.accessWidener), never as it is written
            if (accessWidenerSource != null) exclude { it.name == "$modId.accesswidener" && it.file != accessWidener }
            inputs.property("accessWidener", accessWidener?.readText() ?: "")
            // (Architectury Loom, Forge 1.16.5, turns the one in the jar into the access transformer)
            if ((loader == "fabric" || project.hasProperty("loom.platform")) && accessWidener != null) {
                from(accessWidener.parentFile)
                filesMatching("fabric.mod.json") {
                    filter { it.replace("\"mixins\":", "\"accessWidener\": \"$modId.accesswidener\", \"mixins\":") }
                }
            }
        }
        p.tasks.named("jar", Jar::class.java).configure { from(listOf("LICENSE", "LICENSE.md").map(p.rootProject::file).filter { it.exists() }) }

        // Modrinth and Curse maven, each only for its own group (deps.dev_mods, deps.compile_mods)
        p.repositories.exclusiveContent {
            forRepository { p.repositories.maven { name = "Modrinth"; setUrl("https://api.modrinth.com/maven") } }
            filter { includeGroup("maven.modrinth") }
        }
        p.repositories.exclusiveContent {
            forRepository { p.repositories.maven { name = "CurseMaven"; setUrl("https://cursemaven.com") } }
            filter { includeGroup("curse.maven") }
        }

        // Fletching Table's annotation processor and annotations (the plugins are applied by the buildscripts)
        p.repositories.exclusiveContent {
            forRepository { p.repositories.maven { name = "KikuGieSnapshots"; setUrl("https://maven.kikugie.dev/snapshots") } }
            filter { includeGroupByRegex("dev\\.kikugie\\.fletching-table.*") }
        }

        // dev/stubs: compile-time stand-ins for optional mods (stonecutter.gradle.kts compatStubs)
        val stubs = p.rootProject.layout.buildDirectory.dir("compat-stubs")
        p.dependencies.add("compileOnly", p.files(stubs).builtBy(p.rootProject.tasks.named("compatStubs")))

        // JUnit tests for code that doesn't need a running game (src/test/java)
        val junit = prop("deps.junit")
        p.dependencies.add("testImplementation", p.dependencies.platform("org.junit:junit-bom:$junit"))
        p.dependencies.add("testImplementation", "org.junit.jupiter:junit-jupiter")
        p.dependencies.add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")
        p.tasks.withType(Test::class.java).configureEach { useJUnitPlatform() }

        configurePlaytestSources()
        configureRenames("main")
        if (playtestSources != null) configureRenames("playtest")
        configureCompileMods()
        configureDevMods()
        configurePublishing()
        configureLaunchFiles()
    }

    /**
     * For a game that runs on an older Java than the source is written in (1.16.5: Java 8). JvmDowngrader turns every
     * class file into Java 8 right after it is compiled, so records, switch expressions, pattern matching, text blocks,
     * List.of, String.formatted... all work, and dev runs and playtests really run on Java 8. The few library classes
     * that stand in for newer Java methods are on the dev classpath, and copied into the release jar (only the used
     * ones, under <mod.group>/jvmdg). What it can't replace (java.net.http) is reported while compiling: don't use that.
     * Call it after the loader plugin and the runs are set up.
     */
    fun downgradeJava() {
        if (runtimeJava >= java) return
        val p = project
        val api = "xyz.wagyourtail.jvmdowngrader:jvmdowngrader-java-api:${JavaDowngrade.VERSION}"
        val stubs = p.configurations.detachedConfiguration(p.dependencies.create("$api@jar")).apply { isTransitive = false }
        val shims = p.configurations.detachedConfiguration(p.dependencies.create("$api:downgraded-$runtimeJava@jar")).apply { isTransitive = false }
        // compiling against the downgraded main classes (tests, playtest checks) needs them too: a record extends one
        for (c in listOf("compileOnly", "runtimeOnly", "testCompileOnly")) p.dependencies.add(c, "$api:downgraded-$runtimeJava@jar")
        p.tasks.withType(JavaCompile::class.java).matching { it.name != "compileTestJava" }.configureEach {
            // the class files on disk are no longer what javac wrote, so it always compiles everything
            options.isIncremental = false
            // the plain way of joining strings needs no replacement
            options.compilerArgs.add("-XDstringConcat=inline")
            inputs.files(stubs).withPropertyName("jvmdgStubs")
            inputs.property("jvmdgTarget", runtimeJava)
            doLast { JavaDowngrade.classes(destinationDirectory.get().asFile, classpath.files, stubs.files, runtimeJava, temporaryDir) }
        }
        // the licence of the stand-ins that shade() adds (LGPL 2.1) goes with them
        p.tasks.named("jar", Jar::class.java).configure { from(p.rootProject.file("buildSrc/licenses")) { into("META-INF/licenses") } }
        val shadeInto = prop("mod.group").replace('.', '/') + "/jvmdg/"
        p.tasks.named("remapJar", org.gradle.api.tasks.bundling.AbstractArchiveTask::class.java).configure {
            inputs.files(shims).withPropertyName("jvmdgShims")
            inputs.property("jvmdgPackage", shadeInto)
            doLast { JavaDowngrade.shade(archiveFile.get().asFile, shadeInto, stubs.files, shims.files, runtimeJava, temporaryDir) }
        }
        val launcher = p.extensions.getByType(org.gradle.jvm.toolchain.JavaToolchainService::class.java)
            .launcherFor { languageVersion.set(JavaLanguageVersion.of(runtimeJava)) }
        p.tasks.withType(org.gradle.api.tasks.JavaExec::class.java).configureEach { javaLauncher.set(launcher) }
    }

    /**
     * Uploads this target's release jar to Modrinth and CurseForge with `publishMods` (root `publishMods`: every
     * target). Set up by properties, nothing happens without a project id:
     *
     * gradle.properties:  publish.modrinth=<project id>, publish.curseforge=<project id> (either or both)
     *                     publish.type=stable|beta|alpha (default: from mod.version, `-beta` / `-alpha` in it)
     *                     publish.sides=client (CurseForge: where the mod has to be installed; default client,server)
     *                     publish.requires / publish.optional / publish.incompatible / publish.embeds=<slug>,<slug>
     * versions/<target>/gradle.properties can override any of those for one target, and set
     *                     publish.mc_versions=1.20,1.20.1 (default: the target's version)
     *                     publish.loaders=forge,neoforge   (default: the target's loader)
     *                     publish.skip=true                (this target is not uploaded)
     * A slug must exist on the platform it is sent to; `publish.requires.modrinth` / `.curseforge` (and the same for
     * the other three) name a mod for one platform only. The tokens come from the environment (MODRINTH_TOKEN,
     * CURSEFORGE_TOKEN): without both of the ones needed, or with -Ppublish.dry=true, it is a dry run that uploads
     * nothing and writes what it would send to build/publishMods. The changelog is the top section of CHANGELOG.md.
     */
    private fun configurePublishing() {
        val p = project
        val modrinthId = optional("publish.modrinth")
        val curseforgeId = optional("publish.curseforge")
        if ((modrinthId == null && curseforgeId == null) || optional("publish.skip") == "true") return
        p.pluginManager.apply("me.modmuss50.mod-publish-plugin")
        val modVersion = prop("mod.version")
        val loaders = list("publish.loaders").ifEmpty { listOf(loader) }
        val mcVersions = list("publish.mc_versions").ifEmpty { listOf(mc) }
        val sides = list("publish.sides").ifEmpty { listOf("client", "server") }
        val env = p.providers
        val modrinthToken = env.environmentVariable("MODRINTH_TOKEN")
        val curseforgeToken = env.environmentVariable("CURSEFORGE_TOKEN")
        val dry = env.gradleProperty("publish.dry").orNull == "true" ||
            (modrinthId != null && !modrinthToken.isPresent) || (curseforgeId != null && !curseforgeToken.isPresent)
        fun slugs(relation: String, platform: String) = (list("publish.$relation") + list("publish.$relation.$platform")).toTypedArray()

        p.extensions.getByType(ModPublishExtension::class.java).apply {
            file.set(p.layout.buildDirectory.file("libs/$modId-${p.version}.jar"))
            displayName.set("${prop("mod.name")} $modVersion (${loaders.joinToString("/") { LOADER_NAMES[it] ?: it }} ${mcVersions.last()})")
            version.set(p.version.toString())
            changelog.set(p.provider { latestChangelog(p.rootProject.file("CHANGELOG.md")) })
            type.set(when (optional("publish.type") ?: modVersion.lowercase().let { if ("alpha" in it) "alpha" else if ("beta" in it) "beta" else "stable" }) {
                "alpha" -> ReleaseType.ALPHA
                "beta" -> ReleaseType.BETA
                else -> ReleaseType.STABLE
            })
            modLoaders.addAll(loaders)
            dryRun.set(dry)
            if (modrinthId != null) modrinth {
                projectId.set(modrinthId)
                accessToken.set(modrinthToken)
                minecraftVersions.addAll(mcVersions)
                requires(*slugs("requires", "modrinth"))
                optional(*slugs("optional", "modrinth"))
                incompatible(*slugs("incompatible", "modrinth"))
                embeds(*slugs("embeds", "modrinth"))
            }
            if (curseforgeId != null) curseforge {
                projectId.set(curseforgeId)
                accessToken.set(curseforgeToken)
                minecraftVersions.addAll(mcVersions)
                clientRequired.set("client" in sides)
                serverRequired.set("server" in sides)
                requires(*slugs("requires", "curseforge"))
                optional(*slugs("optional", "curseforge"))
                incompatible(*slugs("incompatible", "curseforge"))
                embeds(*slugs("embeds", "curseforge"))
            }
        }
        p.tasks.withType(PublishModTask::class.java).configureEach { dependsOn(p.tasks.named("build")) }
    }

    /**
     * Creates the `playtest` source set when [comparator] is set: it compiles against the mod (main) and Comparator's
     * API, and its runtime classpath is the mod's plus its own classes, so a run started from it (the buildscripts do
     * that for runClient / runServer) has the checks. Comparator itself arrives as a mod, through [devMods]; only its
     * API package (no Minecraft classes) is compiled against, so its jar needs no remapping here.
     */
    /**
     * `playtestClientLaunch` / `playtestServerLaunch`: everything runClient / runServer would do before starting the
     * game (compile, dev mods, the loader's own launch files), and then, instead of starting it, the command they would
     * run, written to build/playtest/<mode>.launch.json. dev/playtest/playtest.py starts the games from those files, so
     * that one Gradle call prepares every target and several games can run at once.
     */
    private fun configureLaunchFiles() {
        val p = project
        p.afterEvaluate {
            for (mode in listOf("client", "server")) {
                val cap = mode.replaceFirstChar { it.uppercase() }
                val run = p.tasks.findByName("run$cap") as? org.gradle.api.tasks.JavaExec ?: continue
                p.tasks.register("playtest${cap}Launch") {
                    group = "playtest"
                    description = "Prepares run$cap and writes its launch command to build/playtest/$mode.launch.json"
                    dependsOn(run.taskDependencies)
                    dependsOn(run.classpath)
                    val out = p.layout.buildDirectory.file("playtest/$mode.launch.json")
                    outputs.file(out)
                    outputs.upToDateWhen { false }
                    doLast {
                        // ModDevGradle only hands its classpath and environment to the task when it runs
                        fun late(getter: String): Any? = run.javaClass.methods.firstOrNull { it.name == getter && it.parameterCount == 0 }?.invoke(run)
                        val lateClasspath = (late("getClasspathProvider") as? org.gradle.api.file.FileCollection)?.files.orEmpty()
                        val lateEnvironment = (late("getEnvironmentProperty") as? org.gradle.api.provider.MapProperty<*, *>)?.get().orEmpty()
                        // Architectury Loom adds Forge's environment (target, MOD_CLASSES) when it runs
                        fun hidden(name: String, vararg args: Any): Any? = generateSequence<Class<*>>(run.javaClass) { it.superclass }
                            .flatMap { it.declaredMethods.asSequence() }.firstOrNull { it.name == name && it.parameterCount == args.size }
                            ?.let { it.isAccessible = true; it.invoke(run, *args) }
                        (hidden("getInternalEnvironmentVars") as? org.gradle.api.provider.MapProperty<*, *>)?.get()
                            ?.forEach { (k, v) -> run.environment(k.toString(), v.toString()) }
                        if (loader == "forge") hidden("configureForgeModClasses", run)
                        val inherited = System.getenv()
                        val environment = run.environment.mapValues { it.value.toString() }.filter { inherited[it.key] != it.value } +
                            lateEnvironment.map { it.key.toString() to it.value.toString() }
                        val launch = mapOf(
                            "java" to (run.javaLauncher.orNull?.executablePath?.asFile?.absolutePath ?: run.executable),
                            "javaVersion" to runtimeJava,
                            "jvmArgs" to run.allJvmArgs,
                            "classpath" to (run.classpath.files + lateClasspath).map { it.absolutePath },
                            "mainClass" to run.mainClass.get(),
                            "args" to (run.args.orEmpty() + run.argumentProviders.flatMap { it.asArguments() }),
                            "workingDir" to p.file("run").absolutePath,
                            "environment" to environment,
                            // the dev mods of this side, for run/mods (absent: they are on the classpath, or there are none)
                            "mods" to devModJars["run$cap"]?.files?.map { it.absolutePath },
                            // what this mod compiles to: a game that stays open is told what changed in there
                            "outputs" to listOfNotNull(p.extensions.getByType(SourceSetContainer::class.java).getByName("main"), playtestSources)
                                .flatMap { it.output.classesDirs.files + listOfNotNull(it.output.resourcesDir) }.map { it.absolutePath },
                            "modPackage" to prop("mod.group"),
                        )
                        out.get().asFile.apply { parentFile.mkdirs() }.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(launch)))
                    }
                }
            }
        }
    }

    private fun configurePlaytestSources() {
        val coordinate = comparator ?: return
        val p = project
        p.repositories.exclusiveContent {
            forRepository { p.repositories.mavenLocal() }
            filter { includeGroup("ol1v3") }
        }
        val sourceSets = p.extensions.getByType(SourceSetContainer::class.java)
        val main = sourceSets.getByName("main")
        val playtest = sourceSets.create("playtest")
        val configurations = p.configurations
        configurations.getByName(playtest.compileClasspathConfigurationName).extendsFrom(configurations.getByName(main.compileClasspathConfigurationName))
        configurations.getByName(playtest.runtimeClasspathConfigurationName).extendsFrom(configurations.getByName(main.runtimeClasspathConfigurationName))
        p.dependencies.add(playtest.implementationConfigurationName, main.output)
        p.dependencies.add(playtest.compileOnlyConfigurationName, p.dependencies.create(coordinate).also {
            (it as org.gradle.api.artifacts.ModuleDependency).isTransitive = false
        })
        playtestSources = playtest
    }

    /** Runs dev/renames.json over one source set of this target before compiling, if any rule applies to [mc]. */
    private fun configureRenames(sourceSet: String) {
        val p = project
        val rulesFile = p.rootProject.file("dev/renames.json")
        if (!rulesFile.isFile || Renames.parse(rulesFile.readText()).none { it.appliesTo(mc) }) return
        val main = p.extensions.getByType(SourceSetContainer::class.java).getByName(sourceSet)
        val suffix = if (sourceSet == "main") "" else sourceSet.replaceFirstChar { it.uppercase() }
        val renames = p.tasks.register("applyRenames$suffix", ApplyRenames::class.java) {
            // lazily: Stonecutter adds its generated source directory after the buildscript is evaluated
            sourceDirs.from(p.provider { main.java.srcDirs })
            dependsOn(p.tasks.matching { it.name == "stonecutterGenerate$suffix" })
            rules.set(rulesFile)
            mcVersion.set(mc)
            outputDir.set(p.layout.buildDirectory.dir("generated/renamed/$sourceSet/java"))
        }
        p.tasks.named(main.compileJavaTaskName, JavaCompile::class.java).configure {
            dependsOn(renames)
            setSource(renames.flatMap { it.outputDir })
        }
    }
}

private val LOADER_NAMES = mapOf("fabric" to "Fabric", "neoforge" to "NeoForge", "forge" to "Forge")

/**
 * Mods a playtest can ask for: the Spark profiler for scripts with performance windows, and Sodium with Iris (Embeddium
 * with Oculus on Forge) for `playtest.py --sodium` and `--shader-pack`. In that run only, from Modrinth's maven;
 * never a dependency of the mod. A target missing here runs without them, and playtest.py says so.
 */
object PlaytestMods {
    private val spark = mapOf(
        "1.19.2-fabric" to "1.10.37-fabric", "1.19.2-forge" to "1.10.37-forge",
        "1.18.2-fabric" to "1.10.39-fabric", "1.18.2-forge" to "1.10.38-forge",
        // none on Modrinth for 1.16.5-fabric
        "1.16.5-forge" to "1.9.1-forge1165",
    )
    // Spark needs Fabric API on Fabric (a mod that lists its own version in deps.dev_mods keeps that one)
    private val fabricApi = mapOf("1.19.2" to "0.77.0+1.19.2", "1.18.2" to "0.77.0+1.18.2", "1.16.5" to "0.42.0+1.16")
    private val sodium = mapOf(
        "1.19.2-fabric" to listOf("sodium:mc1.19.2-0.4.4", "iris:1.6.11+1.19.2"),
        "1.19.2-forge" to listOf("embeddium:0.3.18.1+mc1.19.2", "oculus:1.19.2-1.6.9a"),
        "1.18.2-fabric" to listOf("sodium:mc1.18.2-0.4.1", "iris:1.6.11+1.18.2"),
        "1.18.2-forge" to listOf("embeddium:0.3.18+mc1.18.2", "oculus:1.18.2-1.6.4"),
        "1.16.5-fabric" to listOf("sodium:mc1.16.5-0.2.0", "iris:1.4.5+1.16.5"),
        "1.16.5-forge" to listOf("embeddium:0.3.18+mc1.16.5", "oculus:1.16.5-1.4.8"),
    )

    fun spark(mc: String, loader: String): List<String> {
        val version = spark["$mc-$loader"] ?: return emptyList()
        val api = if (loader == "fabric") fabricApi[mc]?.let { "maven.modrinth:fabric-api:$it" } else null
        return listOfNotNull("maven.modrinth:spark:$version", api)
    }
    // with Fabric API: the piece of it in these old Sodium versions is too old for ModernFix
    fun sodium(mc: String, loader: String): List<String> = (sodium["$mc-$loader"].orEmpty() +
        (if (loader == "fabric") listOfNotNull(fabricApi[mc]?.let { "fabric-api:$it" }) else emptyList())).map { "maven.modrinth:$it" }
}

/** The newest entry of a CHANGELOG.md: the lines under its first `## ` heading, up to the next one. */
fun latestChangelog(file: java.io.File): String {
    if (!file.isFile) return ""
    val lines = file.readLines()
    val start = lines.indexOfFirst { it.startsWith("## ") }
    if (start < 0) return lines.joinToString("\n").trim()
    val rest = lines.drop(start + 1)
    val end = rest.indexOfFirst { it.startsWith("## ") }
    return (if (end < 0) rest else rest.take(end)).joinToString("\n").trim()
}

/**
 * The Gradle properties dev/playtest/playtest.py passes to runClient / runServer, turned into game arguments and
 * system properties. Nothing is added unless a playtest property is set, so a plain `runClient` is unchanged.
 *
 * -Pplaytest.world=<name>    client: --quickPlaySingleplayer <name>; server: --universe saves --world <name>
 * -Pplaytest.out=<dir>       turns Comparator's in-game director on (results.json and screenshots go there)
 * -Pplaytest.script=<file>   the playtest script the director runs (dev/playtest/client/<name>.txt)
 * -Pplaytest.pidfile=<file>  the game writes its process id there, so the runner can stop a hung game
 * -Pplaytest.audit=1         force-load every mixin target once in game, to surface mixins that cannot apply
 * -Pplaytest.hide=1          client: take the game window off the screen (otherwise it is shown without focus)
 * -Pplaytest.mouse=1         client: let the game capture the mouse cursor (otherwise it never does in a playtest)
 * -Pplaytest.spark=1         client: with the Spark profiler ([PlaytestMods]); playtest.py sets it for scripts with `perf` steps
 * -Pplaytest.sodium=1        client: with Sodium and Iris ([PlaytestMods]; playtest.py --sodium, --shader-pack)
 *
 * gradle.properties `playtest.checks=<class>,<class>` names the mod's check classes in src/playtest/java (default:
 * `<mod.group>.playtest.Checks`).
 * -Pplaytest.username=<name> the offline player name (default PlaytestBot)
 */
class PlaytestRun(private val project: Project, private val modId: String, private val mc: String, private val loader: String) {
    private fun prop(name: String): String? =
        project.providers.gradleProperty("playtest.$name").orNull?.takeIf { it.isNotBlank() }

    val world: String? = prop("world")
    val active: Boolean = prop("out") != null

    val systemProperties: Map<String, String> = buildMap {
        prop("out")?.let {
            put("comparator.playtest", it)
            put("comparator.playtest.mc", mc)
            put("comparator.playtest.loader", loader)
            put("comparator.playtest.mod", modId)
            put("comparator.playtest.checks", prop("checks") ?: "${project.property("mod.group")}.playtest.Checks")
        }
        if (world != null && McVersions.matches(mc, "<1.20")) put("comparator.playtest.world", world)
        prop("script")?.let { put("comparator.playtest.script", it) }
        prop("pidfile")?.let { put("comparator.playtest.pidfile", it) }
        prop("audit")?.let { put("comparator.playtest.audit", it) }
        prop("hide")?.let { put("comparator.playtest.hide", it) }
        prop("mouse")?.let { put("comparator.playtest.mouse", it) }
    }

    val clientArgs: List<String> = buildList {
        add("--username"); add(prop("username") ?: "PlaytestBot")
        // --quickPlaySingleplayer came with 1.20: before it Comparator opens the world (comparator.playtest.world)
        if (world != null && McVersions.matches(mc, ">=1.20")) { add("--quickPlaySingleplayer"); add(world) }
        if (active) { add("--width"); add("1280"); add("--height"); add("720") }
    }

    val serverArgs: List<String> = buildList {
        add("--nogui")
        if (world != null) { add("--universe"); add("saves"); add("--world"); add(world) }
    }
}

/** Copies the source directories to [outputDir], applying the dev/renames.json rules for [mcVersion] to .java files. */
abstract class ApplyRenames : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirs: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val rules: RegularFileProperty

    @get:Input
    abstract val mcVersion: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val mc = mcVersion.get()
        val active = Renames.parse(rules.get().asFile.readText()).filter { it.appliesTo(mc) }
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        var changed = 0
        for (root in sourceDirs.files) {
            if (!root.isDirectory) continue
            root.walkTopDown().filter { it.isFile }.forEach { f ->
                val dest = out.resolve(f.relativeTo(root).path)
                dest.parentFile.mkdirs()
                if (f.extension == "java") {
                    val text = f.readText()
                    val renamed = Renames.apply(active, f.name, text)
                    if (renamed != text) changed++
                    dest.writeText(renamed)
                } else {
                    f.copyTo(dest, overwrite = true)
                }
            }
        }
        logger.lifecycle("dev/renames.json: ${active.size} rules for $mc changed $changed files")
    }
}
