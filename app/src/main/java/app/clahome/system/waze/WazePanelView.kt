package app.clahome.system.waze

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.clahome.R
import app.clahome.core.Packages
import app.clahome.core.WazeStrategy

/**
 * The view the UI places in the Home panel. It swaps its content with the strategy:
 * an ActivityView hosting Waze, an empty transparent area over which a freeform Waze window sits, or a tile.
 *
 * The ActivityView survives page changes and Home being hidden (its surface comes and goes with visibility,
 * the virtual display and Waze stay), so switching pages never relaunches Waze.
 *
 * ActivityView's "started" only means startActivity didn't throw: Android 9 silently drops the launch display when
 * it can't place Waze there, and Waze then opens full screen over Home. So every start is verified against the
 * activity stacks ([Hidden.displaysWithPackage]); Waze on the main display fails the strategy (C2 falls back), and
 * while the panel is shown Waze is re-sent to the panel whenever it isn't on our display (back from full screen,
 * or its process died).
 */
@SuppressLint("ViewConstructor")
internal class WazePanelView(context: Context, private val host: WazeHostImpl) : FrameLayout(context) {

    private var shown: WazeStrategy? = null
    private var activityView: View? = null
    private var wazeStarted = false
    private var startAttempts = 0
    private var lastRelaunchAtMs = 0L
    private var verifyAttempts = 0
    private var night = false

    private val tryStart = object : Runnable {
        override fun run() {
            val av = activityView ?: return
            if (!isAttachedToWindow || wazeStarted) return
            val intent = host.launchIntent() ?: return host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "not installed")
            val (result, detail) = Hidden.startInActivityView(av, intent)
            when (result) {
                Hidden.StartResult.STARTED -> {
                    wazeStarted = true
                    verifyAttempts = 0
                    removeCallbacks(verifyLanding)
                    postDelayed(verifyLanding, VERIFY_DELAY_MS)
                }
                // The virtual display appears once the surface exists; there is no public ready callback.
                Hidden.StartResult.NOT_READY -> if (++startAttempts < MAX_START_ATTEMPTS) {
                    postDelayed(this, START_RETRY_MS)
                } else {
                    host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "never ready ($detail)")
                }
                Hidden.StartResult.FAILED -> host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, detail ?: "start failed")
            }
        }
    }

    /** Where Waze landed after a start into the ActivityView; only a secondary display (ours) counts as working. */
    private val verifyLanding = object : Runnable {
        override fun run() {
            if (shown != WazeStrategy.ACTIVITY_VIEW || activityView == null || !isAttachedToWindow) return
            val displays = Hidden.displaysWithPackage(Packages.WAZE)
            when {
                displays == null -> {
                    // Can't read the stacks: Waze covering our Home right after the start is the tell.
                    if (!host.homeVisible()) landedOnMainDisplay() else host.onStrategyWorked(WazeStrategy.ACTIVITY_VIEW)
                }
                displays.any { it != Display.DEFAULT_DISPLAY } -> host.onStrategyWorked(WazeStrategy.ACTIVITY_VIEW)
                displays.isNotEmpty() -> landedOnMainDisplay()
                // No Waze task yet (cold start): look again shortly.
                ++verifyAttempts < MAX_VERIFY_ATTEMPTS -> postDelayed(this, VERIFY_DELAY_MS)
                else -> host.log("Waze task not found after the embedded start")
            }
        }
    }

    private fun landedOnMainDisplay() {
        host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "Waze opened on the main display, not in the panel")
        host.showOurHome()
    }

    /** While shown: Waze back in the panel if it left it (full screen and back, or its process died). */
    private val keepEmbedded = object : Runnable {
        override fun run() {
            if (!isShown || shown != WazeStrategy.ACTIVITY_VIEW) return
            reembedIfAway(minIntervalMs = REEMBED_MIN_INTERVAL_MS)
            postDelayed(this, KEEP_EMBEDDED_MS)
        }
    }

    /** Re-sends the launch intent into the ActivityView when Waze isn't on our display; true if it did. */
    private fun reembedIfAway(minIntervalMs: Long): Boolean {
        val av = activityView ?: return false
        if (!wazeStarted) return false
        val displays = Hidden.displaysWithPackage(Packages.WAZE)
        val away = displays == null || displays.none { it != Display.DEFAULT_DISPLAY }
        // Without the stack list we can't tell: then only the old, slow re-send (at most every 30 s).
        val interval = if (displays == null) RELAUNCH_MIN_INTERVAL_MS else minIntervalMs
        if (!away || SystemClock.elapsedRealtime() - lastRelaunchAtMs < interval) return false
        lastRelaunchAtMs = SystemClock.elapsedRealtime()
        val intent = host.launchIntent() ?: return false
        if (displays != null) host.log(if (displays.isEmpty()) "Waze was gone; relaunching it in the panel" else "Bringing Waze back into the panel")
        val (result, _) = Hidden.startInActivityView(av, intent)
        if (result == Hidden.StartResult.STARTED) {
            verifyAttempts = 0
            removeCallbacks(verifyLanding)
            postDelayed(verifyLanding, VERIFY_DELAY_MS)
        }
        return true
    }

    /** Rounded like every other card (DESIGN radius 28); the UI masks the ActivityView's corners above it. */
    private val cardBackground = GradientDrawable().apply {
        setColor(Color.rgb(17, 17, 21))
        cornerRadius = CORNER_RADIUS_PX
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
     * Starts [intent] inside the embedded display (Send-to-CLA navigation). False if the ActivityView isn't
     * running Waze yet; the caller then launches it normally.
     */
    fun startInEmbedded(intent: Intent): Boolean {
        val av = activityView ?: return false
        if (!wazeStarted) return false
        val (result, _) = Hidden.startInActivityView(av, intent)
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
        startAttempts = 0
        wazeStarted = false
        if (isAttachedToWindow) post(tryStart)
    }

    /**
     * Re-embeds Waze when Home comes back after a full-screen session (the task left our display). When the
     * panel is shown again with Waze already embedded, re-sends the launch intent (at most every 30 s): that
     * only brings the existing task to front, and relaunches Waze if its process died meanwhile.
     */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeCallbacks(keepEmbedded)
        if (!isVisible) return
        when (shown) {
            WazeStrategy.ACTIVITY_VIEW -> {
                if (activityView == null) {
                    shown = null
                    show(WazeStrategy.ACTIVITY_VIEW)
                } else {
                    // Home puts Waze back in the panel (B11): at once, if it isn't there.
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
        removeCallbacks(tryStart)
        removeCallbacks(verifyLanding)
        removeCallbacks(keepEmbedded)
        // The activity is going away: free the virtual display (Waze keeps navigating in its own process).
        releaseEmbedded()
        super.onDetachedFromWindow()
    }

    fun releaseEmbedded() {
        removeCallbacks(tryStart)
        removeCallbacks(embedRunnable)
        removeCallbacks(verifyLanding)
        removeCallbacks(keepEmbedded)
        activityView?.let {
            Hidden.releaseActivityView(it)
            removeView(it)
        }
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
        const val START_RETRY_MS = 150L
        const val MAX_START_ATTEMPTS = 40 // ~6 s
        const val RELAUNCH_MIN_INTERVAL_MS = 30_000L
        const val VERIFY_DELAY_MS = 1_500L
        const val MAX_VERIFY_ATTEMPTS = 6
        const val KEEP_EMBEDDED_MS = 5_000L
        const val REEMBED_MIN_INTERVAL_MS = 10_000L
        const val CORNER_RADIUS_PX = 28f
    }
}
