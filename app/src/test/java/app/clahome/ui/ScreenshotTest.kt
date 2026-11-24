package app.clahome.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.clahome.core.CallState
import app.clahome.core.Climate
import app.clahome.core.Doors
import app.clahome.ui.home.CAR_CARD_TAG
import app.clahome.core.DrivingState
import app.clahome.core.Gear
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Radar
import app.clahome.core.RelayState
import app.clahome.core.RelayStatus
import app.clahome.core.RepeatMode
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.SharedRoute
import app.clahome.core.UiAction
import app.clahome.core.WarningKind
import app.clahome.media.ArtColors
import app.clahome.media.picks.PlayingContext
import androidx.compose.ui.test.onNodeWithContentDescription
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * Every page and overlay at 1920x720 / density 240, rendered from [FakeServices], including night mode, the
 * moving lockouts, alerts and knob focus (REQUIREMENTS A13). Sample data follows DESIGN.md's mock.
 * `scripts/gradle-locked.sh recordRoborazziDebug` writes src/test/screenshots/ui/<name>.png.
 * The Send-to-CLA QR encodes a FAKE URL: the real topic must never reach a screenshot.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        fake = FakeServices(app)
        // DESIGN's mock: Ocean Static / Tidewater, deep teal and blue art, 26° outside.
        fake.mediaState.value = Samples.media.copy(
            title = "Ocean Static",
            artist = "Tidewater",
            album = "Low Tide Radio",
            art = oceanArt(),
            // Through the real clamps: a dark card tint and a glow bright enough to see (A3, D2).
            colors = ArtColors.fromSwatches(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()),
            positionUpdatedAtMs = fake.now,
            queue = listOf(QueueItem("Harbour Lights", "Tidewater"), QueueItem("Northbound", "Tidewater"), QueueItem("Salt Air", "Coastline")),
        )
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f))
    }

    private fun render(page: Page) {
        fake.navigator.navigate(page)
        compose.setContent {
            // A fixed version: the real one carries the commit count and sha, which would change Settings on every commit.
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }, LocalVersionName provides GOLDEN_VERSION) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    private fun shoot(name: String, page: Page = Page.HOME) {
        render(page)
        capture(name)
    }

    private fun knob(vararg actions: UiAction) = actions.forEach {
        fake.uiActions.tryEmit(it)
        compose.waitForIdle()
    }

    private val turn = NextTurn(Maneuver.RIGHT, "300 m", "Harbour Lane", 0)

    // ---- Home ----

    @Test fun home() = shoot("home")

    @Test
    fun homeParkedEngineOff() {
        // What this car really reports parked (2026-11-21): no fuel, range 0 even with the engine running, so the
        // odometer takes the range slot; no average speed yet ("Parked").
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, fuelL100 = null, rangeKm = null, odometerKm = 70_129L, avgSpeedKmh = null, tripTimeMin = 0))
        shoot("home_engine_off")
    }

    @Test
    fun homeNight() {
        fake.drivingState.value = DrivingState(night = true)
        shoot("home_night")
    }

    @Test
    fun homeNightNothingPlaying() {
        fake.mediaState.value = null
        fake.drivingState.value = DrivingState(night = true)
        shoot("home_night_empty")
    }

    @Test
    fun homeMovingNothingPlaying() {
        fake.mediaState.value = null
        fake.drivingState.value = DrivingState(speedKmh = 48, moving = true)
        shoot("home_moving_empty")
    }

    @Test
    fun homeContinuedFromIphone() {
        fake.mediaState.value = fake.mediaState.value!!.copy(handoffNoticeUntilMs = fake.now + 3_000)
        shoot("home_handoff")
    }

    /** The car card alone, with [doors] open (round 3 option C: every open-face layout gets a golden). */
    private fun carCard(name: String, doors: Doors) {
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, doors = doors))
        render(Page.HOME)
        compose.onNodeWithTag(CAR_CARD_TAG).captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    @Test fun carCardPassengerDoor() = carCard("car_card_passenger_door", Doors(frontLeft = true))

    @Test fun carCardBoot() = carCard("car_card_boot", Doors(boot = true))

    @Test fun carCardBonnet() = carCard("car_card_bonnet", Doors(bonnet = true))

    @Test fun carCardTwoDoors() = carCard("car_card_two_doors", Doors(frontRight = true, rearLeft = true))

    @Test fun carCardBootAndTwoDoors() = carCard("car_card_boot_two_doors", Doors(frontRight = true, rearLeft = true, boot = true))

    @Test
    fun homeDoorOpenParked() {
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, doors = Doors(frontRight = true)))
        shoot("home_door_open")
    }

    @Test
    fun homeWarningDismissedStaysAmber() {
        fake.overlays.post(OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on", "The engine is off"))
        render(Page.HOME)
        knob(UiAction.Back)
        capture("home_warning_dismissed")
    }

    // ---- Pages ----

    @Test
    fun mediaNowPlaying() {
        // Mock-up b.html: no source label, "From Drive Home", the side card on Playlists.
        fake.mediaState.value = fake.mediaState.value!!.copy(shuffle = false, repeat = RepeatMode.OFF, liked = true)
        fake.picks.playingContext.value = PlayingContext(FakeMusicPicks.DRIVE_HOME.uri, null, "Ocean Static")
        render(Page.MEDIA)
        compose.onNodeWithText("Playlists").performClick()
        capture("media_now_playing")
    }

    @Test
    fun mediaNowPlayingWithATurn() {
        fake.turn.value = turn
        shoot("media_turn", Page.MEDIA)
    }

    /** Mock-up a.html: Slow Burn playing from Drive Home, opened from its Home cover. */
    private fun shootPlaylist(name: String) {
        fake.turn.value = turn
        fake.mediaState.value = fake.mediaState.value!!.copy(
            title = "Slow Burn",
            artist = "Amber Fields",
            album = "Low Tide Radio",
            art = emberArt(),
            colors = ArtColors.fromSwatches(0xFFF59E3A.toInt(), 0xFFC2410C.toInt()),
            shuffle = false,
            repeat = RepeatMode.OFF,
        )
        fake.picks.playingContext.value = PlayingContext(FakeMusicPicks.DRIVE_HOME.uri, "spotify:track:s2", "Slow Burn")
        render(Page.HOME)
        compose.onNodeWithText("Playlists").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Open playlist Drive Home").performClick()
        compose.waitForIdle()
        capture(name)
    }

    @Test fun mediaPlaylist() = shootPlaylist("media_playlist")

    @Test
    fun mediaPlaylistMoving() {
        fake.drivingState.value = DrivingState(speedKmh = 64, moving = true)
        shootPlaylist("media_playlist_moving")
    }

    @Test
    fun mediaPlaylistNight() {
        fake.drivingState.value = DrivingState(night = true)
        shootPlaylist("media_playlist_night")
    }

    @Test
    fun mediaMoving() {
        fake.drivingState.value = DrivingState(speedKmh = 64, moving = true)
        shoot("media_moving", Page.MEDIA)
    }

    @Test
    fun mediaNight() {
        fake.drivingState.value = DrivingState(night = true)
        shoot("media_night", Page.MEDIA)
    }

    @Test
    fun mediaBluetoothFromThePhone() {
        // The phone's Bluetooth audio via the stock BT module (D5/B10): the Bluetooth source is active, no times.
        fake.mediaState.value = fake.mediaState.value!!.copy(
            appPackage = Packages.BT_AUDIO,
            appLabel = "Bluetooth",
            durationMs = 0L,
            positionMs = 0L,
            queue = emptyList(),
            shuffle = null,
            repeat = null,
            liked = null,
        )
        shoot("media_bluetooth", Page.MEDIA)
    }

    @Test
    fun mediaNothingPlaying() {
        fake.mediaState.value = null
        shoot("media_empty", Page.MEDIA)
    }

    @Test
    fun phone() {
        fake.turn.value = turn
        shoot("phone", Page.PHONE)
    }

    @Test
    fun phoneDuringCall() {
        fake.call.value = CallState.Active("Alex Morgan", "+44 7700 900123", sinceMs = fake.now - 95_000)
        shoot("phone_active_call", Page.PHONE)
    }

    @Test
    fun phoneWhileMoving() {
        // A12: the stock phone screen (dialpad, contacts) opens when parked or during a call; labelled call buttons.
        fake.drivingState.value = DrivingState(speedKmh = 40, moving = true)
        shoot("phone_moving", Page.PHONE)
    }

    @Test
    fun phoneIncomingCallWithKnobFocus() {
        fake.call.value = Samples.incomingCall
        fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
        render(Page.PHONE) // the ringing call puts the knob in the page, on Answer (the driver's side)
        capture("phone_incoming_focus")
    }

    @Test
    fun car() {
        fake.turn.value = turn
        fake.withCar(
            Samples.carParked.copy(
                outsideTempC = 26f,
                doors = Doors(frontRight = true, boot = true),
                gear = Gear.R,
                radar = Radar(12, 12, 12, 12, rearLeft = 5, rearLeftMid = 2, rearRightMid = 4, rearRight = 12),
            ),
        )
        shoot("car", Page.CAR)
    }

    @Test
    fun homeCarDataStale() {
        // E6: the log went quiet. The pill says so and the last values are dimmed; the climate is off (B7).
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, stale = true, climate = Samples.carParked.climate!!.copy(on = false)))
        shoot("home_stale")
    }

    @Test
    fun carDataStale() {
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, stale = true, climate = Samples.carParked.climate!!.copy(on = false)))
        shoot("car_stale", Page.CAR)
    }

    @Test
    fun carAllClosedNight() {
        fake.drivingState.value = DrivingState(night = true)
        shoot("car_closed_night", Page.CAR)
    }

    @Test
    fun carKnobFocus() {
        render(Page.CAR)
        knob(UiAction.Activate) // enters the page: Original screen, the only action (no cameras on this car)
        capture("car_focus")
    }

    @Test
    fun carEngineOff() {
        // What this car really reports (2026-11-21): range 0 even at 702 rpm (no Range cell), the odometer, no
        // average speed yet ("Parked"), no trip yet.
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, rangeKm = null, rpm = 702, odometerKm = 70_129L, avgSpeedKmh = null, tripTimeMin = 0))
        shoot("car_engine_off", Page.CAR)
    }

    @Test
    fun apps() {
        installApps()
        shoot("apps", Page.APPS)
    }

    @Test
    fun appsWhileMoving() {
        installApps()
        fake.turn.value = turn
        fake.drivingState.value = DrivingState(speedKmh = 48, moving = true)
        render(Page.APPS)
        knob(UiAction.Activate, UiAction.FocusNext) // enters on Waze, then Spotify: locked
        capture("apps_moving")
    }

    @Test
    fun appsWithOwnerApps() {
        // The owner's own apps keep their icons, drawn on one standard plate (AppCatalog.iconBitmap): an adaptive icon
        // loses its own background, a legacy one keeps its shape at the same size. ROM utilities never show.
        installApps()
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        val glyph = Bitmap.createBitmap(108, 108, Bitmap.Config.ARGB_8888).also { b ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 7f }
            Canvas(b).apply { drawCircle(54f, 54f, 22f, p); drawCircle(54f, 54f, 8f, p) }
        }
        val res = RuntimeEnvironment.getApplication().resources
        val adaptive = android.graphics.drawable.AdaptiveIconDrawable(
            android.graphics.drawable.ColorDrawable(0xFFF43E37.toInt()),
            android.graphics.drawable.BitmapDrawable(res, glyph),
        )
        val legacy = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            c.drawCircle(48f, 48f, 46f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2563EB.toInt() })
            c.drawCircle(48f, 48f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() })
        }
        listOf(
            Triple("au.com.shiftyjelly.pocketcasts", "Pocket Casts", adaptive),
            Triple("com.owner.weather", "Weather", android.graphics.drawable.BitmapDrawable(res, legacy)),
            Triple("com.android.calculator2", "Calculator", android.graphics.drawable.ColorDrawable(0xFF888888.toInt())),
        ).forEach { (pkg, label, icon) ->
            val info = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = pkg
                    name = "$pkg.Main"
                    applicationInfo = ApplicationInfo().apply {
                        packageName = pkg
                        flags = if (pkg.startsWith("com.android.")) ApplicationInfo.FLAG_SYSTEM else 0
                    }
                }
                nonLocalizedLabel = label
            }
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), info)
            pm.setUnbadgedApplicationIcon(pkg, icon)
        }
        shoot("apps_owner_apps", Page.APPS)
    }

    @Test
    fun settings() {
        fake.lastRoute.value = SharedRoute("Harbour Lane Market", fake.now - 300_000)
        shoot("settings", Page.SETTINGS)
    }

    @Test
    fun settingsSetupCode() {
        fake.relayStatus.value = RelayStatus(RelayState.LISTENING)
        render(Page.SETTINGS)
        compose.onNodeWithText("Show setup code").performClick()
        capture("settings_setup_code")
    }

    @Test
    fun settingsWhileMoving() {
        // A12: the rows that open the full-screen stock settings, the Waze strategy and the allowance lock.
        fake.drivingState.value = DrivingState(speedKmh = 48, moving = true, speedSource = app.clahome.core.SpeedSource.CAN)
        shoot("settings_moving", Page.SETTINGS)
    }

    @Test
    fun settingsRelayDisabled() {
        fake.publishUrl = null
        fake.relayStatus.value = RelayStatus(RelayState.DISABLED)
        shoot("settings_relay_disabled", Page.SETTINGS)
    }

    @Test
    fun settingsDataAllowanceExceeded() {
        fake.dataUsageState.value = fake.dataUsageState.value!!.copy(usedBytes = 10_600_000_000L)
        shoot("settings_data_exceeded", Page.SETTINGS)
    }

    @Test fun spotifyAccount() = shoot("spotify_account", Page.SPOTIFY_SIGN_IN)

    /** Two people's accounts: hers is linked to her phone, and his phone (connected) can be linked to hers. */
    @Test
    fun spotifyAccountsPickedByThePhone() {
        (fake.spotify.accounts as kotlinx.coroutines.flow.MutableStateFlow<List<app.clahome.core.SpotifyAccount>>).value = listOf(
            app.clahome.core.SpotifyAccount("owner", "Bhavish", listOf("iPhone"), isActive = true),
            app.clahome.core.SpotifyAccount("partner", "Priya", listOf("Priya's iPhone"), isActive = false),
        )
        shoot("spotify_accounts", Page.SPOTIFY_SIGN_IN)
    }

    @Test
    fun spotifyAccountSignedOutMoving() {
        (fake.spotify.isSignedIn as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = false
        fake.drivingState.value = DrivingState(speedKmh = 30, moving = true)
        shoot("spotify_account_moving", Page.SPOTIFY_SIGN_IN)
    }

    // ---- Overlays ----

    @Test
    fun safetyAlertWhileMoving() {
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, doors = Doors(rearLeft = true), handbrake = false, speedKmh = 32))
        fake.drivingState.value = DrivingState(speedKmh = 32, moving = true)
        fake.overlays.post(OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT), 32))
        shoot("overlay_safety")
    }

    @Test
    fun incomingCall() {
        fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
        shoot("overlay_call")
    }

    @Test
    fun activeCallOnTheMediaPage() {
        // The compact banner has no knob buttons, and Now playing is at tab level (push = play/pause): no ring.
        fake.overlays.post(OverlayEvent.Call(CallState.Active("Alex Morgan", "+44 7700 900123", sinceMs = fake.now - 95_000)))
        shoot("overlay_call_active", Page.MEDIA)
    }

    @Test
    fun lowTyreWarning() {
        fake.overlays.post(OverlayEvent.Warning("tyre", WarningKind.LOW_TYRE, "Low tyre pressure", "Front right 1.8 bar"))
        shoot("overlay_warning")
    }

    @Test
    fun lowTyreWarningOnAPageWithoutTheMap() {
        // No map on the Car page: the alert is centred on the whole screen.
        fake.overlays.post(OverlayEvent.Warning("tyre", WarningKind.LOW_TYRE, "Low tyre pressure", "Front right 1.8 bar"))
        shoot("overlay_warning_car", Page.CAR)
    }

    @Test
    fun climateFeedback() {
        fake.overlays.post(OverlayEvent.ClimateFeedback(Climate(21.5f, 22f, fan = 4, auto = true, ac = true, recirc = false, defrost = false)))
        shoot("overlay_climate")
    }

    @Test
    fun climateOffFeedback() {
        fake.overlays.post(OverlayEvent.ClimateFeedback(Climate(21.5f, 22f, fan = 0, auto = false, ac = false, recirc = false, defrost = false, on = false)))
        shoot("overlay_climate_off")
    }

    @Test
    fun volumeFeedback() {
        fake.overlays.post(OverlayEvent.VolumeFeedback(level = 18, max = 30, muted = false))
        shoot("overlay_volume")
    }

    @Test
    fun routeFromIphone() {
        fake.lastRoute.value = SharedRoute("Harbour Lane Market", fake.now - 500)
        shoot("overlay_route")
    }

    @Test
    fun overlayOnCarPageNight() {
        fake.drivingState.value = DrivingState(night = true)
        fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
        shoot("overlay_call_night", Page.CAR)
    }

    private fun installApps() {
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        // ZLink (CarPlay) hidden, as deploy/install.sh leaves it: no launcher entry, and its tile is still there.
        listOf(Packages.WAZE, Packages.SPOTIFY, Packages.YT_MUSIC, Packages.GOOGLE_MAPS, Packages.PLAY_STORE).forEach { pkg ->
            val info = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = pkg
                    name = "$pkg.Main"
                    applicationInfo = ApplicationInfo().apply { packageName = pkg }
                }
                nonLocalizedLabel = pkg
            }
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), info)
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), info)
        }
    }

    /** A stand-in album cover: an amber gradient (the mock-up's Slow Burn). */
    private fun emberArt() = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).also { bmp ->
        val p = Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, 120f, 300f, intArrayOf(0xFFF59E3A.toInt(), 0xFFC2410C.toInt()), null, Shader.TileMode.CLAMP)
        }
        Canvas(bmp).drawRect(0f, 0f, 300f, 300f, p)
    }.asImageBitmap()

    /** A stand-in album cover: deep teal water with a pale sun. */
    private fun oceanArt() = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        c.drawColor(0xFF0B3A4A.toInt())
        val sea = Paint().apply {
            shader = android.graphics.LinearGradient(0f, 300f, 0f, 600f, intArrayOf(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()), null, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 330f, 600f, 600f, sea)
        val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(420f, 230f, 110f, intArrayOf(0xFFF6E7C1.toInt(), 0x00F6E7C1), null, Shader.TileMode.CLAMP)
        }
        c.drawCircle(420f, 230f, 110f, sun)
        val line = Paint().apply { color = 0x55FFFFFF }
        for (i in 0 until 6) c.drawRect(60f + i * 70f, 360f + i * 38f, 300f + i * 40f, 364f + i * 38f, line)
    }.asImageBitmap()

    private companion object {
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time

        /** The version Settings shows in the goldens (the build's own changes with every commit). */
        const val GOLDEN_VERSION = "0.1.0-00000000"
    }
}
