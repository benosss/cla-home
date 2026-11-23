package app.clahome.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards the manifest against drift (docs/REQUIREMENTS.md H8, I2, I3): the privapp whitelist matches the
 * privileged permissions exactly (a missing entry can stop an enforcing Android 9 from booting), every
 * protected permission is classified, no sharedUserId, minimal exported surface, cleartext off.
 */
class ManifestPolicyTest {

    private val android = "http://schemas.android.com/apk/res/android"

    /** Protection levels from the AOSP 9 framework manifest for every protected permission we request. */
    private val privileged = setOf(
        "android.permission.READ_LOGS",
        "android.permission.MEDIA_CONTENT_CONTROL",
        "android.permission.ACTIVITY_EMBEDDING",
        "android.permission.MANAGE_ACTIVITY_STACKS",
        "android.permission.READ_NETWORK_USAGE_HISTORY",
        "android.permission.MODIFY_PHONE_STATE",
        // CarPlay on demand: PackageManager.setApplicationHiddenSettingAsUser (ZLink) on Android 9.
        "android.permission.MANAGE_USERS",
    )
    private val signatureOnly = setOf(
        "android.permission.INJECT_EVENTS",
        "android.permission.INTERNAL_SYSTEM_WINDOW",
        // signature|preinstalled|appop|pre23|development: the platform certificate grants it, no whitelist entry.
        "android.permission.SYSTEM_ALERT_WINDOW",
    )

    /** Normal, dangerous (granted at deploy time) and our own permissions: never privileged, never whitelisted. */
    private val notPrivileged = setOf(
        "android.permission.RECORD_AUDIO",
        "android.permission.READ_PHONE_STATE",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.MODIFY_AUDIO_SETTINGS",
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE",
        "android.permission.CHANGE_WIFI_STATE",
        "android.permission.RECEIVE_BOOT_COMPLETED",
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.BLUETOOTH",
        // androidx.core's signature permission for RECEIVER_NOT_EXPORTED below API 33, declared by our own package.
        "app.clahome.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    )

    private fun parse(path: String): Element {
        val f = File(path)
        assertTrue("missing $path (cwd ${File(".").absolutePath})", f.isFile)
        return DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(f).documentElement
    }

    private fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private val manifest by lazy { parse("src/main/AndroidManifest.xml") }

    /**
     * The merged manifests, which also carry what libraries add. The debug one exists whenever these tests run
     * (processDebugMainManifest runs first); the release one once a release build has run.
     */
    private val mergedManifests: List<File> by lazy {
        listOf("debug/processDebugMainManifest", "release/processReleaseMainManifest")
            .map { File("build/intermediates/merged_manifest/$it/AndroidManifest.xml") }
            .filter { it.isFile }
    }

    @Test
    fun privappWhitelistMatchesPrivilegedPermissionsExactly() {
        val requested = manifest.children("uses-permission").map { it.getAttributeNS(android, "name") }.toSet()
        val protected = manifest.children("uses-permission")
            .filter { it.getAttributeNS("http://schemas.android.com/tools", "ignore").contains("ProtectedPermissions") }
            .map { it.getAttributeNS(android, "name") }.toSet()
        assertEquals("every protected permission must be classified here", protected, protected.filter { it in privileged || it in signatureOnly }.toSet())

        val whitelist = parse("../deploy/privapp-permissions-clahome.xml").children("privapp-permissions")
            .single().also { assertEquals("app.clahome", it.getAttribute("package")) }
            .children("permission").map { it.getAttribute("name") }.toSet()
        assertEquals(requested.filter { it in privileged }.toSet(), whitelist)
    }

    /**
     * The dangerous direction (H6, H8): a privileged permission requested by the APK but missing from the whitelist
     * makes an enforcing Android 9 throw in system_server at every boot. Every permission in the MERGED manifest
     * (libraries included) must be classified here; a privileged one must be whitelisted. An unknown one fails, so
     * a library bump that adds a permission can't ship unreviewed.
     */
    @Test
    fun mergedManifestPermissionsAreAllClassifiedAndPrivilegedOnesWhitelisted() {
        assertTrue("no merged manifest found (cwd ${File(".").absolutePath})", mergedManifests.isNotEmpty())
        val whitelist = parse("../deploy/privapp-permissions-clahome.xml").children("permission").map { it.getAttribute("name") }.toSet()
        for (file in mergedManifests) {
            val requested = parse(file.path).children("uses-permission").map { it.getAttributeNS(android, "name") }.toSet()
            val unknown = requested - privileged - signatureOnly - notPrivileged
            assertTrue("${file.path}: unclassified permissions $unknown (classify them in this test and docs/PERMISSIONS.md)", unknown.isEmpty())
            val missing = requested.filter { it in privileged } - whitelist
            assertTrue("${file.path}: privileged permissions missing from the privapp whitelist: $missing", missing.isEmpty())
        }
    }

    @Test
    fun noSharedUserIdAndCleartextIsOff() {
        assertEquals("", manifest.getAttributeNS(android, "sharedUserId"))
        val application = manifest.children("application").single()
        assertEquals("false", application.getAttributeNS(android, "usesCleartextTraffic"))
        assertEquals("false", application.getAttributeNS(android, "allowBackup"))
        assertEquals("@xml/system_network_security_config", application.getAttributeNS(android, "networkSecurityConfig"))
        val nsc = parse("src/main/res/xml/system_network_security_config.xml")
        val base = nsc.children("base-config").single()
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"))
        assertTrue(nsc.children("domain-config").isEmpty())
        assertEquals(listOf("system"), base.children("certificates").map { it.getAttribute("src") })
    }

    @Test
    fun exportedSurfaceIsMinimal() {
        val components = listOf("activity", "service", "receiver", "provider").flatMap { manifest.children(it) }
        val exported = components.filter { it.getAttributeNS(android, "exported") == "true" }
            .map { it.getAttributeNS(android, "name") }.toSet()
        assertEquals(
            setOf(".HomeActivity", ".car.StockEventsReceiver", ".car.ZlinkEventsReceiver", ".media.SpotifyCallbackActivity"),
            exported,
        )
        // SpotifyCallbackActivity is exported on purpose (2026-11-23): Chrome must deliver the clahome://callback
        // redirect of the browser sign-in (units whose system WebView is too old). Untrusted input: it acts only on
        // the pending sign-in's own state (SpotifyCallbackTest). It must stay that narrow: VIEW + BROWSABLE of
        // exactly clahome://callback, no UI, no other filter, and the sign-in screen itself stays unexported.
        val callback = manifest.children("activity").single { it.getAttributeNS(android, "name") == ".media.SpotifyCallbackActivity" }
        val filter = callback.children("intent-filter").single()
        assertEquals(listOf("android.intent.action.VIEW"), filter.children("action").map { it.getAttributeNS(android, "name") })
        assertEquals(
            setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
            filter.children("category").map { it.getAttributeNS(android, "name") }.toSet(),
        )
        val data = filter.children("data").single()
        assertEquals("clahome", data.getAttributeNS(android, "scheme"))
        assertEquals("callback", data.getAttributeNS(android, "host"))
        assertEquals("true", callback.getAttributeNS(android, "noHistory"))
        val auth = manifest.children("activity").single { it.getAttributeNS(android, "name") == ".media.SpotifyAuthActivity" }
        assertEquals("false", auth.getAttributeNS(android, "exported"))
        assertEquals(0, auth.getElementsByTagName("intent-filter").length)
        // The MCU ACC broadcasts only from senders with a platform signature permission (the stock launcher), I2.
        val mcu = manifest.children("receiver").single { it.getAttributeNS(android, "name") == ".car.StockEventsReceiver" }
        assertEquals("android.permission.INTERNAL_SYSTEM_WINDOW", mcu.getAttributeNS(android, "permission"))
        // Nothing relies on the implicit export of an intent filter.
        components.filter { it.getElementsByTagName("intent-filter").length > 0 }.forEach {
            assertFalse("${it.getAttributeNS(android, "name")} must declare android:exported", it.getAttributeNS(android, "exported").isEmpty())
        }
        val listener = manifest.children("service").single { it.getAttributeNS(android, "name") == ".system.WazeNotificationListener" }
        assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", listener.getAttributeNS(android, "permission"))
    }
}
