package dev.pampa.fluidweather.core.ui

import android.Manifest
import android.app.Application
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import dev.antigravity.fluidengine.foundation.FluidFirstUseMemory
import dev.antigravity.fluidengine.ui.fluid.LocalFluidFirstUseMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** L1 e C1 · La posizione si chiede un passo alla volta, e un rifiuto definitivo non lascia un tasto morto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocationAccessTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val fine = Manifest.permission.ACCESS_FINE_LOCATION
  private val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
  private val background = Manifest.permission.ACCESS_BACKGROUND_LOCATION
  private val app: Application = RuntimeEnvironment.getApplication()
  private val memory = FluidFirstUseMemory.inMemory()
  private val asked = mutableListOf<List<String>>()
  private val visit = mutableIntStateOf(0)

  /** Che cosa risponde Android: i permessi dati, o nessuno. */
  private var answer: (List<String>) -> List<String> = { emptyList() }
  private lateinit var state: LocationAccessState
  private lateinit var proposal: AlwaysLocationProposal

  private val registry = object : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
      override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
        val permissions = (input as Array<*>).map { it as String }
        asked += permissions
        val given = answer(permissions)
        shadowOf(app).grantPermissions(*given.toTypedArray())
        dispatchResult(code, permissions.associateWith { it in given })
      }
    }
  }

  private fun scene() {
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry, LocalFluidFirstUseMemory provides memory) {
        key(visit.intValue) {
          state = rememberLocationAccess()
          proposal = rememberAlwaysLocationProposal(state)
        }
      }
    }
    compose.waitForIdle()
  }

  private fun rationale(permission: String, shown: Boolean) =
    shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(permission, shown)

  private fun tap(action: LocationAccessState.() -> Unit) {
    compose.runOnUiThread { state.action() }
    compose.waitForIdle()
  }

  private fun openedSettings() = shadowOf(app).nextStartedActivity?.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS

  @Test fun precisaEApprossimativaSiChiedonoInsiemeELApprossimativaBasta() {
    answer = { listOf(coarse) }
    scene()
    tap { request() }
    assertEquals(listOf(listOf(fine, coarse)), asked)
    assertTrue(state.access.granted)
    assertFalse(state.access.precise)
    answer = { it }
    tap { requestPrecise() }
    assertTrue(state.access.precise)
  }

  @Test fun sempreSiChiedeDaSoloEDopoLaPosizioneNormale() {
    shadowOf(app).grantPermissions(fine, coarse)
    scene()
    assertFalse(state.access.always)
    answer = { it }
    tap { requestAlways() }
    assertEquals("insieme agli altri, da Android 11 il sistema lo ignora", listOf(listOf(background)), asked)
    assertTrue(state.access.always)
  }

  @Config(sdk = [28])
  @Test fun primaDiAndroid10LaPosizioneValeGiaAdAppChiusa() {
    shadowOf(app).grantPermissions(fine)
    scene()
    assertTrue(state.access.always)
    assertFalse(proposal.visible)
  }

  @Test fun dopoUnRifiutoDefinitivoIlTastoApreLeImpostazioni() {
    scene()
    // Primo no: Android vuole ancora spiegare, si puo' chiedere.
    rationale(fine, true)
    tap { request() }
    assertTrue(state.canAsk)
    // Secondo no: non lo mostra piu'.
    answer = { rationale(fine, false); emptyList() }
    tap { request() }
    assertFalse(state.canAsk)
    assertNull(shadowOf(app).nextStartedActivity)
    tap { request() }
    assertEquals("la domanda non riparte a vuoto", 2, asked.size)
    assertTrue(openedSettings())
    // Vale anche alla prossima visita.
    visit.intValue++
    compose.waitForIdle()
    assertFalse(state.canAsk)
  }

  @Test fun chiudereLaDomandaSenzaScegliereNonEUnRifiuto() {
    scene()
    tap { request() }
    assertTrue(state.canAsk)
    assertNull(shadowOf(app).nextStartedActivity)
    tap { request() }
    assertFalse("la seconda risposta muta e' un no", state.canAsk)
    assertTrue("e il tocco non cade nel vuoto", openedSettings())
  }

  /** Chi aveva detto «non chiedere piu'» a una versione che non lo segnava: un tocco per visita, e poi se ne va. */
  @Test fun unVecchioRifiutoDefinitivoArrivaAlleImpostazioniAlSecondoTocco() {
    scene()
    tap { request() }
    visit.intValue++
    compose.waitForIdle()
    tap { request() }
    assertEquals(2, asked.size)
    assertTrue(openedSettings())
    visit.intValue++
    compose.waitForIdle()
    tap { request() }
    assertEquals("la domanda non riparte a vuoto", 2, asked.size)
    assertTrue(openedSettings())
  }

  private fun textsFor(facts: LocationFacts): Pair<String, String> {
    var remedy = ""
    var offer = ""
    compose.setContent {
      CompositionLocalProvider(LocalFluidFirstUseMemory provides memory, LocalLocationFacts provides facts) {
        remedy = rememberLocationAccess().remedy()!!.text
        offer = alwaysLocationOffer()
      }
    }
    compose.waitForIdle()
    return remedy to offer
  }

  /** La proposta e' una sola per tutti: due o tre righe, e quello che cambia da persona a persona sta in Impostazioni. */
  private fun offerIsTrueForEveryone(offer: String) {
    assertTrue("si dice che la posizione si legge ad app chiusa: $offer", "legge la posizione anche da chiusa" in offer)
    assertTrue("e che cosa succede senza: $offer", "dopo tre ore non sanno più dove sei" in offer)
    assertFalse(offer, "località salvata" in offer || "barometro" in offer)
    assertTrue("tre righe al massimo a 360 dp: ${offer.length} caratteri", offer.length <= 150)
  }

  @Config(qualifiers = "it-rIT")
  @Test fun senzaLocalitaSalvateSiDiceCheGliAvvisiSiFermano() {
    shadowOf(app).grantPermissions(fine, coarse)
    val (remedy, offer) = textsFor(LocationFacts(savedPlace = false, barometer = true))
    assertFalse(remedy, "località salvata" in remedy)
    assertTrue(remedy, "non arrivano più" in remedy)
    assertTrue("e quanto costa: $remedy", "batteria" in remedy)
    offerIsTrueForEveryone(offer)
  }

  @Config(qualifiers = "it-rIT")
  @Test fun conUnaLocalitaSalvataSiDiceDovePassanoGliAvvisi() {
    shadowOf(app).grantPermissions(fine, coarse)
    val (remedy, offer) = textsFor(LocationFacts(savedPlace = true, barometer = true))
    assertTrue(remedy, "passano alla tua prima località salvata" in remedy)
    assertTrue(remedy, "barometro" in remedy)
    offerIsTrueForEveryone(offer)
  }

  @Config(qualifiers = "it-rIT")
  @Test fun aChiNonHaIlBarometroNonLoSiNomina() {
    shadowOf(app).grantPermissions(fine, coarse)
    val (remedy, offer) = textsFor(LocationFacts(savedPlace = true, barometer = false))
    assertFalse(remedy, "barometro" in remedy)
    offerIsTrueForEveryone(offer)
  }

  @Test fun chiRifiutaSempreTrovaLaPaginaDellAppENonLaDomanda() {
    shadowOf(app).grantPermissions(fine, coarse)
    scene()
    tap { requestAlways() }
    assertFalse(state.access.always)
    tap { requestAlways() }
    assertEquals(1, asked.size)
    assertTrue(openedSettings())
  }

  @Test fun laPropostaAChiHaGiaLAppArrivaUnaVoltaSola() {
    scene()
    assertFalse("senza posizione non c'e' niente da estendere", proposal.visible)
    shadowOf(app).grantPermissions(coarse)
    visit.intValue++
    compose.waitForIdle()
    assertTrue(proposal.visible)
    compose.runOnUiThread { proposal.answered() }
    compose.waitForIdle()
    assertFalse(proposal.visible)
    visit.intValue++
    compose.waitForIdle()
    assertFalse("chi ha detto di no non se la ritrova", proposal.visible)
  }

  @Test fun laPosizioneToltaDalleImpostazioniSiVedeAlRitorno() {
    shadowOf(app).grantPermissions(fine, coarse, background)
    scene()
    assertTrue(state.access.always)
    shadowOf(app).denyPermissions(background)
    compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
    compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
    compose.waitForIdle()
    assertFalse(state.access.always)
  }
}
