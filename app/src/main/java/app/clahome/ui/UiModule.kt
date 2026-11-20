package app.clahome.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.clahome.BuildConfig
import app.clahome.core.AppServices
import app.clahome.core.CarState
import app.clahome.core.DrivingState
import app.clahome.core.HandoffReason
import app.clahome.core.MediaColors
import app.clahome.core.Navigator
import app.clahome.core.OverlayEvent
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.UiAction
import app.clahome.ui.components.BlobBackground
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.IconTile
import app.clahome.ui.home.HomeActions
import app.clahome.ui.home.HomeModel
import app.clahome.ui.home.HomePage
import app.clahome.ui.overlay.OverlayActions
import app.clahome.ui.overlay.OverlayLayer
import app.clahome.ui.pages.APP_PACKAGES
import app.clahome.ui.pages.AppTile
import app.clahome.ui.pages.AppsPage
import app.clahome.ui.pages.CarActions
import app.clahome.ui.pages.CarPage
import app.clahome.ui.pages.MediaActions
import app.clahome.ui.pages.MediaModel
import app.clahome.ui.pages.MediaPage
import app.clahome.ui.pages.PhoneActions
import app.clahome.ui.pages.PhoneModel
import app.clahome.ui.pages.PhonePage
import app.clahome.ui.pages.SettingsModel
import app.clahome.ui.pages.SettingsPage
import app.clahome.ui.pages.SettingsRow
import app.clahome.ui.pages.SpotifyAccountActions
import app.clahome.ui.pages.SpotifyAccountModel
import app.clahome.ui.pages.SpotifyAccountPage
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.Ink
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.text
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** UI area factory: the navigator and HomeActivity's whole content. */
object UiModule {

    fun navigator(@Suppress("UNUSED_PARAMETER") graph: AppServices): Navigator = NavigatorImpl()

    /** HomeActivity's whole content: background, rail, pages, the Waze panel and overlays. */
    @Composable
    fun Root(graph: AppServices) {
        val page by graph.navigator.page.collectAsStateWithLifecycle()
        // Speed changes several times a second while driving: only draw code reads it (blobs, bars).
        val drivingState = graph.driving.state.collectAsStateWithLifecycle()
        val night by remember { derivedStateOf { drivingState.value.night } }
        val speed = remember { derivedStateOf { drivingState.value.speedKmh } }
        val media by graph.media.state.collectAsStateWithLifecycle()
        val stock by graph.stockEvents.status.collectAsStateWithLifecycle()
        val overlay by graph.overlays.visible.collectAsStateWithLifecycle()
        val focus = remember(page) { KnobFocus() }
        val clock = graph.env.clock
        // 2 Hz is plenty for a 4 px progress bar and the call timer; it only redraws, it doesn't recompose.
        val now = rememberTicker(clock::nowMs, 500L, active = media?.isPlaying == true || overlay is OverlayEvent.Call || page == Page.PHONE)

        KnobActions(graph, focus, overlay)
        VisualizerLease(graph, on = media != null && (page == Page.HOME || page == Page.MEDIA))

        CompositionLocalProvider(LocalInk provides if (night) Ink.Night else Ink.Day) {
            Box(Modifier.fillMaxSize().background(Tokens.Background)) {
                BlobBackground(media?.colors ?: MediaColors.Neutral, speed, night, active = !stock.standby)
                Rail(page, onSelect = graph.navigator::navigate)
                WazePanel(graph, onHome = page == Page.HOME)
                AnimatedContent(
                    targetState = page,
                    transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) },
                    label = "page",
                    modifier = Modifier.fillMaxSize(),
                ) { p ->
                    // Only the page that is current binds the knob.
                    CompositionLocalProvider(LocalKnobFocus provides if (p == page) focus else remember { KnobFocus() }) {
                        PageContent(graph, p, now, drivingState)
                    }
                }
                OverlayLayer(
                    overlay,
                    now,
                    OverlayActions(answer = graph.calls::answer, hangUp = graph.calls::hangUp, dismiss = { graph.overlays.dismiss(it) }),
                )
            }
        }
    }
}

@Composable
private fun PageContent(graph: AppServices, page: Page, now: State<Long>, drivingState: State<DrivingState>) {
    // Pages recompose on what they show, not on every CAN frame: speed, RPM and frame time are stripped.
    val car by remember { graph.carData.state.map(::displayed).distinctUntilChanged() }
        .collectAsStateWithLifecycle(displayed(graph.carData.state.value))
    val moving by remember { derivedStateOf { drivingState.value.moving } }
    val night by remember { derivedStateOf { drivingState.value.night } }
    val speed = remember { derivedStateOf { drivingState.value.speedKmh } }
    val media by graph.media.state.collectAsStateWithLifecycle()
    val levels = graph.visualizer.levels.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val stock = graph.stockLauncher

    when (page) {
        Page.HOME -> {
            val connectivity by graph.connectivity.state.collectAsStateWithLifecycle()
            val weather by graph.weather.state.collectAsStateWithLifecycle()
            val wall by rememberWallTime()
            HomePage(
                HomeModel(car, media, connectivity, weather, wall, now, levels, speed, night),
                HomeActions(graph.media::previous, graph.media::playPause, graph.media::next, graph.media::openApp, graph.waze::openFullScreen),
            )
        }
        Page.MEDIA -> {
            val turn by graph.nextTurn.nextTurn.collectAsStateWithLifecycle()
            MediaPage(
                MediaModel(media, turn, moving, now, levels, speed, night),
                MediaActions(
                    openApp = graph.media::openApp,
                    openRadio = stock::openOriginalScreen,
                    openBtMusic = stock::openBtMusic,
                    prev = graph.media::previous,
                    playPause = graph.media::playPause,
                    next = graph.media::next,
                    seekTo = graph.media::seekTo,
                    shuffle = graph.media::toggleShuffle,
                    repeat = graph.media::cycleRepeat,
                    like = graph.media::toggleLike,
                ),
            )
        }
        Page.PHONE -> {
            val call by graph.calls.state.collectAsStateWithLifecycle()
            val recent by graph.calls.recent.collectAsStateWithLifecycle()
            val phone by graph.calls.connectedPhone.collectAsStateWithLifecycle()
            PhonePage(PhoneModel(call, recent, phone, now, moving), PhoneActions(stock::openPhone, graph.calls::answer, graph.calls::hangUp))
        }
        Page.CAR -> CarPage(car, CarActions(openCamera = { stock.open360(it) }, openOriginal = stock::openOriginalScreen))
        Page.APPS -> {
            val installed = remember { installedApps(context.packageManager) }
            val tiles = listOf(
                AppTile("Waze", Icons.Navigation, fullScreen = false, available = Packages.WAZE in installed, hint = "Not installed", onClick = graph.waze::openFullScreen),
                AppTile("Spotify", Icons.Spotify, fullScreen = true, available = Packages.SPOTIFY in installed, hint = "Not installed") { graph.media.openApp(Packages.SPOTIFY) },
                AppTile("YT Music", Icons.Youtube, fullScreen = true, available = Packages.YT_MUSIC in installed, hint = "Not installed") { graph.media.openApp(Packages.YT_MUSIC) },
                AppTile("CarPlay", Icons.Smartphone, fullScreen = true, available = Packages.ZLINK in installed, hint = "Not enabled yet") { launch(context, Packages.ZLINK) },
                AppTile("Google Maps", Icons.Map, fullScreen = true, available = Packages.GOOGLE_MAPS in installed, hint = "Not installed") { launch(context, Packages.GOOGLE_MAPS) },
                AppTile("Play Store", Icons.Store, fullScreen = true, available = Packages.PLAY_STORE in installed, hint = "Not installed") { launch(context, Packages.PLAY_STORE) },
                AppTile("Settings", Icons.Settings, fullScreen = false) { graph.navigator.navigate(Page.SETTINGS) },
            )
            AppsPage(tiles, moving)
        }
        Page.SETTINGS -> {
            val health by graph.carData.health.collectAsStateWithLifecycle()
            val waze by graph.waze.diagnostics.collectAsStateWithLifecycle()
            val vis by graph.visualizer.mode.collectAsStateWithLifecycle()
            val handoff by graph.spotify.status.collectAsStateWithLifecycle()
            val rows = listOf(
                SettingsRow("Sound", "Equaliser in the Mercedes settings", Icons.Sliders, stock::openSettings),
                SettingsRow("Brightness", "Display settings", Icons.Brightness, stock::openSettings),
                SettingsRow("Screen off", "Tap the screen to wake it", Icons.Power, stock::closeScreen),
                SettingsRow("Spotify account", if (graph.spotify.isConfigured) "Sign in for handoff" else "Not set up", Icons.Spotify) { graph.navigator.navigate(Page.SPOTIFY_SIGN_IN) },
                SettingsRow("Mercedes system settings", "The stock settings", Icons.Car, stock::openSettings),
            )
            SettingsPage(
                rows,
                SettingsModel(health, graph.env.clock.nowMs(), waze, vis, handoff, car.canboxVersion, BuildConfig.VERSION_NAME),
                onWazeStrategy = graph.waze::setPreferredStrategy,
            )
        }
        Page.SPOTIFY_SIGN_IN -> {
            val signedIn by graph.spotify.isSignedIn.collectAsStateWithLifecycle()
            val status by graph.spotify.status.collectAsStateWithLifecycle()
            SpotifyAccountPage(
                SpotifyAccountModel(graph.spotify.isConfigured, signedIn, status, moving),
                SpotifyAccountActions(
                    signIn = { context.startActivity(graph.spotify.signInIntent(context)) },
                    signOut = graph.spotify::signOut,
                    handoffNow = { graph.spotify.trigger(HandoffReason.MANUAL) },
                ),
            )
        }
    }
}

/** The car state as the pages show it: no current speed, RPM or frame time (they change constantly). */
private fun displayed(c: CarState): CarState =
    c.copy(speedKmh = null, rpm = null, lastFrameAtMs = c.lastFrameAtMs?.let { 0L })

private fun installedApps(pm: PackageManager): Set<String> = APP_PACKAGES.filterTo(HashSet()) { pkg ->
    pm.getLaunchIntentForPackage(pkg) != null
}

private fun launch(context: android.content.Context, pkg: String) {
    val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Left rail: five icon-only items; the clock sits on top on every page except Home. */
@Composable
private fun Rail(page: Page, onSelect: (Page) -> Unit) {
    val ink = LocalInk.current
    val railPage = NavigatorImpl.railPageOf(page)
    ClaCard(Modifier.offset(Tokens.PAD.px, Tokens.PAD.px).size(Tokens.RAIL_W.px, Tokens.USABLE_H.px), padding = 16, paddingTop = 36) {
        Column(
            Modifier.fillMaxSize().padding(bottom = 4.px),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            if (page != Page.HOME) {
                val wall by rememberWallTime()
                BasicText(Format.time(wall, is24Hour()), style = text(26, FontWeight.SemiBold))
            }
            Page.rail.forEach { p ->
                IconTile(
                    icon = railIcon(p),
                    size = 80,
                    iconSize = 34,
                    radius = 26,
                    active = p == railPage,
                    tint = ink.silver,
                    onClick = { onSelect(p) },
                )
            }
        }
    }
}

private fun railIcon(p: Page) = when (p) {
    Page.HOME -> Icons.Home
    Page.MEDIA -> Icons.Music
    Page.PHONE -> Icons.Phone
    Page.CAR -> Icons.Car
    else -> Icons.Apps
}

/**
 * The Waze panel. Its view lives as long as the activity: on other pages it is hidden (the embedded display
 * keeps running without a surface), so switching pages never relaunches Waze. The panel rect is reported
 * only while it is really on screen.
 */
@Composable
private fun WazePanel(graph: AppServices, onHome: Boolean) {
    val context = LocalContext.current
    val visible by graph.homeVisible.collectAsStateWithLifecycle()
    val shown = onHome && visible
    val view = remember { graph.waze.createPanelView(context) }
    val latestShown by rememberUpdatedState(shown)
    LaunchedEffect(shown) { if (!shown) graph.waze.setPanelBounds(null) }
    DisposableEffect(Unit) { onDispose { graph.waze.setPanelBounds(null) } }
    val shape = RoundedCornerShape(28.px)
    Box(
        Modifier
            .offset(Tokens.WAZE_X.px, Tokens.PAD.px)
            .size(Tokens.WAZE_W.px, Tokens.USABLE_H.px)
            // The card frame shows only on Home; elsewhere the (hidden) view just stays alive.
            .then(if (onHome) Modifier.background(Tokens.Card, shape).border(1.px, Tokens.CardBorder, shape) else Modifier),
    ) {
        AndroidView(
            factory = { view },
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { c ->
                    if (latestShown) {
                        val b = c.boundsInWindow()
                        graph.waze.setPanelBounds(Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
                    }
                },
            update = { it.visibility = if (shown) View.VISIBLE else View.INVISIBLE },
        )
    }
}

/** Knob/wheel actions for the UI while it is visible. Media transport is handled app-wide by AppGraph. */
@Composable
private fun KnobActions(graph: AppServices, focus: KnobFocus, overlay: OverlayEvent?) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentFocus by rememberUpdatedState(focus)
    val currentOverlay by rememberUpdatedState(overlay)
    LaunchedEffect(graph, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            graph.inputRouter.actions.collect { action ->
                val nav = graph.navigator
                when (action) {
                    UiAction.Back -> {
                        val o = currentOverlay
                        if (o != null && o.dismissible) graph.overlays.dismiss(o.key) else nav.back()
                    }
                    UiAction.Home -> nav.navigate(Page.HOME)
                    UiAction.RailPrev, UiAction.RailNext -> {
                        val delta = if (action == UiAction.RailNext) 1 else -1
                        val target = (nav as? NavigatorImpl)?.railNeighbour(delta)
                            ?: Page.rail[(Page.rail.indexOf(NavigatorImpl.railPageOf(nav.page.value)) + delta).coerceIn(0, Page.rail.lastIndex)]
                        nav.navigate(target)
                    }
                    UiAction.FocusPrev, UiAction.ScrollUp -> currentFocus.move(-1)
                    UiAction.FocusNext, UiAction.ScrollDown -> currentFocus.move(1)
                    UiAction.Activate -> currentFocus.activate()
                    UiAction.NextTrack, UiAction.PrevTrack, UiAction.PlayPause -> Unit
                }
            }
        }
    }
}

/** The Visualizer runs only while a visualiser is on screen (the source also checks visibility/standby). */
@Composable
private fun VisualizerLease(graph: AppServices, on: Boolean) {
    DisposableEffect(on) {
        if (on) graph.visualizer.start() else graph.visualizer.stop()
        onDispose { if (on) graph.visualizer.stop() }
    }
}
