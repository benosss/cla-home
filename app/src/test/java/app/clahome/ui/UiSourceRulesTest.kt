package app.clahome.ui

import app.clahome.ui.theme.TextRole
import app.clahome.ui.theme.TypeScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * DESIGN-v3 rules checked on the UI sources themselves, so a new screen can't quietly break them:
 * no middle-dot strings, type only from the named roles, metal only on the play button and the active rail item,
 * corner radii only from the radius tokens, and no all-caps labels.
 * Comments are ignored (formulas like `0.55·min(1, v/100)` are fine there); only code and string literals count.
 */
class UiSourceRulesTest {

    private val root = File("src/main/java/app/clahome/ui")
    private val sources: Map<String, KotlinSource> =
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.relativeTo(root).path to KotlinSource(it.readText()) }

    @Test
    fun theSourcesAreThere() {
        assertTrue(sources.size > 20)
        assertTrue(sources.keys.any { it.endsWith("theme/Tokens.kt") })
    }

    @Test
    fun noUserVisibleStringBuiltInUiHasAMiddleDot() {
        val offenders = sources.flatMap { (file, src) -> src.strings.filter { '·' in it }.map { "$file: \"$it\"" } }
        assertEquals("Middle-dot strings (DESIGN-v3: separate items instead)", emptyList<String>(), offenders)
        // The joinToString(" · ") pattern, which builds such a string at run time.
        val joins = sources.filter { (_, src) -> Regex("""joinToString\(\s*"[^"]*·""").containsMatchIn(src.codeWithStrings) }.keys
        assertEquals(emptySet<String>(), joins)
    }

    @Test
    fun typeComesOnlyFromTheNamedRoles() {
        // Sizes, weights, families and spacing are set in one place; every call site picks a role.
        val raw = listOf("""TextStyle\(""", """fontSize""", """FontWeight\.""", """fontFamily\s*=""", """letterSpacing""", """\.toSp\(""", """\.sp\b""", """\.em\b""")
        val offenders = sources.filterKeys { !it.endsWith("theme/Tokens.kt") }.flatMap { (file, src) ->
            raw.filter { Regex(it).containsMatchIn(src.code) }.map { "$file uses $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun theTypeScaleHasFiveSizesAndNothingBelow22Px() {
        assertEquals(listOf(90, 54, 36, 27, 24), TypeScale.SIZES)
        TextRole.entries.forEach { r ->
            assertTrue("$r: ${r.px} px is not on the scale", r.px in TypeScale.SIZES)
            assertTrue("$r: ${r.px} px is below ${TypeScale.MIN_PX}", r.px >= TypeScale.MIN_PX)
        }
        assertTrue(TextRole.CLOCK.condensed && TextRole.CLOCK.bold && TextRole.CLOCK.px == 90)
        assertTrue(TextRole.RAIL_CLOCK.condensed && TextRole.RAIL_CLOCK.bold && TextRole.RAIL_CLOCK.px == 27)
        // Regular and Bold only (the styles are built as one or the other): nothing thinner than 400.
        val tokens = sources.getValue(sources.keys.single { it.endsWith("theme/Tokens.kt") }).code
        val weights = Regex("""FontWeight\.(\w+)""").findAll(tokens).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("Normal", "Bold"), weights)
    }

    @Test
    fun metalOnlyOnThePlayButtonAndTheActiveRailItem() {
        // Ink.metal is drawn in exactly two places: MetalCircle (play/pause) and RailItem (the active page).
        val uses = sources.flatMap { (file, src) -> Regex("""\.metal\b""").findAll(src.code).map { file to src.code.lineAt(it.range.first) }.toList() }
        assertEquals(listOf("components/Components.kt", "components/Components.kt"), uses.map { it.first })
        val components = sources.getValue("components/Components.kt").code
        val metalCircle = components.substringAfter("fun MetalCircle(").substringBefore("\n}\n")
        val railItem = components.substringAfter("fun RailItem(").substringBefore("\n}\n")
        assertTrue(".metal" in metalCircle && ".metal" in railItem)
        // The raw gradient never leaves the theme (it is internal to it and only Ink.metal reads it).
        assertEquals(listOf("theme/Tokens.kt"), sources.filterValues { "Tokens.Metal" in it.code }.keys.toList())
    }

    @Test
    fun cornerRadiiComeOnlyFromTheRadiusTokens() {
        val allowed = Regex("""^(Radius\.(PANEL|CONTROL|PILL)\.px|percent = \d+)$""")
        val offenders = sources.flatMap { (file, src) ->
            Regex("""RoundedCornerShape\(([^()]*(\([^()]*\))?[^()]*)\)""").findAll(src.code)
                .map { it.groupValues[1].trim() }
                .filter { !allowed.matches(it) }
                .map { "$file: RoundedCornerShape($it)" }
                .toList()
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun noAllCapsLabelsAndNoArrowsInButtonText() {
        // Sentence case everywhere (DESIGN-v3 "Words"); short acronyms are fine.
        // "EEEE" and "MMMM" are SimpleDateFormat patterns (Format.date), not words; file names are kept as they are.
        val allowed = setOf("EEEE", "MMMM")
        val fileNames = Regex("""[\w/.-]+\.md\b""")
        val offenders = sources.flatMap { (file, src) ->
            src.strings.filter { s ->
                Regex("""\b[A-Z]{4,}\b""").findAll(s.replace(fileNames, "")).any { it.value !in allowed } || '→' in s
            }.map { "$file: \"$it\"" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    private fun String.lineAt(index: Int) = substring(0, index).count { it == '\n' } + 1

    /**
     * Kotlin source split into [code] (comments removed, string contents blanked), [codeWithStrings] (comments
     * removed) and the text of every string literal in [strings] (template expressions excluded; strings nested in
     * templates are listed on their own).
     */
    private class KotlinSource(src: String) {
        val strings = mutableListOf<String>()
        private val codeOut = StringBuilder()
        private val full = StringBuilder()
        val code: String
        val codeWithStrings: String

        init {
            var i = 0
            i = codeUntil(src, i, stopAtBrace = false)
            check(i >= src.length)
            code = codeOut.toString()
            codeWithStrings = full.toString()
        }

        /** Reads code from [start]; with [stopAtBrace], stops after the `}` that closes a string template. */
        private fun codeUntil(s: String, start: Int, stopAtBrace: Boolean): Int {
            var i = start
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    s.startsWith("//", i) -> i = s.indexOf('\n', i).let { if (it < 0) s.length else it }
                    s.startsWith("/*", i) -> i = skipBlockComment(s, i)
                    s.startsWith("\"\"\"", i) -> i = string(s, i + 3, raw = true)
                    c == '"' -> i = string(s, i + 1, raw = false)
                    c == '\'' -> i = charLiteral(s, i)
                    else -> {
                        if (stopAtBrace) {
                            if (c == '{') depth++
                            if (c == '}') {
                                if (depth == 0) return i + 1
                                depth--
                            }
                        }
                        emit(c)
                        i++
                    }
                }
            }
            return i
        }

        private fun emit(c: Char) {
            codeOut.append(c)
            full.append(c)
        }

        private fun skipBlockComment(s: String, start: Int): Int {
            var i = start + 2
            var depth = 1
            while (i < s.length && depth > 0) {
                when {
                    s.startsWith("/*", i) -> { depth++; i += 2 }
                    s.startsWith("*/", i) -> { depth--; i += 2 }
                    else -> i++
                }
            }
            return i
        }

        private fun charLiteral(s: String, start: Int): Int {
            var i = start + 1
            while (i < s.length && s[i] != '\'') i += if (s[i] == '\\') 2 else 1
            codeOut.append("' '")
            full.append(s, start, minOf(i + 1, s.length))
            return i + 1
        }

        /** Reads a string literal body from [start]; returns the index after its closing quote(s). */
        private fun string(s: String, start: Int, raw: Boolean): Int {
            val text = StringBuilder()
            val quote = if (raw) "\"\"\"" else "\""
            codeOut.append(quote)
            full.append(quote)
            var i = start
            while (i < s.length) {
                when {
                    raw && s.startsWith("\"\"\"", i) -> { i += 3; break }
                    !raw && s[i] == '"' -> { i++; break }
                    !raw && s[i] == '\\' -> { text.append(s, i, i + 2); full.append(s, i, i + 2); i += 2 }
                    s.startsWith("\${", i) -> {
                        codeOut.append("\${")
                        full.append("\${")
                        i = codeUntil(s, i + 2, stopAtBrace = true)
                        codeOut.append('}')
                        full.append('}')
                    }
                    else -> { text.append(s[i]); full.append(s[i]); i++ }
                }
            }
            codeOut.append(quote)
            full.append(quote)
            strings += text.toString()
            return i
        }
    }
}
