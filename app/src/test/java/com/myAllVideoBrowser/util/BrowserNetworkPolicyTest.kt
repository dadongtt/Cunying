package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class BrowserNetworkPolicyTest {
    @Test fun browserHttpPolicyIsWiredWithoutOverridingHttpsTrust() {
        val base = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")
        val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        val manifest = parser.parse(File(base, "AndroidManifest.xml"))
        val app = manifest.getElementsByTagName("application").item(0) as Element
        assertEquals("@xml/network_security_config", app.getAttributeNS(
            "http://schemas.android.com/apk/res/android", "networkSecurityConfig"))
        val config = parser.parse(File(base, "res/xml/network_security_config.xml"))
        val policy = config.getElementsByTagName("base-config").item(0) as Element
        assertEquals("true", policy.getAttribute("cleartextTrafficPermitted"))
        assertEquals(0, config.getElementsByTagName("trust-anchors").length)
        assertEquals(0, config.getElementsByTagName("debug-overrides").length)
    }
}
