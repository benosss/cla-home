package app.clahome.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.view.inputmethod.InputMethod
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.clahome.core.Packages

/**
 * One launchable app on the unit. [icon] is null for the pinned apps, which use our own line icons.
 * [system]: FLAG_SYSTEM (part of the ROM); [updatedSystem]: a ROM app updated from the Play Store
 * (FLAG_UPDATED_SYSTEM_APP); [keyboard]: the package provides an input method (its launcher entry is a keyboard setup).
 */
@Immutable
internal class LaunchableApp(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap? = null,
    val system: Boolean = false,
    val updatedSystem: Boolean = false,
    val keyboard: Boolean = false,
)

/**
 * What the Apps page lists (REQUIREMENTS B17; owner decision 2026-11-21: "a clean UI", no stock-ROM utilities).
 *
 * The page shows, in this order: Waze, Spotify, YT Music, CarPlay, Google Maps, Mercedes (the car's original screen,
 * owner decision 2026-11-21; it was "Radio"), Play Store, then the apps the OWNER installed, then our Settings.
 * The rule for everything else, in order:
 * 1. Never: ourselves, the stock launcher (opening it would replace HOME; its screens are reached through Car, Phone,
 *    Settings and the Mercedes tile) and WhatsApp (owner decision B18: not for now) ([EXCLUDED]).
 * 2. Always: the [PINNED] apps (their tiles are fixed; a missing one stays visible but unavailable) and the few ROM apps
 *    on the [SYSTEM_ALLOWED] list.
 * 3. Never: keyboards (their launcher entry is a setup screen).
 * 4. Never: the stock ROM's own extras, also when preinstalled as ordinary apps ([isStockRomExtra]).
 * 5. ROM apps (FLAG_SYSTEM) only through the allow-list of step 2: Calculator, Clock, FM radio, Files, SIM toolkit,
 *    Camera and the rest of the ROM's utilities never show. A ROM app the Play Store updated counts as the owner's.
 * 6. Everything else (installed by the owner) shows, by label, with its own icon drawn on our standard plate.
 *
 * This is UI only: nothing is hidden or disabled on the unit. Disabled apps (`pm disable-user`) and hidden ones
 * (`pm hide`) have no resolvable launcher activity, so the package manager never returns them; CarPlay's tile doesn't
 * depend on that (ZLink is hidden until the tile is tapped, see system/carplay).
 */
internal object AppCatalog {
    val PINNED = listOf(Packages.WAZE, Packages.SPOTIFY, Packages.YT_MUSIC, Packages.ZLINK, Packages.GOOGLE_MAPS, Packages.PLAY_STORE)

    /** The fixed tiles at the start of the page: the [PINNED] apps plus Mercedes (the car's original screen, no package). */
    const val PINNED_TILES = 7

    /**
     * Never listed (rule 1). Chrome is installed only for the Spotify sign-in (the unit's WebView is too old); the owner
     * doesn't browse on the car (car test 2026-11-23), so it has no tile.
     */
    val EXCLUDED = setOf(Packages.SELF, Packages.STOCK_LAUNCHER, "com.whatsapp", "com.whatsapp.w4b", "com.android.chrome")

    /** ROM apps that are worth a tile (rule 2). Short on purpose: an allow-list, not an ever-growing deny-list. */
    val SYSTEM_ALLOWED = setOf("com.google.android.youtube")

    /**
     * The stock ROM's extras (rule 4). The vendor preinstalls some of them as ordinary apps, so FLAG_SYSTEM alone
     * doesn't catch them: the head unit's own namespaces, AOSP's utilities, and the vendor's bundled third-party apps
     * (Kuwo music, Amap, Mapgoo tracking, Adobe Reader, a `com.example` test app).
     */
    private val STOCK_ROM_PREFIXES = listOf(
        "com.android.", "android.ext.", "com.mediatek.", "com.touchus.", "com.unibroad.", "com.zjinnova.", "com.backaudio.",
        "cn.kuwo.", "com.autonavi.", "com.mapgoo.",
    )
    private val STOCK_ROM_PACKAGES = setOf("com.example", "com.adobe.reader")

    fun isStockRomExtra(pkg: String): Boolean = pkg in STOCK_ROM_PACKAGES || STOCK_ROM_PREFIXES.any { pkg.startsWith(it) }

    /** Rules 1 to 6 for one app. */
    fun isListed(app: LaunchableApp): Boolean {
        val pkg = app.packageName
        return when {
            pkg in EXCLUDED -> false
            pkg in PINNED || pkg in SYSTEM_ALLOWED -> true
            app.keyboard -> false
            isStockRomExtra(pkg) -> false
            app.system && !app.updatedSystem -> false
            else -> true
        }
    }

    /** Bound on the tiles while moving: a 4-column grid of at most 6 rows, pinned + Settings included. */
    const val MAX_TILES = 24

    /** The listed apps: pinned ones that are installed, in pinned order, then the others by label. */
    fun arrange(installed: List<LaunchableApp>): List<LaunchableApp> {
        val byPkg = installed.filter(::isListed).associateBy { it.packageName }
        val pinned = PINNED.mapNotNull { byPkg[it] }
        val others = byPkg.values.filter { it.packageName !in PINNED }.sortedBy { it.label.lowercase() }
        return pinned + others
    }

    /**
     * Launcher activities on the unit, one per package, already filtered by [isListed] (icons are drawn only for the
     * apps that show). Blocking binder calls: run on an IO thread.
     */
    fun query(pm: PackageManager, iconPx: Int): List<LaunchableApp> {
        val keyboards = runCatching {
            pm.queryIntentServices(Intent(InputMethod.SERVICE_INTERFACE), 0).mapNotNull { it.serviceInfo?.packageName }.toSet()
        }.getOrDefault(emptySet())
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .distinctBy { it.activityInfo.packageName }
            .mapNotNull { ri ->
                val pkg = ri.activityInfo.packageName
                val flags = ri.activityInfo.applicationInfo?.flags ?: 0
                val app = LaunchableApp(
                    pkg,
                    ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg,
                    system = flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    updatedSystem = flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
                    keyboard = pkg in keyboards,
                )
                when {
                    !isListed(app) -> null
                    pkg in PINNED -> app
                    else -> LaunchableApp(
                        pkg,
                        app.label,
                        runCatching { iconBitmap(ri.loadIcon(pm), iconPx) }.getOrNull(),
                        app.system,
                        app.updatedSystem,
                        app.keyboard,
                    )
                }
            }
    }

    /**
     * Draws a launcher icon into a bounded [px]×[px] bitmap (REQUIREMENTS J4) that sits on the tile's standard plate,
     * so every owner app looks like part of one set:
     * - an adaptive icon draws only its foreground, scaled so its visible 72/108 area fills the plate (no app-specific
     *   background colour), unless that foreground is too dark to read on the dark plate; then the whole icon is drawn;
     * - any other icon is drawn inset by an eighth on each side (its own shape stays, at the same size as the rest).
     */
    fun iconBitmap(d: Drawable, px: Int): ImageBitmap {
        if (d is AdaptiveIconDrawable) {
            val fg = d.foreground
            val bleed = px / 4 // 108/72 = 1.5: the full layer is a quarter of the plate larger on each side
            if (fg != null) {
                val glyph = render(fg, px, -bleed)
                if (isReadableOnDark(glyph)) return glyph.asImageBitmap()
                glyph.recycle()
            }
            return render(d, px, -bleed).asImageBitmap()
        }
        return render(d, px, px / 8).asImageBitmap()
    }

    private fun render(d: Drawable, px: Int, inset: Int): Bitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.setBounds(inset, inset, px - inset, px - inset)
        d.draw(Canvas(bmp))
        return bmp
    }

    /**
     * True when the visible pixels of [glyph] are bright enough on the dark plate: their alpha-weighted mean luminance
     * is at least [MIN_GLYPH_LUMA]. Fully transparent glyphs count as unreadable.
     */
    fun isReadableOnDark(glyph: Bitmap): Boolean {
        val w = glyph.width
        val h = glyph.height
        val pixels = IntArray(w * h)
        glyph.getPixels(pixels, 0, w, 0, 0, w, h)
        var weight = 0.0
        var luma = 0.0
        for (p in pixels) {
            val a = Color.alpha(p) / 255.0
            if (a == 0.0) continue
            weight += a
            luma += a * (0.2126 * Color.red(p) + 0.7152 * Color.green(p) + 0.0722 * Color.blue(p)) / 255.0
        }
        return weight > 0 && luma / weight >= MIN_GLYPH_LUMA
    }

    const val MIN_GLYPH_LUMA = 0.35
}
