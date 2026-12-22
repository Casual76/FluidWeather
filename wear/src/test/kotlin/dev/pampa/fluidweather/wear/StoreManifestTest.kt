package dev.pampa.fluidweather.wear

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

/** L'artefatto di AGP include anche permessi, provider e servizi transitivi. */
class StoreManifestTest {
  private val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    .parse(File(requireNotNull(System.getProperty("merged.manifest")))).documentElement
  private val app = root.nodes("application").single()
  private val id = "dev.pampa.fluidweather" + if (System.getProperty("wear.variant") != "release") ".debug" else ""

  private fun Element.nodes(tag: String) = getElementsByTagName(tag).let { list ->
    List(list.length) { list.item(it) as Element }
  }
  private fun Element.android(name: String) = getAttribute("android:$name")
  private fun Element.name() = android("name")

  @Test fun versionAndSingleApk() {
    assertEquals(id, root.getAttribute("package"))
    assertEquals(System.getProperty("wear.phoneName"), root.android("versionName"))
    assertEquals(requireNotNull(System.getProperty("wear.phoneCode")).toInt() + 50, root.android("versionCode").toInt())
    val sdk = root.nodes("uses-sdk").single()
    assertEquals("33", sdk.android("minSdkVersion"))
    assertEquals(System.getProperty("wear.sdk"), sdk.android("targetSdkVersion"))
    assertTrue(sdk.android("targetSdkVersion").toInt() >= 35)
    assertFalse(root.hasAttribute("split"))
    assertNotEquals("true", app.android("isSplitRequired"))
    assertTrue(root.nodes("uses-split").isEmpty())
    assertEquals("SINGLE", System.getProperty("wear.outputs"))
  }

  @Test fun publisherCanReadThePhoneVersionAndWatchUsesTheSameSource() {
    val script = File("../app/build.gradle").readText()
    val code = Regex("""(?m)^\s*versionCode\s+(\d+)\s*$""").find(script)!!.groupValues[1].toInt()
    val name = Regex("""(?m)^\s*versionName\s+['"]([^'"]+)['"]\s*$""").find(script)!!.groupValues[1]
    assertEquals(code + 50, root.android("versionCode").toInt())
    assertEquals(name, root.android("versionName"))
  }

  @Test fun companionOnly() {
    val watch = root.nodes("uses-feature").single { it.name() == "android.hardware.type.watch" }
    assertNotEquals("false", watch.android("required"))
    val metadata = app.nodes("meta-data").associate { it.name() to it.android("value") }
    assertEquals("true", metadata["com.pampa.store.WEAR_APK"])
    assertEquals("false", metadata["com.google.android.wearable.standalone"])
    assertEquals("false", app.android("allowBackup"))
  }

  /** S3 · Niente passa a un orologio nuovo, nemmeno col trasferimento diretto (Android 12 e successivi). */
  @Test fun nothingLeavesTheWatchOnATransferOrABackup() {
    assertEquals("@xml/data_extraction_rules", app.android("dataExtractionRules"))
    assertEquals("le regole sono quelle del telefono", File("../app/src/main/res/xml/data_extraction_rules.xml").readText().substringAfter("-->"),
      File("src/main/res/xml/data_extraction_rules.xml").readText().substringAfter("-->"))
  }

  @Test fun minimalPermissionsAndNoInstaller() {
    val permissions = root.nodes("*").filter { it.tagName.startsWith("uses-permission") }.map { it.name() }.toSet()
    assertEquals(setOf("android.permission.VIBRATE", "android.permission.RECEIVE_BOOT_COMPLETED",
      "android.permission.USE_EXACT_ALARM", "$id.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"), permissions)
    val prefix = "android.support.wearable.complications."
    assertTrue(app.nodes("*").none {
      it.name().contains("update", ignoreCase = true) &&
        it.name() !in setOf(prefix + "ACTION_COMPLICATION_UPDATE_REQUEST", prefix + "UPDATE_PERIOD_SECONDS")
    })
    val receiver = app.nodes("receiver").single { it.name() != "androidx.profileinstaller.ProfileInstallReceiver" }
    assertEquals("dev.pampa.fluidweather.wear.ComplicationReceiver", receiver.name())
    assertEquals("false", receiver.android("exported"))
    assertEquals(setOf("BOOT_COMPLETED", "MY_PACKAGE_REPLACED", "TIME_SET", "TIMEZONE_CHANGED"),
      receiver.nodes("action").map { it.name().removePrefix("android.intent.action.") }.toSet())
    assertTrue(root.nodes("queries").isEmpty())
    assertEquals(5, app.nodes("service").size)
    assertTrue(app.nodes("property").isEmpty())
  }

  @Test fun onlyThreeComplicationProvidersWithNoPeriodicWakeup() {
    val prefix = "android.support.wearable.complications."
    val providers = app.nodes("service").filter {
      it.nodes("action").single().name() == prefix + "ACTION_COMPLICATION_UPDATE_REQUEST"
    }
    assertEquals(3, providers.size)
    val types = providers.associate {
      assertEquals("true", it.android("exported"))
      assertEquals("com.google.android.wearable.permission.BIND_COMPLICATION_PROVIDER", it.android("permission"))
      assertTrue(it.android("icon").startsWith("@drawable/"))
      assertTrue(it.android("label").startsWith("@string/"))
      val meta = it.nodes("meta-data").associate { field -> field.name() to field.android("value") }
      assertEquals("0", meta[prefix + "UPDATE_PERIOD_SECONDS"])
      it.name().substringAfterLast('.') to meta[prefix + "SUPPORTED_TYPES"]
    }
    assertEquals(mapOf(
      "CurrentComplicationService" to "SHORT_TEXT",
      "RainComplicationService" to "RANGED_VALUE,SHORT_TEXT",
      "AlertComplicationService" to "SHORT_TEXT",
    ), types)
    assertEquals(System.getProperty("wear.variant") == "debug", app.android("debuggable") == "true")
  }

  @Test fun listenersHaveSeparateFilters() {
    val services = app.nodes("service").filter { it.nodes("action").any { a ->
      a.name() == "com.google.android.gms.wearable.DATA_CHANGED"
    } }
    assertEquals(2, services.size)
    val prefixes = services.associate {
      assertEquals("true", it.android("exported"))
      val data = it.nodes("data").single()
      assertEquals("wear", data.android("scheme"))
      assertEquals("*", data.android("host"))
      val name = it.name().substringAfterLast('.')
      val exact = name == "WeatherListener"
      assertEquals("", data.android(if (exact) "pathPrefix" else "path"))
      name to data.android(if (exact) "path" else "pathPrefix")
    }
    assertEquals(mapOf("WeatherListener" to "/fluid-wear/status/meteo-dati", "WatchBridge" to "/fluid-wear/receipt/"), prefixes)
  }
}
