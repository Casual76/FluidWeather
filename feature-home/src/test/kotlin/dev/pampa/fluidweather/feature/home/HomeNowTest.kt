package dev.pampa.fluidweather.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.feature.home.pages.HourlyModel
import dev.pampa.fluidweather.feature.home.pages.rememberHourlyModel
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Quello che arriva fra uno scatto dell'orologio e l'altro vale subito: la testata non passa dalla temperatura attuale a quella dell'ora. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeNowTest {
  @get:Rule val compose = createComposeRule()

  private val place = Place(id = 7, name = "Bologna", region = "Emilia-Romagna", latitude = 44.49, longitude = 11.34, zoneId = "Europe/Rome")

  /** Un meteo scaricato adesso: 5 gradi in questo momento, 9 nell'ora prevista. */
  private fun downloadedNow(): HomeUiState {
    val now = System.currentTimeMillis()
    val model = WeatherEvidence("open-meteo", WeatherEvidenceType.MODEL, precipitationState = PrecipitationState.DRY,
      sourceTimestampMillis = now - 60_000L, downloadedAtMillis = now)
    return HomeUiState(
      loading = false, latitude = 44.49, longitude = 11.34, dataAtMillis = now,
      fusedHours = listOf(FusedHour(now, mapOf(FusionVariables.TEMPERATURE to FusedValue(9.0, emptyList())), WeatherKind.CLOUDY)),
      weatherBrief = WeatherBrief(
        LocalPrecipitationAssessment(PrecipitationState.DRY, now, place, GeoPoint(44.49, 11.34), evidence = listOf(model)),
        CurrentWeatherSummary(WeatherKind.CLOUDY, 5.0, listOf(model)),
      ),
    )
  }

  @Test fun laPaginaOrarioSegueLOraEIlFusoAncheConLeStessePrevisioni() {
    val hour = 3_600_000L
    val start = System.currentTimeMillis() / hour * hour
    var clock by mutableStateOf(start)
    var zone by mutableStateOf("Etc/GMT")
    val hours = (0..3).map { FusedHour(start + it * hour, emptyMap(), null) }
    var shown: HourlyModel? = null
    compose.setContent {
      CompositionLocalProvider(LocalHomeNow provides clock) {
        shown = rememberHourlyModel(HomeUiState(fusedHours = hours, snapshotZoneId = zone))
      }
    }
    fun first() = shown!!.days.first().rows.first()
    compose.waitForIdle()
    val initial = first()
    clock += 60_000L
    compose.waitForIdle()
    assertSame(initial, first())
    clock = start + hour
    compose.waitForIdle()
    assertEquals(start + hour, first().timestampMillis)
    val label = first().hour
    zone = "Etc/GMT-3"
    compose.waitForIdle()
    assertNotEquals(label, first().hour)
  }

  /** Mezzanotte e dieci a Delhi: a Greenwich sono le 18:40, e l'ora intera di la' e' ancora ieri. */
  @Test fun laPaginaOrarioCambiaGiornoAMezzanotteAncheDoveIlFusoHaLaMezzOra() {
    val hour = 3_600_000L
    val midnight = LocalDate.of(2026, 6, 2).atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    val hours = (-2..30).map { FusedHour(midnight - hour / 2 + it * hour, emptyMap(), null) }
    var clock by mutableStateOf(midnight - 10 * 60_000L)
    var shown: HourlyModel? = null
    compose.setContent {
      CompositionLocalProvider(LocalHomeNow provides clock) {
        shown = rememberHourlyModel(HomeUiState(fusedHours = hours, snapshotZoneId = "Asia/Kolkata"))
      }
    }
    fun today() = shown!!.days.single { it.rows.any { row -> row.timestampMillis == midnight + 12 * hour + hour / 2 } }.label
    compose.waitForIdle()
    val tomorrow = today()
    clock = midnight + 10 * 60_000L
    compose.waitForIdle()
    assertNotEquals("il 2 giugno adesso e' oggi", tomorrow, today())
    fun first() = shown!!.days.first().rows.first().timestampMillis
    assertEquals("fino alla mezza vale ancora l'ora delle 23:30", midnight - hour / 2, first())
    clock = midnight + 40 * 60_000L
    compose.waitForIdle()
    assertEquals(midnight + hour / 2, first())
  }

  @Test fun `la temperatura attuale appena scaricata si vede subito`() {
    var state by mutableStateOf(downloadedNow())
    var shown: Double? = null
    compose.setContent {
      val now = rememberHomeNow(state)
      shown = state.forPlace(place.id, now).headerWeather(now).temperatureC
    }
    compose.waitForIdle()
    assertEquals("aprendo", 5.0, shown!!, 0.0)

    Thread.sleep(50)
    state = downloadedNow()
    compose.waitForIdle()
    assertEquals("dopo un aggiornamento", 5.0, shown!!, 0.0)
  }

  /** Il GPS balla di qualche metro a ogni lettura, e il riepilogo del punto nuovo arriva qualche fotogramma dopo. */
  @Test fun `un GPS che si sposta di cinque metri non toglie la temperatura attuale`() {
    val state = downloadedNow()
    val now = System.currentTimeMillis()
    fun header(latitude: Double?) = state.copy(latitude = latitude).forPlace(place.id, now).headerWeather(now).temperatureC!!
    assertEquals(5.0, header(44.490045), 0.0)
    assertEquals("a cinque chilometri e' un altro posto", 9.0, header(44.535), 0.0)
    assertEquals("senza un punto non si sa", 9.0, header(null), 0.0)
  }
}
