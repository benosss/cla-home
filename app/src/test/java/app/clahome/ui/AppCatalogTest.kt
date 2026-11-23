package app.clahome.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.view.inputmethod.InputMethod
import androidx.compose.ui.graphics.asAndroidBitmap
import app.clahome.core.CarPlayPhase
import app.clahome.core.CarPlayState
import app.clahome.core.Packages
import app.clahome.core.StockMenu
import app.clahome.ui.pages.cappedWhileMoving
import app.clahome.ui.pages.enabled
import app.clahome.ui.pages.tileKeys
import app.clahome.ui.pages.AppTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** The curated Apps page (REQUIREMENTS B17, owner decision 2026-11-21: a clean UI). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppCatalogTest {

    private val app = RuntimeEnvironment.getApplication()

    /** Every stock-ROM launcher entry seen on the unit (device evidence, 2026-11-21). */
    private val stockRom = listOf(
        "com.android.calculator2", "com.android.deskclock", "com.android.fmradio", "com.android.documentsui",
        "com.android.providers.downloads.ui", "com.android.stk", "com.android.settings", "com.android.inputmethod.latin",
        "com.mediatek.filemanager", "com.mediatek.engineermode", "com.mediatek.ygps", "com.mediatek.camera",
        "com.mediatek.callrecorder", "com.mediatek.lbs.em2.ui", "com.touchus.factorytest", "com.unibroad.voiceassistant",
        "cn.kuwo.kwmusiccar", "com.autonavi.amapauto", "com.adobe.reader", "com.example", "com.mapgoo.diruite",
        "android.ext.services",
    )

    @Test
    fun theStockRomsUtilitiesNeverShowWhetherSystemOrPreinstalled() {
        for (pkg in stockRom) {
            assertFalse("$pkg as a ROM app", AppCatalog.isListed(LaunchableApp(pkg, pkg, system = true)))
            assertFalse("$pkg preinstalled as an ordinary app", AppCatalog.isListed(LaunchableApp(pkg, pkg)))
            assertFalse("$pkg updated from Play", AppCatalog.isListed(LaunchableApp(pkg, pkg, system = true, updatedSystem = true)))
        }
    }

    @Test
    fun romAppsNeedTheAllowListButTheOwnersAppsShow() {
        // ROM apps: only the allow-list (and the pinned apps, whose tiles are fixed).
        assertFalse(AppCatalog.isListed(LaunchableApp("com.google.android.apps.photos", "Photos", system = true)))
        assertFalse("Chrome is only for the sign-in", AppCatalog.isListed(LaunchableApp("com.android.chrome", "Chrome", system = true)))
        assertTrue(AppCatalog.isListed(LaunchableApp("com.google.android.youtube", "YouTube", system = true)))
        for (pkg in AppCatalog.PINNED) assertTrue(pkg, AppCatalog.isListed(LaunchableApp(pkg, pkg, system = true)))
        // The owner's: installed from Play, or a ROM app the Play Store updated.
        assertTrue(AppCatalog.isListed(LaunchableApp("au.com.shiftyjelly.pocketcasts", "Pocket Casts")))
        assertTrue(AppCatalog.isListed(LaunchableApp("com.google.android.apps.photos", "Photos", system = true, updatedSystem = true)))
        // Never: keyboards (a setup entry), ourselves, the stock launcher, WhatsApp (B18).
        assertFalse(AppCatalog.isListed(LaunchableApp("com.touchtype.swiftkey", "SwiftKey", keyboard = true)))
        assertFalse(AppCatalog.isListed(LaunchableApp("com.google.android.inputmethod.latin", "Gboard", system = true, updatedSystem = true, keyboard = true)))
        for (pkg in AppCatalog.EXCLUDED) assertFalse(pkg, AppCatalog.isListed(LaunchableApp(pkg, pkg)))
    }

    @Test
    fun queryReadsTheFlagsAndTheKeyboardsFromThePackageManager() {
        val pm = shadowOf(app.packageManager)
        fun launcher(pkg: String, label: String, flags: Int) {
            val info = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = pkg
                    name = "$pkg.Main"
                    applicationInfo = ApplicationInfo().apply {
                        packageName = pkg
                        this.flags = flags
                    }
                }
                nonLocalizedLabel = label
            }
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), info)
        }
        launcher(Packages.WAZE, "Waze", 0)
        launcher("com.android.calculator2", "Calculator", ApplicationInfo.FLAG_SYSTEM)
        launcher("com.google.android.apps.photos", "Photos", ApplicationInfo.FLAG_SYSTEM)
        launcher("com.google.android.apps.podcasts", "Podcasts", ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)
        launcher("com.touchtype.swiftkey", "SwiftKey", 0)
        launcher("au.com.shiftyjelly.pocketcasts", "Pocket Casts", 0)
        pm.addResolveInfoForIntent(
            Intent(InputMethod.SERVICE_INTERFACE),
            ResolveInfo().apply { serviceInfo = ServiceInfo().apply { packageName = "com.touchtype.swiftkey"; name = "Ime" } },
        )

        val listed = AppCatalog.query(app.packageManager, 96)
        assertEquals(
            listOf(Packages.WAZE, "com.google.android.apps.podcasts", "au.com.shiftyjelly.pocketcasts"),
            listed.map { it.packageName },
        )
        assertNull("pinned apps use our line icons", listed.first().icon)
        assertTrue(listed.drop(1).all { it.icon != null && it.icon!!.width == 96 && it.icon!!.height == 96 })
        assertEquals(listOf("Waze", "Pocket Casts", "Podcasts"), AppCatalog.arrange(listed).map { it.label })
    }

    // ---- icons on one plate ------------------------------------------------------------------------------------

    @Test
    fun anAdaptiveIconDrawsOnlyItsForegroundOnThePlate() {
        val icon = AdaptiveIconDrawable(ColorDrawable(Color.RED), ColorDrawable(Color.WHITE))
        val bmp = AppCatalog.iconBitmap(icon, 96).asAndroidBitmap()
        // The white foreground fills the plate; the app's red background is gone.
        assertEquals(Color.WHITE, bmp.getPixel(48, 48))
        assertEquals(Color.WHITE, bmp.getPixel(2, 2))
    }

    @Test
    fun aForegroundTooDarkForThePlateKeepsItsOwnBackground() {
        val icon = AdaptiveIconDrawable(ColorDrawable(Color.RED), ColorDrawable(Color.BLACK))
        val bmp = AppCatalog.iconBitmap(icon, 96).asAndroidBitmap()
        assertEquals(Color.BLACK, bmp.getPixel(48, 48)) // drawn whole: background under foreground
        val glyph = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        assertFalse("nothing visible", AppCatalog.isReadableOnDark(glyph))
        glyph.eraseColor(Color.rgb(200, 200, 200))
        assertTrue(AppCatalog.isReadableOnDark(glyph))
        glyph.eraseColor(Color.rgb(30, 30, 40))
        assertFalse(AppCatalog.isReadableOnDark(glyph))
    }

    @Test
    fun aLegacyIconIsInsetToTheSameSizeAsTheRest() {
        val bmp = AppCatalog.iconBitmap(ColorDrawable(Color.BLUE), 96).asAndroidBitmap()
        assertEquals(Color.BLUE, bmp.getPixel(48, 48))
        assertEquals(Color.BLUE, bmp.getPixel(12, 12))
        assertEquals("an eighth of padding on each side", 0, Color.alpha(bmp.getPixel(11, 11)))
        assertEquals(0, Color.alpha(bmp.getPixel(84, 84)))
    }

    // ---- the tiles ---------------------------------------------------------------------------------------------

    @Test
    fun theTilesComeInTheOwnersOrderWithTheirAppsBeforeSettings() {
        val fake = FakeServices(app)
        val installed = listOf(
            LaunchableApp(Packages.WAZE, "Waze"),
            LaunchableApp(Packages.SPOTIFY, "Spotify"),
            LaunchableApp("au.com.shiftyjelly.pocketcasts", "Pocket Casts"),
            LaunchableApp("com.android.calculator2", "Calculator", system = true),
        )
        val tiles = appTiles(installed, turn = null, carPlay = CarPlayState(), graph = fake, context = app)
        assertEquals(
            listOf("Waze", "Spotify", "YT Music", "CarPlay", "Google Maps", "Mercedes", "Play Store", "Pocket Casts", "Settings"),
            tiles.map { it.label },
        )
        val byLabel = tiles.associateBy { it.label }
        assertTrue("CarPlay doesn't need ZLink's launcher entry (it is hidden)", byLabel.getValue("CarPlay").available)
        assertFalse("a missing pinned app stays, unavailable", byLabel.getValue("YT Music").available)
        // "Mercedes" (it was "Radio", owner decision 2026-11-21): the car's original screen, main_original.
        val mercedes = byLabel.getValue("Mercedes")
        assertTrue("the car's own screen opens while moving", mercedes.enabled(moving = true))
        mercedes.onClick()
        assertEquals(listOf(StockMenu.ORIGINAL), fake.stockCommands)
        assertTrue(byLabel.getValue("CarPlay").enabled(moving = true))
        assertFalse(byLabel.getValue("Pocket Casts").enabled(moving = true))

        val missing = appTiles(installed, null, CarPlayState(CarPlayPhase.MISSING), fake, app).first { it.label == "CarPlay" }
        assertFalse(missing.available)
        assertEquals("Not installed", missing.hint)
        assertEquals("Starting CarPlay…", carPlayStatus(CarPlayState(CarPlayPhase.STARTING)))
        assertNull(carPlayStatus(CarPlayState()))
    }

    @Test
    fun theMovingCapKeepsThePinnedTilesWithMercedesAndSettings() {
        val fake = FakeServices(app)
        val many = (1..40).map { LaunchableApp("com.owner.app$it", "App %02d".format(it)) }
        val tiles = appTiles(many, null, CarPlayState(), fake, app)
        val capped = cappedWhileMoving(tiles)
        assertEquals(AppCatalog.MAX_TILES, capped.size)
        assertEquals(tiles.take(AppCatalog.PINNED_TILES).map { it.label }, capped.take(AppCatalog.PINNED_TILES).map { it.label })
        assertEquals("Mercedes", capped[5].label)
        assertEquals("Settings", capped.last().label)
    }

    @Test
    fun gridKeysStayUniqueWhenLabelsRepeat() {
        val t = { label: String -> AppTile(label, null, fullScreen = true) {} }
        assertEquals(listOf("Radio", "Settings", "Radio#2", "Radio#3"), tileKeys(listOf(t("Radio"), t("Settings"), t("Radio"), t("Radio"))))
    }
}
