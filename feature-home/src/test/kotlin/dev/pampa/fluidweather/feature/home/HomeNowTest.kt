package dev.pampa.fluidweather.feature.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import dev.pampa.fluidweather.core.model.*
import org.junit.Assert.assertEquals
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
}
