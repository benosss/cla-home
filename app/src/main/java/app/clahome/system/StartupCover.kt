package app.clahome.system

import android.os.SystemClock
import android.util.Log
import android.view.Display
import app.clahome.core.AppServices
import app.clahome.core.Clock
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.StartupCoverState
import app.clahome.core.StockEvent
import app.clahome.core.WazeStrategy
import app.clahome.system.waze.Hidden
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the cover reads each tick; built by [CoverProber] on the unit, by hand in the tests. */
internal data class CoverProbe(
    val callActive: Boolean = false,
    val reverseActive: Boolean = false,
    val homeVisible: Boolean = false,
    /** Package of the activity in front, null if it can't be read. */
    val topPackage: String? = null,
    /** Waze is where it belongs ([StartupCover.wazeSettled]). */
    val wazeSettled: Boolean = false,
    val musicPlaying: Boolean = false,
    /** When the stock launcher's media restore (musicType 5) ran since the last wake, null if it hasn't. */
    val restoreAtMs: Long? = null,
    /**
     * The car's last wake signal (the live wake, or our process start after a standby); null while a cover that went up
     * at a cold boot still waits for the stock launcher's own wake, which reopens its screen and media about 9 s later.
     */
    val wakeAtMs: Long? = null,
)

/**
 * The switch-on cover's rules ([StartupCoverState]). Pure; [StartupCoverRunner] drives it from one coroutine.
 *
 * The three steps: **music** is back (playing, or no media restore came within [NO_RESTORE_MS] of the wake, or the
 * restore gave up), **navigation** (Waze in our panel, the only place it can't jump full screen from), **Home** (our
 * HomeActivity in front; while Waze sits in the panel Android may call Waze the focused app, which is fine). Every
 * step is checked again on every tick until ready, because Waze or the restored music app can still jump in front,
 * and a later wake restarts the music wait. Ready = all three, but never before the ignition sweep has played
 * ([MIN_SHOW_MS]), or the cap ([CAP_MS]). The cover goes [StartupCoverState.CUT_MS] after ready, at once on a tap,
 * and at once for a call or reverse (the stock call window and the camera come first) or a standby (the runner).
 */
internal class StartupCover(private val clock: Clock) {
    var state: StartupCoverState? = null
        private set

    /** A wake: the cover goes up, or a cover that is still up stays (the boot's cover, then the car's own wake). */
    fun start(): StartupCoverState {
        state?.let { if (it.readyAtMs == null) return it }
        return StartupCoverState(startedAtMs = clock.nowMs()).also { state = it }
    }

    fun skip() {
        state = null
    }

    fun update(p: CoverProbe): StartupCoverState? {
        val s = state ?: return null
        val now = clock.nowMs()
        if (p.callActive || p.reverseActive) return null.also { state = null }
        val ready = s.readyAtMs
        if (ready != null) return if (now - ready >= StartupCoverState.CUT_MS) null.also { state = null } else s
        val elapsed = now - s.startedAtMs
        val music = if (musicDone(p, now)) s.musicDoneAtMs ?: now else null
        val nav = if (p.wazeSettled) s.navDoneAtMs ?: now else null
        val home = if (homeInFront(p)) s.homeDoneAtMs ?: now else null
        val allDone = music != null && nav != null && home != null
        val next = s.copy(
            musicDoneAtMs = music,
            navDoneAtMs = nav,
            homeDoneAtMs = home,
            readyAtMs = now.takeIf { (allDone && elapsed >= MIN_SHOW_MS) || elapsed >= CAP_MS },
        )
        state = next
        return next
    }

    private fun musicDone(p: CoverProbe, now: Long): Boolean = p.musicPlaying ||
        (p.restoreAtMs != null && now - p.restoreAtMs >= RESTORE_GIVE_UP_MS) ||
        (p.restoreAtMs == null && p.wakeAtMs != null && now - p.wakeAtMs >= NO_RESTORE_MS)

    /** Our Home is what the driver sees: visible, and nothing but us (or Waze, inside our panel) in focus. */
    private fun homeInFront(p: CoverProbe): Boolean = p.homeVisible &&
        (p.topPackage == null || p.topPackage == Packages.SELF || (p.topPackage == Packages.WAZE && p.wazeSettled))

    /** Which steps a state still waits for, for the log. */
    fun waitingFor(s: StartupCoverState): String = listOfNotNull(
        "music".takeIf { s.musicDoneAtMs == null },
        "navigation".takeIf { s.navDoneAtMs == null },
        "home".takeIf { s.homeDoneAtMs == null },
    ).joinToString().ifEmpty { "nothing" }

    companion object {
        /** The ignition sweep (full and back) always plays out. */
        const val MIN_SHOW_MS = 1_150L

        /** The cover never stays longer (Waze's cold start alone is about 13 s on this unit). */
        const val CAP_MS = 20_000L

        /** The stock media restore runs about 1.5 s after the wake; none this long after it means no music was playing. */
        const val NO_RESTORE_MS = 4_500L

        /** After the restore, the background resume ([MediaAppStarter]) gets this long to start the music. */
        const val RESTORE_GIVE_UP_MS = 9_000L

        /**
         * Waze can't jump full screen any more: it is only on our panel's display, or there is nothing to wait for
         * (not installed, no panel display in use, the panel not on screen, or the stacks unreadable and it isn't in
         * front).
         */
        fun wazeSettled(installed: Boolean, strategy: WazeStrategy, page: Page, displays: Set<Int>?, top: String?): Boolean = when {
            !installed -> true
            strategy != WazeStrategy.ACTIVITY_VIEW || page != Page.HOME || displays == null -> top != Packages.WAZE
            else -> displays.isNotEmpty() && Display.DEFAULT_DISPLAY !in displays
        }
    }
}

/** Reads a [CoverProbe] on the unit (binder calls: off the main thread). */
internal interface CoverProber {
    fun read(restoreAtMs: Long?, wakeAtMs: Long?): CoverProbe

    /** The process started with the unit just booted (a cold start at ACC on also restores media and starts Waze). */
    fun freshBoot(): Boolean
}

internal class AndroidCoverProber(private val graph: AppServices) : CoverProber {
    private val wazeInstalled by lazy {
        runCatching { graph.env.context.packageManager.getLaunchIntentForPackage(Packages.WAZE) != null }.getOrDefault(true)
    }

    override fun read(restoreAtMs: Long?, wakeAtMs: Long?): CoverProbe {
        val top = Hidden.focusedTopPackage()
        return CoverProbe(
            callActive = graph.calls.state.value.isActive,
            reverseActive = graph.carData.state.value.reverseActive,
            homeVisible = graph.homeVisible.value,
            topPackage = top,
            wazeSettled = StartupCover.wazeSettled(
                wazeInstalled,
                graph.waze.strategy.value,
                graph.navigator.page.value,
                Hidden.displaysWithPackage(Packages.WAZE),
                top,
            ),
            musicPlaying = graph.media.state.value?.isPlaying == true,
            restoreAtMs = restoreAtMs,
            wakeAtMs = wakeAtMs,
        )
    }

    override fun freshBoot(): Boolean = SystemClock.elapsedRealtime() < FRESH_BOOT_MS

    private companion object {
        const val FRESH_BOOT_MS = 180_000L
    }
}

/**
 * Runs [StartupCover] for the process and publishes [state] for the cover window. The cover goes up at once when our
 * process starts with the unit just booted (car test 2026-11-24: after a long standby the unit cold-boots, and the stock
 * launcher's own wake, which reopens its screen, came 9 s after our start), on the live wake (`StockEvent.Wake`), and
 * at a process start that finds the car awake after a standby this boot (the same rule as [WakeRecoveryRunner], so a
 * crash or a deploy while driving shows nothing). Started once by [CarCoreService]; everything runs on one background
 * thread at a time.
 */
internal class StartupCoverRunner(
    private val graph: AppServices,
    private val prober: CoverProber = AndroidCoverProber(graph),
) {
    private val cover = StartupCover(graph.env.clock)
    private val _state = MutableStateFlow<StartupCoverState?>(null)
    val state: StateFlow<StartupCoverState?> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private var loop: Job? = null
    private var restoreAtMs: Long? = null
    private var wakeAtMs: Long? = null

    fun start(parent: CoroutineScope) {
        val s = CoroutineScope(parent.coroutineContext + graph.env.dispatchers.default.limitedParallelism(1))
        scope = s
        s.launch {
            if (prober.freshBoot()) {
                // The standby state isn't known yet this early in a boot; the stock launcher's wake follows.
                show("boot", wake = false)
                return@launch
            }
            val status = withTimeoutOrNull(WakeRecovery.RESTORE_TIMEOUT_MS) { graph.stockEvents.status.first { it.restored } }
            if (status != null && !status.standby && status.standbyBeforeStart) show("process start after a standby", wake = true)
        }
        s.launch {
            graph.stockEvents.events.collect { event ->
                when (event) {
                    StockEvent.Wake -> show("wake", wake = true)
                    StockEvent.Standby -> hide("standby")
                    is StockEvent.MediaRestore -> if (event.musicType == StockEvent.MediaRestore.THIRD_PARTY_APP) {
                        restoreAtMs = graph.env.clock.nowMs()
                    }
                    is StockEvent.Zlink -> Unit
                }
            }
        }
    }

    /** The owner tapped the cover. */
    fun skip() {
        scope?.launch { hide("tap") }
    }

    /** [wake]: this is the car's wake signal (the music wait counts from it); false for the boot's early cover. */
    private fun show(why: String, wake: Boolean) {
        val now = graph.env.clock.nowMs()
        if (wake) {
            wakeAtMs = now
            restoreAtMs = null
        }
        val before = cover.state
        val s = cover.start()
        if (s === before) {
            Log.i(TAG, "Cover stays ($why, ${now - s.startedAtMs} ms in)")
            return
        }
        if (!wake) {
            wakeAtMs = null
            restoreAtMs = null
        }
        _state.value = s
        Log.i(TAG, "Cover up ($why)")
        loop?.cancel()
        loop = scope?.launch { run(s) }
    }

    private suspend fun run(first: StartupCoverState) {
        var last = first
        while (true) {
            delay(TICK_MS)
            val probe = prober.read(restoreAtMs, wakeAtMs)
            val next = cover.update(probe)
            _state.value = next
            if (next == null) {
                Log.i(TAG, "Cover gone after ${graph.env.clock.nowMs() - first.startedAtMs} ms")
                return
            }
            if (next.readyAtMs != null && last.readyAtMs == null) {
                val waiting = cover.waitingFor(next)
                Log.i(TAG, "Ready after ${next.readyAtMs - first.startedAtMs} ms" +
                    if (waiting == "nothing") "" else " (cap; still waiting for $waiting: $probe)")
            } else if (cover.waitingFor(next) != cover.waitingFor(last)) {
                Log.i(TAG, "Waiting for ${cover.waitingFor(next)} at ${graph.env.clock.nowMs() - first.startedAtMs} ms")
            }
            last = next
        }
    }

    private fun hide(why: String) {
        if (cover.state == null) return
        loop?.cancel()
        cover.skip()
        _state.value = null
        Log.i(TAG, "Cover gone ($why)")
    }

    private companion object {
        const val TAG = "StartupCover"
        const val TICK_MS = 150L
    }
}
