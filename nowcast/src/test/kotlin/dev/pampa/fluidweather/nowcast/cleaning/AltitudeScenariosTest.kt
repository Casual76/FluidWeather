package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.nowcast.climatology.LocalPriors
import dev.pampa.fluidweather.nowcast.climatology.PooledPriors
import dev.pampa.fluidweather.nowcast.features.ContextTier
import dev.pampa.fluidweather.nowcast.features.FeatureExtractorV3
import dev.pampa.fluidweather.nowcast.learning.LearningState
import dev.pampa.fluidweather.nowcast.learning.NowcastEngine
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.TrainedNowcastV3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Le salite di tutti i giorni non sono temporali, e i temporali non sono salite. Ogni scena vive quattro giorni accanto a un
 * telefono che resta a casa: chi si muove non deve dare un'allerta in piu', ne' dire misurata una quota che non lo e'.
 *
 * E' la misura del quinto giro in piccolo, con una pressione inventata al posto di quella vera delle stazioni: se una soglia
 * qui cede, le quote si sono rotte.
 */
class AltitudeScenariosTest {
  private val start = 1_700_006_400_000L // mezzanotte
  private val home = 100.0

  /** Quota vera, chilometri da casa verso nord e verso est; [ground] se si sa il terreno; [error]: quanto sbaglia li' la posizione, se si sa. */
  private class Spot(
    val altitude: Double, val north: Double = 0.0, val east: Double = 0.0, val ground: Double? = null, val activity: ActivityKind = ActivityKind.STILL, val error: Double? = null,
  )

  /** Come un telefono vero: mai allo stesso minuto, e con posizioni che vanno dal Wi-Fi di casa alle sole celle. */
  private var untidy = false

  /** Alti e bassi di tre giorni, con dentro un fronte di sei hPa in tre ore il terzo pomeriggio. */
  private fun sea(hour: Double) = 1_012.0 + 5 * sin(hour / 11) + 1.5 * sin(hour / 3.1) - 6 * ((hour - 62) / 3).coerceIn(0.0, 1.0) + 6 * ((hour - 70) / 8).coerceIn(0.0, 1.0)

  /** I modelli vedono il fronte, un po' piu' lento di com'e'. */
  private fun forecast(sea: (Double) -> Double): (Long) -> Double? = { at -> hourOf(at).let { h -> (-2..2).map { sea(h + it) }.average() + 1.0 } }

  private fun hourOf(millis: Long) = (millis - start) / 3_600_000.0

  private fun latitude(north: Double) = 43.8 + north / 111.195
  private fun longitude(east: Double) = 11.2 + east / (111.195 * cos(Math.toRadians(43.8)))

  private class Life(val samples: List<PressureSample>, val grounds: List<GroundPoint>)

  private fun live(everyMinutes: Int, sea: (Double) -> Double, hours: Int, where: (Double) -> Spot): Life {
    val grounds = linkedMapOf<Pair<Double, Double>, GroundPoint>()
    val samples = (0..hours * 60 / everyMinutes).map { pass ->
      val hour = pass * everyMinutes / 60.0 + if (untidy) listOf(0, 3, 1, 4, 2)[pass % 5] * everyMinutes / 15.0 / 60 else 0.0
      val spot = where(hour)
      // Fermi si riusa la stessa posizione per un'ora; in giro se ne chiede una a ogni passata.
      val fix = if (spot.activity == ActivityKind.STILL) hour.toInt() else pass
      val error = spot.error ?: if (untidy) listOf(30.0, 45.0, 25.0, 220.0, 30.0, 700.0, 35.0)[fix % 7] else 30.0
      val off = if (untidy) error / 2_000 * (if (fix % 2 == 0) 1 else -1) else 0.0
      val at = start + (hour * 3_600_000).toLong()
      if (spot.ground != null) grounds.getOrPut(spot.north to spot.east) { GroundPoint(latitude(spot.north), longitude(spot.east), spot.ground, 30.0) }
      PressureSample(
        at, sea(hour) / SeaLevel.reduce(1.0, spot.altitude) + if (pass % 2 == 0) 0.03 else -0.03, SampleSource.PERIODIC,
        // La copia l'app, su ogni posizione entro trecento metri da dove la si e' misurata: anche per strada.
        altitudeMeters = home.takeIf { if (error > 300) spot.north == 0.0 && spot.east == 0.0 else hypot(spot.north + off, spot.east) <= 0.3 }, latitude = latitude(spot.north + off), longitude = longitude(spot.east),
        activity = spot.activity, activityConfidence = 85, horizontalAccuracyMeters = error,
      )
    }
    return Life(samples, grounds.values.toList())
  }

  private val pipeline = CleaningPipeline(tideEstimator = null)
  private val engine = NowcastEngine.v3()
  private val priors = LocalPriors.pooledOnly(PooledPriors.decode(TrainedNowcastV3.POOLED)!!)

  private fun Life.at(hour: Double, sea: (Double) -> Double) = pipeline.process(
    samples.filter { hourOf(it.timestampMillis) in hour - 24..hour }, referenceAltitudeMeters = home, referencePlace = 43.8 to 11.2, grounds = grounds, forecast = forecast(sea),
  )

  private fun CleaningResult.alerts(): Boolean = FeatureExtractorV3.extract(this, null, null, latest!!.timestampMillis, priors, altitudeKnown)
    ?.let { engine.evaluate(it, LearningState.EMPTY, null, ContextTier.NONE_NOCLIMA).verdict.level == AlertLevel.ALLERTA } == true

  private fun CleaningResult.overThreeHours() =
    latest!!.levelHpa - filtered.minByOrNull { abs(it.timestampMillis - (latest!!.timestampMillis - 3 * 3_600_000L)) }!!.levelHpa

  /** [worst]: quanto puo' sbagliare la variazione in tre ore rispetto al telefono rimasto a casa. */
  private fun assertHarmless(name: String, everyMinutes: Int = 15, worst: Double = 1.5, where: (Double) -> Spot) {
    for (messy in listOf(false, true)) {
      untidy = messy
      assertCalm(if (messy) "$name, come un telefono vero" else name, everyMinutes, worst, where)
    }
    untidy = false
  }

  private fun assertCalm(name: String, everyMinutes: Int, worst: Double, where: (Double) -> Spot) {
    val away = live(everyMinutes, ::sea, 96, where)
    val still = live(everyMinutes, ::sea, 96) { Spot(home, ground = home) }
    var alerts = 0
    var evaluations = 0
    for (half in 50..192) {
      val hour = half / 2.0
      val seen = away.at(hour, ::sea)
      val there = still.at(hour, ::sea)
      evaluations++
      assertEquals("$name, ora $hour: tre ore, ${seen.altitudeSource}", there.overThreeHours(), seen.overThreeHours(), worst)
      if (seen.alerts() && !there.alerts()) alerts++
      // L'ultima lettura buona: quelle in auto si scartano.
      val altitude = where(hourOf(seen.cleaned.last().timestampMillis)).altitude
      if (seen.altitudeSource == AltitudeSource.MEASURED) assertEquals("$name, ora $hour: detta misurata", altitude, seen.reductionAltitudeMeters, 15.0)
      seen.calibrationPoint?.let { assertEquals("$name, ora $hour: si tara", sea(hourOf(it.timestampMillis)), it.seaLevelPressureHpa, 0.5) }
    }
    assertTrue("$name: $alerts allerte false su $evaluations", alerts * 100 <= evaluations)
  }

  private fun office(kilometers: Double, rise: Double, floor: Double = 0.0, terrain: Boolean = true, activity: ActivityKind = ActivityKind.IN_VEHICLE): (Double) -> Spot = { hour ->
    when (hour % 24) {
      in 8.0..8.2, in 18.0..18.2 -> Spot(home + (rise + floor) / 2, kilometers / 2, activity = activity)
      in 8.2..18.0 -> Spot(home + rise + floor, kilometers, ground = (home + rise).takeIf { terrain })
      else -> Spot(home, ground = home)
    }
  }

  @Test fun `l'ufficio su o giu' per la collina, da mezzo chilometro a tre`() {
    for (kilometers in listOf(0.5, 1.0, 2.0, 3.0)) for (rise in listOf(-120.0, -80.0, -50.0, -30.0, 30.0, 50.0, 80.0, 120.0)) {
      assertHarmless("$kilometers km, $rise m", where = office(kilometers, rise))
    }
    assertHarmless("senza terreno", where = office(2.0, 80.0, terrain = false))
    assertHarmless("a piedi", where = office(2.0, 80.0, activity = ActivityKind.WALKING))
  }

  @Test fun `l'ufficio al ventesimo piano, vicino e lontano`() {
    for (kilometers in listOf(1.0, 12.0)) for (floor in listOf(15.0, 70.0)) assertHarmless("$kilometers km, $floor m sopra la strada", where = office(kilometers, 0.0, floor))
  }

  /** Si torna per una strada che passa sopra casa, e una passata cade li'; e in ufficio dopo pranzo ci sono solo le celle. */
  @Test fun `la strada di casa sale, e in ufficio a volte ci sono solo le celle`() {
    for (activity in listOf(ActivityKind.WALKING, ActivityKind.UNKNOWN)) assertHarmless("$activity") { hour ->
      when (hour % 24) {
        in 8.0..8.2 -> Spot(home - 30, 0.75, activity = activity)
        in 13.0..14.0 -> Spot(home - 60, 1.5, ground = home - 60, error = 1_600.0)
        in 8.2..18.0 -> Spot(home - 60, 1.5, ground = home - 60)
        in 18.0..18.2 -> Spot(home + 60, 0.7, activity = activity, error = 350.0)
        else -> Spot(home, ground = home)
      }
    }
  }

  /** Dalle nove alle diciannove: tre quarti d'ora di cammino, mezz'ora di sosta, un anello di venti chilometri fino a 120 metri piu' su. */
  private fun walker(rise: Double): (Double) -> Spot = { hour ->
    val minutes = (hour % 24 - 9) * 60
    if (minutes !in 0.0..<600.0) Spot(home, ground = home) else {
      val round = minutes % 75
      val done = (minutes.toInt() / 75 * 45 + minOf(round, 45.0)) / (8 * 45)
      val radius = 21.0 / (2 * PI)
      // Ogni giorno da un'altra parte.
      val from = hour.toInt() / 24 * 2 * PI / 7
      Spot(
        home + rise * sin(PI * done) * (0.55 + 0.45 * sin(2 * PI * done * 6)), radius * (cos(from) - cos(from + 2 * PI * done)), radius * (sin(from) - sin(from + 2 * PI * done)),
        activity = if (round < 45) ActivityKind.WALKING else ActivityKind.STILL,
      )
    }
  }

  @Test fun `una giornata a piedi in una citta' in collina`() {
    assertHarmless("ogni quarto d'ora", worst = 2.5, where = walker(120.0))
    assertHarmless("ogni cinque minuti", everyMinutes = 5, worst = 2.5, where = walker(120.0))
  }

  /** Il fronte del terzo pomeriggio si deve vedere: da fermi, in ufficio, col telefono in mano, e a piedi se la previsione lo sa. */
  @Test fun `un crollo vero si vede ancora`() {
    val scenes = mapOf<String, (Double) -> Spot>(
      "a casa" to { _ -> Spot(home, ground = home) },
      "in ufficio a due chilometri" to office(2.0, 80.0),
      "col telefono in mano" to { hour -> Spot(home, ground = home, activity = if ((hour * 4).toInt() % 3 == 0) ActivityKind.UNKNOWN else ActivityKind.STILL) },
      "a piedi" to walker(0.0),
    )
    for ((name, where) in scenes) {
      val fall = live(15, ::sea, 72, where).at(65.0, ::sea)
      // I modelli vedono il fronte piu' lento: chi cammina ne vede meno.
      assertTrue("$name: ${fall.overThreeHours()}", fall.overThreeHours() < if (name == "a piedi") -2.5 else -4.0)
    }
    // Chi e' fermo lo vede anche se i modelli non se lo aspettano: qui la previsione e' piatta.
    val blind = pipeline.process(
      live(15, ::sea, 65, scenes.getValue("in ufficio a due chilometri")).samples.filter { hourOf(it.timestampMillis) >= 41 }, referenceAltitudeMeters = home,
      referencePlace = 43.8 to 11.2, forecast = { 1_012.0 },
    )
    assertTrue("${blind.overThreeHours()}", blind.overThreeHours() < -4.0)
  }
}
