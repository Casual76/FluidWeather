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

  private fun verdict(p: Double, level: AlertLevel = AlertLevel.QUIETE) = NowcastVerdict(listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, p, p, p, emptyList()) }, level)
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
      // Finche' valgono tutte: quarantacinque minuti dal fotogramma del radar, che ne aveva gia' cinque, e dal barometro.
      for (minutes in if (rain.radar != null) listOf(0, 7, 25, 39) else listOf(0, 7, 25, 44)) {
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
    assertEquals(RainLevel.LIKELY, lowered.levelWithoutBarometer)
    assertEquals(80.0, lowered.values.getValue(FusionVariables.PRECIP_PROBABILITY).contributions.single().value, 0.0)
  }

  @Test
  fun `ogni fonte vale fino alla sua scadenza, chiunque scriva dopo di lei`() {
    val seen = at(14, 5)
    val dry = (0..40).map { fused(it, 5.0, 0.0, WeatherKind.PARTLY_CLOUDY) }
    fun level(rain: RainCorrection, minutes: Int) = snapshot(seen, dry).copy(rain = rain).let { s ->
      val now = seen + minutes * 60_000L
      assertEquals("+$minutes: grafico e ore", NextHoursTimelineModel.state(s.hoursAt(now).hourContaining(now)!!.rainLevel), s.nextHoursAt(now)!!.now)
      s.hoursAt(now).hourContaining(now)!!.rainLevel
    }
    // Un fotogramma di cinque minuti che vede piovere: vale altri quaranta, come il barometro.
    val alone = RainCorrection(seen, point).withRadar(seen, radar(seen, 40))
    assertEquals(listOf(RainLevel.LIKELY, RainLevel.LIKELY, RainLevel.LIKELY, RainLevel.DRY), listOf(0, 16, 40, 41).map { level(alone, it) })
    // Il barometro che scrive dopo non lo tiene in vita, neanche per le ore piu' avanti.
    val withBarometer = alone.withBarometer(seen + 12 * 60_000L, verdict(0.05), 24.0)
    assertEquals(listOf(RainLevel.LIKELY, RainLevel.LIKELY, RainLevel.DRY), listOf(14, 40, 41).map { level(withBarometer, it) })
    assertNull(withBarometer.aliveAt(seen + 41 * 60_000L)!!.radar)
    // Una lettura che arriva gia' vecchia non cancella quella buona di prima.
    assertEquals(alone.radar, alone.withRadar(seen + 21 * 60_000L, radar(seen, 0)).radar)
    // E il radar non tiene in vita un verdetto vecchio: quarantacinque minuti dalla sua lettura.
    val rainySnapshot = snapshot(seen).copy(rain = RainCorrection(seen, point).withBarometer(seen, verdict(0.10), 24.0)
      .withRadar(seen + 40 * 60_000L, radar(seen + 40 * 60_000L, 0)))
    assertNotNull(rainySnapshot.rain!!.aliveAt(seen + 44 * 60_000L)!!.verdict)
    assertNull(rainySnapshot.rain!!.aliveAt(seen + 45 * 60_000L)!!.verdict)
    // Scadute tutte, valgono per tutti i modelli.
    val expired = seen + RainCorrection.VERDICT_VALID_MILLIS
    val barometer = snapshot(seen).copy(rain = RainCorrection(seen, point).withBarometer(seen, verdict(0.10), 24.0))
    assertNotEquals(80.0, barometer.hoursAt(expired - 1).pop(15)!!, 1.0)
    assertEquals(rainy, barometer.hoursAt(expired))
    assertEquals(80.0, barometer.nextHoursAt(expired)!!.steps.first { it.timestampMillis == at(15) }.probabilityPercent, 0.0)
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
  fun `un altro processo rilegge la stessa correzione, a ogni livello del barometro e con ogni combinazione di fonti`() = runTest {
    val now = at(14, 5)
    val barometers = AlertLevel.entries.flatMap { level -> listOf(0.10, 0.65).map { p -> { rain: RainCorrection -> rain.withBarometer(now, verdict(p, level), 24.0) } } } +
      { rain: RainCorrection -> rain }
    val moving = Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0)
    val radars = listOf<(RainCorrection) -> RainCorrection>({ it }, { it.withRadar(now, radar(now, 0)) }, { it.withRadar(now, radar(now, 35)) },
      { it.withRadar(now, radar(now, 0, eta = Eta(arrivesInMin = 40, expectedDbz = 35, endsInMin = null, horizonMin = 60), motion = moving)) })
    var checked = 0
    for (barometer in barometers) for (radar in radars) {
      val directory = Files.createTempDirectory("istantanee").toFile()
      val store = WeatherSnapshotStore(directory)
      store.write(snapshot(now))
      // Un'ora finita, poi la lettura, poi la stessa lettura un minuto dopo: passano dal disco anche le ore finite e la conferma.
      store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(at(13, 20), verdict(0.9), 24.0) }
      val written = store.correctRain(WeatherSnapshot.GPS_KEY, point) { radar(barometer(it.withBarometer(now, null, 0.0))) }!!
      val reread = WeatherSnapshotStore(directory).read(WeatherSnapshot.GPS_KEY)!!
      assertEquals(1, written.rain!!.past.size)
      for (later in listOf(now, now + 10 * 60_000L, now + 30 * 60_000L)) assertEquals(written.hoursAt(later), reread.hoursAt(later))
      assertEquals(written.rain, reread.rain)
      val confirmed = written.rain!!.copy(confirmedBy = written.rain!!.copy(past = emptyList(), atMillis = now + 60_000L))
      assertEquals(confirmed, RainCorrection.decode(confirmed.encode()))
      checked++
    }
    assertEquals(28, checked)
    assertNull("un file della versione prima si scarta", RainCorrection.decode(byteArrayOf(0, 0, 0, 1) + ByteArray(80)))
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
    // Dopo quaranta minuti il fotogramma e' vecchio, e una lettura nuova del radar lascia il verdetto.
    val later = both.withBarometer(now + 41 * 60_000L, verdict(0.9), 24.0)
    assertNull(later.radar)
    assertNotNull(later.withRadar(now + 42 * 60_000L, radar(now + 42 * 60_000L, 0)).verdict)
    assertNull("un verdetto scaduto non torna col radar", both.withRadar(now + 50 * 60_000L, radar(now + 50 * 60_000L, 0)).verdict)
  }

  @Test
  fun `dove vale l'istantanea valgono anche radar e barometro`() = runTest {
    val now = at(14, 5)
    fun away(km: Double) = GeoPoint(point.latitude + km / 111.2, point.longitude)
    for ((km, near) in listOf(1.0 to true, 2.5 to true, 3.5 to false)) {
      val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
      store.write(snapshot(now))
      assertEquals("$km km", near, store.correctRain(WeatherSnapshot.GPS_KEY, away(km)) { it.withBarometer(now, verdict(0.1), 24.0) }!!.rain != null)
    }
  }

  @Test
  fun `cio' che si e' letto col telefono avanti di un giorno non vale quando torna l'ora giusta`() {
    val now = at(14, 5)
    val ahead = now + 24 * hour
    val both = RainCorrection(ahead, point).withBarometer(ahead, verdict(0.9), 24.0).withRadar(ahead, radar(ahead, 40))
    assertNull(both.aliveAt(now))
    assertNull(both.withRadar(now, radar(now, 0)).verdict)
    assertNull(both.withBarometer(now, verdict(0.1), 24.0).radar)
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
        assertEquals("giro $round", now + round * 20 * 60_000L, store.read(WeatherSnapshot.GPS_KEY)!!.rain?.let { it.confirmedBy ?: it }?.atMillis)
      }
    }
  }

  @Test
  fun `una lettura quasi uguale allunga la correzione e non ridisegna niente`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
    val now = at(14, 5)
    store.write(snapshot(now))
    val first = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.10), 24.0) }!!
    val drawn = store.changes.value
    val told = store.revisions.value
    val minute = 60_000L
    val same = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now + 5 * minute, verdict(0.12), 24.0) }!!
    assertEquals("gli stessi numeri", first.hoursAt(now), same.hoursAt(now + 5 * minute))
    assertEquals(drawn, store.changes.value)
    assertNotEquals("chi tiene una copia sa che vale piu' a lungo", told, store.revisions.value)
    val expired = now + RainCorrection.VERDICT_VALID_MILLIS + minute
    assertEquals(rainy, first.hoursAt(expired))
    assertEquals(first.hoursAt(now), same.hoursAt(expired).map { it })
    // Un giro senza letture (una localita' salvata, senza radar) non allunga niente.
    val idle = store.revisions.value
    assertEquals(same, store.correctRain(WeatherSnapshot.GPS_KEY, point) { it })
    assertEquals(idle, store.revisions.value)
    // Se cambia davvero si riscrive.
    val rain = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now + 7 * minute, verdict(0.95), 24.0) }!!
    assertNotEquals(first.hoursAt(now), rain.hoursAt(now + 7 * minute))
    assertNotEquals(drawn, store.changes.value)
  }

  /** Una giornata di giri del ciclo col barometro immobile: quante volte si ridisegnano i widget e si scrive il file. */
  @Test
  fun `col barometro fermo la correzione non ridisegna i widget e scrive poco`() = runTest {
    val minute = 60_000L
    fun day(rain: IntRange) = (-3..40).map { h -> if (h in rain) fused(h, 80.0, 0.3, WeatherKind.DRIZZLE) else fused(h, 5.0, 0.0, WeatherKind.PARTLY_CLOUDY) }
    for (every in listOf(1, 5, 15, 30)) for ((name, hours, most) in listOf(Triple("asciutto", day(IntRange.EMPTY), 1), Triple("pioggia leggera dalle 15 alle 21", day(15..20), 40))) {
      val directory = Files.createTempDirectory("istantanee").toFile()
      val store = WeatherSnapshotStore(directory)
      store.write(snapshot(at(0), hours))
      val file = directory.resolve("${WeatherSnapshot.GPS_KEY}.rain")
      var drawn = store.changes.value; var redraws = 0; var writes = 0; var bytes = ByteArray(0)
      for (i in 0 until 24 * 60 / every) {
        val now = at(0) + i * every * minute
        store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.08), 24.0) }
        if (store.changes.value != drawn) { redraws++; drawn = store.changes.value }
        if (!file.readBytes().contentEquals(bytes)) { writes++; bytes = file.readBytes() }
        val ahead = WeatherSnapshotStore(directory).read(WeatherSnapshot.GPS_KEY)!!.rain!!
        assertNotNull("$name ogni $every: sul disco vale ancora", ahead.aliveAt(now + 14 * minute))
      }
      println("Barometro fermo, $name, giri ogni $every min: ${24 * 60 / every} letture, $redraws ridisegni, $writes scritture")
      assertTrue("$name ogni $every: $redraws ridisegni", redraws <= most)
      assertTrue("$name ogni $every: $writes scritture", writes <= 48 + redraws)
    }
  }

  @Test
  fun `con modelli e barometro fermi l'icona di oggi non cambia mai e le percentuali non fanno gradini`() = runTest {
    // Pioggia leggera all'80% dalle 15 alle 21, il barometro dice 8% tutto il giorno: un giro ogni quarto d'ora, dalle 9 alle 23.
    val day = (0..40).map { h -> if (h in 15..20) fused(h, 80.0, 0.3, WeatherKind.DRIZZLE) else fused(h, 5.0, 0.0, WeatherKind.PARTLY_CLOUDY) }
    val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
    store.write(snapshot(at(9), day))
    val icons = mutableSetOf<WeatherKind?>(); val seen = mutableMapOf<Int, MutableList<Double>>()
    for (i in 0..56) {
      val now = at(9) + i * 15 * 60_000L
      val hours = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.08), 24.0) }!!.hoursAt(now)
      icons += DailyAggregate.kindOf(hours.filter { it.timestampMillis in at(0) until at(24) }, rome)
      for (h in 0..23) seen.getOrPut(h) { mutableListOf() } += hours.pop(h)!!
    }
    assertEquals(setOf<WeatherKind?>(WeatherKind.DRIZZLE), icons)
    val jumps = seen.mapValues { (_, values) -> values.zipWithNext().maxOf { (a, b) -> kotlin.math.abs(a - b) } }
    println("Salto piu' alto di un'ora fra due giri: ${jumps.values.max().roundToInt()} punti; le 17: ${seen.getValue(17).map { it.roundToInt() }}")
    assertTrue("$jumps", jumps.values.all { it < 10.0 })
    // Un'ora finita resta com'era: non torna ai numeri dei modelli.
    val end = 4 * (18 - 9)
    assertEquals(1, seen.getValue(17).drop(end).distinct().size)
    assertTrue("${seen.getValue(17)}", seen.getValue(17).last() < 60.0)
  }

  @Test
  fun `il radar cambia l'icona di oggi solo se vede una pioggia che i modelli non davano`() {
    val now = at(14, 5)
    fun icon(hours: List<FusedHour>, dbz: Int) = DailyAggregate.kindOf(
      snapshot(now, hours).copy(rain = RainCorrection(now, point).withRadar(now, radar(now, dbz))).hoursAt(now).filter { it.timestampMillis in at(0) until at(24) }, rome)
    val dry = (0..40).map { fused(it, 5.0, 0.0, WeatherKind.PARTLY_CLOUDY) }
    assertEquals(WeatherKind.PARTLY_CLOUDY, icon(dry, 0))
    assertEquals(WeatherKind.RAIN, icon(dry, 45))
    // Il radar asciutto di adesso non toglie la pioggia a una giornata che i modelli danno bagnata.
    val wet = (0..40).map { h -> if (h in 14..16) fused(h, 80.0, 0.7, WeatherKind.RAIN) else fused(h, 5.0, 0.0, WeatherKind.PARTLY_CLOUDY) }
    assertEquals(WeatherKind.RAIN, icon(wet, 0))
  }

  @Test
  fun `dove il barometro si attenua non comincia niente, ma chi avvisa sa da quando`() {
    fun seen(now: Long) = snapshot(now).copy(rain = RainCorrection(now, point).withBarometer(now, verdict(0.05), 24.0))
      .let { it to RainOutlook.of(it.nextHoursAt(now), it.hoursAt(now), now) }
    // Da lontano il barometro pesa poco: la pioggia e' probabile, dalle 15.
    assertEquals(at(15), seen(at(13, 20)).second.likely!!.startMillis)
    for (h in 14..19) {
      val now = at(h, 50)
      val (snapshot, outlook) = seen(now)
      // Sullo schermo la prima ora di pioggia e' «possibile», e il punto dove torna «probabile» non e' un inizio.
      val first = outlook.stretches.first { it.endMillis > at(15) }
      assertEquals("alle $h:50", RainLevel.POSSIBLE, first.level)
      assertNull("alle $h:50", outlook.likely)
      assertNull("alle $h:50", snapshot.nextHoursAt(now)!!.firstWetIndex)
      // Per l'avviso l'inizio e' quello dei modelli, sempre lo stesso, e il livello quello che si legge.
      assertEquals("alle $h:50", maxOf(at(15), NextHoursTimelineModel.stepStart(now)), outlook.onset!!.startMillis)
      assertEquals("alle $h:50", RainLevel.POSSIBLE, outlook.onset!!.level)
    }
  }

  @Test
  fun `il radar puo' smentire un inizio, il barometro da solo no`() {
    val now = at(14, 30)
    val hours = (0..40).map { h -> if (h == 15) fused(h, 70.0, 0.3) else fused(h, 5.0, 0.0) }
    fun outlook(rain: RainCorrection?, at: Long = now) = snapshot(now, hours).copy(rain = rain).let { RainOutlook.of(it.nextHoursAt(at), it.hoursAt(at), at) }
    val none = RainCorrection(now, point)
    assertEquals(at(15), outlook(null).likely!!.startMillis)
    assertEquals(at(15), outlook(none.withBarometer(now, verdict(0.02), 24.0)).onset!!.startMillis)
    val radarSaysNo = none.withRadar(now, radar(now, 0))
    assertNull(outlook(radarSaysNo).onset)
    assertNull(outlook(radarSaysNo.withBarometer(now, verdict(0.9), 24.0).withBarometer(now, verdict(0.02), 24.0)).onset)
    // Letto da troppo tempo, il radar non smentisce piu' niente.
    assertNull(outlook(radarSaysNo, at(15, 10)).onset)
    assertEquals(at(15, 10), outlook(radarSaysNo, at(15, 11)).onset!!.startMillis)
  }

  @Test
  fun `una pioggia forte comincia dove comincia, qualunque cosa dica il barometro dell'ora prima`() {
    fun seen(now: Long, p: Double?, vararg from14: Pair<Double, Double>) = snapshot(now, (0..40).map { h ->
      from14.getOrNull(h - 14)?.let { (pop, mm) -> fused(h, pop, mm, if (mm > 5) WeatherKind.THUNDERSTORM else WeatherKind.DRIZZLE) } ?: fused(h, 5.0, 0.0)
    }).copy(rain = p?.let { RainCorrection(now, point).withBarometer(now, verdict(it), 24.0) }).let { it.nextHoursAt(now)!! to RainOutlook.of(it.nextHoursAt(now), it.hoursAt(now), now) }
    val light = 65.0 to 0.3; val storm = 95.0 to 9.0
    for (p in listOf(0.0, 0.05, 0.3)) for (minute in listOf(0, 20, 55)) {
      val (chart, outlook) = seen(at(14, minute), p, light, storm, storm, storm)
      assertEquals("$p 14:$minute", RainLevel.POSSIBLE, outlook.now)
      assertEquals("$p 14:$minute", at(15), outlook.likely!!.startMillis)
      assertEquals("$p 14:$minute", at(15), chart.steps[chart.firstWetIndex!!].timestampMillis)
      assertEquals("$p 14:$minute", NextHoursOutlook.RAIN_LATER, chart.outlook)
      // Chi avvisa parla del temporale, non della pioviggine «possibile» di adesso.
      assertEquals("$p 14:$minute", at(15), outlook.arriving!!.startMillis)
    }
    // Anche con in mezzo un'ora dove il barometro si attenua: li' non comincia niente, alle 16 si'.
    val (_, later) = seen(at(14, 20), 0.3, 80.0 to 0.3, 90.0 to 0.3, storm, storm)
    assertEquals(listOf(RainLevel.POSSIBLE, RainLevel.LIKELY), later.stretches.take(2).map { it.level })
    assertEquals(at(16), later.likely!!.startMillis)
    // Lontana pero' no: «dalle 18» nasconderebbe le ore probabili di mezzo.
    assertNull(seen(at(14, 20), 0.3, 80.0 to 0.3, 90.0 to 0.3, 90.0 to 0.3, 90.0 to 0.3, storm).second.likely)
    // Col barometro d'accordo, o senza, la pioggia e' gia' cominciata.
    assertEquals(at(14, 20), seen(at(14, 20), null, light, storm).second.likely!!.startMillis)
  }

  private val dry = (0..40).map { fused(it, 5.0, 0.0, WeatherKind.PARTLY_CLOUDY) }
  private fun WeatherSnapshot.today(now: Long) = DailyAggregate.of(hoursAt(now), rome, point.latitude, point.longitude, LocalDate.of(2026, 7, 10), 1).single()

  @Test
  fun `la pioggia che il radar ha visto cadere resta nella giornata, coi suoi millimetri`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
    store.write(snapshot(at(13), dry))
    // Il radar vede piovere forte dalle 14:05 alle 14:35, poi piu' niente. I modelli non ne sanno nulla.
    for (minute in 5..125 step 15) {
      val now = at(14, minute)
      val seen = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withRadar(now, radar(now, if (minute <= 35) 42 else 0)) }!!
      val where = "14:05 + ${minute - 5} min"
      assertEquals(where, WeatherKind.RAIN, seen.today(now).kind)
      assertEquals(where, 60.0, seen.today(now).precipitationProbabilityMaxPercent!!, 40.0)
      // Adesso pero' e' quello che e': ore, grafico e titolo dicono lo stesso.
      val state = NextHoursTimelineModel.state(seen.hoursAt(now).hourContaining(now)!!.rainLevel)
      assertEquals(where, if (minute <= 35) NextHoursState.WET else NextHoursState.DRY, state)
      assertEquals(where, state, seen.nextHoursAt(now)!!.now)
    }
    // Quarantacinque minuti visti a 42 dBZ, non un'ora intera ne' zero; e l'ora finita se li tiene.
    // Una lettura nuova, diversa, riscrive tutto: l'ora finita no.
    store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(at(16, 20), verdict(0.9), 24.0) }
    val evening = store.read(WeatherSnapshot.GPS_KEY)!!
    val hourly = radar(at(14), 42).let { dev.pampa.fluidweather.core.weather.radar.RadarObservations.millimetresPerHour(it.atPointDbz) }
    val fallen = evening.today(at(20)).precipitationMm
    assertTrue("$fallen mm con $hourly mm/h", fallen > hourly / 2 && fallen < hourly)
    assertEquals(fallen, evening.hoursAt(at(20)).first { it.timestampMillis == at(14) }.values.getValue(FusionVariables.PRECIPITATION).value, 1e-9)
    assertEquals("e resta dopo un riavvio", fallen, RainCorrection.decode(evening.rain!!.encode())!!.applyTo(dry, at(20)).let {
      DailyAggregate.of(it, rome, null, null, LocalDate.of(2026, 7, 10), 1).single().precipitationMm }, 1e-9)
    // Con la Home aperta si rilegge ogni minuto, e ogni volta un po' diverso: gli stessi minuti non si contano due volte.
    val often = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile()).also { it.write(snapshot(at(13), dry)) }
    for (m in 5..35) often.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withRadar(at(14, m), radar(at(14, m), if (m == 35) 0 else 42 - 8 * (m % 2))) }
    val half = often.read(WeatherSnapshot.GPS_KEY)!!.today(at(14, 36)).precipitationMm
    assertTrue("$half mm in mezz'ora con $hourly mm/h", half > hourly / 6 && half < hourly / 2)
    // Quella che doveva arrivare e non e' arrivata non e' caduta.
    val never = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile()).also { it.write(snapshot(at(13), dry)) }
    val moving = Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0)
    never.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withRadar(at(14, 5), radar(at(14, 5), 0, eta = Eta(arrivesInMin = 15, expectedDbz = 42, endsInMin = null, horizonMin = 60), motion = moving)) }
    assertTrue(never.read(WeatherSnapshot.GPS_KEY)!!.nextHoursAt(at(14, 5))!!.steps.any { it.state != NextHoursState.DRY })
    never.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withRadar(at(14, 35), radar(at(14, 35), 0)) }
    assertEquals(0.0, never.read(WeatherSnapshot.GPS_KEY)!!.today(at(14, 35)).precipitationMm, 0.05)
  }

  @Test
  fun `mezz'ora di rovescio a cavallo dell'ora vale i suoi millimetri, comunque la si guardi`() = runTest {
    val hourly = dev.pampa.fluidweather.core.weather.radar.RadarObservations.millimetresPerHour(45)
    // Il rovescio dura mezz'ora; i modelli non lo davano, o davano due millimetri in quell'ora.
    for (start in listOf(5, 20, 35, 50, 55)) for (every in listOf(1, 5, 15)) for (model in listOf(0.0, 2.0)) {
      val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
      store.write(snapshot(at(13, 50), dry.map { if (it.timestampMillis == at(14) && model > 0) fused(14, 90.0, model, WeatherKind.RAIN) else it }))
      for (minute in 0..150 step every) {
        val now = at(14, minute)
        store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withRadar(now, radar(now, if (minute in start until start + 30) 45 else 0)) }
      }
      val today = store.read(WeatherSnapshot.GPS_KEY)!!.today(at(17)).precipitationMm
      // Al piu' un giro di troppo, dopo l'ultima lettura che la vedeva.
      val most = hourly * (30 + every) / 60 + model
      assertTrue("dalle 14:$start ogni $every, modelli $model: $today mm, caduti ${hourly / 2}", today > hourly / 2 * 0.5 && today <= most + 0.1)
    }
  }

  @Test
  fun `la pioggia vista cadere resta in oggi anche fra la scadenza del radar e il giro dopo`() {
    // Una lettura sola, alle 14:05; il radar vale fino alle 14:45, poi non si rilegge niente.
    val seen = snapshot(at(14), dry).copy(rain = RainCorrection(at(14, 5), point).withRadar(at(14, 5), radar(at(14, 5), 45)))
    val days = (5..180).map { seen.today(at(14, it)) }
    assertEquals(setOf<WeatherKind?>(WeatherKind.RAIN), days.map { it.kind }.toSet())
    // Quella che si aspettava ancora nell'ora e non si e' piu' vista cala; quella caduta no.
    assertTrue("${days.last().precipitationMm}", days.last().precipitationMm > 5.0)
    assertEquals(NextHoursState.DRY, seen.nextHoursAt(at(14, 46))!!.now)
  }

  @Test
  fun `chi vede piovere va riletto finche' vale, e dice piove solo da poco`() {
    val seen = RainCorrection(at(14, 5), point).withRadar(at(14, 5), radar(at(14, 5), 45))
    val piove = dev.pampa.fluidweather.core.weather.radar.RadarSafety.MAX_FRAME_AGE_MILLIS
    assertTrue(seen.radarSeesRain(at(14, 45)) && !seen.radarSeesRain(at(14, 46)))
    // Il fotogramma e' delle 14:00.
    assertTrue(seen.radarSeesRain(at(14, 20), piove) && !seen.radarSeesRain(at(14, 21), piove))
    assertTrue(!RainCorrection(at(14, 5), point).withRadar(at(14, 5), radar(at(14, 5), 0)).radarSeesRain(at(14, 6)))
    assertTrue(!RainCorrection(at(14, 5), point).withBarometer(at(14, 5), verdict(0.9), 24.0).radarSeesRain(at(14, 6)))
    // Letto e confermato: conta l'ultima lettura, anche se i numeri restano quelli di prima.
    val again = RainCorrection(at(14, 7), point).withRadar(at(14, 7), radar(at(14, 7), 45)).after(seen, dry)
    assertNotNull(again.confirmedBy)
    assertTrue(again.radarSeesRain(at(14, 22), piove))
    // Se il radar stesso dice che finisce fra dieci minuti, dopo non la vede piu'.
    val moving = Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0)
    val ending = RainCorrection(at(14, 5), point).withRadar(at(14, 5), radar(at(14, 5), 45, eta = Eta(arrivesInMin = null, expectedDbz = null, endsInMin = 15, horizonMin = 60), motion = moving))
    assertTrue(ending.radarSeesRain(at(14, 14)) && !ending.radarSeesRain(at(14, 15)))
  }

  @Test
  fun `a dati fermi la percentuale di oggi non scende mentre passano le ore`() = runTest {
    for (p in listOf(0.03, 0.3, 0.8)) {
      val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
      store.write(snapshot(at(8)))
      val percents = (0..12 * 60 step 15).map { m ->
        val now = at(11) + m * 60_000L
        store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(p), 24.0) }!!.today(now).precipitationProbabilityMaxPercent!!
      }
      assertTrue("$p: ${percents.distinct()}", percents.zipWithNext().all { (a, b) -> b >= a - 1e-9 } && percents.all { it >= 80.0 })
    }
  }

  @Test
  fun `quando il radar scade i widget lo sanno, anche se il barometro dice lo stesso di prima`() = runTest {
    for (dbz in listOf(0, 40)) {
      val hours = if (dbz > 0) dry else (0..40).map { if (it in 13..18) fused(it, 90.0, 0.4) else fused(it, 5.0, 0.0) }
      val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
      store.write(snapshot(at(14), hours))
      store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(at(14, 5), verdict(0.3), 24.0).withRadar(at(14, 5), radar(at(14, 5), dbz)) }
      var token = store.changes.value; var drawn = store.read(WeatherSnapshot.GPS_KEY)!!.nextHoursAt(at(14, 5))!!.now
      for (m in 20..95 step 15) {
        val now = at(14, m)
        store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, verdict(0.3), 24.0) }
        val real = store.read(WeatherSnapshot.GPS_KEY)!!.nextHoursAt(now)!!.now
        if (store.changes.value != token) { token = store.changes.value; drawn = real }
        assertEquals("radar $dbz, 14:00 + $m min", real, drawn)
      }
      assertNull(store.read(WeatherSnapshot.GPS_KEY)!!.rain!!.radar)
    }
  }

  @Test
  fun `fra un giro e l'altro il radar non sparisce, e intanto pesa sempre meno`() = runTest {
    // Un fotogramma ogni dieci minuti, che arriva dopo cinque: il ciclo piu' lento passa ogni mezz'ora.
    for (dbz in listOf(0, 35)) for (every in listOf(5, 15, 30)) {
      val hours = if (dbz > 0) dry else (0..40).map { if (it in 13..20) fused(it, 90.0, 0.4) else fused(it, 5.0, 0.0) }
      val store = WeatherSnapshotStore(Files.createTempDirectory("istantanee").toFile())
      store.write(snapshot(at(14), hours))
      val answers = (0 until 120).map { m ->
        val now = at(14) + m * 60_000L
        if (m % every == 0) store.correctRain(WeatherSnapshot.GPS_KEY, point) {
          val frame = now - Math.floorMod(now - 5 * 60_000L, 600_000L) - 5 * 60_000L
          it.withBarometer(now, verdict(0.4), 24.0).withRadar(now, radar(now, dbz).copy(frameTimeMillis = frame))
        }
        store.read(WeatherSnapshot.GPS_KEY)!!.copy(fetchedAtMillis = now).let { s -> assertNotNull("radar $dbz ogni $every, +$m", s.rain!!.aliveAt(now)!!.radar); s.nextHoursAt(now)!!.now }
      }
      assertEquals("radar $dbz, ogni $every minuti", 1, answers.distinct().size)
    }
    // Riletto mezz'ora dopo da un altro giro non torna giovane: conta meno di quando e' stato letto.
    val fresh = RainCorrection(at(14, 5), point).withRadar(at(14, 5), radar(at(14, 5), 35))
    fun now(rain: RainCorrection) = rain.steps(dry).first().weights.radar
    assertTrue(now(fresh.withBarometer(at(14, 35), null, 24.0)) < now(fresh) - 0.05)
  }

  @Test
  fun `senza rete da ore titolo e ore dicono lo stesso, e un giro vecchio da solo non decide niente`() {
    for (hours in listOf(dry, rainy, (0..40).map { fused(it, 95.0, 2.0, WeatherKind.RAIN) })) for (p in listOf(0.03, 0.3, 0.8)) for (made in listOf(at(13, 50), at(13), at(12), at(8, 10))) {
      val now = at(14, 5)
      val old = snapshot(made, hours).copy(rain = RainCorrection(now, point).withBarometer(now, verdict(p), 24.0))
      val chart = old.nextHoursAt(now)!!
      for (step in chart.steps.dropLast(1)) {
        val hour = old.hoursAt(now).hourContaining(maxOf(step.timestampMillis, now))!!
        assertEquals("barometro $p, dati di ${(now - made) / 60_000L} minuti fa", hour.values.getValue(FusionVariables.PRECIP_PROBABILITY).value, step.probabilityPercent, 1e-9)
        assertEquals(NextHoursTimelineModel.state(hour.rainLevel), step.state)
      }
    }
    assertNull(snapshot(at(12)).nextHoursAt(at(14, 5)))
  }

  @Test
  fun `dopo sei ore senza rete la previsione di allora non dice piu' che piove adesso`() {
    val now = at(14, 5)
    fun title(made: Long, p: Double?): BriefRainHeadline {
      val old = snapshot(made, (-24..40).map { fused(it, 95.0, 2.0, WeatherKind.RAIN) }).copy(rain = p?.let { RainCorrection(now, point).withBarometer(now, verdict(it), 24.0) })
      val brief = LocalPrecipitationEvaluator().evaluate(Place.gps(), point, old, null, now)
      return WeatherBriefPresentation.headline(NextHoursRainPolicy.agreed(brief, now, old.nextHoursAt(now), old.hoursAt(now)))
    }
    assertEquals(BriefRainHeadline.MODEL_WET, title(at(8, 10), 0.03))
    for (made in listOf(at(8, 5), at(-10), at(-20))) {
      assertEquals("il barometro non la vede: non si sa", BriefRainHeadline.UNAVAILABLE, title(made, 0.03))
      assertEquals("senza barometro non si sa", BriefRainHeadline.UNAVAILABLE, title(made, null))
      assertEquals("se la vede lui, si dice", BriefRainHeadline.MODEL_WET, title(made, 0.8))
    }
  }

  @Test
  fun `il barometro da solo non fa diventare asciutta una pioggia probabile`() {
    for (pop in listOf(60.0, 70.0, 80.0, 95.0, 100.0)) for (minute in 0..55 step 5) {
      val now = at(14, minute)
      val hours = snapshot(now, (0..40).map { fused(it, pop, 0.3) }).copy(rain = RainCorrection(now, point).withBarometer(now, verdict(0.0), 24.0)).hoursAt(now)
      assertTrue("$pop alle 14:$minute", (14..18).none { hours[it].rainLevel == RainLevel.DRY })
    }
  }

  @Test
  fun `se il radar non vede la pioggia dei modelli l'ora in corso non resta probabile`() {
    for (minute in 0..55 step 5) for ((pop, mm) in listOf(80.0 to 0.4, 95.0 to 2.0, 95.0 to 8.0)) {
      val now = at(14, minute)
      val snapshot = snapshot(now, (0..40).map { fused(it, pop, mm, WeatherKind.RAIN) }).copy(rain = RainCorrection(now, point).withRadar(now, radar(now, 0)))
      val hour = snapshot.hoursAt(now)[14]
      val percent = hour.values.getValue(FusionVariables.PRECIP_PROBABILITY).value
      // Fra piu' di mezz'ora puo' sempre arrivare; prima no, per quanta ne diano i modelli.
      if (minute >= 20) assertNotEquals("14:$minute $pop $mm: $percent", RainLevel.LIKELY, hour.rainLevel)
    }
  }

  @Test
  fun `la pioggia che il radar vede qui e' pioggia, qualunque cosa dicano modelli e barometro`() {
    for (dbz in listOf(10, 20, 45)) for (minute in listOf(0, 10, 25, 40, 55)) for (pop in listOf(0.0, 5.0, 40.0, 90.0)) for (p in listOf(null, 0.02, 0.5)) {
      val now = at(14, minute)
      val sensed = RainCorrection(now, point).withRadar(now, radar(now, dbz)).let { if (p == null) it else it.withBarometer(now, verdict(p), 24.0) }
      val snapshot = snapshot(now, (0..40).map { fused(it, pop, if (pop > 50) 0.4 else 0.0) }).copy(rain = sensed)
      assertEquals("$minute $pop $p", RainLevel.LIKELY, snapshot.hoursAt(now)[14].rainLevel)
      assertEquals("$minute $pop $p", NextHoursState.WET, snapshot.nextHoursAt(now)!!.now)
    }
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
      // Il barometro non ne inventa una: mescolato ai millimetri farebbe un numero che non ha detto nessuno.
      for (p in listOf(0.1, 0.9)) {
        val sensed = snapshot.copy(rain = RainCorrection(now, point).withBarometer(now, verdict(p), 24.0))
        assertNull("$mm mm", sensed.hoursAt(now).pop(12))
        assertNull("$mm mm", sensed.nextHoursAt(now)!!.peakPercent)
        assertEquals("$mm mm", chart.now, sensed.nextHoursAt(now)!!.now)
        assertEquals("$mm mm", snapshot.hoursAt(now)[12].rainLevel, sensed.hoursAt(now)[12].rainLevel)
      }
      // Il radar corregge i millimetri, e con loro il livello.
      val wet = snapshot.copy(rain = RainCorrection(now, point).withRadar(now, radar(now, 35)))
      assertEquals("$mm mm", RainLevel.LIKELY, wet.hoursAt(now)[12].rainLevel)
      assertNull("$mm mm", wet.hoursAt(now).pop(12))
      assertEquals("$mm mm", NextHoursState.WET, wet.nextHoursAt(now)!!.now)
    }
    assertEquals(RainLevel.DRY, snapshot(now, (0..23).map { fused(it, null, 0.3) }).copy(rain = RainCorrection(now, point).withRadar(now, radar(now, 0))).hoursAt(now)[12].rainLevel)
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
    // E il livello, da cui si decide l'avviso: qui il barometro lo fa possibile, senza e' probabile, coi dati vecchi non si sa.
    assertEquals(RainLevel.POSSIBLE, assessment.rainLevel)
    fun level(s: WeatherSnapshot, at: Long) = RoutineWindowEvaluator().evaluate(listOf(window), Place.gps(), point, s, at, rome).single().rainLevel
    assertEquals(RainLevel.LIKELY, level(snapshot.copy(rain = null), now))
    assertEquals(RainLevel.UNKNOWN, level(snapshot.copy(rain = null, context = bundle.copy(fetchedAtMillis = now - 2 * hour)), now))
  }
}
