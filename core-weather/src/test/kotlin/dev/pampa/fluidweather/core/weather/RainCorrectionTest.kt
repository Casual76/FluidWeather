package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.radar.Eta
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.Motion
import dev.pampa.fluidweather.core.weather.radar.NearestEcho
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Radar e barometro correggono la pioggia delle prossime ore in un posto solo, l'istantanea: chi la legge trova lo stesso
 * numero, chi la scrive non ne perde un pezzo, e quando scade tornano per tutti i modelli.
 */
class RainCorrectionTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val midnight = LocalDate.of(2026, 7, 10).atStartOfDay(rome).toInstant().toEpochMilli()
  private val point = GeoPoint(43.77, 11.25)
  private fun at(h: Int, minute: Int = 0) = midnight + h * hour + minute * 60_000L

  private fun fused(h: Int, pop: Double?, mm: Double?, kind: WeatherKind = WeatherKind.CLOUDY) = FusedHour(at(h), buildMap {
    put(FusionVariables.TEMPERATURE, FusedValue(20.0, emptyList()))
    pop?.let { put(FusionVariables.PRECIP_PROBABILITY, FusedValue(it, listOf(Contribution("open-meteo", 1.0, it)))) }
    mm?.let { put(FusionVariables.PRECIPITATION, FusedValue(it, emptyList())) }
  }, kind)

  /** I modelli: 80% e una pioggia leggera dalle 15 alle 21. */
  private val rainy = (0..40).map { h -> if (h in 15..20) fused(h, 80.0, 0.3) else fused(h, 5.0, 0.0) }
  private fun snapshot(now: Long, hours: List<FusedHour> = rainy, at: GeoPoint = point) = WeatherSnapshot(WeatherSnapshot.GPS_KEY, at.latitude, at.longitude,
    now, emptyList(), FusedForecast(hours, emptyMap()), null, zoneId = rome.id)

  private fun verdict(p: Double) = NowcastVerdict(listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, p, p, p, emptyList()) }, AlertLevel.QUIETE)
  private fun radar(now: Long, dbz: Int, eta: Eta? = null, motion: Motion? = null) = RadarReading(
    frameTimeMillis = now - 5 * 60_000L, frameAgeMin = 5, boxKm = 30, atPointDbz = dbz, nearest = if (dbz > 0) NearestEcho(0.0, 0, dbz) else null, searchedKm = 30.0,
    areaRainingPct = if (dbz > 0) 60 else 0, maxDbz = dbz, trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0, motion = motion, eta = eta,
    nowcastAtPoint = emptyList(), coverage = 1.0, confidence = 0.9, notes = emptyList(), geographicCoverage = GeographicCoverage.SUPPORTED, complete = true)

  private fun List<FusedHour>.pop(h: Int) = first { it.timestampMillis == at(h) }.values[FusionVariables.PRECIP_PROBABILITY]?.value

  @Test
  fun `le ore e il grafico hanno la stessa percentuale e lo stesso livello, a ogni minuto in cui la correzione vale`() {
    val written = at(14, 5)
    val corrections = listOf(
      RainCorrection(written, point).withBarometer(written, verdict(0.10), 24.0),
      RainCorrection(written, point).withRadar(written, radar(written, 0)),
      RainCorrection(written, point).withRadar(written, radar(written, 32)).withBarometer(written, verdict(0.8), 24.0),
    )
    for (rain in corrections) {
      val snapshot = snapshot(written).copy(rain = rain)
      for (minutes in listOf(0, 7, 25, 44)) {
        val now = written + minutes * 60_000L
        val hours = snapshot.hoursAt(now)
        val chart = snapshot.nextHoursAt(now)!!
        assertTrue(chart.coversFullHorizon)
        chart.steps.groupBy { it.hourMillis!! }.forEach { (start, steps) ->
          val own = hours.first { it.timestampMillis == start }
          val where = "${rain.radar?.atPointDbz} +$minutes min, ore ${(start - midnight) / hour}"
          assertEquals(where, own.values.getValue(FusionVariables.PRECIP_PROBABILITY).value, steps.maxOf { it.probabilityPercent }, 1e-9)
          assertEquals(where, NextHoursTimelineModel.state(own.rainLevel), steps.first().state)
        }
        assertEquals("i numeri non cambiano mentre li si guarda", snapshot.hoursAt(written).pop(15), hours.pop(15))
      }
    }
    // Il barometro ha davvero spostato qualcosa, e i modelli restano scritti accanto.
    val lowered = snapshot(written).copy(rain = corrections[0]).hoursAt(written).first { it.timestampMillis == at(15) }
    assertTrue("${lowered.values}", lowered.values.getValue(FusionVariables.PRECIP_PROBABILITY).value < 60.0)
    assertEquals(RainLevel.LIKELY, lowered.modelRainLevel)
    assertEquals(80.0, lowered.values.getValue(FusionVariables.PRECIP_PROBABILITY).contributions.single().value, 0.0)
  }

  @Test
  fun `scaduta la correzione valgono per tutti i modelli`() {
    val written = at(14, 5)
    val snapshot = snapshot(written).copy(rain = RainCorrection(written, point).withBarometer(written, verdict(0.10), 24.0))
    val expired = written + RainCorrection.VALID_MILLIS
    assertNotEquals(80.0, snapshot.hoursAt(expired - 1).pop(15)!!, 1.0)
    assertEquals(rainy, snapshot.hoursAt(expired))
    assertEquals(80.0, snapshot.nextHoursAt(expired)!!.steps.first { it.timestampMillis == at(15) }.probabilityPercent, 0.0)
  }

  @Test
  fun `il passaggio visto dal radar divide l'ora, ma l'ora resta una`() {
    val now = at(14, 5)
    val moving = Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0)
    val arriving = radar(now, 0, eta = Eta(arrivesInMin = 40, expectedDbz = 35, endsInMin = null, horizonMin = 60), motion = moving)
    val snapshot = snapshot(now, (0..40).map { fused(it, 40.0, 0.1) }).copy(rain = RainCorrection(now, point).withRadar(now, arriving))
    val chart = snapshot.nextHoursAt(now)!!
    val arrival = chart.blocks.map { chart.steps[it.first].timestampMillis }[1]
    assertEquals(at(14, 40), arrival)
    val before = chart.steps.first().probabilityPercent
    val after = chart.steps.first { it.timestampMillis == arrival }.probabilityPercent
    assertTrue("$before $after", before < after)
    assertEquals(after, snapshot.hoursAt(now).pop(14)!!, 1e-9)
  }

  @Test
  fun `se piove e i modelli non lo sanno l'icona dell'ora segue il radar`() {
    val now = at(14, 5)
    val dry = (0..40).map { fused(it, 5.0, 0.0, WeatherKind.PARTLY_CLOUDY) }
    val hours = snapshot(now, dry).copy(rain = RainCorrection(now, point).withRadar(now, radar(now, 40))).hoursAt(now)
    assertEquals(RainLevel.LIKELY, hours[14].rainLevel)
    assertEquals(WeatherKind.RAIN, hours[14].kind)
    assertEquals(WeatherKind.PARTLY_CLOUDY, hours[18].kind)
    // Piu' avanti il radar pesa poco: nessuna ora e' «probabile» con una percentuale da asciutto.
    val shown = hours.filter { it.rainLevel == RainLevel.LIKELY }.map { it.values.getValue(FusionVariables.PRECIP_PROBABILITY).value }
    assertTrue("$shown", shown.all { it >= RainLevels.POSSIBLE_PERCENT })
    // Il barometro abbassa le percentuali, non cambia il cielo dei modelli.
    val calm = snapshot(now).copy(rain = RainCorrection(now, point).withBarometer(now, verdict(0.1), 24.0)).hoursAt(now)
    assertEquals(rainy.map { it.kind }, calm.map { it.kind })
  }

  @Test
  fun `la correzione sta sul disco, resta sul giro dopo e non segue il telefono in un altro posto`() = runTest {
    val directory = Files.createTempDirectory("istantanee").toFile()
    val store = WeatherSnapshotStore(directory)
    val now = at(14, 5)
    assertNull("senza istantanea non c'e' niente da correggere", store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.1), 24.0) })
    store.write(snapshot(now))
    val corrected = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.1), 24.0) }!!
    assertEquals(corrected, store.read(WeatherSnapshot.GPS_KEY))
    val shown = corrected.hoursAt(now).pop(15)!!
    // Un altro processo la ritrova uguale.
    assertEquals(shown, WeatherSnapshotStore(directory).read(WeatherSnapshot.GPS_KEY)!!.hoursAt(now).pop(15)!!, 1e-9)
    // Un giro nuovo dei modelli esce gia' corretto.
    val next = store.write(snapshot(now + 60_000L, rainy.map { it.copy(kind = WeatherKind.PARTLY_CLOUDY) }))
    assertEquals(shown, next.hoursAt(now + 60_000L).pop(15)!!, 1e-9)
    // A dieci chilometri no: ne' subito ne' rileggendo il file.
    val elsewhere = GeoPoint(43.86, 11.25)
    assertNull(store.write(snapshot(now, at = elsewhere)).rain)
    assertNull(WeatherSnapshotStore(directory).read(WeatherSnapshot.GPS_KEY)!!.rain)
    assertNull(store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.1), 24.0) }!!.rain)
    store.clear()
    assertTrue("con «cancella tutto» sparisce anche lei", directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `radar e barometro si aggiungono, nessuno cancella l'altro`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
    val now = at(14, 5)
    store.write(snapshot(now))
    store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withRadar(now, radar(now, 32)) }
    val both = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now + 60_000L, verdict(0.9), 24.0) }!!.rain!!
    assertNotNull(both.radar)
    assertNotNull(both.verdict)
    // Mezz'ora dopo il fotogramma e' vecchio, e una lettura nuova del radar lascia il verdetto.
    val later = both.withBarometer(now + 30 * 60_000L, verdict(0.9), 24.0)
    assertNull(later.radar)
    assertNotNull(later.withRadar(now + 31 * 60_000L, radar(now + 31 * 60_000L, 0)).verdict)
    assertNull("un verdetto scaduto non torna col radar", both.withRadar(now + 50 * 60_000L, radar(now + 50 * 60_000L, 0)).verdict)
  }

  @Test
  fun `cio' che si e' letto col telefono avanti non vale quando torna l'ora giusta`() {
    val now = at(14, 5)
    val tomorrow = now + 24 * hour
    val ahead = RainCorrection(tomorrow, point).withBarometer(tomorrow, verdict(0.9), 24.0)
    assertEquals(rainy, snapshot(now).copy(rain = ahead).hoursAt(now))
    assertNull("il verdetto di domani non rientra col radar di adesso", ahead.withRadar(now, radar(now, 0)).verdict)
    // Un minuto di differenza fra due letture non e' un salto.
    assertNotNull(RainCorrection(now, point).withBarometer(now + 60_000L, verdict(0.9), 24.0).withRadar(now, radar(now, 0)).verdict)
  }

  @Test
  fun `la pulizia toglie la correzione con la sua previsione e la lascia ai posti che restano`() = runTest {
    val directory = Files.createTempDirectory("istantanee").toFile()
    val now = at(14, 5)
    val written = WeatherSnapshotStore(directory)
    val past = listOf(ArchivedHour(now - 80 * hour, 20.0, 0.0), ArchivedHour(now - 2 * hour, 20.0, 0.0))
    written.write(snapshot(now).copy(dayArchive = DayArchive(point.latitude, point.longitude, past)))
    val old = now - DataAge.SHOWABLE_AGE_MILLIS - 60 * hour
    written.write(snapshot(old, listOf(FusedHour(old, emptyMap(), null))).copy(placeKey = "place-7"))
    val here = written.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.1), 24.0) }!!.rain
    assertNotNull(written.correctRain("place-7", point) { it.withBarometer(old, verdict(0.1), 24.0) }!!.rain)
    // Resta da sola se il telefono si spegne fra una cancellazione e l'altra.
    java.io.File(directory, "place-9.rain").writeBytes(byteArrayOf(1))

    // Un processo appena nato: la previsione che resta si riscrive senza le ore scadute, e la sua correzione non si perde.
    val store = WeatherSnapshotStore(directory)
    store.prune(now)
    assertEquals(listOf("gps.json", "gps.rain"), directory.list()!!.sorted())
    assertEquals(1, store.read(WeatherSnapshot.GPS_KEY)!!.dayArchive!!.hours.size)
    assertEquals(here!!.atMillis, store.read(WeatherSnapshot.GPS_KEY)!!.rain?.atMillis)
    assertEquals(here.atMillis, WeatherSnapshotStore(directory).read(WeatherSnapshot.GPS_KEY)!!.rain?.atMillis)
  }

  @Test
  fun `chi legge mentre arriva la correzione non la cancella`() = runTest {
    val directory = Files.createTempDirectory("istantanee").toFile()
    val now = at(14, 5)
    WeatherSnapshotStore(directory).write(snapshot(now))
    withContext(Dispatchers.IO) {
      repeat(40) { round ->
        // Un processo appena nato: la prima lettura passa dal disco, e intanto il ciclo scrive.
        val store = WeatherSnapshotStore(directory)
        val reads = List(4) { launch { store.read(WeatherSnapshot.GPS_KEY) } }
        launch { store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now + round * 20 * 60_000L, verdict(0.1), 24.0) } }.join()
        reads.joinAll()
        assertEquals("giro $round", now + round * 20 * 60_000L, store.read(WeatherSnapshot.GPS_KEY)!!.rain?.atMillis)
      }
    }
  }

  @Test
  fun `una lettura quasi uguale pochi minuti dopo non ridisegna niente`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
    val now = at(14, 5)
    store.write(snapshot(now))
    val first = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.10), 24.0) }!!
    val drawn = store.changes.value
    val same = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now + 60_000L, verdict(0.12), 24.0) }!!
    assertEquals(first.rain, same.rain)
    assertEquals(drawn, store.changes.value)
    // Se cambia davvero, o se passa il tempo, si riscrive.
    val rain = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now + 120_000L, verdict(0.95), 24.0) }!!
    assertNotEquals(first.rain, rain.rain)
    assertNotEquals(drawn, store.changes.value)
    assertEquals(now + 15 * 60_000L, store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now + 15 * 60_000L, verdict(0.95), 24.0) }!!.rain!!.atMillis)
  }

  @Test
  fun `l'inizio della pioggia e' quello dei modelli, non il punto in cui la correzione si attenua`() {
    for (h in 13..16) {
      val now = at(h, 20)
      val snapshot = snapshot(now).copy(rain = RainCorrection(now, point).withBarometer(now, verdict(0.08), 24.0))
      val hours = snapshot.hoursAt(now)
      val likely = hours.first { it.timestampMillis + hour > now && it.rainLevel == RainLevel.LIKELY }
      assertTrue("alle $h:20 la correzione si attenua piu' avanti", likely.timestampMillis > at(15))
      assertEquals("alle $h:20", at(15), hours.rainStart(likely))
      // E il grafico non promette una pioggia «dalle» che fra un'ora sarebbe un'ora dopo.
      assertNull("alle $h:20", snapshot.nextHoursAt(now)!!.firstWetIndex)
    }
  }

  @Test
  fun `se i sensori smentiscono la pioggia gia' cominciata non si inventa da quando comincia`() {
    // Per i modelli piove dalle 14; il radar non vede niente adesso e le ore dopo restano possibili.
    fun corrected(h: Int, pop: Double) = fused(h, pop, 0.0).copy(modelRainLevel = RainLevel.LIKELY)
    val hours = listOf(fused(13, 5.0, 0.0), corrected(14, 10.0), corrected(15, 40.0), corrected(16, 50.0), fused(17, 80.0, 0.3))
    assertNull(hours.rainStart(hours.last()))
    // Se invece i modelli la danno dalle 16, l'inizio e' quello.
    val later = listOf(fused(15, 5.0, 0.0), corrected(16, 50.0), fused(17, 80.0, 0.3))
    assertEquals(at(16), later.rainStart(later.last()))
    // Una pioggia senza correzioni comincia dove comincia il suo tratto.
    assertEquals(at(15), rainy.rainStart(rainy.first { it.timestampMillis == at(18) }))
  }

  @Test
  fun `senza una percentuale il grafico ha lo stesso livello delle ore e non ne scrive una`() {
    val now = at(12)
    for (mm in listOf(0.0, 0.1, 0.19, 0.2, 0.3, 0.49, 0.5, 1.0, 3.0)) {
      val snapshot = snapshot(now, (0..23).map { fused(it, null, mm) })
      val chart = snapshot.nextHoursAt(now)!!
      assertEquals("$mm mm", NextHoursTimelineModel.state(snapshot.hoursAt(now)[12].rainLevel), chart.now)
      assertNull("$mm mm", chart.peakPercent)
      assertTrue(chart.steps.none { it.hasProbability })
      // Col barometro una percentuale c'e', ed e' la stessa nelle ore.
      val sensed = snapshot.copy(rain = RainCorrection(now, point).withBarometer(now, verdict(0.3), 24.0))
      assertEquals(sensed.hoursAt(now).pop(12)!!.roundToInt(), sensed.nextHoursAt(now)!!.steps.first().probabilityPercent.roundToInt())
    }
    // Un barometro che dice quasi lo stesso non toglie dal «probabile» i millimetri che ci stavano da soli.
    val light = snapshot(now, (0..23).map { fused(it, null, 0.3) }).copy(rain = RainCorrection(now, point).withBarometer(now, verdict(0.62), 24.0))
    assertEquals(RainLevel.LIKELY, light.hoursAt(now)[12].rainLevel)
  }

  @Test
  fun `la percentuale di una finestra personale e' quella delle ore di tutti`() {
    val now = at(14, 5)
    val bundle = ForecastBundle(ProviderRegistry.OPEN_METEO, now, point.latitude, point.longitude,
      (0..40).map { HourlyPoint(at(it), temperatureC = 20.0, precipitationMm = 0.0, precipitationProbabilityPercent = 33.0) },
      zoneId = rome.id, hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING))
    val snapshot = snapshot(now).copy(context = bundle, rain = RainCorrection(now, point).withBarometer(now, verdict(0.1), 24.0))
    val window = RoutineWindow(id = "w", name = "Palestra", start = java.time.LocalTime.of(15, 0), end = java.time.LocalTime.of(16, 0),
      daysOfWeek = java.time.DayOfWeek.entries.toSet())
    val assessment = RoutineWindowEvaluator().evaluate(listOf(window), Place.gps(), point, snapshot, now, rome).single()
    assertEquals(snapshot.hoursAt(now).pop(15)!!, assessment.maxProbabilityPercent!!, 0.0)
  }
}
