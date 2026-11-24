package app.clahome.system.waze

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.clahome.R
import app.clahome.core.Packages
import app.clahome.core.WazeStrategy
import app.clahome.system.waze.WazeWindowMachine.Action
import app.clahome.system.waze.WazeWindowMachine.Timer

/**
 * The view the UI places in the Home panel. It swaps its content with the strategy:
 * an ActivityView hosting Waze, an empty transparent area over which a freeform Waze window sits, or a tile.
 *
 * The ActivityView survives page changes and Home being hidden (its surface comes and goes with visibility,
 * the virtual display and Waze stay), so switching pages never relaunches Waze.
 *
 * - **Landing check** ([WazeLaunchPolicy]): ActivityView's "started" only means startActivity didn't throw. Android 9
 *   silently drops the launch display when it can't place Waze there, or drops the start altogether (first boot after
 *   an install). Every start is checked against the activity stacks ([Hidden.stacksWithPackage]) and retried with a
 *   growing pause; Waze that keeps opening on the main display, or never appears, fails the strategy (C2 falls back).
 * - **Cover:** an opaque card-coloured view above the ActivityView hides the embedded surface until Waze is seen on
 *   our display, has had time to draw, and the panel has stopped moving; and again while Waze changes size.
 * - **Full screen and back** ([WazeWindowMachine]): every display move is made size-neutral by resizing our virtual
 *   display to the screen first; back in the panel it shrinks in place. No relaunch either way.
 * - While the panel is shown, Waze is brought back if it isn't on our display (its process died, or it was opened
 *   on the main display some other way).
 * - **Stay guard** ([WazeStayGuard]): for 20 s after every start into the panel, and on every task-stack change
 *   Android reports, Waze found on the main display without the owner asking for full screen comes back the
 *   size-neutral way, even while our Home is hidden behind it (a cold start's splash moves it there). After a cold
 *   start it waits until Waze has started up (moving it earlier crashes it); while Waze covers our Home, our Home
 *   comes to the front first (a start into our display is ignored otherwise) and the checks go on, with a growing
 *   pause, until Waze is back.
 */
@SuppressLint("ViewConstructor")
internal class WazePanelView(context: Context, private val host: WazeHostImpl) : FrameLayout(context) {

    private var shown: WazeStrategy? = null
    private var activityView: View? = null
    private var surfaceView: SurfaceView? = null
    private var darkFilter: WazeDarkFilter? = null
    private var cover: View? = null
    private var wazeStarted = false
    private var readyAttempts = 0
    private var lastRelaunchAtMs = 0L
    private var night = false
    private val policy = WazeLaunchPolicy()
    private val machine = WazeWindowMachine(canResize = { activityView?.let(Hidden::virtualDisplay) != null })
    private val stayGuard = WazeStayGuard()

    /** A start was sent and the landing policy hasn't decided yet: the stay guard keeps out of its way. */
    private var verifying = false

    /** Our registration with the activity manager's task-stack events (null: not registered). */
    private var taskEventsHandle: Any? = null

    /** Waze is (going) full screen on the main display: intents must go there, not into the panel. */
    val fullScreen: Boolean get() = shown == WazeStrategy.ACTIVITY_VIEW && machine.fullScreen

    /** Display id of our panel's virtual display, null if it isn't up or can't be read. */
    private fun ourDisplayId(): Int? = activityView?.let(Hidden::virtualDisplay)?.display?.displayId

    private fun landing(): Landing =
        classifyLanding(Hidden.displaysWithPackage(Packages.WAZE), ourDisplayId(), host.homeVisible())

    private val tryStart: Runnable = object : Runnable {
        override fun run() {
            val av = activityView ?: return
            if (!isAttachedToWindow || wazeStarted) return
            if (host.launchIntent() == null) return host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "not installed")
            val before = landing()
            // A Waze task already on the main display (a leftover from our previous process: Android 9 moves the tasks
            // of a removed ActivityView display there) comes back the size-neutral way.
            if (policy.attempts == 0 && Hidden.virtualDisplay(av) != null && before == Landing.MAIN) {
                wazeStarted = true
                policy.onStarted()
                execute(machine.adoptFromMain(showHome = wazeCoversHome(before)))
                return
            }
            val (result, detail) = startEntry(av, cold = WazeStayGuard.isColdStart(before))
            when (result) {
                Hidden.StartResult.STARTED -> {
                    wazeStarted = true
                    policy.onStarted()
                    host.log("Waze start ${policy.attempts} sent to the panel")
                    verifying = true
                    removeCallbacks(verifyLanding)
                    postDelayed(verifyLanding, VERIFY_DELAY_MS)
                }
                // The virtual display appears with the first surface (surfaceCreated also retries at once).
                Hidden.StartResult.NOT_READY -> if (++readyAttempts < MAX_READY_ATTEMPTS) {
                    removeCallbacks(this)
                    postDelayed(this, READY_RETRY_MS)
                } else {
                    host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "never ready ($detail)")
                }
                Hidden.StartResult.FAILED -> host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, detail ?: "start failed")
            }
        }
    }

    /**
     * Re-sends the start after a backoff pause. If Waze is in front over our Home by then, our Home comes first: a start
     * into our display is ignored while Waze's task is the top of the focused stack.
     */
    private val relaunch: Runnable = Runnable {
        if (activityView == null || !isAttachedToWindow || shown != WazeStrategy.ACTIVITY_VIEW) return@Runnable
        if (wazeCoversHome(landing())) {
            host.showOurHome()
            removeCallbacks(relaunchNow)
            postDelayed(relaunchNow, HOME_FIRST_MS)
        } else {
            relaunchNow.run()
        }
    }

    private val relaunchNow: Runnable = Runnable {
        if (activityView == null || !isAttachedToWindow || shown != WazeStrategy.ACTIVITY_VIEW) return@Runnable
        wazeStarted = false
        readyAttempts = 0
        tryStart.run()
    }

    /** Waze in front on the main display with our Home hidden behind it (not behind some other app). */
    private fun wazeCoversHome(where: Landing): Boolean =
        where == Landing.MAIN && !host.homeVisible() && Hidden.focusedTopPackage() == Packages.WAZE

    /** Where Waze landed after a start into the ActivityView; see [WazeLaunchPolicy]. */
    private val verifyLanding: Runnable = object : Runnable {
        override fun run() {
            if (shown != WazeStrategy.ACTIVITY_VIEW || activityView == null || !isAttachedToWindow) return
            if (machine.busy) {
                verifying = false // a return into the panel runs its own checks
                return
            }
            val where = landing()
            when (val d = policy.onLanding(where)) {
                WazeLaunchPolicy.Decision.Working -> {
                    verifying = false
                    host.onStrategyWorked(WazeStrategy.ACTIVITY_VIEW)
                    liftCover(DRAW_SETTLE_MS)
                    if (isShown) {
                        removeCallbacks(keepEmbedded)
                        postDelayed(keepEmbedded, KEEP_EMBEDDED_MS)
                    }
                }
                is WazeLaunchPolicy.Decision.CheckAgain -> postDelayed(this, d.delayMs)
                is WazeLaunchPolicy.Decision.Relaunch -> {
                    val onMain = where == Landing.MAIN || where == Landing.UNKNOWN_HOME_COVERED
                    // A cold start's MainActivity moved before it has a window crashes Waze: wait out the hold.
                    val delay = if (onMain) maxOf(d.delayMs, stayGuard.holdRemainingMs(SystemClock.elapsedRealtime())) else d.delayMs
                    host.warn("Waze not in the panel (${d.why}); start ${d.attempt} in ${(delay + 999) / 1000} s")
                    if (onMain) host.showOurHome()
                    removeCallbacks(relaunch)
                    removeCallbacks(relaunchNow)
                    postDelayed(relaunch, delay)
                }
                is WazeLaunchPolicy.Decision.GiveUp -> {
                    verifying = false
                    if (where == Landing.MAIN || where == Landing.UNKNOWN_HOME_COVERED) host.showOurHome()
                    host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, d.why)
                }
            }
        }
    }

    /** While shown: Waze back in the panel if it left it (opened elsewhere, or its process died). */
    private val keepEmbedded: Runnable = object : Runnable {
        override fun run() {
            if (!isShown || shown != WazeStrategy.ACTIVITY_VIEW) return
            reembedIfAway(minIntervalMs = REEMBED_MIN_INTERVAL_MS)
            postDelayed(this, KEEP_EMBEDDED_MS)
        }
    }

    /** Brings Waze back into the panel when it isn't on our display; true if it did something. */
    private fun reembedIfAway(minIntervalMs: Long): Boolean {
        val av = activityView ?: return false
        if (!wazeStarted || machine.state != WazeWindowMachine.State.PANEL) return false
        val displays = Hidden.displaysWithPackage(Packages.WAZE)
        val where = classifyLanding(displays, ourDisplayId(), host.homeVisible())
        // Without the stack list we can't tell: then only the old, slow re-send (at most every 30 s).
        val interval = if (displays == null) RELAUNCH_MIN_INTERVAL_MS else minIntervalMs
        val away = displays == null || where == Landing.MAIN || where == Landing.NOWHERE
        if (!away || SystemClock.elapsedRealtime() - lastRelaunchAtMs < interval) return false
        // Waze still in its cold start: moving it now could crash it; the stay guard brings it back after the hold.
        if (where == Landing.MAIN && stayGuard.holdRemainingMs(SystemClock.elapsedRealtime()) > 0) return false
        lastRelaunchAtMs = SystemClock.elapsedRealtime()
        if (where == Landing.MAIN) {
            execute(machine.adoptFromMain(showHome = wazeCoversHome(where)))
            return true
        }
        if (host.launchIntent() == null) return false
        if (displays != null) host.warn("Waze was gone; relaunching it in the panel")
        val (result, _) = startEntry(av, cold = where == Landing.NOWHERE)
        if (result == Hidden.StartResult.STARTED) {
            policy.reset()
            policy.onStarted()
            verifying = true
            removeCallbacks(verifyLanding)
            postDelayed(verifyLanding, VERIFY_DELAY_MS)
        }
        return true
    }

    /** Our panel's surface: (re)created → start if not started yet; sized → the machine may bring Waze back. */
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (!wazeStarted && activityView != null) {
                removeCallbacks(tryStart)
                post(tryStart)
            }
        }

        // Runs after ActivityView's own callback (registered first), which has just sized its display to the panel.
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (isShown) execute(machine.surfaceReady())
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
    }

    /** Without access to the SurfaceView: the panel shown again stands in for "surface ready". */
    private val surfaceReadyFallback = Runnable { if (isShown) execute(machine.surfaceReady()) }

    private val timers: Map<Timer, Runnable> = Timer.entries.associateWith { t -> Runnable { execute(machine.timer(t)) } }

    private fun execute(actions: List<Action>) {
        for (a in actions) {
            when (a) {
                Action.CoverOn -> coverOn()
                Action.CoverOff -> liftCover(0L)
                Action.ResizeToScreen -> resizeDisplay(toScreen = true)
                Action.ResizeToPanel -> resizeDisplay(toScreen = false)
                Action.MoveToMain -> host.moveToMain()
                Action.StartInPanel -> startInPanel()
                Action.ShowHome -> host.showOurHome()
                Action.CheckLanding -> {
                    val where = landing()
                    if (where == Landing.OURS || where == Landing.UNKNOWN_HOME_VISIBLE) {
                        host.onStrategyWorked(WazeStrategy.ACTIVITY_VIEW)
                        policy.reset()
                    }
                    execute(machine.landing(where))
                    // Back in the panel, or given up: the periodic check takes over either way.
                    if (isShown && machine.state == WazeWindowMachine.State.PANEL) {
                        removeCallbacks(keepEmbedded)
                        postDelayed(keepEmbedded, KEEP_EMBEDDED_MS)
                    }
                }
                Action.CheckFullScreen -> {
                    val stacks = Hidden.stacksWithPackage(Packages.WAZE)
                    val onMain = fullScreenLanded(stacks?.map { it.displayId }?.toSet(), ourDisplayId(), host.homeVisible())
                    execute(machine.fullScreenChecked(onMain, describeMain(stacks)))
                }
                is Action.Schedule -> {
                    val r = timers.getValue(a.timer)
                    removeCallbacks(r)
                    postDelayed(r, a.delayMs)
                }
                Action.CancelTimers -> timers.values.forEach(::removeCallbacks)
                is Action.Log -> if (a.warn) host.warn(a.message) else host.log(a.message)
            }
        }
    }

    /** "stack 1920x720, screen 1920x720": what the full-screen check saw (sizes only). */
    private fun describeMain(stacks: List<Hidden.StackSnapshot>?): String {
        val screen = host.screenSize()
        val main = stacks?.firstOrNull { it.displayId == MAIN_DISPLAY }?.bounds
        val stack = when {
            stacks == null -> "stacks unreadable"
            main == null -> "no stack on the main display"
            else -> "stack ${main.width()}x${main.height()}"
        }
        return "$stack, screen ${screen.first}x${screen.second}"
    }

    private fun startInPanel() {
        val av = activityView ?: return
        val (result, detail) = startEntry(av)
        if (result != Hidden.StartResult.STARTED) host.warn("Start into the panel failed: ${detail ?: result.name}")
    }

    /**
     * Starts Waze into our display with the host's entry intent ([WazeEntry]: MainActivity without the splash when
     * allowed). A refused direct start falls back to the launcher activity at once, for good. Arms the stay guard;
     * [cold]: Waze had no task before this start, so the guard holds off moving it while it starts up.
     */
    private fun startEntry(av: View, cold: Boolean = false): Pair<Hidden.StartResult, String?> {
        val intent = host.launchIntent() ?: return Hidden.StartResult.FAILED to "not installed"
        host.noteEntry()
        var result = Hidden.startInActivityView(av, intent)
        if (result.first == Hidden.StartResult.FAILED && host.isDirectEntry(intent)) {
            host.directEntryRefused(result.second)
            val launcher = host.launchIntent() ?: return result
            result = Hidden.startInActivityView(av, launcher)
        }
        if (result.first == Hidden.StartResult.STARTED) armStayGuard(cold)
        return result
    }

    private fun armStayGuard(cold: Boolean = false) {
        stayGuard.onStartedInPanel(SystemClock.elapsedRealtime(), cold)
        removeCallbacks(stayCheck)
        postDelayed(stayCheck, stayGuard.checkEveryMs)
    }

    /**
     * Every second while the guard is armed (after a start, during a cold-start hold, and while Waze covers our Home):
     * Waze still on our display? Runs while our Home is hidden too, unlike [keepEmbedded].
     */
    private val stayCheck = Runnable { checkStay() }

    private val taskEventCheck = Runnable { checkStay() }

    /** Android's task-stack events (binder thread): one check on the main thread after each burst. */
    private val taskEvents = Hidden.TaskStackEvents {
        post {
            removeCallbacks(taskEventCheck)
            postDelayed(taskEventCheck, WazeStayGuard.EVENT_DEBOUNCE_MS)
        }
    }

    /** Waze left our display for the main one without the owner asking: back, size-neutral ([WazeStayGuard]). */
    private fun checkStay() {
        if (shown != WazeStrategy.ACTIVITY_VIEW || activityView == null || !wazeStarted) return
        var where = landing()
        // Without the stacks: Waze focused while our Home is covered means it is in front on the main display.
        if (where == Landing.UNKNOWN_HOME_COVERED && Hidden.focusedTopPackage() == Packages.WAZE) where = Landing.MAIN
        val now = SystemClock.elapsedRealtime()
        val covers = wazeCoversHome(where)
        when (val d = stayGuard.check(now, where, machine.fullScreen, machine.busy, verifying, coversHome = covers)) {
            WazeStayGuard.Decision.Stay -> Unit
            is WazeStayGuard.Decision.PullBack -> execute(machine.adoptFromMain(d.why, showHome = d.showHome))
            is WazeStayGuard.Decision.Wait -> {
                host.log(d.why)
                // Our Home in front meanwhile, not Waze drawn at the panel's scale over it; Waze itself stays put.
                if (d.showHome) host.showOurHome()
            }
            is WazeStayGuard.Decision.Leave -> host.warn(d.why)
        }
        // One loop, whether this check came from the timer or a task-stack event.
        removeCallbacks(stayCheck)
        if (stayGuard.armed(now)) postDelayed(stayCheck, stayGuard.checkEveryMs)
    }

    /** Resizes our virtual display to the screen (size and density) or back to the panel. */
    private fun resizeDisplay(toScreen: Boolean) {
        val av = activityView ?: return
        val vd = Hidden.virtualDisplay(av) ?: return
        val (sw, sh) = host.screenSize()
        val w = if (toScreen) sw else av.width
        val h = if (toScreen) sh else av.height
        if (w <= 0 || h <= 0) return
        try {
            vd.resize(w, h, host.densityDpi())
        } catch (e: RuntimeException) {
            host.warn("Panel display resize failed: ${e.javaClass.simpleName}")
        }
    }

    /** Rounded like every other card (DESIGN radius 28); the UI masks the ActivityView's corners above it. */
    private val cardBackground = GradientDrawable().apply {
        setColor(CARD_COLOR)
        cornerRadius = CORNER_RADIUS_PX
    }

    private fun coverOn() {
        removeCallbacks(liftCoverCheck)
        cover?.visibility = View.VISIBLE
    }

    private var coverSample: List<Int>? = null
    private var coverChecks = 0

    /** Lifts the cover after [afterMs], once the panel sits still at its final rect (two equal samples). */
    private fun liftCover(afterMs: Long) {
        removeCallbacks(liftCoverCheck)
        coverSample = null
        coverChecks = 0
        postDelayed(liftCoverCheck, afterMs)
    }

    private val liftCoverCheck: Runnable = object : Runnable {
        override fun run() {
            val c = cover ?: return
            if (c.visibility != View.VISIBLE) return
            // Not on screen: nothing to hide, and Waze is already at the panel size when it comes back.
            if (!isShown) {
                c.visibility = View.GONE
                return
            }
            val loc = IntArray(2).also(::getLocationOnScreen)
            val sample = listOf(loc[0], loc[1], width, height)
            val still = width > 0 && height > 0 && sample == coverSample && host.homeVisible()
            if (still || ++coverChecks > MAX_COVER_CHECKS) {
                c.visibility = View.GONE
            } else {
                coverSample = sample
                postDelayed(this, COVER_SAMPLE_MS)
            }
        }
    }

    /** Night (low beam): the tile's whites drop to #E0E0E0 like the rest of the UI (A11). */
    fun setNight(night: Boolean) {
        if (night == this.night) return
        this.night = night
        if (shown == WazeStrategy.TILE) {
            removeAllViews()
            addView(tile(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    init {
        background = cardBackground
    }

    fun show(strategy: WazeStrategy) {
        if (strategy == shown) return
        releaseEmbedded()
        removeAllViews()
        shown = strategy
        background = if (strategy == WazeStrategy.FREEFORM) null else cardBackground
        when (strategy) {
            // Built on the next main-loop turn so it never delays Home's first frame.
            WazeStrategy.ACTIVITY_VIEW -> post(embedRunnable)
            // Normally covered by the Waze window. Visible only if our Home got in front of it: tap to bring it back.
            WazeStrategy.FREEFORM -> addView(freeformHint(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            WazeStrategy.TILE -> addView(tile(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    /**
     * Full screen (B11) for the embedded strategy, size-neutral ([WazeWindowMachine]). False if there is no embedded
     * Waze to expand; the host then launches it on the main display directly.
     */
    fun expand(): Boolean {
        if (shown != WazeStrategy.ACTIVITY_VIEW || activityView == null || !wazeStarted) return false
        execute(machine.expand())
        return true
    }

    /**
     * Starts [intent] inside the embedded display (Send-to-CLA navigation). False if the ActivityView isn't
     * running Waze yet; the caller then launches it normally.
     */
    fun startInEmbedded(intent: Intent): Boolean {
        val av = activityView ?: return false
        if (!wazeStarted) return false
        val (result, _) = Hidden.startInActivityView(av, intent)
        if (result == Hidden.StartResult.STARTED) armStayGuard()
        return result == Hidden.StartResult.STARTED
    }

    private val embedRunnable = Runnable { embed() }

    private fun embed() {
        if (shown != WazeStrategy.ACTIVITY_VIEW || activityView != null) return
        val av = Hidden.newActivityView(context)
        if (av == null) {
            host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "constructor failed")
            return
        }
        activityView = av
        addView(av, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Above the surface until Waze is in and drawn (the window draws over a SurfaceView's hole).
        cover = View(context).apply { setBackgroundColor(CARD_COLOR) }
        addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        surfaceView = Hidden.surfaceView(av)?.also { it.holder.addCallback(surfaceCallback) }
        if (surfaceView == null) host.warn("Panel surface not accessible; using the visibility fallback")
        // Added after ActivityView's callback and ours, so it takes the display over last.
        darkFilter = surfaceView?.let { sv ->
            WazeDarkFilter(
                av, sv,
                level = { WazeDarkMath.Level.parse(Hidden.systemProperty(DARK_PROP)) },
                log = host::log, warn = host::warn,
            ).also { it.attach() }
        }
        readyAttempts = 0
        wazeStarted = false
        verifying = false
        policy.reset()
        stayGuard.reset()
        execute(machine.reset())
        if (taskEventsHandle == null) {
            taskEventsHandle = Hidden.registerTaskStackListener(taskEvents)
            if (taskEventsHandle == null) host.warn("Task-stack events unavailable; Waze is checked on a timer only")
        }
        if (isAttachedToWindow) post(tryStart)
    }

    /**
     * Home shown again: the machine brings Waze back from full screen (on the surface callback); otherwise Waze goes
     * back into the panel at once if it isn't there, and the periodic check starts.
     */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeCallbacks(keepEmbedded)
        removeCallbacks(surfaceReadyFallback)
        if (!isVisible) {
            execute(machine.panelHidden())
            return
        }
        when (shown) {
            WazeStrategy.ACTIVITY_VIEW -> {
                if (activityView == null) {
                    shown = null
                    show(WazeStrategy.ACTIVITY_VIEW)
                } else {
                    if (surfaceView == null) postDelayed(surfaceReadyFallback, SURFACE_FALLBACK_MS)
                    reembedIfAway(minIntervalMs = 0L)
                    postDelayed(keepEmbedded, KEEP_EMBEDDED_MS)
                }
            }
            else -> Unit
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (activityView != null && !wazeStarted) post(tryStart)
    }

    override fun onDetachedFromWindow() {
        // The activity is going away: free the virtual display (Waze keeps navigating in its own process).
        releaseEmbedded()
        super.onDetachedFromWindow()
    }

    fun releaseEmbedded() {
        removeCallbacks(tryStart)
        removeCallbacks(relaunch)
        removeCallbacks(relaunchNow)
        removeCallbacks(embedRunnable)
        removeCallbacks(verifyLanding)
        removeCallbacks(keepEmbedded)
        removeCallbacks(surfaceReadyFallback)
        removeCallbacks(liftCoverCheck)
        removeCallbacks(stayCheck)
        removeCallbacks(taskEventCheck)
        taskEventsHandle?.let(Hidden::unregisterTaskStackListener)
        taskEventsHandle = null
        verifying = false
        timers.values.forEach(::removeCallbacks)
        machine.reset()
        darkFilter?.detach()
        darkFilter = null
        activityView?.let { av ->
            surfaceView?.holder?.removeCallback(surfaceCallback)
            // Android 9 moves the tasks of a removed ActivityView display to the main display, full screen. Resize
            // to the screen first so Waze isn't drawn at the panel's scale there.
            val ours = ourDisplayId()
            if (ours != null && Hidden.displaysWithPackage(Packages.WAZE)?.contains(ours) == true) resizeDisplay(toScreen = true)
            Hidden.releaseActivityView(av)
            removeView(av)
        }
        cover?.let(::removeView)
        cover = null
        surfaceView = null
        activityView = null
        wazeStarted = false
    }

    private fun freeformHint(): View = TextView(context).apply {
        setText(R.string.system_waze_freeform_hint)
        setTextColor(Color.rgb(161, 161, 166))
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
        gravity = Gravity.CENTER
        isClickable = true
        setOnClickListener { host.reassertFreeform() }
    }

    private fun tile(): View {
        val px = { n: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_PX, n.toFloat(), resources.displayMetrics) }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { host.openFullScreen() }
            addView(TextView(context).apply {
                setText(if (host.wazeInstalled) R.string.system_waze_tile_title else R.string.system_waze_not_installed)
                setTextColor(if (night) Color.rgb(0xE0, 0xE0, 0xE0) else Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(40))
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
            })
            if (host.wazeInstalled) {
                addView(TextView(context).apply {
                    setText(R.string.system_waze_tile_hint)
                    setTextColor(Color.rgb(161, 161, 166))
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(24))
                    gravity = Gravity.CENTER
                })
            }
        }
    }

    private companion object {
        val CARD_COLOR = Color.rgb(17, 17, 21)

        /** Dark-map strength, read each time the panel's surface appears: off | medium (default) | strong. */
        const val DARK_PROP = "debug.clahome.wazedark"
        const val READY_RETRY_MS = 150L
        const val MAX_READY_ATTEMPTS = 40 // ~6 s
        const val RELAUNCH_MIN_INTERVAL_MS = 30_000L
        const val VERIFY_DELAY_MS = 1_500L
        const val KEEP_EMBEDDED_MS = 5_000L
        const val REEMBED_MIN_INTERVAL_MS = 10_000L
        const val SURFACE_FALLBACK_MS = 300L

        /** Our Home brought to the front before a re-start: the activity manager has it on top well within this. */
        const val HOME_FIRST_MS = 400L

        /** After Waze is seen on our display: time for its first frames (about 19 at 47 Hz). */
        const val DRAW_SETTLE_MS = 400L
        const val COVER_SAMPLE_MS = 100L

        /** Never covered for more than ~2 s waiting for the rect to settle. */
        const val MAX_COVER_CHECKS = 20
        const val CORNER_RADIUS_PX = 28f
    }
}
