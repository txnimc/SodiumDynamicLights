import java.io.File
import java.util.jar.JarFile
import xyz.wagyourtail.jvmdg.ClassDowngrader
import xyz.wagyourtail.jvmdg.cli.Flags
import xyz.wagyourtail.jvmdg.compile.ApiShader
import xyz.wagyourtail.jvmdg.compile.PathDowngrader

/** JvmDowngrader (LGPL 2.1, github.com/unimined/JvmDowngrader) for [ModTarget.downgradeJava]. */
object JavaDowngrade {
    /** The version buildSrc/gradle.properties asks for: its library jar and its api jar belong together. */
    val VERSION: String = Flags.jvmdgVersion ?: error("JvmDowngrader does not know its version")

    private fun flags(stubs: Set<File>, java: Int) = Flags().apply {
        api = stubs.toList()
        classVersion = 44 + java
        logAnsiColors = false
    }

    /** Rewrites the class files in [dir] for [java], in place. [classpath]: what they were compiled against. */
    fun classes(dir: File, classpath: Set<File>, stubs: Set<File>, java: Int, temp: File) {
        val out = temp.resolve("downgraded")
        out.deleteRecursively()
        out.mkdirs()
        ClassDowngrader.downgradeTo(flags(stubs, java)).use {
            PathDowngrader.downgradePaths(it, listOf(dir.toPath()), listOf(out.toPath()),
                classpath.filter { f -> f.exists() }.map { f -> f.toURI().toURL() }.toSet())
        }
        dir.deleteRecursively()
        out.copyRecursively(dir, overwrite = true)
    }

    /** Copies the stand-ins for newer Java classes that [jar] uses into it, under [into] (`a/b/`). */
    fun shade(jar: File, into: String, stubs: Set<File>, shims: Set<File>, java: Int, temp: File) {
        val out = temp.resolve("shaded.jar")
        out.delete()
        ApiShader.shadeApis(flags(stubs, java), into, jar, out, shims)
        out.copyTo(jar, overwrite = true)
        JarFile(jar).use { check(it.manifest != null) { "no manifest in $jar after adding the Java stand-ins" } }
    }
}
