package dev.pampa.fluidweather.wear

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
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
}
