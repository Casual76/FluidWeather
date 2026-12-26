package dev.pampa.fluidweather.feature.report

import android.Manifest
import android.content.Context
import android.location.Location
import android.database.sqlite.SQLiteFullException
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.ObservationDao
import dev.pampa.fluidweather.core.data.ObservationEntity
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.ui.GlassActionTags
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.labelRes
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** N1 · «Segnala» premuto mentre si cerca la posizione la aspetta; se non arriva, la conferma lo dice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h1600dp-xhdpi")
class ReportLocationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = RuntimeEnvironment.getApplication()
  private val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
  private val rows = MutableStateFlow(emptyList<ObservationEntity>())
  /** Se c'e', la scrittura aspetta lui e poi non riesce. */
  private var broken: CompletableDeferred<Unit>? = null
  private val dao = object : ObservationDao {
    override suspend fun insert(observation: ObservationEntity): Long {
      broken?.let { it.await(); throw SQLiteFullException() }
      rows.value += observation.copy(id = 1)
      return 1
    }
    override fun changes() = rows.map { null }
    override suspend fun recent(limit: Int, untilMillis: Long) = rows.value
    override suspend fun since(sinceMillis: Long, untilMillis: Long) = rows.value
    override suspend fun delete(id: Long) = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun maxId() = 0L
    override suspend fun deleteByIds(ids: Collection<Long>) = Unit
  }

  private val saving = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val open = mutableStateOf(true)

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun fix(ageMillis: Long, now: Long = System.currentTimeMillis()) = Location(LocationManager.GPS_PROVIDER).apply {
    latitude = 43.8
    longitude = 11.2
    time = now - ageMillis
  }

  private fun shown(id: Int) = compose.onAllNodesWithText(app.getString(id), substring = true).fetchSemanticsNodes().isNotEmpty()

  private fun submit(locating: Boolean = true, send: Boolean = true, provider: LocationProvider = LocationProvider(app)) {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          if (open.value) ReportContent(ReportDependencies(ObservationRepository(dao), provider, saving))
        }
      }
    }
    advance(600)
    assertEquals("si sta ancora cercando", locating, shown(R.string.report_locating))
    if (!send) return
    sendRain()
    if (locating) assertEquals("non si salva una segnalazione senza aspettare la posizione", 0, rows.value.size)
  }

  private fun sendRain() {
    compose.onNode(hasText(app.getString(ObservedCondition.RAIN.labelRes())) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
      .performSemanticsAction(SemanticsActions.OnClick)
    advance(500)
    compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)
    advance(500)
  }

  // In queste due prove System.currentTimeMillis() nell'app segue l'orologio di Robolectric,
  // nel corpo della prova quello del computer. Diamo anche ai fix l'ora del telefono.
  @Config(instrumentedPackages = ["dev.pampa.fluidweather"])
  @Test fun unaPosizioneScadutaColFoglioApertoSiRilegge() {
    SystemClock.setCurrentTimeMillis(1_800_000_000_000L)
    submit(send = false)
    shadowOf(manager).simulateLocation(fix(0, SystemClock.uptimeMillis()))
    advance(500)
    compose.onNodeWithText(app.getString(R.string.report_phone_position, ""), substring = true).assertExists()
    SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 3_600_000L)
    val moved = fix(0, SystemClock.uptimeMillis()).apply { latitude = 0.1 }
    shadowOf(manager).setLastKnownLocation(LocationManager.GPS_PROVIDER, moved)
    sendRain()
    shadowOf(manager).simulateLocation(moved)
    advance(3_000)
    assertEquals(0.1, rows.value.single().latitude!!, 1e-6)
  }

  @Config(instrumentedPackages = ["dev.pampa.fluidweather"])
  @Test fun unAltraEIlNuovoInvioAspettanoLaStessaRicerca() {
    SystemClock.setCurrentTimeMillis(1_800_000_000_000L)
    val next = CompletableDeferred<LocationSnapshot>()
    var calls = 0
    val provider = LocationProvider(app, request = { name ->
      if (name != LocationManager.GPS_PROVIDER) null
      else if (++calls == 1) LocationSnapshot(0.0, 0.0, null, SystemClock.uptimeMillis())
      else next.await()
    })
    submit(locating = false, provider = provider)
    advance(3_000)
    assertEquals(1, calls)
    SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 3_600_000L)
    compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)
    advance(1_000)
    assertTrue(shown(R.string.report_locating))
    sendRain()
    assertEquals(2, calls)
    assertEquals(1, rows.value.size)
    next.complete(LocationSnapshot(0.1, 0.0, null, SystemClock.uptimeMillis()))
    advance(3_000)
    assertEquals(2, calls)
    assertEquals(0.1, rows.value.last().latitude!!, 1e-6)
  }

  @Test fun ilPermessoRevocatoValeGiaAllaProssimaSegnalazione() {
    submit(send = false)
    shadowOf(manager).simulateLocation(fix(0))
    advance(500)
    shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    sendRain()
    advance(3_000)
    assertNull(rows.value.single().latitude)
    assertTrue(shown(R.string.report_saved_without_place))
    compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)
    advance(1_000)
    assertTrue(shown(R.string.report_no_position))
  }

  @Test fun laSegnalazioneAspettaLaPosizione() {
    submit()
    shadowOf(manager).simulateLocation(fix(ageMillis = 0))
    advance(3_000)
    assertEquals(43.8, rows.value.single().latitude!!, 1e-6)
    assertTrue(shown(R.string.report_thanks))
  }

  /** Fra un tentativo e l'altro ci si puo' essere mossi: la posizione e' quella del tentativo riuscito. */
  @Test fun dopoUnErroreLaPosizioneSiRilegge() {
    val full = CompletableDeferred<Unit>()
    broken = full
    submit()
    shadowOf(manager).simulateLocation(fix(ageMillis = 0))
    advance(500)
    shadowOf(manager).simulateLocation(fix(ageMillis = 0).apply { latitude = 45.0 })
    full.complete(Unit)
    advance(1_000)
    assertTrue(shown(R.string.report_failed))
    broken = null
    compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)
    advance(3_000)
    assertEquals(45.0, rows.value.single().latitude!!, 1e-6)
  }

  @Test fun chiudereIlFoglioDopoSegnalaNonPerdeLaSegnalazione() {
    submit()
    open.value = false
    advance(500)
    shadowOf(manager).simulateLocation(fix(ageMillis = 0))
    advance(3_000)
    assertEquals(43.8, rows.value.single().latitude!!, 1e-6)
  }

  @Test fun chiudereIlFoglioSenzaSegnalareSmetteDiCercare() {
    submit(send = false)
    assertTrue(shadowOf(manager).getLegacyLocationRequests(LocationManager.GPS_PROVIDER).isNotEmpty())
    open.value = false
    advance(500)
    assertTrue(shadowOf(manager).getLegacyLocationRequests(LocationManager.GPS_PROVIDER).isEmpty())
    assertEquals(0, rows.value.size)
  }

  @Test fun seLaPosizioneNonArrivaLaConfermaLoDice() {
    submit()
    advance(12_000)
    assertNull(rows.value.single().latitude)
    assertTrue(shown(R.string.report_without_place))
    assertTrue(shown(R.string.report_saved_without_place))
    assertTrue("non promette quello che non e'", !shown(R.string.report_thanks))
  }

  @Test fun unaPosizioneDiOreFaNonEDoveSei() {
    shadowOf(manager).setLastKnownLocation(LocationManager.GPS_PROVIDER, fix(ageMillis = 5 * 3_600_000L))
    submit(locating = false)
    advance(12_000)
    assertNull(rows.value.single().latitude)
  }
}
