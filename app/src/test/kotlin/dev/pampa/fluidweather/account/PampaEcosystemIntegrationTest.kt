package dev.pampa.fluidweather.account

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AccountTransport
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.PampaSharedAppearance
import dev.antigravity.fluidengine.account.PlacesAccess
import dev.antigravity.fluidengine.account.PlacesResult
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.feedback.FluidFeedbackConfig
import dev.antigravity.fluidengine.feedback.FluidFeedbackDraft
import dev.antigravity.fluidengine.feedback.FluidFeedbackGitHub
import dev.antigravity.fluidengine.feedback.FluidFeedbackInfo
import dev.antigravity.fluidengine.feedback.FluidFeedbackModules
import dev.antigravity.fluidengine.feedback.FluidFeedbackText
import dev.antigravity.fluidengine.storage.EngineSharedAppearance
import java.util.ServiceLoader
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PampaEcosystemIntegrationTest {

  private val app: Application = ApplicationProvider.getApplicationContext()

  @Test
  fun `manifest declares exactly 4 ICON_SET activity-aliases with only default enabled`() {
    val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS
    val pkgInfo = if (Build.VERSION.SDK_INT >= 33) {
      app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
      @Suppress("DEPRECATION")
      app.packageManager.getPackageInfo(app.packageName, flags)
    }

    val aliases = pkgInfo.activities.orEmpty().filter {
      it.targetActivity != null && it.metaData?.getString(AccountProtocol.META_ICON_SET) != null
    }
    assertEquals(4, aliases.size)
    assertEquals(
      setOf("default", "tinted", "dark", "clear"),
      aliases.map { it.metaData.getString(AccountProtocol.META_ICON_SET) }.toSet(),
    )
    aliases.forEach { alias ->
      assertEquals("dev.pampa.fluidweather.MainActivity", alias.targetActivity)
    }
    val enabled = aliases.filter { it.enabled }
    assertEquals(1, enabled.size)
    assertEquals("default", enabled.single().metaData.getString(AccountProtocol.META_ICON_SET))

    val icons = PampaAccount.icons(app)
    assertTrue(icons.hasAliases)
    assertEquals("default", icons.currentIconSet())
  }

  @Test
  fun `ServiceLoader discovers PampaSharedAppearance automatically`() {
    val providers = ServiceLoader.load(EngineSharedAppearance::class.java).toList()
    assertTrue(
      "EngineSettingsStore relies on ServiceLoader finding PampaSharedAppearance",
      providers.any { it is PampaSharedAppearance },
    )
  }

  @Test
  fun `engine-feedback runs without engine-ink, detects local engine-diagnostics, and builds FluidWeather GitHub URL`() {
    assertFalse(FluidFeedbackModules.hasInk)
    assertTrue(FluidFeedbackModules.hasDiagnostics)

    val github = FluidFeedbackGitHub(owner = "Casual76", repo = "FluidWeather")
    val info = FluidFeedbackInfo.collect(app, FluidFeedbackConfig("FluidWeather", github = github))
    val url = FluidFeedbackText.issueUrl(
      draft = FluidFeedbackDraft(description = "Radar tile slow to appear"),
      info = info,
      github = github,
    )
    assertTrue(url.startsWith("https://github.com/Casual76/FluidWeather/issues/new?"))
    assertTrue(url.contains("FluidWeather"))
  }

  @Test
  fun `PampaAccountClient handles NoStore, SignedOut, SignedIn, PlacesAccess, and confirmed remote wipe`() = runBlocking {
    val host = StoreHost("com.pampa.store", "com.pampa.store.account", "4.0.0")
    var hasStore = false
    var signedIn = false
    var remoteExitAt: Long? = null
    var placesAccess = "not_asked"

    val transport = AccountTransport { _, method, _ ->
      val json: JsonObject = when (method) {
        AccountProtocol.METHOD_NEGOTIATE -> buildJsonObject {
          put("ok", true)
          put("protocol", AccountProtocol.PROTOCOL)
          putJsonArray("capabilities") {
            AccountProtocol.CAPABILITIES.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
          }
        }
        AccountProtocol.METHOD_APPEARANCE -> buildJsonObject {
          put("ok", true)
          put("version", 1L)
          put("followGlobal", true)
          putJsonObject("global") {}
        }
        AccountProtocol.METHOD_STATE -> buildJsonObject {
          put("ok", true)
          put("signedIn", signedIn)
          if (signedIn) {
            put("accountId", "acc-1")
            put("displayName", "Alessio")
          }
          remoteExitAt?.let { put("remoteExitAt", it) }
        }
        AccountProtocol.METHOD_PLACES_LIST -> when (placesAccess) {
          "read" -> buildJsonObject {
            put("ok", true)
            put("canWrite", false)
            putJsonArray("places") {
              add(
                buildJsonObject {
                  put("id", "home-1")
                  put("name", "Casa")
                  put("kind", "home")
                  put("lat", 43.7696)
                  put("lon", 11.2558)
                },
              )
            }
          }
          else -> buildJsonObject {
            put("ok", false)
            put("access", placesAccess)
          }
        }
        else -> buildJsonObject { put("ok", false) }
      }
      CallResult.Ok(json)
    }

    var elapsedMillis = 10_000L
    val client = PampaAccountClient(
      locate = { if (hasStore) host else null },
      transport = transport,
      elapsed = { elapsedMillis },
    )

    // 1. NoStore
    assertEquals(AccountState.NoStore, client.refresh())
    assertEquals(PlacesAccess.NO_STORE, client.placesAccess())

    // 2. Store installed, SignedOut, Places NOT_ASKED
    hasStore = true
    assertEquals(AccountState.SignedOut, client.refresh())
    assertEquals(PlacesAccess.NOT_ASKED, client.placesAccess())

    // 3. Places denied -> never nag
    placesAccess = "denied"
    assertEquals(PlacesAccess.DENIED, client.placesAccess())
    assertEquals(PlacesResult.NotAllowed, client.places())

    // 4. SignedIn + Places READ
    signedIn = true
    placesAccess = "read"
    assertTrue(client.refresh() is AccountState.SignedIn)
    assertEquals(PlacesAccess.READ, client.placesAccess())
    val placesRes = client.places() as PlacesResult.Ok
    assertEquals(1, placesRes.places.size)
    assertEquals("Casa", placesRes.places.single().name)

    // 5. Confirmed remote wipe triggers onWiped, retries if it fails once, then completes once.
    val wipeCalls = AtomicInteger(0)
    client.onWiped {
      if (wipeCalls.incrementAndGet() == 1) error("transient I/O failure")
    }
    signedIn = false
    remoteExitAt = 1_760_500_000_000L
    client.refresh()
    assertEquals(1, wipeCalls.get())
    // FW-13 (R38): refresh waits a second after the first failed handler.
    elapsedMillis += 999L
    client.refresh()
    assertEquals(1, wipeCalls.get())
    elapsedMillis += 1L
    client.refresh()
    assertEquals(2, wipeCalls.get())
    // After success even a refresh beyond the longest backoff cannot repeat the same wipe.
    elapsedMillis += 60_000L
    client.refresh()
    assertEquals(2, wipeCalls.get())
    client.close()
  }
}
