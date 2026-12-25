package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.cycle.NotificationExpiryReceiver
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Store v1.1. Anche una feature watch facoltativa renderebbe ambiguo l'APK del telefono. */
class PhoneManifestTest {
  private val document by lazy {
    DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(requireNotNull(System.getProperty("merged.manifest"))))
  }

  /** Senza queste due righe il codice compila e non fa niente: «Consenti sempre» non esiste, nessun avviso scade. */
  @Test fun backgroundLocationAndNotificationExpiryAreDeclared() {
    fun names(tag: String) = document.getElementsByTagName(tag).let { nodes ->
      (0 until nodes.length).mapNotNull { nodes.item(it).attributes.getNamedItem("android:name")?.nodeValue }
    }
    assertTrue("android.permission.ACCESS_BACKGROUND_LOCATION" in names("uses-permission"))
    assertTrue(NotificationExpiryReceiver::class.java.name in names("receiver"))
  }

  @Test fun mergedManifestHasNoWatchMarkers() {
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

  /** L'orologio c'e' solo con l'interruttore acceso: spento, nel manifesto non resta niente di Google e l'app non ne parla. */
  @Test fun theWatchIsThereOnlyWhenItIsSwitchedOn() {
    val on = System.getProperty("fluidweather.orologio").toBoolean()
    val manifest = File(requireNotNull(System.getProperty("merged.manifest"))).readText()
    assertEquals("servizi di Google nel manifesto", on, "com.google.android.gms" in manifest)
    assertEquals("il servizio del polso", on, WatchPhoneService::class.java.name in manifest)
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
    // Verso un iPhone, da Android 16 QPR2.
    assertEquals("ios", (rules.getElementsByTagName("cross-platform-transfer").item(0) as Element).getAttribute("platform"))
    for (way in listOf("cloud-backup", "device-transfer", "cross-platform-transfer")) {
      val section = rules.getElementsByTagName(way).item(0) as Element
      assertEquals("$way: niente di incluso", 0, section.getElementsByTagName("include").length)
      val excluded = section.getElementsByTagName("exclude").let { list -> List(list.length) { list.item(it) as Element } }
      assertEquals(way, everything, excluded.filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet())
    }
  }
}
