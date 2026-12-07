/**
 * Minecraft version comparisons for the build logic, with the same predicate syntax as Stonecutter comments:
 * `>=1.21.5`, `<26.1`, `>=1.21 <1.21.9` (space = and), `=1.20.1` or a bare `1.20.1`.
 */
object McVersions {
    /** Numeric, segment by segment; missing segments count as 0 and a `-pre1`-style suffix is ignored. */
    fun compare(a: String, b: String): Int {
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun matches(version: String, predicate: String): Boolean =
        predicate.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.all { token ->
            val op = OPS.firstOrNull { token.startsWith(it) } ?: ""
            val c = compare(version, token.removePrefix(op))
            when (op) {
                ">=" -> c >= 0
                "<=" -> c <= 0
                ">" -> c > 0
                "<" -> c < 0
                else -> c == 0
            }
        }

    /** The first version of the next minor line: 1.21.1 -> 1.22, 26.1.2 -> 26.2 (for `[mc, next)` dependency ranges). */
    fun nextMinor(mc: String): String {
        val p = parts(mc)
        return "${p[0]}.${p.getOrElse(1) { 0 } + 1}"
    }

    /** The Java release a Minecraft version runs on: 17 up to 1.20.4, 21 for 1.20.5 - 1.21.11, 25 for 26.x. */
    fun javaFor(mc: String): Int = when {
        compare(mc, "26") >= 0 -> 25
        compare(mc, "1.20.5") >= 0 -> 21
        else -> 17
    }

    private val OPS = listOf(">=", "<=", ">", "<", "=")

    private fun parts(v: String): List<Int> =
        v.substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
}
