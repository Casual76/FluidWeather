package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.DeviceCalibration
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.PressureTrend
import dev.pampa.fluidweather.core.model.SampleSource
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I casi da manuale del piano (§5), giocati contro gli stadi 1-2 interi. L'esito verificabile
 * della fase 2 e' il primo test: l'ascensore non produce piu' un fronte.
 */
class CleaningPipelineTest {

  private val pipeline = CleaningPipeline()
  private val start = 1_700_000_000_000L

  private fun zigzag(index: Int): Double = if (index % 2 == 0) 0.02 else -0.02

  private fun sample(
    secondsFromStart: Long,
    hPa: Double,
    activity: ActivityKind = ActivityKind.STILL,
    confidence: Int? = 90,
    altitude: Double? = null,
    source: SampleSource = SampleSource.PERIODIC,
    latitude: Double? = null,
  ) = PressureSample(
    latitude = latitude,
    longitude = latitude?.let { 11.2 },
    timestampMillis = start + secondsFromStart * 1_000L,
    pressureHpa = hPa,
    source = source,
    altitudeMeters = altitude,
    activity = activity,
    activityConfidence = confidence,
  )

  /** Il fattore di riduzione a una quota: comodo per costruire serie coerenti col mare. */
  private fun factor(altitude: Double) = SeaLevel.reduce(1.0, altitude)

  @Test
  fun `l'ascensore non produce un fronte`() {
    // Tre ore ferme a 1013, un punto ogni 10 minuti. A meta' serie, un giro rapido in ascensore
    // col GPS cieco (indoor): tre letture ravvicinate 1,2 hPa piu' in basso, poi di nuovo giu'.
    val base = (0..18).map { i -> sample(i * 600L, 1013.0 + zigzag(i)) }
    val elevator = listOf(
      sample(90 * 60 + 10, 1011.8, source = SampleSource.CONTINUOUS),
      sample(90 * 60 + 30, 1011.8, source = SampleSource.CONTINUOUS),
      sample(90 * 60 + 50, 1011.8, source = SampleSource.CONTINUOUS),
    )
    val result = pipeline.process(base + elevator)

    // I tre punti dell'ascensore sono stati scartati come salto non-meteo...
    assertEquals(3, result.rejected.count { it.reason == RejectionReason.NON_WEATHER_JUMP })
    // ...la tendenza resta quiete dall'inizio alla fine: la sorveglianza non deve mai scattare...
    assertTrue(result.filtered.all { abs(it.trendHpaPerHour) < 1.0 })
    assertTrue(abs(result.latest!!.trendHpaPerHour) < 0.1)
    // ...mentre sul segnale grezzo lo stesso ascensore un "fronte" lo disegnerebbe eccome.
    val rawAroundElevator = (base + elevator)
      .filter { it.timestampMillis >= start + 60 * 60_000L }
      .filter { it.timestampMillis <= start + 100 * 60_000L }
    assertTrue(abs(PressureTrend.hPaPerHour(rawAroundElevator)!!) > 1.0)
  }

  /** Da casa (60 m) alla montagna (900 m): sono cento hPa che non sono tempo. */
  @Test
  fun `arrivati altrove senza quota il valore al mare non e' affidabile, con la quota si`() {
    val home = (0..12).map { i -> sample(i * 900L, 1013.0 / factor(60.0) + zigzag(i), altitude = 60.0, latitude = 43.8) }
    fun upThere(altitude: Double?) = (0..12).map { i ->
      sample(6 * 3_600L + i * 900L, 1013.0 / factor(900.0) + zigzag(i), altitude = altitude.takeIf { i == 0 }, latitude = 44.2)
    }
    // Senza la marea, che qui non c'e' e sposterebbe la serie di mezzo hPa.
    fun clean(samples: List<PressureSample>) = CleaningPipeline(tideEstimator = null).process(samples, referenceAltitudeMeters = 60.0)

    assertTrue(clean(home).altitudeKnown)
    val blind = clean(home + upThere(null))
    assertFalse(blind.altitudeKnown)
    assertNull("e non insegna niente alla taratura", blind.calibrationPoint)
    // La tendenza e le differenze con le ore prima reggono: ci si annuncia la pioggia.
    fun assertQuiet(result: CleaningResult) {
      assertTrue("${result.filtered.map { it.trendHpaPerHour }}", result.filtered.all { abs(it.trendHpaPerHour) < 0.5 })
      assertTrue("${result.filtered.map { it.levelHpa }}", result.filtered.maxOf { it.levelHpa } - result.filtered.minOf { it.levelHpa } < 0.5)
    }
    assertQuiet(blind)
    // Appena arrivati pero' la tendenza e' incerta: quanto tempo sia passato in viaggio non si sa.
    val arrival = blind.filtered.first { it.timestampMillis >= start + 13 * 900_000L }
    assertTrue("$arrival", arrival.trendSigmaHpaPerHour > 1.5 * clean(home).latest!!.trendSigmaHpaPerHour)
    // Ottanta metri piu' su dopo un'ora di macchina: nove hPa, piano abbastanza da sembrare un temporale.
    val hill = clean(home + (0..8).map { i -> sample(4 * 3_600L + i * 900L, 1013.0 / factor(60.0) - 9.0 + zigzag(i), latitude = 44.2) })
    assertFalse(hill.altitudeKnown)
    assertQuiet(hill)
    // La quota arriva due ore dopo: il valore si aggiusta, la tendenza non se ne accorge.
    val late = clean(home + upThere(null) + (13..20).map { i ->
      sample(6 * 3_600L + i * 900L, 1013.0 / factor(900.0) + zigzag(i), altitude = 900.0, latitude = 44.2)
    })
    assertTrue(late.altitudeKnown)
    assertEquals(1013.0, late.latest!!.levelHpa, 0.5)
    assertQuiet(late)
    // Con la quota misurata di qua e di la' il tempo che cambia durante il viaggio si vede.
    val storm = clean(home + (0..8).map { i ->
      sample(6 * 3_600L + i * 900L, 1007.0 / factor(900.0) + zigzag(i), altitude = 900.0, latitude = 44.2)
    })
    assertEquals(-6.0, storm.latest!!.levelHpa - storm.filtered.first().levelHpa, 0.5)
    // Basta una misura all'arrivo.
    val measured = clean(home + upThere(900.0))
    assertTrue(measured.altitudeKnown)
    assertEquals(1013.0, measured.latest!!.levelHpa, 0.5)
    // Al quarantesimo piano, dopo un gradino che nessuno spiega; tornati giu' e' tutto come prima.
    val upstairs = home + (13..20).map { i -> sample(i * 900L, 1013.0 / factor(60.0) - 18.0 + zigzag(i), latitude = 43.8) }
    assertFalse(clean(upstairs).altitudeKnown)
    assertQuiet(clean(upstairs))
    val down = clean(upstairs + (21..30).map { i -> sample(i * 900L, 1013.0 / factor(60.0) + zigzag(i), latitude = 43.8) })
    assertTrue(down.altitudeKnown)
    assertQuiet(down)
    // Senza nessuna quota in archivio.
    assertFalse(clean(home.map { it.copy(altitudeMeters = null) }).altitudeKnown)
    // Una lettura senza quota nello stesso posto non la fa dimenticare.
    assertTrue(clean(home + sample(13 * 900L, 1013.0 / factor(60.0), latitude = 43.801)).altitudeKnown)
  }

  /** Casa a 60 m, ufficio [rise] metri piu' in alto a dodici chilometri, tre quarti d'ora di auto; [sea] e' la pressione vera. */
  private fun commuter(rise: Double, days: Int, until: Double, office: Double? = null, home: Double? = 60.0, sea: (Double) -> Double = { 1013.0 }) =
    generateSequence(0.0) { it + 0.25 }.takeWhile { it <= (days - 1) * 24 + until }.map { hour ->
      val clock = hour % 24
      val away = clock >= 8.75 && clock < 18.0
      val driving = clock >= 8.0 && clock < 8.75 || clock >= 18.0 && clock < 18.75
      sample(
        (hour * 3_600).toLong(), sea(hour) / factor(if (away) 60.0 + rise else 60.0) + zigzag((hour * 4).toInt()),
        activity = if (driving) ActivityKind.IN_VEHICLE else ActivityKind.STILL,
        altitude = if (driving) null else if (away) office else home, latitude = if (away) 43.908 else 43.8,
      )
    }.toList()

  /** [forecast]: la pressione al mare prevista, alle ore di [commuter]. */
  private fun cleanAt(samples: List<PressureSample>, grounds: List<GroundPoint> = emptyList(), forecast: (Double) -> Double? = { null }) =
    CleaningPipeline(tideEstimator = null).process(
      samples, referenceAltitudeMeters = 60.0, referencePlace = 43.8 to 11.2, grounds = grounds, forecast = { forecast((it - start) / 3_600_000.0) },
    )

  private fun CleaningResult.at(hour: Double) = filtered.minByOrNull { abs(it.timestampMillis - (start + (hour * 3_600_000).toLong())) }!!.levelHpa

  @Test
  fun `tornati a casa il dislivello non e' un crollo, e la settimana nel grafico resta ferma`() {
    for (rise in listOf(-100.0, -60.0, -40.0, 60.0, 200.0)) for ((office, home) in listOf(null to 60.0, 60.0 + rise to null, null to null, 60.0 + rise to 60.0)) {
      val evening = cleanAt(commuter(rise, days = 1, until = 19.75, office = office, home = home))
      assertTrue("$rise $office $home: ${evening.at(17.0)} -> ${evening.at(19.75)}", abs(evening.at(19.75) - evening.at(17.0)) < 0.5)
      assertTrue(evening.filtered.all { abs(it.trendHpaPerHour) < 0.7 })
      assertEquals("$rise $office $home: a casa la quota si ritrova", AltitudeSource.MEASURED, evening.altitudeSource)
    }
    val week = cleanAt(commuter(-60.0, days = 7, until = 22.0))
    for (day in 0..6) assertEquals("giorno $day", 1013.0, week.at(day * 24 + 3.0), 0.3)
    assertTrue(week.altitudeKnown)
    // Il tempo passato mentre si era fuori si ritrova tutto, viaggi compresi.
    val falling = cleanAt(commuter(-60.0, days = 1, until = 22.0, sea = { 1013.0 - 0.5 * (it - 8.0).coerceIn(0.0, 12.0) }))
    assertEquals(-6.0, falling.at(22.0) - falling.at(7.0), 0.3)
  }

  /** Il primo giorno in ufficio si impara lo scarto; dal secondo una burrasca lungo la strada si vede. */
  @Test
  fun `in un posto ignoto gia' visto il righello e' quello di prima`() {
    val twice = cleanAt(commuter(60.0, days = 2, until = 11.0, sea = { 1013.0 - 6.0 * ((it - 32.0) / 0.75).coerceIn(0.0, 1.0) }))
    assertEquals(AltitudeSource.UNKNOWN, twice.altitudeSource)
    assertEquals(-6.0, twice.at(35.0) - twice.at(31.0), 0.5)
  }

  /** Su e giu' in seggiovia fra 900 e 1400 metri, con la quota misurata a ogni lettura: il mare e' fermo. */
  @Test
  fun `in salita vale la quota di adesso, non la mediana di tre quarti d'ora`() {
    val home = (0..20).map { i -> sample(i * 900L, 1013.0 / factor(60.0) + zigzag(i), altitude = 60.0, latitude = 43.8) }
    val slopes = (24..50).map { i ->
      val altitude = 900.0 + 100.0 * abs((i % 10) - 5)
      sample(i * 900L, 1013.0 / factor(altitude) + zigzag(i), altitude = altitude + zigzag(i) * 100, latitude = 44.2)
    }
    val result = cleanAt(home + slopes)
    assertEquals("nessuna lettura scartata", home.size + slopes.size, result.cleaned.size)
    assertTrue("${result.filtered.map { it.levelHpa }}", result.filtered.all { abs(it.levelHpa - 1013.0) < 1.5 && abs(it.trendHpaPerHour) < 1.0 })
  }

  /** Il terreno dice il dislivello, mai il tempo: al ventesimo piano sbaglierebbe di otto hPa. Quello lo dice la previsione. */
  @Test
  fun `col terreno la quota si conosce, il tempo del viaggio e' quello che vede la previsione`() {
    fun ground(latitude: Double, elevation: Double, error: Double = 50.0) = GroundPoint(latitude, 11.2, elevation, error)
    // Il GPS di casa dice 60 m sull'ellissoide, il terreno 15 sul mare: conta solo la differenza fra i due posti.
    val grounds = listOf(ground(43.8, 15.0), ground(43.908, 75.0))
    for (floor in listOf(0.0, 8.0, 70.0, -40.0)) {
      val steady = cleanAt(commuter(60.0 + floor, days = 1, until = 17.0), grounds)
      assertEquals(AltitudeSource.TERRAIN, steady.altitudeSource)
      assertEquals(120.0, steady.reductionAltitudeMeters, 0.0)
      assertNull("mai per tarare", steady.calibrationPoint)
      assertEquals("$floor metri sopra la strada", steady.at(7.0), steady.at(12.0), 0.1)
    }
    // Sei hPa di burrasca mentre si guidava: se la vede la previsione si', se no meglio nessun avviso che uno inventato.
    fun storm(hour: Double) = 1013.0 - 6.0 * ((hour - 8.0) / 0.75).coerceIn(0.0, 1.0)
    val rough = listOf(ground(43.8, 15.0, error = 1_000.0), ground(43.908, 75.0, error = 1_000.0))
    for ((known, source) in listOf(grounds to AltitudeSource.TERRAIN, rough to AltitudeSource.UNKNOWN, emptyList<GroundPoint>() to AltitudeSource.UNKNOWN)) {
      val trip = commuter(60.0, days = 1, until = 10.0, sea = ::storm)
      val seen = cleanAt(trip, known) { storm(it) + 2.0 }
      assertEquals(source, seen.altitudeSource)
      assertEquals(-6.0, seen.at(10.0) - seen.at(7.0), 0.3)
      val blind = cleanAt(trip, known) { 1015.0 }
      assertEquals(0.0, blind.at(10.0) - blind.at(7.0), 0.3)
    }
  }

  /** Citta' in collina: a due chilometri la posizione dice che non si e' a casa, prima che arrivi il terreno. */
  @Test
  fun `entro tre chilometri un posto e' un altro se le posizioni sono precise`() {
    fun office(accuracy: Double?, grounds: List<GroundPoint> = emptyList(), kilometers: Double = 2.0) = cleanAt((0..40).map { i ->
      val away = i >= 20
      sample(i * 900L, 1013.0 / factor(if (away) 140.0 else 60.0) + zigzag(i), altitude = 60.0.takeUnless { away }, latitude = if (away) 43.8 + kilometers / 111.195 else 43.8)
        .copy(horizontalAccuracyMeters = accuracy)
    }, grounds)
    for (precise in listOf(office(30.0), office(30.0, kilometers = 0.5), office(null, listOf(GroundPoint(43.8, 11.2, 15.0, 30.0), GroundPoint(43.8 + 2.0 / 111.195, 11.2, 95.0, 30.0))))) {
      assertTrue("la quota non e' quella di casa", precise.altitudeSource != AltitudeSource.MEASURED)
      assertNull(precise.calibrationPoint)
      assertEquals(precise.at(4.0), precise.at(10.0), 0.3)
    }
    // Le sole celle ballano di chilometri anche da fermi: da sole non spostano nessuno.
    assertEquals(AltitudeSource.MEASURED, office(1_500.0).altitudeSource)
    assertEquals(AltitudeSource.MEASURED, office(30.0, kilometers = 0.2).altitudeSource)
  }

  /** La quota misurata una volta resta scritta accanto al terreno del posto: vale anche quando i campioni sono scaduti. */
  @Test
  fun `la quota gia' misurata di un posto si ritrova, e ci si puo' tarare`() {
    val there = (0..40).map { i -> sample(i * 900L, 1013.0 / factor(140.0) + zigzag(i), latitude = 43.9).copy(horizontalAccuracyMeters = 30.0) }
    val known = cleanAt(there, listOf(GroundPoint(43.9, 11.2, 95.0, 30.0, altitudeMeters = 140.0)))
    assertEquals(AltitudeSource.MEASURED, known.altitudeSource)
    assertEquals(1013.0, known.calibrationPoint!!.seaLevelPressureHpa, 0.1)
    // Il dislivello si conta da un posto misurato, anche se nella finestra non c'e'.
    val terrain = cleanAt(there, listOf(GroundPoint(43.9, 11.2, 95.0, 30.0), GroundPoint(43.7, 11.2, 15.0, 30.0, altitudeMeters = 60.0)))
    assertEquals(AltitudeSource.TERRAIN, terrain.altitudeSource)
    assertEquals(1013.0, terrain.latest!!.levelHpa, 0.1)
    // Senza niente il numero lo da' la previsione, e non cambia quando casa esce dalla finestra.
    assertEquals(1015.0, cleanAt(there) { 1015.0 }.latest!!.levelHpa, 0.1)
  }

  /** Posizione spenta o di sole celle: ottanta metri a piedi non sono un crollo; un temporale previsto si', e da fermi sempre. */
  @Test
  fun `chi si muove senza sapere dov'e' sale, chi e' fermo vede il tempo`() {
    fun walk(minutes: Int, moving: ActivityKind = ActivityKind.WALKING, sea: (Double) -> Double = { 1013.0 }, climb: Double = 80.0) = (0..40).map { i ->
      val hour = i / 4.0
      val up = ((hour - 4.0) * 60 / minutes).coerceIn(0.0, 1.0)
      sample(i * 900L, sea(hour) / factor(60.0 + climb * up) + zigzag(i), activity = if (up > 0 && up < 1 || i == 16) moving else ActivityKind.STILL, altitude = 60.0.takeIf { up == 0.0 })
    }
    for (minutes in listOf(30, 60, 90)) {
      val top = cleanAt(walk(minutes))
      assertTrue("$minutes min: ${top.at(4.0)} -> ${top.at(7.0)}", abs(top.at(7.0) - top.at(4.0)) < 2.1)
      assertEquals(AltitudeSource.UNKNOWN, top.altitudeSource)
    }
    fun storm(hour: Double) = 1013.0 - 6.0 * ((hour - 4.0) / 1.5).coerceIn(0.0, 1.0)
    val forecast = cleanAt(walk(90, sea = ::storm, climb = 0.0)) { storm(it) }
    assertEquals(-6.0, forecast.at(7.0) - forecast.at(3.5), 0.4)
    val still = cleanAt(walk(90, ActivityKind.STILL, ::storm, climb = 0.0)) { 1013.0 }
    assertEquals(-6.0, still.at(7.0) - still.at(3.5), 0.4)
  }

  /** Otto hPa in un'ora e mezza che nessuno ha previsto, col telefono in mano ogni due letture. */
  @Test
  fun `col telefono in mano il temporale si vede se si sa di essere sempre li'`() {
    fun fall(latitude: Double?): Double = cleanAt((0..40).map { i ->
      sample(
        i * 900L, (1013.0 - 8.0 * ((i / 4.0 - 4.0) / 1.5).coerceIn(0.0, 1.0)) / factor(60.0) + zigzag(i), altitude = 60.0.takeIf { i < 16 },
        activity = if (i >= 16 && i % 2 == 0) ActivityKind.UNKNOWN else ActivityKind.STILL, confidence = if (i >= 16 && i % 2 == 0) 0 else 85, latitude = latitude,
      )
    }) { 1013.0 }.let { it.at(6.0) - it.at(3.5) }
    assertTrue("a casa: ${fall(43.8)}", fall(43.8) < -2.5)
    // Senza posizione potrebbe essere una salita: meglio nessun avviso che uno inventato.
    assertTrue("chissa' dove: ${fall(null)}", fall(null) > -1.5)
  }

  /** Posizione spenta: la finestra di ventiquattr'ore comincia in ufficio, ottanta metri piu' su, e nessuno lo dice. */
  @Test
  fun `se la finestra comincia al piano sbagliato lo dice la previsione`() {
    fun until(pass: Int) = cleanAt((0..pass).map { i ->
      val office = i < 16 || i >= 60
      sample(
        i * 900L, 1013.0 / factor(if (office) 140.0 else 60.0) + zigzag(i), activity = if (i == 16 || i == 60) ActivityKind.WALKING else ActivityKind.STILL, altitude = 60.0,
      )
    }) { 1014.0 }
    val evening = until(50)
    assertEquals("a casa la quota e' quella di casa", AltitudeSource.MEASURED, evening.altitudeSource)
    assertEquals(1013.0, evening.latest!!.levelHpa, 0.5)
    val morning = until(80)
    assertEquals("in ufficio no", AltitudeSource.UNKNOWN, morning.altitudeSource)
    assertEquals(1013.0, morning.latest!!.levelHpa, 1.0)
    for (hour in listOf(evening, morning)) assertNull("e nessuno dei due insegna", hour.calibrationPoint)
  }

  /** Otto hPa in un quarto d'ora, fermi e senza che niente li spieghi: un groppo, o l'ottavo piano dei vicini. La quota scritta e' copiata. */
  @Test
  fun `dopo un salto inspiegato la taratura aspetta il GPS`() {
    fun after(jump: Double, gps: Double?) = cleanAt((0..24).map { i ->
      sample(i * 900L, 1013.0 / factor(60.0) - (if (i >= 12) jump else 0.0) + zigzag(i), altitude = 60.0, latitude = 43.8)
        .copy(verticalAccuracyMeters = gps.takeIf { i == 24 })
    }).calibrationPoint
    assertTrue("niente salti", after(jump = 0.0, gps = null) != null)
    assertNull(after(jump = 8.0, gps = null))
    assertTrue("la quota e' sempre quella: era tempo", after(jump = 8.0, gps = 8.0) != null)
  }

  /** Con la localizzazione spenta la quota di casa vale finche' un salto non dice che ci si e' mossi; altrove no. */
  @Test
  fun `la quota di casa vale dove e' stata misurata, e per chi non dice dov'e'`() {
    fun still(latitude: Double?, hPa: (Int) -> Double = { 1005.0 }) = cleanAt((0..96).map { i -> sample(i * 900L, hPa(i) + zigzag(i), latitude = latitude) })
    assertTrue(still(latitude = null).altitudeKnown)
    assertTrue(still(latitude = 43.801).altitudeKnown)
    assertFalse("a dieci chilometri e' un altro posto", still(latitude = 43.9).altitudeKnown)
    assertFalse("salito in montagna", still(latitude = null) { if (it < 40) 1005.0 else 960.0 }.altitudeKnown)
    assertNull("nessuna misura: la taratura non si tocca", still(latitude = null).calibrationPoint)
  }

  @Test
  fun `una quota sbagliata dal GPS non e' un altro piano, il barometro non si e' mosso`() {
    val samples = (0..24).map { i -> sample(i * 900L, 1005.8 + zigzag(i), altitude = if (i in 10..16) 210.0 else 60.0, latitude = 43.8) }
    assertTrue(cleanAt(samples).cleaned.none { it.leapt })
  }

  @Test
  fun `nell'occhio dell'uragano col GPS acceso il salto e' tempo, con una quota copiata e' un ascensore`() {
    fun jump(error: Double?) = cleanAt((0..24).map { i ->
      sample(i * 900L, (if (i < 12) 985.0 else 1003.0) + zigzag(i), altitude = 60.0, latitude = 43.8).copy(verticalAccuracyMeters = error)
    })
    val eye = jump(8.0)
    assertTrue(eye.cleaned.none { it.leapt })
    assertEquals(18.0, eye.latest!!.levelHpa - eye.filtered.first().levelHpa, 0.5)
    val lift = jump(null)
    assertEquals(0.0, lift.latest!!.levelHpa - lift.filtered.first().levelHpa, 0.5)
  }

  @Test
  fun `il viaggio in auto in salita viene scartato per attivita'`() {
    val before = (0..6).map { i -> sample(i * 600L, 1013.0 + zigzag(i)) }
    // Venti minuti d'auto su per la montagna: la pressione crolla di 8 hPa, ma non e' meteo.
    val driving = (1..4).map { i ->
      sample(3600L + i * 300L, 1013.0 - i * 2.0, activity = ActivityKind.IN_VEHICLE)
    }
    // Arrivo in quota cinque minuti dopo: 8 hPa piu' in basso rispetto all'ultimo punto fermo.
    val after = (0..6).map { i -> sample(5100L + i * 600L, 1005.0 + zigzag(i)) }
    val result = pipeline.process(before + driving + after)

    assertEquals(4, result.rejected.count { it.reason == RejectionReason.VEHICLE })
    // Il salto residuo viene bocciato finche' il tasso non rientra sotto soglia (~48 minuti per
    // 8 hPa), poi la serie si riaggancia da sola al nuovo livello: e' il self-healing voluto.
    assertTrue(result.rejected.count { it.reason == RejectionReason.NON_WEATHER_JUMP } in 1..5)
    assertTrue(result.cleaned.any { it.stationPressureHpa < 1006.0 })
    assertTrue(result.filtered.isNotEmpty())
  }

  @Test
  fun `la caduta pre-temporalesca NON viene scartata - e' il segnale che cerchiamo`() {
    val calm = (0..12).map { i -> sample(i * 900L, 1013.0 + zigzag(i)) }
    val falling = (1..12).map { i ->
      sample(10800L + i * 900L, 1013.0 - i * 0.375 + zigzag(i)) // -1,5 hPa/h per 3 ore
    }
    val result = pipeline.process(calm + falling)

    assertTrue(result.rejected.isEmpty())
    assertTrue(result.discardedBursts.isEmpty())
    assertEquals(-1.5, result.latest!!.trendHpaPerHour, 0.35)
    assertTrue(PressureTrend.callsForSurveillance(result.latest!!.trendHpaPerHour))
  }

  @Test
  fun `alta pressione stabile - quiete su tutta la linea`() {
    val series = (0..24).map { i -> sample(i * 900L, 1028.0 + zigzag(i)) }
    val result = pipeline.process(series)

    assertTrue(result.rejected.isEmpty())
    assertEquals(0.0, result.latest!!.trendHpaPerHour, 0.1)
    assertEquals(1028.0, result.latest!!.levelHpa, 0.1)
  }

  @Test
  fun `un cambio di quota col GPS onesto viene compensato, non scartato`() {
    // Un'ora a 100 m, poi ci si sposta a 130 m (un punto ogni 15': fuori dalla finestra del
    // dislivello). La pressione di stazione cala di ~3,5 hPa, ma al livello del mare e' piatta.
    val seaLevel = 1013.0
    val low = (0..4).map { i ->
      sample(i * 900L, seaLevel / factor(100.0) + zigzag(i), altitude = 100.0)
    }
    val high = (5..9).map { i ->
      sample(i * 900L, seaLevel / factor(130.0) + zigzag(i), altitude = 130.0)
    }
    val result = pipeline.process(low + high)

    assertTrue(result.rejected.isEmpty())
    assertEquals(seaLevel, result.latest!!.levelHpa, 0.2)
    assertTrue(result.filtered.all { abs(it.trendHpaPerHour) < 0.5 })
  }

  /** Il ballonzolamento verticale del GPS, deterministico: sette valori che si ripetono. */
  private fun jitter(index: Int): Double =
    listOf(0.0, 9.0, -8.0, 7.0, -9.0, 8.0, -7.0)[index % 7]

  @Test
  fun `il ballonzolamento della quota GPS non entra nel segnale`() {
    // Sei ore ferme a cento metri con pressione al mare costante. La quota *dichiarata* dal GPS
    // balla di piu' o meno dieci metri, che ridotti punto per punto valgono 1,2 hPa: piu' del
    // segnale sinottico che stiamo cercando. Dopo la traccia di quota, la serie deve essere
    // piatta — un offset costante e' innocuo, il dente di sega no.
    val seaLevel = 1013.0
    val series = (0..24).map { i ->
      sample(i * 900L, seaLevel / factor(100.0) + zigzag(i), altitude = 100.0 + jitter(i))
    }
    val result = pipeline.process(series)

    val levels = result.filtered.map { it.levelHpa }
    assertTrue("escursione del livello: ${levels.max() - levels.min()}", levels.max() - levels.min() < 0.15)
    assertTrue(result.filtered.all { abs(it.trendHpaPerHour) < 0.15 })
    // La quota di riduzione e' una sola per tutta la serie: nessun punto porta la propria.
    assertEquals(1, result.cleaned.map { it.reductionAltitudeMeters }.distinct().size)
  }

  @Test
  fun `la finestra che scorre non ridisegna la curva`() {
    // Ventiquattro ore, e poi le stesse venti ore finali. Con la quota di riferimento persistita
    // le due letture devono dare lo stesso livello: prima la mediana dell'intera finestra
    // cambiava con la finestra, e la curva traslava a ogni refresh.
    val seaLevel = 1013.0
    val series = (0..96).map { i ->
      sample(i * 900L, seaLevel / factor(100.0) + zigzag(i), altitude = 100.0 + jitter(i))
    }
    val whole = pipeline.process(series, referenceAltitudeMeters = 100.0)
    val tail = pipeline.process(series.drop(16), referenceAltitudeMeters = 100.0)

    assertEquals(whole.latest!!.levelHpa, tail.latest!!.levelHpa, 0.05)
    assertEquals(100.0, whole.reductionAltitudeMeters, 1e-9)
  }

  @Test
  fun `un trasloco confermato e' un gradino, non una tendenza`() {
    // Il GPS e' cieco (nessuna quota), ma la serie vive davvero tre hPa piu' in basso da un
    // certo punto in poi: tre punti d'accordo su venti minuti bastano a dichiararlo.
    val before = (0..8).map { i -> sample(i * 900L, 1013.0 + zigzag(i)) }
    val after = (9..16).map { i -> sample(i * 900L, 1010.0 + zigzag(i)) }
    val result = pipeline.process(before + after)

    assertEquals(1010.0, result.latest!!.levelHpa, 0.3)
    // Senza la dichiarazione del gradino, tre hPa in un quarto d'ora sono -12 hPa/h.
    assertTrue("tendenza: ${result.latest!!.trendHpaPerHour}", abs(result.latest!!.trendHpaPerHour) < 1.2)
    assertTrue(result.cleaned.any { it.levelStep })
  }

  @Test
  fun `il bias del dispositivo si sottrae prima di tutto`() {
    val series = (0..8).map { i -> sample(i * 900L, 1015.0) }
    val result = pipeline.process(series, calibration = DeviceCalibration(biasHpa = 2.0))

    assertEquals(1013.0, result.latest!!.levelHpa, 0.05)
  }

  @Test
  fun `la temperatura reale cambia la riduzione`() {
    val series = (0..8).map { i -> sample(i * 900L, 1000.0, altitude = 200.0) }
    val standard = pipeline.process(series).latest!!.levelHpa
    val warm = pipeline.process(series, temperatureCelsius = 30.0).latest!!.levelHpa

    assertTrue(warm < standard)
  }

  @Test
  fun `senza campioni nessun crash e nessuna stima`() {
    val result = pipeline.process(emptyList())
    assertNull(result.latest)
    assertTrue(result.cleaned.isEmpty() && result.rejected.isEmpty())
  }

  @Test
  fun `i conteggi per stadio raccontano cosa e' stato mangiato`() {
    val base = (0..6).map { i -> sample(i * 600L, 1013.0) }
    val vehicle = sample(4000, 1010.0, activity = ActivityKind.IN_VEHICLE)
    val burst = (0 until 30).map { i ->
      sample(4500L + i, 1013.0 - i * 0.04, source = SampleSource.MANUAL_BURST)
        .copy(burstId = "ascensore-in-raffica")
    }
    val counts = pipeline.process(base + vehicle + burst).rejectionCounts()

    assertEquals(1, counts[RejectionReason.VEHICLE])
    assertEquals(1, counts[RejectionReason.ANOMALOUS_VARIANCE])
  }
}
