package dev.pampa.fluidweather.wear

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Store v1.1. Anche una feature watch facoltativa renderebbe ambiguo l'APK del telefono. */
class PhoneManifestTest {
  @Test fun mergedManifestHasNoWatchMarkers() {
    val manifest = File(requireNotNull(System.getProperty("merged.manifest")))
    val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
    fun exclude(tag: String, name: String) {
      val nodes = document.getElementsByTagName(tag)
      for (index in 0 until nodes.length) {
        assertNotEquals("Marcatore Wear sul telefono", name,
          nodes.item(index).attributes.getNamedItem("android:name")?.nodeValue)
      }
    }
    exclude("uses-feature", "android.hardware.type.watch")
    exclude("meta-data", "com.pampa.store.WEAR_APK")
    exclude("meta-data", "com.google.android.wearable.standalone")
  }

  /** S3 · Da Android 12 `allowBackup="false"` non ferma da solo il trasferimento a un telefono nuovo. */
  @Test fun nothingLeavesThePhoneOnATransferOrABackup() {
    val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(requireNotNull(System.getProperty("merged.manifest"))))
    val application = manifest.getElementsByTagName("application").item(0) as Element
    assertEquals("false", application.getAttribute("android:allowBackup"))
    assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
    val rules = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/data_extraction_rules.xml"))
    val everything = setOf("root", "file", "database", "sharedpref", "external",
      "device_root", "device_file", "device_database", "device_sharedpref")
    for (way in listOf("cloud-backup", "device-transfer")) {
      val section = rules.getElementsByTagName(way).item(0) as Element
      assertEquals("$way: niente di incluso", 0, section.getElementsByTagName("include").length)
      val excluded = section.getElementsByTagName("exclude").let { list -> List(list.length) { list.item(it) as Element } }
      assertEquals(way, everything, excluded.filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet())
    }
  }
}
