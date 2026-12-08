package com.trainalarm.app.tracking

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Reads the source manifest (the unit test working directory is the module). */
class ManifestTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))

    private fun service(name: String): Element? =
        (0 until doc.getElementsByTagName("service").length).map { doc.getElementsByTagName("service").item(it) as Element }
            .firstOrNull { it.getAttributeNS(ns, "name") == name }

    @Test fun trackingServiceIsDeclaredAsAPrivateLocationForegroundService() {
        val s = service(".tracking.TrackingService")
        assertNotNull("TrackingService must be declared", s)
        assertEquals("false", s!!.getAttributeNS(ns, "exported"))
        assertEquals("location", s.getAttributeNS(ns, "foregroundServiceType"))
        assertEquals("false", s.getAttributeNS(ns, "stopWithTask"))
    }

    @Test fun theForegroundServicePermissionsAreDeclared() {
        val perms = (0 until doc.getElementsByTagName("uses-permission").length)
            .map { (doc.getElementsByTagName("uses-permission").item(it) as Element).getAttributeNS(ns, "name") }
        assertTrue(perms.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(perms.contains("android.permission.FOREGROUND_SERVICE_LOCATION"))
    }
}
