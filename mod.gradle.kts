// This mod's own build logic, applied to every target after its build.<toolchain>.gradle.kts. The other build files
// (build.*.gradle.kts, buildSrc/, settings.gradle.kts, stonecutter.gradle.kts) belong to the template and are replaced
// by a template sync (dev/template.json), so anything only this mod needs goes here or in the gradle.properties files.
//
// Most dependencies on other mods need no code: list maven coordinates in versions/<target>/gradle.properties as
// deps.compile_mods (compile against), deps.dev_mods (present in runClient / runServer and the playtests) and
// deps.dev_mods_client (runClient only: client-only mods such as Sodium).
//
// Loader plugins have no typed accessors in this file, so name configurations as strings; `t` knows the right ones.

val t = extra["target"] as ModTarget

// Examples:
//
// repositories {
//     maven("https://maven.sample.org/releases") { name = "Sample" }
// }
//
// dependencies {
//     // a library shipped inside the jar (jar-in-jar) on every target
//     "implementation"("org.sample:library:1.0")
//     t.includeConfiguration("org.sample:library:1.0")
//
//     // only some targets: t.loader ("fabric", "neoforge", "forge"), t.mc, t.matches(">=1.21 <26.1"), t.optional("deps.x")
//     // Fabric API (the template does everything with mixins): add deps.fabric_api to every Fabric target's
//     // versions/<target>/gradle.properties and "fabric-api": "*" to fabric.mod.json "depends"
//     if (t.loader == "fabric") {
//         t.modConfiguration("implementation")("net.fabricmc.fabric-api:fabric-api:${t.prop("deps.fabric_api")}")
//     }
// }

repositories {
    // Sodium Options API has no published build for these versions yet: its jars come from the sibling project's dist/
    // folder (coordinates local:sodium_options_api:<version>+<target>).
    flatDir { dirs(rootProject.file("../sodium-options-api/dist")) }
}

if (t.loader == "fabric") {
    // Dev runs only: ModernFix (it comes with Comparator) can't handle a mod whose files lie in several folders and
    // reports them as missing, so none of the light files would load. A jar has one root and is not affected.
    val option = "mixin.perf.resourcepacks=false"
    val config = file("run/config/modernfix-mixins.properties")
    if (!config.exists() || option !in config.readLines()) {
        config.parentFile.mkdirs()
        config.appendText("$option\n")
    }
}

if (t.matches("<1.17")) {
    // Playtests only: the resource packs of these loaders read one folder per mod (Fabric API: the classes, Forge: the
    // resources), so the light files of the mod or of src/playtest would be missing. Starts the game from one folder
    // that holds everything, build/playtest/root, by rewriting the launch file playtest.py reads.
    // Added this late so that it comes after the action that writes the file.
    val root = layout.buildDirectory.dir("playtest/root").get().asFile
    gradle.projectsEvaluated {
        for (name in listOf("playtestClientLaunch", "playtestServerLaunch")) tasks.findByName(name)?.doLast {
            val file = outputs.files.singleFile
            @Suppress("UNCHECKED_CAST")
            val launch = groovy.json.JsonSlurper().parse(file) as MutableMap<String, Any?>
            val folders = (launch["outputs"] as List<*>).map { it.toString() }
            project.sync {
                from(folders)
                into(root)
                duplicatesStrategy = DuplicatesStrategy.INCLUDE
            }
            launch["classpath"] = listOf(root.absolutePath) + (launch["classpath"] as List<*>).filter { it !in folders }
            @Suppress("UNCHECKED_CAST")
            val environment = launch["environment"] as Map<String, Any?>
            // Forge takes the first folder for the resources and looks for classes in the others
            if ("MOD_CLASSES" in environment)
                launch["environment"] = environment + ("MOD_CLASSES" to "main%%${root.absolutePath}${File.pathSeparator}main%%${root.absolutePath}")
            file.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(launch)))
        }
    }
}
