import java.io.File
import java.util.zip.ZipFile

/**
 * Forge 1.20.1 runs with SRG names, and its access transformers name fields and methods that way (`f_123_`, `m_456_`),
 * while an access widener is written with Mojang names. This translates the member names of an access transformer
 * from Mojang to SRG with the two files the game's own names come from: Mojang's official mappings (named to
 * obfuscated) and MCPConfig's `joined.tsrg` (obfuscated to SRG). Class names are the same in both.
 */
object SrgNames {
    private class Members {
        val fields = HashMap<String, String>()
        /** name + descriptor (Mojang class names) to the obfuscated name */
        val methods = HashMap<String, String>()
    }

    /** Rewrites [accessTransformer] in place. Returns the entries whose names were not found (left as they were). */
    fun remap(accessTransformer: File, mojangMappings: File, mcpConfig: File): List<String> {
        val lines = accessTransformer.readLines()
        val wanted = lines.mapNotNull { entry(it)?.second }.toSet()
        if (wanted.isEmpty()) return emptyList()

        val obfClass = HashMap<String, String>()
        val members = HashMap<String, Members>()
        var current: Members? = null
        mojangMappings.forEachLine { line ->
            if (line.startsWith("#") || line.isBlank()) return@forEachLine
            if (!line.startsWith(" ")) {
                val named = line.substringBefore(" -> ")
                obfClass[named] = line.substringAfter(" -> ").trimEnd(':')
                current = if (named in wanted) Members().also { members[named] = it } else null
                return@forEachLine
            }
            val into = current ?: return@forEachLine
            val obf = line.substringAfter(" -> ").trim()
            val signature = line.substringBefore(" -> ").trim()
                .replace(Regex("^[0-9]+:[0-9]+:"), "").replace(Regex("[)]:[0-9]+(:[0-9]+)?$"), ")")
            val type = signature.substringBefore(' ')
            val rest = signature.substringAfter(' ')
            if ('(' in rest) {
                val name = rest.substringBefore('(')
                val args = rest.substringAfter('(').substringBefore(')').split(',').filter { it.isNotBlank() }
                into.methods[name + "(" + args.joinToString("") { descriptor(it.trim()) } + ")" + descriptor(type)] = obf
            } else {
                into.fields[rest] = obf
            }
        }

        // obfuscated class -> (obfuscated field, or obfuscated method + descriptor) -> SRG name
        val srg = HashMap<String, HashMap<String, String>>()
        val wantedObf = wanted.mapNotNull { obfClass[it] }.toSet()
        ZipFile(mcpConfig).use { zip ->
            var into: HashMap<String, String>? = null
            zip.getInputStream(zip.getEntry("config/joined.tsrg")).bufferedReader().forEachLine { line ->
                if (line.startsWith("tsrg2") || line.startsWith("\t\t")) return@forEachLine
                if (!line.startsWith("\t")) {
                    val obf = line.substringBefore(' ')
                    into = if (obf in wantedObf) HashMap<String, String>().also { srg[obf] = it } else null
                    return@forEachLine
                }
                val parts = line.trim().split(' ')
                val target = into ?: return@forEachLine
                if (parts.size >= 3 && parts[1].startsWith("(")) target[parts[0] + parts[1]] = parts[2]
                else if (parts.size >= 2) target[parts[0]] = parts[1]
            }
        }

        val missing = ArrayList<String>()
        val out = lines.map { line ->
            val (prefix, owner, member) = entry(line)?.takeIf { it.third.isNotEmpty() } ?: return@map line
            val name = member.substringBefore('(')
            if (name.startsWith("<") || name == "*") return@map line
            val ownerMembers = members[owner]
            val table = obfClass[owner]?.let { srg[it] }
            val translated = if ('(' in member) {
                val descriptor = "(" + member.substringAfter('(')
                ownerMembers?.methods?.get(name + descriptor)?.let { obf ->
                    table?.get(obf + obfuscate(descriptor, obfClass))?.let { it + descriptor }
                }
            } else {
                ownerMembers?.fields?.get(name)?.let { table?.get(it) }
            }
            if (translated == null) { missing += "$owner $member"; line } else "$prefix $owner $translated"
        }
        accessTransformer.writeText(out.joinToString("\n") + "\n")
        return missing
    }

    /** An access transformer line as (modifier, class, member or ""), or null for comments and blank lines. */
    private fun entry(line: String): Triple<String, String, String>? {
        val parts = line.substringBefore('#').trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        return Triple(parts[0], parts[1], parts.getOrElse(2) { "" })
    }

    /** `int[]`, `net.minecraft.Foo` (as the official mappings write types) to a JVM descriptor. */
    private fun descriptor(type: String): String {
        val dims = Regex("\\[]").findAll(type).count()
        val base = type.replace("[]", "")
        val primitive = mapOf(
            "void" to "V", "int" to "I", "boolean" to "Z", "long" to "J", "float" to "F", "double" to "D",
            "byte" to "B", "short" to "S", "char" to "C",
        )[base]
        return "[".repeat(dims) + (primitive ?: ("L" + base.replace('.', '/') + ";"))
    }

    private fun obfuscate(descriptor: String, obfClass: Map<String, String>): String =
        Regex("L([^;]+);").replace(descriptor) { m ->
            "L" + (obfClass[m.groupValues[1].replace('/', '.')]?.replace('.', '/') ?: m.groupValues[1]) + ";"
        }
}
