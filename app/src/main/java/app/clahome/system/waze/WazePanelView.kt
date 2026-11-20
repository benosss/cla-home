package app.clahome.system.waze

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.clahome.R
import app.clahome.core.WazeStrategy

/**
 * The view the UI places in the Home panel. It swaps its content with the strategy:
 * an ActivityView hosting Waze, an empty transparent area over which a freeform Waze window sits, or a tile.
 *
 * The ActivityView survives page changes and Home being hidden (its surface comes and goes with visibility,
 * the virtual display and Waze stay), so switching pages never relaunches Waze.
 */
@SuppressLint("ViewConstructor")
internal class WazePanelView(context: Context, private val host: WazeHostImpl) : FrameLayout(context) {

    private var shown: WazeStrategy? = null
    private var activityView: View? = null
    private var wazeStarted = false
    private var startAttempts = 0

    private val tryStart = object : Runnable {
        override fun run() {
            val av = activityView ?: return
            if (!isAttachedToWindow || wazeStarted) return
            val intent = host.launchIntent() ?: return host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "not installed")
            val (result, detail) = Hidden.startInActivityView(av, intent)
            when (result) {
                Hidden.StartResult.STARTED -> {
                    wazeStarted = true
                    host.onStrategyWorked(WazeStrategy.ACTIVITY_VIEW)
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

    init {
        background = GradientDrawable().apply { setColor(Color.rgb(17, 17, 21)) }
    }

    fun show(strategy: WazeStrategy) {
        if (strategy == shown) return
        releaseEmbedded()
        removeAllViews()
        shown = strategy
        when (strategy) {
            // Built on the next main-loop turn so it never delays Home's first frame.
            WazeStrategy.ACTIVITY_VIEW -> post(embedRunnable)
            WazeStrategy.FREEFORM -> setBackgroundColor(Color.TRANSPARENT)
            WazeStrategy.TILE -> addView(tile(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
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

    /** Re-embeds Waze when Home comes back after a full-screen session (the task left our display). */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && shown == WazeStrategy.ACTIVITY_VIEW && activityView == null) {
            shown = null
            show(WazeStrategy.ACTIVITY_VIEW)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (activityView != null && !wazeStarted) post(tryStart)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tryStart)
        // The activity is going away: free the virtual display (Waze keeps navigating in its own process).
        releaseEmbedded()
        super.onDetachedFromWindow()
    }

    fun releaseEmbedded() {
        removeCallbacks(tryStart)
        removeCallbacks(embedRunnable)
        activityView?.let {
            Hidden.releaseActivityView(it)
            removeView(it)
        }
        activityView = null
        wazeStarted = false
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
                setTextColor(Color.WHITE)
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
    }
}
