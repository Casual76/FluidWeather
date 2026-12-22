package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.cycle.NotificationExpiryReceiver
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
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
}
