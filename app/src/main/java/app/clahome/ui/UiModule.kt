package app.clahome.ui

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.clahome.BuildConfig
import app.clahome.core.AppServices
import app.clahome.core.CarPlayFailure
import app.clahome.core.CarPlayPhase
import app.clahome.core.CarPlayState
import app.clahome.core.CarState
import app.clahome.core.ConnectDevice
import app.clahome.core.Clock
import app.clahome.core.DrivingState
import app.clahome.core.HandoffReason
import app.clahome.core.Navigator
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.SendToCarRelay
import app.clahome.core.SharedRoute
import app.clahome.core.StockHooks
import app.clahome.core.UiAction
import app.clahome.ui.components.BlobBackground
import app.clahome.ui.components.FocusRingLayer
import app.clahome.ui.components.LocalNextTurnClick
import app.clahome.ui.home.HomeActions
import app.clahome.ui.home.HomeModel
import app.clahome.ui.home.HomePage
import app.clahome.ui.home.MusicCardMemory
import app.clahome.ui.home.glowColors
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.NoOverscrollGlow
import app.clahome.ui.motion.ProvideMotion
import app.clahome.ui.motion.ProvideVisibilityScope
import app.clahome.ui.motion.SharedElementsLayout
import app.clahome.ui.overlay.CallBarState
import app.clahome.ui.overlay.OverlayActions
import app.clahome.ui.overlay.OverlayButton
import app.clahome.ui.overlay.OverlayLayer
import app.clahome.ui.overlay.initialOverlayFocus
import app.clahome.ui.overlay.overlayButtons
import app.clahome.ui.overlay.overlayFor
import app.clahome.ui.pages.AppTile
import app.clahome.ui.pages.AppsPage
import app.clahome.ui.pages.CarActions
import app.clahome.ui.pages.CarPage
import app.clahome.ui.pages.MediaActions
import app.clahome.ui.pages.MediaModel
import app.clahome.ui.pages.MediaMemory
import app.clahome.ui.pages.MediaPage
import app.clahome.ui.pages.OpenCollection
import app.clahome.ui.pages.PhoneActions
import app.clahome.ui.pages.PhoneModel
import app.clahome.ui.pages.PhonePage
import app.clahome.ui.pages.SendToCarModel
import app.clahome.ui.pages.SettingsActions
import app.clahome.ui.pages.SettingsModel
import app.clahome.ui.pages.SettingsPage
import app.clahome.ui.pages.SettingsRow
import app.clahome.ui.pages.SpotifyAccountActions
import app.clahome.ui.pages.SpotifyAccountModel
import app.clahome.ui.pages.SpotifyAccountPage
import app.clahome.ui.pages.launchTile
import app.clahome.ui.pages.pinnedLocally
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.Ink
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI area factory: the navigator and HomeActivity's whole content. */
object UiModule {

    fun navigator(@Suppress("UNUSED_PARAMETER") graph: AppServices): Navigator = NavigatorImpl()

    /** HomeActivity's whole content: background, rail, pages, the Waze panel and overlays. */
    @Composable
    fun Root(graph: AppServices) {
        RecomposeProbe.Mark("Root")
        val page by graph.navigator.page.collectAsStateWithLifecycle()
        // Speed changes several times a second while driving: only draw code reads it (blobs, bars).
        val drivingState = graph.driving.state.collectAsStateWithLifecycle()
        val night by remember { derivedStateOf { drivingState.value.night } }
        val moving by remember { derivedStateOf { drivingState.value.moving } }
        val speed = remember { derivedStateOf { drivingState.value.speedKmh } }
        val media by graph.media.state.collectAsStateWithLifecycle()
        val stock by graph.stockEvents.status.collectAsStateWithLifecycle()
        val queued by graph.overlays.visible.collectAsStateWithLifecycle()
        val overlay = overlayFor(queued, page)
        // The knob's fast-spin state, shared by the action collector and the rail (its pill follows every detent).
        val tabs = remember { KnobTabs() }
        // A new page always starts at tab level, unless a knob push committed the spin that brought it (KnobTabs).
        val focus = remember(page) { KnobFocus().also { if (tabs.takeEnter(page)) it.enterOnBind() } }
        // A fresh focus for every overlay (and for a ringing call turning into an active one), on Answer when ringing.
        val overlayFocus = remember(overlay?.key, overlayButtons(overlay)) { KnobFocus(initialOverlayFocus(overlay)) }
        // The stock MCU backlight-off (B14) leaves Android interactive: pause the glow and visualiser ourselves (J2).
        val hooks = graph.stockLauncher as? StockHooks
        val screenOff by (hooks?.screenOff ?: NOT_OFF).collectAsStateWithLifecycle()
        val ui = remember { UiState() }
        val clock = graph.env.clock
        // 2 Hz is plenty for a 4 px progress bar and the call timer; readers are draw code and derived states.
        val now = rememberTicker(clock::nowMs, 500L, active = media?.isPlaying == true || overlay is OverlayEvent.Call || page == Page.PHONE)
        val route by rememberRouteBanner(graph.sendToCar, clock)
        val overlayActions = remember(graph) {
            OverlayActions(answer = graph.calls::answer, hangUp = graph.calls::hangUp, dismiss = { graph.overlays.dismiss(it) })
        }

        BindOverlayFocus(overlayFocus, overlay, overlayActions)
        PublishCallBarFocus(overlayFocus, overlay)
        val callBar by CallBarState.shown.collectAsStateWithLifecycle()
        KnobActions(graph, focus, overlayFocus, overlay, tabs)
        ClearKnobFocusWhenIdle(focus)
        VisualizerLease(graph, on = media != null && (page == Page.HOME || page == Page.MEDIA))
        SetupCodeTimeout(ui, page, moving)

        val toHome = remember(graph) { { graph.navigator.navigate(Page.HOME) } }
        // The Home status line opens the quick controls (system area); safety, call and warning overlays close them.
        val quickControls = remember(graph) { app.clahome.ui.components.QuickControlsBinding(graph.systemControls.quickToggles, graph.overlays.visible) }
        // The motion rules (docs/MOTION.md) from the same driving state as the lockouts, and no Android edge glow
        // (the lists rubber-band instead).
        ProvideMotion(drivingState, graph.env.dispatchers.io) {
            // Settling in (docs/MOTION.md): back from another app, the page content; the boot's first frame, the rail,
            // the info column and the music card. Never the Waze panel.
            val resume = rememberResumeSettle()
            val boot = rememberBootSettle()
            NoOverscrollGlow {
                CompositionLocalProvider(
                    LocalInk provides if (night) Ink.Night else Ink.Day,
                    LocalNextTurnClick provides toHome,
                    app.clahome.ui.components.LocalQuickControls provides quickControls,
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Tokens.Background)
                            // A touch anywhere ends the knob highlight on the page (F4); the touch itself goes on as usual.
                            .clearFocusOnTouch(focus),
                    ) {
                        BlobBackground(glowColors(media), speed, night, active = !stock.standby && !screenOff)
                        KnobRail(page, tabs, graph, ui, Modifier.settleLayer(boot.rail))
                        // A direct child of this Box, outside the pages' shared-element layout: the Waze panel hosts a
                        // separate surface and never animates (L6, G3). MotionRulesTest keeps it that way.
                        WazePanel(graph, onHome = page == Page.HOME, night = night)
                        Pages(page, focus, Modifier.settleLayer(resume, CONTENT_ORIGIN).bootSettleRegions(boot, onHome = page == Page.HOME)) { p ->
                            PageContent(graph, p, now, drivingState, ui)
                        }
                        OverlayLayer(overlay, now, overlayActions, overlayFocus, route, wazeOnScreen = page == Page.HOME, callBar = callBar)
                    }
                }
            }
        }
    }
}

/**
 * The pages, inside the shared-element layout (the artwork flight; docs/MOTION.md). A change shifts along the rail
 * or pushes (Apps to Settings) as [pageTransition] says; moving it is a crossfade. Each page gets its AnimatedContent
 * scope through LocalPageVisibilityScope and its own knob focus ring layer. Only the page that is current binds the
 * knob; a page on its way out gets a throwaway focus. [modifier] carries the settle layers (never the Waze panel's).
 */
@Composable
private fun Pages(page: Page, focus: KnobFocus, modifier: Modifier, content: @Composable (Page) -> Unit) {
    val motion = LocalMotion.current
    SharedElementsLayout(modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = page,
            transitionSpec = { pageTransition(initialState, targetState, motion) },
            label = "page",
            modifier = Modifier.fillMaxSize(),
        ) { p ->
            val pageFocus = if (p == page) focus else remember { KnobFocus() }
            // A page leaving towards Home never draws over the map, nor takes its touches (G3): the map is live at once.
            val clear = if (page == Page.HOME && p != Page.HOME) Modifier.graphicsLayer { clip = true; shape = OutsideWaze } else Modifier
            ProvideVisibilityScope(this) {
                FocusRingLayer(Modifier.fillMaxSize().then(clear), inPage = { pageFocus.inPage }) {
                    CompositionLocalProvider(LocalKnobFocus provides pageFocus) { content(p) }
                }
            }
        }
    }
}

/**
 * Everything but the Waze card's rect: the clip of a page that is leaving towards Home. A layer clip limits both the
 * drawing and the hit testing, so the old page fades out around the live map, never over it, and a tap on the map
 * reaches Waze at once. Drawn in the page's own coordinates (the pages fill the screen).
 */
private val OutsideWaze: Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Generic(
        Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
            addRect(androidx.compose.ui.geometry.Rect(Offset(Tokens.WAZE_X.toFloat(), Tokens.PAD.toFloat()), Size(Tokens.WAZE_W.toFloat(), Tokens.USABLE_H.toFloat())))
        },
    )
}

/** The rail, with its pill on the tab a fast knob spin is heading for ([KnobTabs.pending]) while the page catches up. */
@Composable
private fun KnobRail(page: Page, tabs: KnobTabs, graph: AppServices, ui: UiState, modifier: Modifier) {
    Rail(
        page,
        selected = tabs.pending ?: page,
        onSelect = { target ->
            // The Music tab while the Media page shows a playlist: back to Now playing.
            if (target == Page.MEDIA && page == Page.MEDIA) ui.media.showNowPlaying()
            graph.navigator.navigate(target)
        },
        onHomeLongPress = graph.stockLauncher::closeScreen,
        modifier = modifier,
    )
}

/** The page content's centre (x 24-1760 of 1920, full height): the resume settle scales about it. */
private val CONTENT_ORIGIN = TransformOrigin((Tokens.CONTENT_X + Tokens.CONTENT_W / 2f) / Tokens.SCREEN_W, 0.5f)

/**
 * UI-only state that outlives a page: the Send-to-CLA setup code. (The Car page opens no camera views:
 * REQUIREMENTS B2, no cameras on this car.)
 */
@Stable
internal class UiState {
    /** The secret setup QR is on screen (Settings, parked, for at most a minute). */
    var setupCodeRevealed by mutableStateOf(false)

    /** The Home music card's chip pick and recent covers, kept while other pages show. */
    val music = MusicCardMemory()

    /** The Media page's side-card chip, its covers, and a playlist a Home cover asked it to open. */
    val media = MediaMemory()
}

/** How long the setup code stays on screen once revealed. */
internal const val SETUP_CODE_MS = 60_000L

/** How long "Route from iPhone" shows after the relay hands a route to Waze. */
internal const val ROUTE_BANNER_MS = 4_000L

/** Hides the setup QR after a minute, when leaving Settings and as soon as the car moves. */
@Composable
private fun SetupCodeTimeout(ui: UiState, page: Page, moving: Boolean) {
    val animate = LocalAnimate.current
    if (page != Page.SETTINGS || moving) SideEffect { ui.setupCodeRevealed = false }
    LaunchedEffect(ui.setupCodeRevealed, animate) {
        if (ui.setupCodeRevealed && animate) {
            delay(SETUP_CODE_MS)
            ui.setupCodeRevealed = false
        }
    }
}

/**
 * The route the relay just accepted, for [ROUTE_BANNER_MS] after it arrived (REQUIREMENTS C6), else null.
 * A route that is already older than that when we start (e.g. after a restart) is never shown.
 */
@Composable
private fun rememberRouteBanner(relay: SendToCarRelay, clock: Clock): State<SharedRoute?> {
    val route by relay.lastRoute.collectAsStateWithLifecycle()
    val shown = remember { mutableStateOf<SharedRoute?>(null) }
    val animate = LocalAnimate.current
    LaunchedEffect(route, animate) {
        val r = route
        val left = if (r == null) 0L else r.receivedAtMs + ROUTE_BANNER_MS - clock.nowMs()
        if (r == null || left <= 0) {
            shown.value = null
            return@LaunchedEffect
        }
        shown.value = r
        if (!animate) return@LaunchedEffect // screenshot tests keep it up
        delay(left)
        shown.value = null
    }
    return shown
}

@Composable
private fun PageContent(graph: AppServices, page: Page, now: State<Long>, drivingState: State<DrivingState>, ui: UiState) {
    RecomposeProbe.Mark("Page:$page")
    // Pages recompose on what they show, not on every CAN frame: speed, RPM and frame time are stripped.
    val rawCar = graph.carData.state.collectAsStateWithLifecycle()
    val car by remember { derivedStateOf { displayed(rawCar.value) } }
    val moving by remember { derivedStateOf { drivingState.value.moving } }
    val night by remember { derivedStateOf { drivingState.value.night } }
    val speed = remember { derivedStateOf { drivingState.value.speedKmh } }
    val media by graph.media.state.collectAsStateWithLifecycle()
    val levels = graph.visualizer.levels.collectAsStateWithLifecycle()
    // Waze keeps navigating on every page: the next turn shows everywhere except Home, where the map is (C3).
    val turn by graph.nextTurn.nextTurn.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val stock = graph.stockLauncher

    when (page) {
        Page.HOME -> {
            val connectivity by graph.connectivity.state.collectAsStateWithLifecycle()
            val weather by graph.weather.state.collectAsStateWithLifecycle()
            val warnings by rememberWarnings(graph)
            val wall by rememberWallTime()
            HomePage(
                HomeModel(car, media, connectivity, weather, wall, now, levels, speed, night, carStatus(car, warnings), moving),
                HomeActions(
                    graph.media::previous,
                    graph.media::playPause,
                    graph.media::next,
                    graph.media::openApp,
                    // A Playlists cover opens the playlist on the Media page; nothing plays until a song or Play is tapped.
                    openPlaylist = { pick, art ->
                        ui.media.openOnArrival(OpenCollection(pick.key, pick.title, pick.artUrl, art))
                        graph.navigator.navigate(Page.MEDIA)
                    },
                ),
                picks = graph.musicPicks,
                music = ui.music,
            )
        }
        Page.MEDIA -> MediaPage(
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
            picks = graph.musicPicks,
            memory = ui.media,
        )
        Page.PHONE -> {
            val call by graph.calls.state.collectAsStateWithLifecycle()
            val recent by graph.calls.recent.collectAsStateWithLifecycle()
            val phone by graph.calls.connectedPhone.collectAsStateWithLifecycle()
            PhonePage(PhoneModel(call, recent, phone, now, moving, turn), PhoneActions(stock::openPhone, graph.calls::answer, graph.calls::hangUp))
        }
        Page.CAR -> {
            val warnings by rememberWarnings(graph)
            CarPage(
                car,
                warnings,
                turn,
                CarActions(openOriginal = stock::openOriginalScreen),
            )
        }
        Page.APPS -> {
            // Queried each time the page opens (cheap), off the main thread.
            val installed by produceState<List<LaunchableApp>?>(null) {
                value = withContext(graph.env.dispatchers.io) {
                    runCatching { AppCatalog.query(context.packageManager, APP_ICON_PX) }
                        .onFailure { Log.w(TAG, "App list unavailable: ${it.javaClass.simpleName}") }
                        .getOrDefault(emptyList())
                }
            }
            val carPlay by graph.carPlay.state.collectAsStateWithLifecycle()
            val tiles = remember(installed, turn, carPlay) { appTiles(installed, turn, carPlay, graph, context) }
            AppsPage(tiles, moving)
        }
        Page.SETTINGS -> {
            val health by graph.carData.health.collectAsStateWithLifecycle()
            val waze by graph.waze.diagnostics.collectAsStateWithLifecycle()
            val vis by graph.visualizer.mode.collectAsStateWithLifecycle()
            val handoff by graph.spotify.status.collectAsStateWithLifecycle()
            val relay by graph.sendToCar.status.collectAsStateWithLifecycle()
            val lastRoute by graph.sendToCar.lastRoute.collectAsStateWithLifecycle()
            // SECRET: only ever drawn as the QR code (SettingsPage), never as text and never logged.
            val publishUrl = remember(relay.state) { graph.sendToCar.publishUrl() }
            // Collected only while Settings is on screen: the provider reads the stats every 5 min while collected.
            val dataUsage by graph.dataUsage.state.collectAsStateWithLifecycle()
            // The stock settings open full screen with long lists and Wi-Fi/Bluetooth keyboards: parked only (A12).
            val rows = listOf(
                SettingsRow("Sound", "Bass, treble and balance (Mercedes settings)", Icons.Sliders, lockedWhileMoving = true, onClick = stock::openSettings),
                SettingsRow("Brightness", "Screen brightness (Mercedes settings)", Icons.Brightness, lockedWhileMoving = true, onClick = stock::openSettings),
                SettingsRow("Screen off", "Tap the screen to wake it", Icons.Power, onClick = stock::closeScreen),
                SettingsRow("Spotify account", if (graph.spotify.isConfigured) "Sign in for handoff" else "Not set up", Icons.Spotify) { graph.navigator.navigate(Page.SPOTIFY_SIGN_IN) },
                SettingsRow("Mercedes system settings", "The stock settings", Icons.Car, lockedWhileMoving = true, onClick = stock::openSettings),
            )
            val stockProblem by ((stock as? StockHooks)?.stockServiceProblem ?: NO_PROBLEM).collectAsStateWithLifecycle()
            SettingsPage(
                rows,
                SettingsModel(
                    health, graph.env.clock.nowMs(), waze, vis, handoff, car.canboxVersion, LocalVersionName.current,
                    SendToCarModel(relay, publishUrl, lastRoute, ui.setupCodeRevealed, moving),
                    turn,
                    dataUsage,
                    moving = moving,
                    speedSource = drivingState.value.speedSource,
                    stockProblem = stockProblem,
                ),
                SettingsActions(
                    // Switching strategy tears down and relaunches Waze mid-route: parked only (A12).
                    onWazeStrategy = { if (!moving) graph.waze.setPreferredStrategy(it) },
                    revealSetupCode = { if (!moving) ui.setupCodeRevealed = true },
                    hideSetupCode = { ui.setupCodeRevealed = false },
                    setDataLimit = { if (!moving) graph.dataUsage.setMonthlyLimit(it) },
                ),
            )
        }
        Page.SPOTIFY_SIGN_IN -> {
            val signedIn by graph.spotify.isSignedIn.collectAsStateWithLifecycle()
            val status by graph.spotify.status.collectAsStateWithLifecycle()
            val accounts by graph.spotify.accounts.collectAsStateWithLifecycle()
            val phone by graph.calls.connectedPhone.collectAsStateWithLifecycle()
            // The Connect device list, fetched when the page opens (signed in, parked) and on Refresh.
            var refreshes by remember { mutableIntStateOf(0) }
            var devices by remember { mutableStateOf<List<ConnectDevice>?>(null) }
            // Another account in use has its own devices (and ids): fetch again.
            val activeAccount = accounts.firstOrNull { it.isActive }?.id
            LaunchedEffect(signedIn, moving, refreshes, activeAccount) {
                if (!signedIn || moving) return@LaunchedEffect
                devices = null
                // A failure must never take Home down: show the empty list (the page says how to retry).
                devices = try {
                    graph.spotify.connectDevices()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Connect devices unavailable: ${e.javaClass.simpleName}")
                    emptyList()
                }
            }
            SpotifyAccountPage(
                SpotifyAccountModel(graph.spotify.isConfigured, signedIn, status, moving, turn, devices, accounts, phone),
                SpotifyAccountActions(
                    signIn = { if (!moving) startSafely(context, graph.spotify.signInIntent(context)) },
                    signOut = graph.spotify::signOut,
                    handoffNow = { graph.spotify.trigger(HandoffReason.MANUAL) },
                    pinDevice = { id ->
                        if (!moving) {
                            graph.spotify.pinDevice(id)
                            devices = devices?.let { pinnedLocally(it, id) }
                        }
                    },
                    refreshDevices = { if (!moving) refreshes++ },
                    linkPhone = { id, p -> if (!moving) graph.spotify.linkPhone(id, p) },
                ),
            )
        }
    }
}

/** Active and dismissed warnings, for the car card and the Car page (G1.4). */
@Composable
private fun rememberWarnings(graph: AppServices): State<List<OverlayEvent.Warning>> =
    remember(graph) {
        graph.overlays.state.scan(emptyMap(), ::foldWarnings).map { it.values.toList() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(emptyList())

/**
 * The app version Settings shows (BuildConfig's, which carries the git commit count and sha). The screenshot tests
 * provide a fixed one, so the Settings goldens don't change with every commit.
 */
internal val LocalVersionName = staticCompositionLocalOf { BuildConfig.VERSION_NAME }

private const val TAG = "ClaHomeUi"
private const val APP_ICON_PX = 96

/** The car state as the pages show it: no current speed, RPM or frame time (they change constantly). */
internal fun displayed(c: CarState): CarState =
    c.copy(speedKmh = null, rpm = null, lastFrameAtMs = c.lastFrameAtMs?.let { 0L })

/**
 * Apps page tiles (AppCatalog has the rule): Waze, Spotify, YT Music, CarPlay, Google Maps, Mercedes, Play Store (always
 * shown; a missing app says why), the apps the owner installed, then our Settings. [installed] null = still loading
 * (pinned tiles show as available). [carPlay] is the CarPlay tile's state (B12): ZLink is hidden until it is tapped,
 * so its tile never depends on [installed].
 */
internal fun appTiles(installed: List<LaunchableApp>?, turn: NextTurn?, carPlay: CarPlayState, graph: AppServices, context: Context): List<AppTile> {
    val present = installed?.map { it.packageName }?.toSet()
    fun has(pkg: String) = present == null || pkg in present
    val pinned = listOf(
        AppTile("Waze", Icons.Navigation, fullScreen = false, available = has(Packages.WAZE), hint = "Not installed", nextTurn = turn, onClick = graph.waze::openFullScreen),
        AppTile("Spotify", Icons.Spotify, fullScreen = true, available = has(Packages.SPOTIFY), hint = "Not installed") { graph.media.openApp(Packages.SPOTIFY) },
        AppTile("YT Music", Icons.Youtube, fullScreen = true, available = has(Packages.YT_MUSIC), hint = "Not installed") { graph.media.openApp(Packages.YT_MUSIC) },
        // CarPlay on demand (system/carplay): the tap unhides ZLink, waits until it can be launched and opens it through
        // SystemControls (which records the tap). A driving interface, so like Waze it opens while moving (A12/B12).
        AppTile(
            "CarPlay",
            Icons.Smartphone,
            fullScreen = false,
            available = carPlay.phase != CarPlayPhase.MISSING,
            hint = "Not installed",
            status = carPlayStatus(carPlay),
            onClick = graph.carPlay::open,
        ),
        launchTile("Google Maps", Icons.Map, fullScreen = true, available = has(Packages.GOOGLE_MAPS), hint = "Not installed") { launch(context, Packages.GOOGLE_MAPS, it) },
        // "Mercedes" (owner decision 2026-11-21, B17): the car's original screen through the stock launcher's `main_original`,
        // like the Car page's "Original screen" (the stock ChangeMenuReceiver treats `main_radio` the same), never Android's
        // FM radio app. Not an Android app screen, so it opens while moving (B1).
        AppTile("Mercedes", Icons.CarFront, fullScreen = false, onClick = graph.stockLauncher::openOriginalScreen),
        launchTile("Play Store", Icons.Store, fullScreen = true, available = has(Packages.PLAY_STORE), hint = "Not installed") { launch(context, Packages.PLAY_STORE, it) },
    )
    val others = AppCatalog.arrange(installed.orEmpty()).filter { it.packageName !in AppCatalog.PINNED }.map { app ->
        launchTile(app.label, icon = null, fullScreen = true, image = app.icon) { launch(context, app.packageName, it) }
    }
    return pinned + others + AppTile("Settings", Icons.Settings, fullScreen = false) { graph.navigator.navigate(Page.SETTINGS) }
}

/** The CarPlay tile's status line; null when there's nothing to say. */
internal fun carPlayStatus(s: CarPlayState): String? = when (s.phase) {
    CarPlayPhase.STARTING -> "Starting CarPlay\u2026"
    CarPlayPhase.CONNECTED -> "iPhone connected"
    CarPlayPhase.FAILED -> if (s.failure == CarPlayFailure.NOT_ALLOWED) "Can't enable CarPlay" else "Didn't start, tap to retry"
    CarPlayPhase.READY, CarPlayPhase.MISSING -> null
}

/** Starts [pkg]'s launcher activity; [options] (the zoom-up from its tile) when it was opened from the Apps page. */
private fun launch(context: Context, pkg: String, options: Bundle?) {
    val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
    startSafely(context, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
}

/** Starting another app must never crash the HOME screen (e.g. the app was just disabled). */
private fun startSafely(context: Context, intent: Intent, options: Bundle? = null) {
    try {
        context.startActivity(intent, options)
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't start activity: ${e.javaClass.simpleName}")
    }
}

/**
 * The Waze panel. Its view lives as long as the activity: on other pages it is INVISIBLE and its container
 * draws nothing (A14), while the embedded display keeps running without a surface, so switching pages never
 * relaunches Waze. The panel rect is reported only while it is really on screen, and re-sent whenever the
 * panel comes back (the layout doesn't move, so a position callback alone wouldn't). On Home it also draws the
 * two buttons over the map (search and expand), which stay still with it.
 */
@Composable
private fun WazePanel(graph: AppServices, onHome: Boolean, night: Boolean) {
    val context = LocalContext.current
    val visible by graph.homeVisible.collectAsStateWithLifecycle()
    val shown = onHome && visible
    val view = remember { graph.waze.createPanelView(context) }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    LaunchedEffect(shown, bounds) { graph.waze.setPanelBounds(if (shown) bounds else null) }
    LaunchedEffect(night) { graph.waze.setNightMode(night) }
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
                    val b = c.boundsInWindow()
                    val r = Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                    if (r != bounds && !r.isEmpty) bounds = r
                },
            update = { it.visibility = if (shown) View.VISIBLE else View.INVISIBLE },
        )
        // API 28: the ActivityView's SurfaceView ignores clipping and outlines, so its corners are square. Masks in
        // the background colour, drawn by the window above the surface, round them like every other card.
        if (onHome) {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    val r = 28f // physical px, like the rest of the layout
                    val outside = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                        addRoundRect(RoundRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size), CornerRadius(r)))
                    }
                    drawPath(outside, Tokens.Background)
                    drawRoundRect(Tokens.CardBorder, cornerRadius = CornerRadius(r), style = Stroke(1f))
                },
            )
            // Search, left of the expand button: Waze full screen, where its "Where to?" has room.
            WazeSearchButton(graph.waze::openSearch, Modifier.offset(WAZE_SEARCH_X.px, WAZE_BUTTON_INSET.px))
            WazeExpandButton(graph.waze::openFullScreen, Modifier.offset(WAZE_EXPAND_X.px, WAZE_BUTTON_INSET.px))
        }
    }
}

/** Binds the overlay's buttons to its knob focus (non-Home pages: turn moves, push presses). */
@Composable
private fun BindOverlayFocus(focus: KnobFocus, overlay: OverlayEvent?, a: OverlayActions) {
    val buttons = overlayButtons(overlay)
    val latest by rememberUpdatedState(overlay)
    SideEffect {
        focus.bind(buttons.size) { i ->
            when (buttons.getOrNull(i)) {
                OverlayButton.ANSWER -> a.answer()
                OverlayButton.DECLINE, OverlayButton.HANG_UP -> a.hangUp()
                OverlayButton.DISMISS -> latest?.let { a.dismiss(it.key) }
                null -> Unit
            }
        }
    }
}

/** The knob's place on the call's buttons, for our call bar's ring (the bar draws the call while it is up). */
@Composable
private fun PublishCallBarFocus(focus: KnobFocus, overlay: OverlayEvent?) {
    val isCall = overlay is OverlayEvent.Call
    LaunchedEffect(focus, isCall) {
        if (!isCall) {
            CallBarState.focus.value = -1
            return@LaunchedEffect
        }
        snapshotFlow { focus.index }.collect { CallBarState.focus.value = it }
    }
}

private val NOT_OFF = kotlinx.coroutines.flow.MutableStateFlow(false)
private val NO_PROBLEM = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

/** Clears the page's knob highlight [KNOB_IDLE_CLEAR_MS] after the last knob move (not in screenshot tests). */
@Composable
private fun ClearKnobFocusWhenIdle(focus: KnobFocus) {
    val animate = LocalAnimate.current
    val index = focus.index
    LaunchedEffect(focus, index, animate) {
        if (!animate || index < 0) return@LaunchedEffect
        delay(KNOB_IDLE_CLEAR_MS)
        focus.clear()
    }
}

/** Observes every touch-down (without consuming it) and clears [focus]. */
private fun Modifier.clearFocusOnTouch(focus: KnobFocus): Modifier = pointerInput(focus) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press) focus.clear()
        }
    }
}

/** Knob/wheel actions for the UI while it is visible. Media transport is handled app-wide by AppGraph. */
@Composable
private fun KnobActions(graph: AppServices, focus: KnobFocus, overlayFocus: KnobFocus, overlay: OverlayEvent?, tabs: KnobTabs) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentFocus by rememberUpdatedState(focus)
    val currentOverlayFocus by rememberUpdatedState(overlayFocus)
    val currentOverlay by rememberUpdatedState(overlay)
    LaunchedEffect(graph, lifecycle, tabs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var spinEnd: Job? = null
            try {
                graph.inputRouter.actions.collect { action ->
                    if (handleKnob(action, graph, currentFocus, currentOverlayFocus, currentOverlay, tabs)) {
                        // A fast spin: show the tab it lands on once the knob stops.
                        spinEnd?.cancel()
                        spinEnd = launch {
                            delay(tabs.windowMs)
                            tabs.flush(graph.navigator.page.value)?.let(graph.navigator::navigate)
                        }
                    }
                }
            } finally {
                // Stopped mid-spin: its flush dies here, so its tab is dropped (the next detent counts from the screen).
                tabs.cancel()
            }
        }
    }
}

/**
 * What a knob action does in the UI (REQUIREMENTS F4, owner decision 2026-11-21). While an overlay takes the knob
 * ([overlayTakesKnob]: call card, warnings off Home/Media), turn, slide up/down and push go to its buttons. Otherwise
 * at tab level turn and slide up/down switch the rail tab ([KnobTabs]) and a push on Phone, Car, Apps or Settings
 * enters the page; inside it they move the ring and open the focused item, and Back returns to tab level. Back at tab
 * level dismisses a warning, else goes up a page. A page may handle Back itself first ([KnobFocus.back]: the Media
 * page closes its playlist) or hold the knob with no ring ([KnobFocus.holdsKnob]: the Media page's open playlist, where a
 * turn walks the songs and a push plays one). Otherwise the push on Home and Media plays/pauses the music (the mapper sends
 * every knob push as [UiAction.Activate], so the page it acts on is decided here, after a fast spin is committed).
 * A push during a spin first shows the spin's tab and then acts on it (entering Phone, Car, Apps or Settings); Back and
 * Home drop the spin. Returns true when [tabs] holds a fast spin's tab for [KnobTabs.flush]. (Track keys are AppGraph's.)
 */
internal fun handleKnob(
    action: UiAction,
    graph: AppServices,
    focus: KnobFocus,
    overlayFocus: KnobFocus,
    overlay: OverlayEvent?,
    tabs: KnobTabs = KnobTabs(),
    nowMs: Long = graph.env.clock.nowMs(),
): Boolean {
    val nav = graph.navigator
    when (action) {
        UiAction.Activate -> tabs.flush(nav.page.value)?.let { target ->
            nav.navigate(target)
            // The push acts on the page the spin showed (the rail's pill is already there), never the one in between.
            when {
                overlayTakesKnob(overlay, target) -> overlayFocus.activate()
                knobEntersPage(target) -> tabs.enterOnArrival(target) // as soon as it is composed (a new focus)
                else -> graph.media.playPause()
            }
            return false
        }
        UiAction.Back, UiAction.Home -> tabs.cancel()
        else -> Unit
    }
    val page = nav.page.value
    val toOverlay = overlayTakesKnob(overlay, page)
    // Page level: the ring is on the page, or the page holds the knob by itself (the Media page's open playlist).
    val inPage = !toOverlay && (focus.inPage || focus.holdsKnob)
    fun tab(delta: Int): Boolean {
        tabs.step(page, delta, nowMs)?.let(nav::navigate)
        return tabs.spinning
    }
    when (action) {
        UiAction.Back -> when {
            !toOverlay && focus.back() -> Unit // the page's own level (the Media page's playlist back to Now playing)
            inPage -> focus.clear()
            overlay != null && overlay.dismissible -> graph.overlays.dismiss(overlay.key)
            else -> nav.back()
        }
        UiAction.Home -> nav.navigate(Page.HOME)
        UiAction.FocusPrev, UiAction.FocusNext -> {
            val delta = if (action == UiAction.FocusNext) 1 else -1
            when {
                toOverlay -> overlayFocus.move(delta)
                inPage -> focus.move(delta)
                else -> return tab(delta)
            }
        }
        UiAction.ScrollUp, UiAction.ScrollDown -> {
            val delta = if (action == UiAction.ScrollDown) 1 else -1
            when {
                toOverlay -> overlayFocus.move(delta)
                inPage -> focus.moveRow(delta)
                else -> return tab(delta)
            }
        }
        UiAction.Activate -> when {
            toOverlay -> overlayFocus.activate()
            knobEntersPage(page) || inPage -> focus.activate() // enters the page, or opens the focused item
            else -> graph.media.playPause() // Home and Media at tab level (F4)
        }
        UiAction.NextTrack, UiAction.PrevTrack, UiAction.PlayPause -> Unit
    }
    return false
}

/** The Visualizer runs only while a visualiser is on screen (the source also checks visibility/standby). */
@Composable
private fun VisualizerLease(graph: AppServices, on: Boolean) {
    DisposableEffect(on) {
        if (on) graph.visualizer.start() else graph.visualizer.stop()
        onDispose { if (on) graph.visualizer.stop() }
    }
}
