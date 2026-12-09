package dev.pampa.fluidweather.lab

import dev.antigravity.fluidengine.foundation.lab.FluidLab
import dev.antigravity.fluidengine.foundation.lab.FluidLabStore
import dev.pampa.fluidweather.feature.home.HomeLabPage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4a · Le quattro funzioni «Per te» stanno dietro il Laboratorio: spente di serie, una pagina della Home
 * ciascuna, accese e spente subito (senza riavvio).
 */
class WeatherLabPagesTest {

  @Test
  fun `le quattro funzioni sono spente di serie e ognuna ha la sua pagina`() {
    assertEquals(HomeLabPage.entries.toSet(), WeatherLabPages.byExperiment.values.toSet())
    WeatherLabPages.byExperiment.keys.forEach { experiment ->
      assertFalse(experiment.key, experiment.defaultEnabled)
      assertTrue(experiment.key, experiment in WeatherExperiments.all)
      assertTrue(experiment.key, FluidLab.isValidKey(experiment.key))
    }
  }

  @Test
  fun `accendendo una funzione la sua pagina compare, spegnendola sparisce`() = runTest {
    val lab = FluidLab(WeatherExperiments.all, FluidLabStore.inMemory())
    assertEquals(emptySet<HomeLabPage>(), WeatherLabPages.enabledNow(lab))
    assertEquals(emptySet<HomeLabPage>(), WeatherLabPages.enabled(lab).first())

    lab.setEnabled(WeatherExperiments.SourceDiary, true)
    lab.setEnabled(WeatherExperiments.ActivityWindows, true)
    assertEquals(setOf(HomeLabPage.ACTIVITIES, HomeLabPage.DIARY), WeatherLabPages.enabled(lab).first())
    assertEquals(listOf(HomeLabPage.ACTIVITIES, HomeLabPage.DIARY), WeatherLabPages.enabledNow(lab).toList())

    lab.setEnabled(WeatherExperiments.ActivityWindows, false)
    assertEquals(setOf(HomeLabPage.DIARY), WeatherLabPages.enabledNow(lab))
  }
}
