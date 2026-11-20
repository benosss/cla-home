package app.clahome.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.clahome.core.Packages

/** One launchable app on the unit. [icon] is null for the pinned apps, which use our own line icons. */
@Immutable
internal class LaunchableApp(val packageName: String, val label: String, val icon: ImageBitmap? = null)

/**
 * What the Apps page lists (REQUIREMENTS B17): the launchable apps on the unit. The ones the owner uses are
 * pinned first in DESIGN order; everything else that has a launcher entry follows alphabetically.
 *
 * Disabled apps (the 20 `pm disable-user` bloat apps) and hidden ones (`pm hide`, e.g. ZLink today) have no
 * resolvable launcher activity, so the package manager never returns them. CarPlay is pinned anyway and shows
 * "Not enabled yet" until the deploy step unhides ZLink.
 */
internal object AppCatalog {
    val PINNED = listOf(Packages.WAZE, Packages.SPOTIFY, Packages.YT_MUSIC, Packages.ZLINK, Packages.GOOGLE_MAPS, Packages.PLAY_STORE)

    /**
     * Never listed: ourselves, the stock launcher (opening it would replace HOME; its screens are reached
     * through Car, Phone and Settings), and WhatsApp (owner decision B18: not for now).
     */
    val EXCLUDED = setOf(Packages.SELF, Packages.STOCK_LAUNCHER, "com.whatsapp", "com.whatsapp.w4b")

    /** Bound on the extra (non-pinned) apps: a 4-column grid of at most 6 rows, pinned + Settings included. */
    const val MAX_TILES = 24

    /** Pinned apps that are installed, in pinned order, then the other [installed] apps by label. */
    fun arrange(installed: List<LaunchableApp>): List<LaunchableApp> {
        val byPkg = installed.filter { it.packageName !in EXCLUDED }.associateBy { it.packageName }
        val pinned = PINNED.mapNotNull { byPkg[it] }
        val others = byPkg.values.filter { it.packageName !in PINNED }.sortedBy { it.label.lowercase() }
        return pinned + others
    }

    /** Launcher activities on the unit, one per package. Blocking binder calls: run on an IO thread. */
    fun query(pm: PackageManager, iconPx: Int): List<LaunchableApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName !in EXCLUDED }
            .map { ri ->
                val pkg = ri.activityInfo.packageName
                val icon = if (pkg in PINNED) null else runCatching { iconBitmap(ri.loadIcon(pm), iconPx) }.getOrNull()
                LaunchableApp(pkg, ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg, icon)
            }
    }

    /** Draws a launcher icon into a bounded [px]×[px] bitmap (REQUIREMENTS J4: bitmap sizes are bounded). */
    private fun iconBitmap(d: android.graphics.drawable.Drawable, px: Int): ImageBitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, px, px)
        d.draw(c)
        return bmp.asImageBitmap()
    }
}
