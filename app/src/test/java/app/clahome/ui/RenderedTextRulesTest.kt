package app.clahome.ui

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import app.clahome.core.CallState
import app.clahome.core.Climate
import app.clahome.core.Doors
import app.clahome.core.DrivingState
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.RepeatMode
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.SharedRoute
import app.clahome.core.WarningKind
import app.clahome.ui.theme.Fonts
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import app.clahome.ui.theme.TypeScale
import app.clahome.ui.theme.clockStyle
import app.clahome.ui.theme.railClockStyle
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.tabularFigures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The type rules on what is really drawn (DESIGN-v3, REQUIREMENTS A8): every text on every page and overlay, by day
 * and by night, moving and parked, is D-DIN, at least 22 px, Regular or Bold (never below 400), and no visible string
 * contains a middle dot. Read from each text's own layout, so a style built any other way is caught too.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderedTextRulesTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        fake = FakeServices(app)
        fake.mediaState.value = Samples.media.copy(
            shuffle = true,
            repeat = RepeatMode.ALL,
            liked = false,
            queue = listOf(QueueItem("Harbour Lights", "Tidewater"), QueueItem("Northbound", "Tidewater")),
        )
        fake.turn.value = NextTurn(Maneuver.RIGHT, "300 m", "Queen Victoria Street", 0)
    }

    private class Seen(val state: String, val text: String, val px: Float, val weight: FontWeight, val din: Boolean)

    private val seen = mutableListOf<Seen>()

    private fun inspect(state: String) {
        compose.waitForIdle()
        val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
        nodes.forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            val layout = layouts.firstOrNull() ?: return@forEach
            val input = layout.layoutInput
            val px = with(input.density) { input.style.fontSize.toPx() }
            val weight = input.style.fontWeight ?: FontWeight.Normal
            val family = input.style.fontFamily
            seen += Seen(state, input.text.text, px, weight, family == Fonts.Din || family == Fonts.DinCondensed)
            // A span may not override the size, weight or family either.
            input.text.spanStyles.forEach { span ->
                val s = span.item
                if (s.fontSize.isSpecified() || s.fontWeight != null || s.fontFamily != null) {
                    seen += Seen(state, "span in \"${input.text.text}\"", 0f, FontWeight.Thin, false)
                }
            }
        }
    }

    private fun androidx.compose.ui.unit.TextUnit.isSpecified() = this != androidx.compose.ui.unit.TextUnit.Unspecified

    private fun show(page: Page, state: String) {
        compose.runOnIdle { fake.navigator.navigate(page) }
        inspect("$state $page")
    }

    private fun overlay(event: OverlayEvent, state: String) {
        compose.runOnIdle { fake.overlays.post(event) }
        inspect(state)
        compose.runOnIdle { fake.overlays.resolve(event.key) }
        compose.waitForIdle()
    }

    @Test
    fun everyTextIsDinAtLeast22PxRegularOrBoldAndHasNoMiddleDot() {
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        val pages = listOf(Page.HOME, Page.MEDIA, Page.PHONE, Page.CAR, Page.APPS, Page.SETTINGS, Page.SPOTIFY_SIGN_IN)
        pages.forEach { show(it, "parked") }

        compose.runOnIdle { fake.drivingState.value = DrivingState(speedKmh = 48, moving = true) }
        pages.forEach { show(it, "moving") }
        compose.runOnIdle { fake.drivingState.value = DrivingState(night = true) }
        pages.forEach { show(it, "night") }
        compose.runOnIdle { fake.drivingState.value = DrivingState() }

        // Variants with different strings: nothing playing, stale data, doors open, a call in progress.
        compose.runOnIdle { fake.mediaState.value = null }
        listOf(Page.HOME, Page.MEDIA).forEach { show(it, "empty") }
        compose.runOnIdle { fake.mediaState.value = Samples.media }
        compose.runOnIdle { fake.withCar(Samples.carParked.copy(stale = true)) }
        listOf(Page.HOME, Page.CAR).forEach { show(it, "stale") }
        compose.runOnIdle { fake.withCar(Samples.carParked.copy(doors = Doors(frontRight = true, boot = true))) }
        listOf(Page.HOME, Page.CAR).forEach { show(it, "doors") }
        compose.runOnIdle { fake.call.value = CallState.Active("Alex Morgan", "+44 7700 900123", sinceMs = fake.now - 95_000) }
        show(Page.PHONE, "on a call")
        compose.runOnIdle { fake.call.value = CallState.Idle }

        // Every overlay, on Home and on another page.
        listOf(Page.HOME, Page.MEDIA).forEach { page ->
            compose.runOnIdle { fake.navigator.navigate(page) }
            overlay(OverlayEvent.Call(Samples.incomingCall), "incoming call on $page")
            overlay(OverlayEvent.Call(CallState.Dialing("Alex Morgan", "+44 7700 900123")), "dialing on $page")
            overlay(OverlayEvent.Call(CallState.Active("Alex Morgan", null, sinceMs = fake.now - 95_000)), "active call on $page")
            overlay(OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT, SafetyIssue.BOOT), 32), "safety on $page")
            overlay(OverlayEvent.Warning("tyre", WarningKind.LOW_TYRE, "Low tyre pressure", "Front right 1.8 bar"), "warning on $page")
            overlay(OverlayEvent.ClimateFeedback(Climate(21.5f, 22f, fan = 4, auto = true, ac = true, recirc = false, defrost = false)), "climate on $page")
            overlay(OverlayEvent.VolumeFeedback(level = 18, max = 30, muted = false), "volume on $page")
        }
        compose.runOnIdle { fake.navigator.navigate(Page.HOME) }
        compose.runOnIdle { fake.lastRoute.value = SharedRoute("Borough Market, London", fake.now - 500) }
        inspect("route banner")

        assertTrue("too few texts inspected: ${seen.size}", seen.size > 400)
        val small = seen.filter { it.px < TypeScale.MIN_PX - 0.01f }.map { "${it.state}: \"${it.text}\" ${it.px} px" }.distinct()
        assertEquals("Text below ${TypeScale.MIN_PX} px", emptyList<String>(), small)
        val weights = seen.filter { it.weight != FontWeight.Normal && it.weight != FontWeight.Bold }.map { "${it.state}: \"${it.text}\" ${it.weight}" }.distinct()
        assertEquals("Weights other than Regular (400) and Bold (700)", emptyList<String>(), weights)
        val thin = seen.filter { it.weight.weight < 400 }.map { "${it.state}: \"${it.text}\"" }.distinct()
        assertEquals("Weight below 400", emptyList<String>(), thin)
        val notDin = seen.filter { !it.din }.map { "${it.state}: \"${it.text}\"" }.distinct()
        assertEquals("Text not in D-DIN", emptyList<String>(), notDin)
        val dots = seen.filter { '·' in it.text }.map { "${it.state}: \"${it.text}\"" }.distinct()
        assertEquals("Visible strings with a middle dot", emptyList<String>(), dots)
        // Every size drawn is on the five-step scale.
        val offScale = seen.map { Math.round(it.px) }.filter { it !in TypeScale.SIZES }.distinct()
        assertEquals("Sizes off the scale", emptyList<Int>(), offScale)
    }

    @Test
    fun fixedWidthFiguresKeepTheClockAndTimersStill() {
        val clockTimes = listOf("11:11", "00:00", "15:42", "20:08", "19:59", "07:47")
        var tabular = emptyMap<String, Int>()
        var hours = emptyMap<String, Int>()
        var plain = emptyMap<String, Int>()
        var railTimes = emptyMap<String, Int>()
        var timers = emptyMap<String, Int>()
        compose.setContent {
            val measurer = rememberTextMeasurer()
            val clock = clockStyle()
            tabular = clockTimes.associateWith { measurer.measure(tabularFigures(it, clock), clock).size.width }
            // Where the colon sits: the width of the hours alone.
            hours = listOf("11", "00", "20", "07").associateWith { measurer.measure(tabularFigures(it, clock), clock).size.width }
            plain = clockTimes.associateWith { measurer.measure(AnnotatedString(it), clock).size.width }
            val rail = railClockStyle()
            railTimes = clockTimes.associateWith { measurer.measure(tabularFigures(it, rail), rail).size.width }
            val sub = secondaryStyle()
            timers = listOf("1:11", "0:00", "8:48", "4:03").associateWith { measurer.measure(tabularFigures(it, sub), sub).size.width }
        }
        compose.waitForIdle()
        fun spread(m: Map<String, Int>) = m.values.max() - m.values.min()
        // D-DIN's own figures are proportional: "15:42" is about 32 px wider than "11:11" at 90 px. This proves the
        // bundled font is the one measured (Roboto, the fallback, has tabular figures and would show ~0).
        assertTrue("plain widths $plain", abs((plain.getValue("15:42") - plain.getValue("11:11")) - 32) <= 4)
        // With fixed-width figures nothing moves (1 px of rounding per digit at most).
        assertTrue("clock widths $tabular", spread(tabular) <= 2)
        assertTrue("hours widths $hours", spread(hours) <= 1)
        assertTrue("rail clock widths $railTimes", spread(railTimes) <= 2)
        assertTrue("timer widths $timers", spread(timers) <= 2)
    }

    private companion object {
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time
    }
}
