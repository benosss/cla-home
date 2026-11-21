package app.clahome.system.carplay

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import app.clahome.core.Packages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The package-manager side of CarPlay on demand: the hidden API is reached by reflection. */
@RunWith(RobolectricTestRunner::class)
class AndroidZlinkPackageTest {

    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun hidesAndUnhidesZlinkThroughTheHiddenApi() {
        val zlink = AndroidZlinkPackage(app)
        assertFalse(zlink.isInstalled())

        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = Packages.ZLINK
                applicationInfo = ApplicationInfo().apply {
                    packageName = Packages.ZLINK
                    flags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_PERSISTENT
                }
            },
        )
        assertTrue(zlink.isInstalled())
        assertEquals(false, zlink.isHidden())
        assertTrue(zlink.setHidden(true))
        assertEquals(true, zlink.isHidden())
        assertTrue("hidden packages are still found (MATCH_UNINSTALLED_PACKAGES)", zlink.isInstalled())
        assertTrue(zlink.setHidden(false))
        assertEquals(false, zlink.isHidden())
        assertTrue("asking for the state it already has is fine", zlink.setHidden(false))
    }
}
