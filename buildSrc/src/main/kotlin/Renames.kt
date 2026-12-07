/**
 * dev/renames.json: one-way text replacements applied to the Java sources of the targets whose Minecraft version
 * matches a rule's `when`. For API renames that would otherwise need a Stonecutter `//? if` block at every use.
 *
 * ```
 * [
 *   {"from": "getSelectedSlot()", "to": "selected", "when": "<1.21.5"},
 *   {"regex": "\\.setSelectedSlot\\(([^()]*)\\)", "to": ".selected = $1", "when": "<1.21.5", "files": "^Foo\\.java$"}
 * ]
 * ```
 * `from` is a literal, `regex` a Java regex (`$1` in `to` for groups); `files` (optional) is a regex on the file name.
 */
data class RenameRule(val from: String?, val regex: String?, val to: String, val `when`: String, val files: String?) {
    fun appliesTo(mc: String): Boolean = McVersions.matches(mc, `when`)

    fun apply(fileName: String, text: String): String {
        if (files != null && !Regex(files).containsMatchIn(fileName)) return text
        return when {
            regex != null -> Regex(regex).replace(text, to)
            from != null -> text.replace(from, to)
            else -> text
        }
    }
}

object Renames {
    fun parse(json: String): List<RenameRule> {
        val root = MiniJson(json).value()
        require(root is List<*>) { "dev/renames.json must be a JSON array" }
        return root.mapIndexed { i, item ->
            require(item is Map<*, *>) { "dev/renames.json entry $i is not an object" }
            fun s(k: String) = item[k] as String?
            val rule = RenameRule(s("from"), s("regex"), s("to") ?: "", s("when") ?: "", s("files"))
            require(rule.from != null || rule.regex != null) { "dev/renames.json entry $i needs \"from\" or \"regex\"" }
            require(rule.`when`.isNotBlank()) { "dev/renames.json entry $i needs a \"when\" version predicate" }
            rule
        }
    }

    fun apply(rules: List<RenameRule>, fileName: String, text: String): String =
        rules.fold(text) { acc, r -> r.apply(fileName, acc) }
}

/** Just enough JSON for dev/renames.json (objects, arrays, strings, numbers, true/false/null). */
internal class MiniJson(private val s: String) {
    private var i = 0

    fun value(): Any? {
        ws()
        require(i < s.length) { "unexpected end of JSON" }
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> if (c == '-' || c.isDigit()) num() else error("unexpected '$c' at $i")
        }
    }

    private fun obj(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        i++
        ws()
        if (s[i] == '}') { i++; return m }
        while (true) {
            ws()
            val k = str()
            ws(); expect(':')
            m[k] = value()
            ws()
            if (s[i] == ',') { i++; continue }
            expect('}')
            return m
        }
    }

    private fun arr(): List<Any?> {
        val l = ArrayList<Any?>()
        i++
        ws()
        if (s[i] == ']') { i++; return l }
        while (true) {
            l += value()
            ws()
            if (s[i] == ',') { i++; continue }
            expect(']')
            return l
        }
    }

    private fun str(): String {
        expect('"')
        val b = StringBuilder()
        while (true) {
            val c = s[i++]
            when (c) {
                '"' -> return b.toString()
                '\\' -> when (val e = s[i++]) {
                    'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r')
                    'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                    'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                    else -> b.append(e)
                }
                else -> b.append(c)
            }
        }
    }

    private fun num(): Double {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(start, i).toDouble()
    }

    private fun word(w: String, v: Any?): Any? {
        require(s.startsWith(w, i)) { "bad literal at $i" }
        i += w.length
        return v
    }

    private fun expect(c: Char) {
        require(i < s.length && s[i] == c) { "expected '$c' at $i" }
        i++
    }

    private fun ws() {
        while (i < s.length && s[i].isWhitespace()) i++
    }
}
