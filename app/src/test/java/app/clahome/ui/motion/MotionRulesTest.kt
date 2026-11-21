package app.clahome.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/MOTION.md "Implementation rules", checked on the UI sources (comments ignored, string contents blanked):
 * - Animation specs are built only in ui/motion/: no tween(, spring(, keyframes(, easing literals, Animatable(,
 *   repeat/infinite loops or frame loops anywhere else. The A4 glow drift loop is the one allow-listed exception.
 * - No animateContentSize anywhere.
 * - Every animation call outside ui/motion/ takes its spec or transition from the motion API (no Compose
 *   defaults, which are raw springs).
 * - The Waze panel never animates: nothing animated, layered, faded, offset by a lambda, scaled or shared in the
 *   WazePanel composable, at its call site, or in anything that encloses it.
 */
class MotionRulesTest {

    private val root = File("src/main/java/app/clahome/ui")
    private val sources: Map<String, String> =
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.relativeTo(root).path to stripComments(it.readText()) }
    private val outsideMotion = sources.filterKeys { !it.startsWith("motion/") }

    @Test
    fun theSourcesAreThere() {
        assertTrue(sources.size > 20)
        assertTrue("motion/Motion.kt" in sources && "UiModule.kt" in sources)
    }

    @Test
    fun specsAreBuiltOnlyInTheMotionPackage() {
        val offenders = outsideMotion.flatMap { (file, code) -> rawSpecs(code).filter { it !in ALLOWED[file].orEmpty() }.map { "$file: $it" } }
        assertEquals("Raw animation specs outside ui/motion/ (use LocalMotion.current and the Springs tokens)", emptyList<String>(), offenders)
    }

    @Test
    fun theAllowListIsOnlyTheGlowDrift() {
        assertEquals(mapOf("components/BlobBackground.kt" to setOf("withFrameNanos")), ALLOWED)
        // And the drift loop is still where the allow-list says (stale entries would hide a new loop).
        ALLOWED.forEach { (file, names) -> names.forEach { assertTrue("$file no longer uses $it", it in rawSpecs(sources.getValue(file))) } }
    }

    @Test
    fun noAnimateContentSize() {
        assertEquals(emptyList<String>(), sources.filterValues { "animateContentSize" in it }.keys.toList())
    }

    @Test
    fun animationsTakeTheirSpecsFromTheMotionApi() {
        val offenders = outsideMotion.flatMap { (file, code) -> defaultSpecCalls(code).map { "$file: $it" } }
        assertEquals("Animation calls with Compose's default spec (pass motion.move/fade/colorSpec or a motion transition)", emptyList<String>(), offenders)
    }

    @Test
    fun theWazePanelNeverAnimates() {
        val ui = sources.getValue("UiModule.kt")
        assertEquals(emptyList<String>(), wazeViolations(ui))
        // One call site only, in UiModule.
        val callers = sources.filterValues { Regex("""(?<!fun )\bWazePanel\s*\(""").containsMatchIn(it) }.keys
        assertEquals(setOf("UiModule.kt"), callers)
    }

    // ---- The detectors catch what they should (so a rule can't silently stop working) ----

    @Test
    fun detectorsCatchViolations() {
        assertEquals(listOf("tween("), rawSpecs("val a = animateFloatAsState(1f, tween(200))"))
        assertEquals(listOf("spring("), rawSpecs("x.animateTo(1f, spring(dampingRatio = 0.5f))"))
        assertEquals(listOf("LinearEasing"), rawSpecs("val e = LinearEasing"))
        assertEquals(listOf("EaseInOutCubic"), rawSpecs("val e = EaseInOutCubic"))
        assertEquals(listOf("Animatable("), rawSpecs("val a = remember { Animatable(0f) }"))
        assertEquals(listOf("keyframes"), rawSpecs("keyframes { durationMillis = 300 }"))
        assertEquals(listOf("rememberInfiniteTransition"), rawSpecs("val t = rememberInfiniteTransition()"))
        assertEquals(emptyList<String>(), rawSpecs("val s = motion.move(Springs.Snappy); val a = rememberMotionAnimatable(0f)"))

        assertEquals(1, defaultSpecCalls("val a by animateFloatAsState(if (on) 1f else 0f, label = \"a\")").size)
        assertEquals(0, defaultSpecCalls("val a by animateFloatAsState(if (on) 1f else 0f, motion.fade(), label = \"a\")").size)
        assertEquals(1, defaultSpecCalls("AnimatedVisibility(visible = on) { Text() }").size)
        assertEquals(0, defaultSpecCalls("AnimatedVisibility(visible = on, enter = motion.alertFadeIn(), exit = motion.fadeOut()) { }").size)
        assertEquals(2, defaultSpecCalls("enter = fadeIn() + expandVertically()").size)
        assertEquals(0, defaultSpecCalls("enter = fadeIn(motion.fade(Springs.Smooth))").size)
        assertEquals(1, defaultSpecCalls("scope.launch { a.animateTo(1f) }").size)

        val inAnimatedContent = """
            @Composable fun Root(graph: AppServices) {
                Box(Modifier.fillMaxSize()) {
                    AnimatedContent(page) { WazePanel(graph, onHome = true, night = false) }
                }
            }
            @Composable private fun WazePanel(graph: AppServices, onHome: Boolean, night: Boolean) { Box(Modifier.offset(1.px, 2.px)) }
        """.trimIndent()
        assertTrue(wazeViolations(inAnimatedContent).any { "AnimatedContent" in it })
        val layered = """
            @Composable fun Root(graph: AppServices) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = a.value }) { WazePanel(graph, onHome = true, night = false) }
            }
            @Composable private fun WazePanel(graph: AppServices, onHome: Boolean, night: Boolean) { Box(Modifier.offset(1.px, 2.px)) }
        """.trimIndent()
        assertTrue(wazeViolations(layered).any { "graphicsLayer" in it })
        val fadedInside = """
            @Composable fun Root(graph: AppServices) { Box(Modifier) { WazePanel(graph, onHome = true, night = false) } }
            @Composable private fun WazePanel(graph: AppServices, onHome: Boolean, night: Boolean) {
                val a by animateFloatAsState(1f, motion.fade())
                Box(Modifier.offset { IntOffset(0, 0) }.alpha(a))
            }
        """.trimIndent()
        assertTrue(wazeViolations(fadedInside).size >= 2)
    }

    companion object {
        /** The only raw constructs allowed outside ui/motion/: the A4 glow drift loop (REQUIREMENTS A4; it is not a UI movement). */
        val ALLOWED: Map<String, Set<String>> = mapOf("components/BlobBackground.kt" to setOf("withFrameNanos"))

        private val RAW = listOf(
            """\btween\s*\(""" to "tween(",
            """\bspring\s*\(""" to "spring(",
            """\bkeyframes\b""" to "keyframes",
            """\bkeyframesWithSpline\b""" to "keyframesWithSpline",
            """\bCubicBezierEasing\b""" to "CubicBezierEasing",
            """\bLinearEasing\b""" to "LinearEasing",
            """\bFastOutSlowInEasing\b""" to "FastOutSlowInEasing",
            """\bLinearOutSlowInEasing\b""" to "LinearOutSlowInEasing",
            """\bFastOutLinearInEasing\b""" to "FastOutLinearInEasing",
            """\bAnimatable\s*\(""" to "Animatable(",
            """\brepeatable\s*\(""" to "repeatable(",
            """\binfiniteRepeatable\s*\(""" to "infiniteRepeatable(",
            """\brememberInfiniteTransition\b""" to "rememberInfiniteTransition",
            """\bwithFrameNanos\b""" to "withFrameNanos",
            """\bwithFrameMillis\b""" to "withFrameMillis",
        )

        /** Raw spec constructs in [code], by name (Ease* easings by their own name). */
        fun rawSpecs(code: String): List<String> {
            val found = RAW.filter { (re, _) -> Regex(re).containsMatchIn(code) }.map { it.second }
            val easings = Regex("""\bEase[A-Z]\w*""").findAll(code).map { it.value }.distinct().toList()
            return found + easings
        }

        /** Calls whose spec defaults to Compose's own spring unless one is passed; each must name the motion API. */
        private val NEEDS_SPEC = listOf(
            Regex("""\banimate\w*AsState\s*\("""),
            Regex("""\bAnimatedContent\s*\("""),
            Regex("""\bAnimatedVisibility\s*\("""),
            Regex("""\bCrossfade\s*\("""),
            Regex("""\.animateTo\s*\("""),
            Regex("""\.animate(Float|Dp|Color|Offset|IntOffset|Int|Size|IntSize|Rect|Value)\s*\("""),
            Regex("""(?<![.\w])(fadeIn|fadeOut|scaleIn|scaleOut|slideIn|slideOut|slideInVertically|slideOutVertically|slideInHorizontally|slideOutHorizontally|expandIn|expandVertically|expandHorizontally|shrinkOut|shrinkVertically|shrinkHorizontally)\s*\("""),
        )
        private val MOTION_API = Regex("""\b(motion|LocalMotion|Springs|colorSpec|statusColorSpec)\b""")

        fun defaultSpecCalls(code: String): List<String> = NEEDS_SPEC.flatMap { re ->
            re.findAll(code).mapNotNull { m ->
                val open = m.range.last
                val args = code.substring(open, matching(code, open) + 1)
                if (MOTION_API.containsMatchIn(args)) null else (m.value + args).replace(Regex("""\s+"""), " ").take(120)
            }.toList()
        }

        private val ANIMATED = Regex(
            """\b(graphicsLayer|motionLayer|alpha|animate\w*|Animat\w+|sharedElement|sharedBounds|sharedArtwork|sharedSurface|scale|rotate|pressFeedback|Crossfade|motion\w*)\b|offset\s*\{|\.tap\s*[({]""",
        )

        /** Calls that may enclose the Waze panel: plain layout and providers, nothing that animates. */
        private val SAFE_PARENTS = setOf("Root", "ProvideMotion", "NoOverscrollGlow", "CompositionLocalProvider", "Box")

        /** What animates the Waze panel in [ui] (UiModule.kt's code): in its body, at its call site, or around it. */
        fun wazeViolations(ui: String): List<String> {
            val out = mutableListOf<String>()
            val decl = Regex("""fun WazePanel\s*\(""").find(ui) ?: return listOf("WazePanel not found")
            val bodyStart = ui.indexOf('{', matching(ui, decl.range.last))
            val body = ui.substring(bodyStart, matching(ui, bodyStart) + 1)
            ANIMATED.findAll(body).forEach { out += "WazePanel body: ${it.value}" }

            val call = Regex("""(?<!fun )\bWazePanel\s*\(""").find(ui) ?: return out + "WazePanel call not found"
            val callArgs = ui.substring(call.range.last, matching(ui, call.range.last) + 1)
            ANIMATED.findAll(callArgs).forEach { out += "WazePanel call: ${it.value}" }
            enclosingCalls(ui, call.range.first).forEach { (name, args) ->
                if (name !in SAFE_PARENTS) out += "WazePanel inside $name"
                ANIMATED.findAll(args).forEach { out += "WazePanel inside $name(${it.value})" }
            }
            return out
        }

        /** The calls whose `{ }` (or `( )`) encloses [index], innermost first: name and argument text. */
        private fun enclosingCalls(code: String, index: Int): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            var depth = 0
            var i = index - 1
            while (i >= 0) {
                val c = code[i]
                if (c == '}' || c == ')') depth++
                if (c == '{' || c == '(') {
                    if (depth == 0) {
                        // An unmatched opener: the call it belongs to.
                        var j = i - 1
                        while (j >= 0 && code[j].isWhitespace()) j--
                        var args = ""
                        if (c == '{' && j >= 0 && code[j] == ')') {
                            val open = openerOf(code, j)
                            args = code.substring(open, j + 1)
                            j = open - 1
                        } else if (c == '(') {
                            args = code.substring(i, matching(code, i) + 1)
                        }
                        while (j >= 0 && code[j].isWhitespace()) j--
                        val end = j + 1
                        while (j >= 0 && (code[j].isLetterOrDigit() || code[j] == '_')) j--
                        val name = code.substring(j + 1, end)
                        out += (if (name.isEmpty()) "?" else name) to args
                        // Root's own body is as far out as the panel's parents go.
                        if (name == "Root") break
                    } else {
                        depth--
                    }
                }
                i--
            }
            // The outermost `{` of `fun Root(...) {` names itself "Root" through its parameter list.
            return out.filter { it.first != "?" || it.second.isNotEmpty() }
        }

        /** Index of the bracket closing the one at [open]. */
        private fun matching(code: String, open: Int): Int {
            val o = code[open]
            val c = if (o == '(') ')' else if (o == '{') '}' else ']'
            var depth = 0
            for (k in open until code.length) {
                if (code[k] == o) depth++
                if (code[k] == c) {
                    depth--
                    if (depth == 0) return k
                }
            }
            return code.length - 1
        }

        /** Index of the `(` opening the `)` at [close]. */
        private fun openerOf(code: String, close: Int): Int {
            var depth = 0
            for (k in close downTo 0) {
                if (code[k] == ')') depth++
                if (code[k] == '(') {
                    depth--
                    if (depth == 0) return k
                }
            }
            return 0
        }

        /** Kotlin code without comments and with string contents blanked (string templates kept as code). */
        fun stripComments(src: String): String {
            val out = StringBuilder(src.length)
            var i = 0
            while (i < src.length) {
                when {
                    src.startsWith("//", i) -> i = src.indexOf('\n', i).let { if (it < 0) src.length else it }
                    src.startsWith("/*", i) -> {
                        var depth = 0
                        do {
                            if (src.startsWith("/*", i)) { depth++; i += 2 } else if (src.startsWith("*/", i)) { depth--; i += 2 } else i++
                        } while (depth > 0 && i < src.length)
                    }
                    src.startsWith("\"\"\"", i) -> {
                        val end = src.indexOf("\"\"\"", i + 3).let { if (it < 0) src.length else it + 3 }
                        out.append("\"\"")
                        i = end
                    }
                    src[i] == '"' -> {
                        var k = i + 1
                        while (k < src.length && src[k] != '"' && src[k] != '\n') k += if (src[k] == '\\') 2 else 1
                        out.append("\"\"")
                        i = k + 1
                    }
                    src[i] == '\'' && i + 2 < src.length && (src[i + 2] == '\'' || src[i + 1] == '\\') -> {
                        val end = src.indexOf('\'', i + 2)
                        out.append("' '")
                        i = if (end < 0) src.length else end + 1
                    }
                    else -> {
                        out.append(src[i])
                        i++
                    }
                }
            }
            return out.toString()
        }
    }
}
