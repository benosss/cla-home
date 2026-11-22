@file:OptIn(ExperimentalSharedTransitionApi::class)

package app.clahome.ui.motion

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/*
 * Shared-element scaffolding (docs/MOTION.md "Home to Media", "Call answered"). SharedTransitionLayout is
 * experimental in Compose 1.7.8; this file is the one place that opts in, so the rest of the UI only sees
 * [SharedElementsLayout], [ProvideVisibilityScope], [sharedArtwork] and [sharedSurface].
 *
 * UiModule wraps ONLY the page AnimatedContent in [SharedElementsLayout] (the Waze panel stays outside it: it is a
 * separate surface and never animates). An overlay that morphs (the call card into the call banner) wraps its own
 * AnimatedContent the same way.
 */

/** The nearest [SharedElementsLayout]'s scope, or null outside one. */
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

/** The AnimatedContent (or AnimatedVisibility) scope that the current page or overlay content belongs to. */
val LocalPageVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** A SharedTransitionLayout that provides [LocalSharedTransitionScope]. Lays its content out like a Box. */
@Composable
fun SharedElementsLayout(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SharedTransitionLayout(modifier) {
        CompositionLocalProvider(LocalSharedTransitionScope provides this, content = content)
    }
}

/** Provides [scope] (the receiver of an AnimatedContent or AnimatedVisibility content lambda) to [content]. */
@Composable
fun ProvideVisibilityScope(scope: AnimatedVisibilityScope, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPageVisibilityScope provides scope, content = content)
}

/**
 * The album artwork flies between pages that both mark it with the same [key] (Home's music card to Media's Now
 * Playing), on the gentle token. A no-op while moving, with reduce motion, in screenshot tests, or outside a
 * [SharedElementsLayout] / visibility scope: then it simply crossfades with its page.
 */
@Composable
fun Modifier.sharedArtwork(key: Any): Modifier {
    val shared = LocalSharedTransitionScope.current
    val visibility = LocalPageVisibilityScope.current
    val motion = LocalMotion.current
    if (shared == null || visibility == null || !motion.sharedElements) return this
    // One frame ahead, like the page fade around it: the art is already on its way on the first frame.
    val bounds = remember(motion) { BoundsTransform { _, _ -> leading(motion.rect(Springs.Gentle)) } }
    return with(shared) {
        this@sharedArtwork.sharedElement(rememberSharedContentState(key), visibility, boundsTransform = bounds)
    }
}

/**
 * A surface that turns into another one with the same [key] (the call card into the call banner): its bounds
 * morph on the gentle token while the two contents crossfade (smooth in, exit out). The content is scaled to the
 * moving bounds, never relaid out per frame. Same no-op rules as [sharedArtwork].
 */
@Composable
fun Modifier.sharedSurface(key: Any): Modifier {
    val shared = LocalSharedTransitionScope.current
    val visibility = LocalPageVisibilityScope.current
    val motion = LocalMotion.current
    if (shared == null || visibility == null || !motion.sharedElements) return this
    val bounds = remember(motion) { BoundsTransform { _, _ -> leading(motion.rect(Springs.Gentle)) } }
    return with(shared) {
        this@sharedSurface.sharedBounds(
            rememberSharedContentState(key),
            visibility,
            enter = motion.fadeIn(Springs.Smooth),
            exit = motion.fadeOut(Springs.Exit),
            boundsTransform = bounds,
        )
    }
}
