package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.NextHoursState
import dev.pampa.fluidweather.core.weather.NextHoursOutlook
import dev.pampa.fluidweather.core.weather.NextHoursWindow

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-1 · La timeline «prossime 2 ore» a passi da 5 minuti: gli stati dei passi, la finestra asciutta, il
 * riassunto per TalkBack, i buchi che fermano la timeline e la soglia dell'aptica.
 */
class NextHoursTimelineTest {

  private val now = 1_788_330_000_000L

  private fun step(lead: Int, probability: Double, rate: Double? = null, radar: Boolean = false) = ShortRangeRainStep(
    timestampMillis = now + lead * 60_000L,
    leadMinutes = lead,
    probabilityPercent = probability,
    rateMmPerHour = rate,
    rateBandMmPerHour = null,
    weights = ShortRangeSourceWeights(if (radar) 0.6 else 0.0, 0.0, if (radar) 0.4 else 1.0),
    evidence = if (radar) setOf(WeatherEvidenceType.RADAR_ESTIMATE, WeatherEvidenceType.MODEL) else setOf(WeatherEvidenceType.MODEL),
  )

  /** Una serie da 0 a 120 minuti: la probabilita' di ogni passo da [probability]. */
  private fun series(probability: (Int) -> Double): List<ShortRangeRainStep> =
    (0..120 step 5).map { step(it, probability(it)) }

  @Test
  fun `le soglie dividono asciutto, incerto e pioggia probabile`() {
    assertEquals(NextHoursState.DRY, NextHoursTimelineModel.state(RainLevels.of(0.0, null)))
    // Le soglie di tutta l'app: 25 e 60 (`RainLevels`).
    assertEquals(NextHoursState.DRY, NextHoursTimelineModel.state(RainLevels.of(24.9, null)))
    assertEquals(NextHoursState.UNCERTAIN, NextHoursTimelineModel.state(RainLevels.of(25.0, null)))
    assertEquals(NextHoursState.UNCERTAIN, NextHoursTimelineModel.state(RainLevels.of(59.9, null)))
    assertEquals(NextHoursState.WET, NextHoursTimelineModel.state(RainLevels.of(60.0, null)))
    assertEquals(NextHoursState.WET, NextHoursTimelineModel.state(RainLevels.of(100.0, null)))
  }

  @Test
  fun `tutto asciutto per due ore e' una finestra sola, lunga tutto l'orizzonte`() {
    val timeline = NextHoursTimelineModel.of(series { 10.0 })!!
    assertEquals(25, timeline.steps.size)
    assertEquals(NextHoursOutlook.ALL_DRY, timeline.outlook)
    assertEquals(0, timeline.dryWindow!!.firstIndex)
    assertEquals(24, timeline.dryWindow!!.lastIndex)
    assertEquals(120, timeline.dryWindow!!.minutes)
    assertNull(timeline.firstWetIndex)
  }

  @Test
  fun `asciutto adesso e pioggia dopo dice quando arriva`() {
    val timeline = NextHoursTimelineModel.of(series { if (it < 40) 10.0 else 80.0 })!!
    assertEquals(NextHoursOutlook.RAIN_LATER, timeline.outlook)
    assertEquals(8, timeline.firstWetIndex)
    assertEquals(now + 40 * 60_000L, timeline.steps[timeline.firstWetIndex!!].timestampMillis)
    // La finestra asciutta e' quella prima della pioggia.
    assertEquals(0, timeline.dryWindow!!.firstIndex)
    assertEquals(7, timeline.dryWindow!!.lastIndex)
  }

  @Test
  fun `piove adesso e spiove fra poco, si evidenzia la prima finestra asciutta abbastanza lunga`() {
    val timeline = NextHoursTimelineModel.of(
      series {
        when {
          it < 20 -> 85.0
          it < 35 -> 10.0 // dieci minuti asciutti (20–30): troppo pochi per uscire
          it < 50 -> 70.0
          it <= 85 -> 15.0
          else -> 60.0
        }
      },
    )!!
    assertEquals(NextHoursOutlook.DRY_WINDOW, timeline.outlook)
    val window = timeline.dryWindow!!
    assertEquals(now + 50 * 60_000L, window.startMillis)
    // Finisce quando ricomincia la pioggia, non cinque minuti prima.
    assertEquals(now + 90 * 60_000L, window.endMillis)
    assertEquals(40, window.minutes)
    assertEquals(0, timeline.firstWetIndex)
  }

  @Test
  fun `pioggia per tutte e due le ore`() {
    val timeline = NextHoursTimelineModel.of(series { 90.0 })!!
    assertEquals(NextHoursOutlook.ALL_WET, timeline.outlook)
    assertNull(timeline.dryWindow)
  }

  @Test
  fun `solo passi incerti non promettono niente`() {
    val timeline = NextHoursTimelineModel.of(series { 40.0 })!!
    assertEquals(NextHoursOutlook.UNCERTAIN, timeline.outlook)
    assertNull(timeline.dryWindow)
    assertNull(timeline.firstWetIndex)
  }

  @Test
  fun `incerto adesso e pioggia dopo, senza finestra asciutta, dice da quando piove`() {
    val timeline = NextHoursTimelineModel.of(series { if (it < 20) 40.0 else 80.0 })!!
    assertNull(timeline.dryWindow)
    assertEquals(4, timeline.firstWetIndex)
    assertEquals(NextHoursOutlook.RAIN_LATER, timeline.outlook)
  }

  @Test
  fun `pioggia adesso e poi incerto, senza finestra asciutta, dice che piove adesso`() {
    val timeline = NextHoursTimelineModel.of(series { if (it <= 30) 80.0 else 40.0 })!!
    assertNull(timeline.dryWindow)
    assertEquals(0, timeline.firstWetIndex)
    assertEquals(NextHoursOutlook.RAIN_NOW, timeline.outlook)
  }

  @Test
  fun `tutto asciutto ma per meno di due ore dichiara l'orizzonte vero`() {
    val short = NextHoursTimelineModel.of((0..60 step 5).map { step(it, 10.0) })!!
    assertEquals(NextHoursOutlook.ALL_DRY, short.outlook)
    assertEquals(60, short.horizonMinutes)
    assertFalse(short.coversFullHorizon)
    val full = NextHoursTimelineModel.of(series { 10.0 })!!
    assertEquals(120, full.horizonMinutes)
    assertTrue(full.coversFullHorizon)
  }

  @Test
  fun `un buco nei passi ferma la timeline invece di saltarlo`() {
    val steps = series { 10.0 }.filterNot { it.leadMinutes == 50 }
    val timeline = NextHoursTimelineModel.of(steps)!!
    assertEquals((0..45 step 5).toList(), timeline.steps.map { it.leadMinutes })
    // Il riassunto non promette le due ore che i dati non coprono.
    assertEquals(NextHoursOutlook.ALL_DRY, timeline.outlook)
    assertFalse(timeline.coversFullHorizon)
  }

  @Test
  fun `la timeline parte da adesso, si ferma a due ore e ha bisogno di almeno due passi`() {
    assertNull(NextHoursTimelineModel.of(emptyList()))
    assertNull(NextHoursTimelineModel.of(listOf(step(0, 10.0))))
    // Senza il passo di adesso non c'e' timeline: non si parte dal futuro facendo finta che sia ora.
    assertNull(NextHoursTimelineModel.of(series { 10.0 }.drop(1)))
    val long = (0..180 step 5).map { step(it, 10.0) }
    assertEquals(120, NextHoursTimelineModel.of(long)!!.steps.last().leadMinutes)
  }

  @Test
  fun `ogni passo porta probabilita', intensita' e se c'era il radar`() {
    val timeline = NextHoursTimelineModel.of(listOf(step(0, 72.0, rate = 1.4, radar = true), step(5, 20.0, rate = 0.0)))!!
    val first = timeline.steps[0]
    assertEquals(72.0, first.probabilityPercent, 0.0)
    assertEquals(1.4, first.rateMmPerHour!!, 0.0)
    assertEquals(NextHoursState.WET, first.state)
    assertTrue(first.radar)
    assertFalse(timeline.steps[1].radar)
  }

  @Test
  fun `l'aptica segna la soglia solo entrando o uscendo dalla finestra asciutta`() {
    val window = NextHoursWindow(firstIndex = 4, lastIndex = 9, startMillis = 0L, endMillis = 25 * 60_000L)
    assertTrue(NextHoursTimelineModel.crossesWindowEdge(3, 4, window))
    assertTrue(NextHoursTimelineModel.crossesWindowEdge(9, 10, window))
    assertTrue(NextHoursTimelineModel.crossesWindowEdge(12, 6, window))
    assertFalse(NextHoursTimelineModel.crossesWindowEdge(4, 5, window))
    assertFalse(NextHoursTimelineModel.crossesWindowEdge(1, 2, window))
    assertFalse(NextHoursTimelineModel.crossesWindowEdge(1, 2, null))
  }

  @Test
  fun `la fusione per la home va a passi da 5 minuti fino a due ore`() {
    val hours = (0..3).map { h ->
      FusedHour(
        timestampMillis = now + h * 3_600_000L,
        values = mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(80.0, emptyList())),
        kind = null,
      )
    }
    val steps = NextHoursTimelineModel.fuse(now, hours, null)
    assertEquals((0..120 step 5).toList(), steps.map { it.leadMinutes })
    val timeline = NextHoursTimelineModel.of(steps)!!
    assertEquals(NextHoursOutlook.ALL_WET, timeline.outlook)
  }
}
