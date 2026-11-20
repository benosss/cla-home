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
    )
    private val signatureOnly = setOf(
        "android.permission.INJECT_EVENTS",
        "android.permission.INTERNAL_SYSTEM_WINDOW",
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
        assertEquals(setOf(".HomeActivity", ".car.StockEventsReceiver"), exported)
        // Nothing relies on the implicit export of an intent filter.
        components.filter { it.getElementsByTagName("intent-filter").length > 0 }.forEach {
            assertFalse("${it.getAttributeNS(android, "name")} must declare android:exported", it.getAttributeNS(android, "exported").isEmpty())
        }
        val listener = manifest.children("service").single { it.getAttributeNS(android, "name") == ".system.WazeNotificationListener" }
        assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", listener.getAttributeNS(android, "permission"))
    }
}
