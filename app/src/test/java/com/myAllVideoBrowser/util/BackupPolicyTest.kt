package com.myAllVideoBrowser.util

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class BackupPolicyTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val domains = setOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref")
    private fun xml(path: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(File(main, path))
    private fun exclusions(element: Element) {
        val rules = element.getElementsByTagName("exclude")
        assertEquals(0, element.getElementsByTagName("include").length)
        assertEquals(domains, (0 until rules.length).map {
            val rule = rules.item(it) as Element
            assertEquals(".", rule.getAttribute("path")); rule.getAttribute("domain")
        }.toSet())
    }
    @Test fun manifestDisablesBackupAndReferencesBothGenerationsOfRules() {
        val app = xml("AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        val ns = "http://schemas.android.com/apk/res/android"
        assertEquals("false", app.getAttributeNS(ns, "allowBackup"))
        assertEquals("@xml/backup_rules", app.getAttributeNS(ns, "fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.getAttributeNS(ns, "dataExtractionRules"))
        assertFalse(app.hasAttributeNS(ns, "backupAgent"))
    }
    @Test fun legacyCloudAndDeviceTransferExcludeAllPrivateStorageDomains() {
        exclusions(xml("res/xml/backup_rules.xml").documentElement)
        val modern = xml("res/xml/data_extraction_rules.xml")
        listOf("cloud-backup", "device-transfer").forEach { name ->
            val transport = modern.getElementsByTagName(name)
            assertEquals(1, transport.length); exclusions(transport.item(0) as Element)
        }
    }
}
