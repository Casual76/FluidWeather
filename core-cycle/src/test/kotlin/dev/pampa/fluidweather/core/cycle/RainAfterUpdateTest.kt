package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.RainCorrection
import dev.pampa.fluidweather.core.weather.radar.*
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chi aggiorna: la 2.1.3 (la sua politica della pioggia, copiata dal tag) lascia il registro, poi parte quella di oggi. Le giornate sono
 * del revisore della 2.2.0, che cosi' ha trovato una forte rimasta muta e la fine di piogge mai arrivate.
 */
class RainAfterUpdateTest {
  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val minute = 60_000L
  private val noon = 1_781_517_600_000L
  private val settings = NotificationSettings(nowcastAlert = false)

  private fun fused(t: Long, pop: Double?, mm: Double?, kind: WeatherKind? = WeatherKind.CLOUDY) = FusedHour(t, buildMap {
    pop?.let { put(FusionVariables.PRECIP_PROBABILITY, FusedValue(it, emptyList())) }
    mm?.let { put(FusionVariables.PRECIPITATION, FusedValue(it, emptyList())) }
  }, kind)

  private fun day(levels: String) = (-6..-1).map { fused(noon + it * hour, 5.0, 0.0) } + levels.mapIndexed { i, c ->
    when (c) {
      'L' -> fused(noon + i * hour, 90.0, 2.0, WeatherKind.RAIN)
      'l' -> fused(noon + i * hour, 80.0, 0.3, WeatherKind.DRIZZLE)
      'P' -> fused(noon + i * hour, 45.0, 0.1)
      else -> fused(noon + i * hour, 5.0, 0.0)
    }
  }

  // --- 2.1.3, PrecipitationTransitions e AlertPolicy dal tag stable-fluidweather-v2.1.3

  private fun isWet(h: FusedHour): Boolean {
    val probability = h.values[FusionVariables.PRECIP_PROBABILITY]?.value
    val amount = h.values[FusionVariables.PRECIPITATION]?.value
    return (probability != null && probability >= 60.0) || (amount != null && amount >= 0.2)
  }

  private fun oldNext(hours: List<FusedHour>, nowMillis: Long): PrecipitationTransition? {
    val sorted = hours.sortedBy { it.timestampMillis }
    val current = sorted.firstOrNull { it.timestampMillis <= nowMillis && nowMillis - it.timestampMillis < hour } ?: return null
    val currentlyWet = isWet(current)
    val upcoming = sorted.filter { it.timestampMillis > current.timestampMillis && it.timestampMillis - nowMillis <= 75 * minute }
    val turn = upcoming.firstOrNull { isWet(it) != currentlyWet } ?: return null
    return PrecipitationTransition(if (currentlyWet) TransitionKind.END else TransitionKind.ONSET, turn.timestampMillis, if (currentlyWet) current.kind else turn.kind)
  }

  private fun clock(m: Long) = Instant.ofEpochMilli(m).atZone(rome).toLocalDateTime().toString().substring(8, 16)

  private fun old(from: Long, to: Long, start: NotificationLedger = NotificationLedger(), every: Int = 15, hours: (Long) -> List<FusedHour>): NotificationLedger {
    var ledger = start
    var now = from
    while (now <= to) {
      oldNext(hours(now), now)?.let { t ->
        val already = if (t.kind == TransitionKind.ONSET) ledger.precipitationOnsetMillis else ledger.precipitationEndMillis
        if (already == null || abs(t.atMillis - already) > 2 * hour) {
          ledger = if (t.kind == TransitionKind.ONSET) ledger.copy(precipitationOnsetMillis = t.atMillis) else ledger.copy(precipitationEndMillis = t.atMillis)
        }
      }
      ledger = ledger.copy(lastCycleAtMillis = now)
      now += every * minute
    }
    return ledger
  }

  // --- oggi. [fix] = false: senza ricordare la pioggia della 2.1.3 (con rainPlaceKey gia' scritta `saidByOldApp` non si chiama).

  private data class Rung(val at: Long, val kind: TransitionKind, val event: Long, val text: String)

  private fun new(start: NotificationLedger, from: Long, to: Long, fix: Boolean = true, every: Int = 15, radar: (Long) -> RainCorrection? = { null }, hours: (Long) -> List<FusedHour>): List<Rung> {
    var ledger = if (fix) start else start.copy(rainPlaceKey = "gps")
    val said = mutableListOf<Rung>()
    var now = from
    while (now <= to) {
      val models = hours(now)
      val seen = radar(now)
      val steps = if (models.isEmpty()) emptyList() else NextHoursTimelineModel.fuse(now, models, seen, horizonMinutes = 180)
      val d = AlertPolicy.decide(texts = ItalianTexts, inputs = AlertInputs(now, rome, settings, ledger.forPlace("gps", now, BackgroundCycle::sameRainPlace), null, seen?.applyTo(models, now) ?: models, emptyList(),
        rainingNow = seen?.radarSeesRain(now) == true, shortRangeSteps = steps, modelHours = models))
      ledger = d.baseLedger
      d.planned.forEach { plan ->
        ledger = plan.applyToLedger(ledger)
        val m = plan.mutation
        val r = when (m) {
          is LedgerMutation.PrecipitationOnset -> Rung(now, TransitionKind.ONSET, m.atMillis, "${plan.notification.title} · ${plan.notification.text}")
          is LedgerMutation.PrecipitationEnd -> Rung(now, TransitionKind.END, m.atMillis, "${plan.notification.title} · ${plan.notification.text}")
          else -> null
        }
        if (r != null) said += r
      }
      ledger = ledger.copy(lastCycleAtMillis = now, lastCyclePlaceKey = "gps")
      now += every * minute
    }
    return said
  }


  /** Annunciata per le 14, alle 13:15 la previsione cambia: non piove mai. Si aggiorna alle 17. */
  @Test fun `una pioggia annunciata e mai arrivata non si dice finita ore dopo`() {
    val hours = { now: Long -> if (now < noon + 75 * minute) day("..LL........") else day("............") }
    val left = old(noon + 5 * minute, noon + 5 * hour, hours = hours)
    val without = new(left, noon + 5 * hour + 5 * minute, noon + 8 * hour, fix = false, hours = hours)
    val said = new(left, noon + 5 * hour + 5 * minute, noon + 8 * hour, hours = hours)
    assertEquals("senza la correzione", emptyList<Rung>(), without)
    assertEquals(emptyList<Rung>(), said)
  }

  /** Rovesci, previsione mai cambiata: piove 14-16 e 17-18. La seconda fine sta a due ore dalla prima e la 2.1.3 non la dice. */
  @Test fun `dopo due rovesci, l'ultimo finito da ore, niente fine in ritardo`() {
    val hours = { _: Long -> day("..LL.L..............") }
    val left = old(noon + 5 * minute, noon + 10 * hour, hours = hours)
    val without = new(left, noon + 10 * hour + 5 * minute, noon + 13 * hour, fix = false, hours = hours)
    val said = new(left, noon + 10 * hour + 5 * minute, noon + 13 * hour, hours = hours)
    assertEquals("senza la correzione", emptyList<Rung>(), without)
    assertEquals(emptyList<Rung>(), said)
  }

  /** Annunciata, poi il telefono resta senza rete (la 2.1.3 gira lo stesso, coi dati oltre i 90 minuti non decide): piove e smette. */
  @Test fun `una notte senza rete, si aggiorna la mattina`() {
    val hours = { now: Long -> if (now < noon + 90 * minute || now >= noon + 9 * hour) day("..LLL...............") else emptyList() }
    val left = old(noon + 5 * minute, noon + 9 * hour + 5 * minute, hours = hours)
    val without = new(left, noon + 9 * hour + 20 * minute, noon + 12 * hour, fix = false, hours = hours)
    val said = new(left, noon + 9 * hour + 20 * minute, noon + 12 * hour, hours = hours)
    assertEquals("senza la correzione", emptyList<Rung>(), without)
    assertEquals(emptyList<Rung>(), said)
  }

  /** Mai arrivata, il cielo resta «possibile», e quattro ore dopo ne arriva una vera, leggera. */
  @Test fun `una pioggia nuova e leggera si annuncia anche dopo un pomeriggio incerto`() {
    val hours = { now: Long -> if (now < noon + 75 * minute) day("..LL........") else day(".PPPPPlll....") }
    val left = old(noon + 5 * minute, noon + 4 * hour + 35 * minute, hours = hours)
    val without = new(left, noon + 4 * hour + 50 * minute, noon + 11 * hour, fix = false, hours = hours)
    val said = new(left, noon + 4 * hour + 50 * minute, noon + 11 * hour, hours = hours)
    // La stessa giornata con l'app di oggi dall'inizio.
    val always = new(NotificationLedger(), noon + 5 * minute, noon + 11 * hour, hours = hours)
    assertEquals("con l'app di oggi dall'inizio", 1, always.count { it.kind == TransitionKind.ONSET && it.event == noon + 6 * hour })
    assertEquals("senza la correzione", 1, without.count { it.kind == TransitionKind.ONSET })
    assertEquals(1, said.count { it.kind == TransitionKind.ONSET })
  }

  /** Mai arrivata, asciutto; si aggiorna alle 17 e alle 18 arriva una pioggia nuova. */
  @Test fun `la pioggia nuova dopo una mai arrivata`() {
    val hours = { now: Long -> if (now < noon + 75 * minute) day("..LL........") else day("......LL.....") }
    val left = old(noon + 5 * minute, noon + 4 * hour + 35 * minute, hours = hours)
    val without = new(left, noon + 5 * hour + 5 * minute, noon + 11 * hour, fix = false, hours = hours)
    val said = new(left, noon + 5 * hour + 5 * minute, noon + 11 * hour, hours = hours)
    assertEquals(without, said)
  }

  /** Debole, annunciata per le 14; si aggiorna alle 13:20, prima che cominci. Pioviggina, e alle 18 arriva quella forte. */
  @Test fun `la pioggia forte che segue quella debole appena annunciata suona`() {
    val hours = { _: Long -> day("..llllLL........") }
    val left = old(noon + 5 * minute, noon + 65 * minute, hours = hours)
    val without = new(left, noon + 80 * minute, noon + 9 * hour, fix = false, hours = hours)
    val said = new(left, noon + 80 * minute, noon + 9 * hour, hours = hours)
    val always = new(NotificationLedger(), noon + 5 * minute, noon + 9 * hour, hours = hours)
    val strong = { r: List<Rung> -> r.count { it.kind == TransitionKind.ONSET && it.event == noon + 6 * hour } }
    assertEquals("con l'app di oggi dall'inizio", 1, strong(always))
    assertEquals("senza la correzione", 1, strong(without))
    assertEquals("con la correzione", 1, strong(said))
  }

  private fun List<Rung>.startAt(event: Long) = count { it.kind == TransitionKind.ONSET && it.event == event }

  /** Pioviggina dalle 14, forte dalle 15: si aggiorna prima che cominci, o quando pioviggina gia'. */
  @Test fun `la forte che comincia un'ora dopo la debole annunciata suona`() {
    val hours = { _: Long -> day("..lLLL........") }
    val always = new(NotificationLedger(), noon + 5 * minute, noon + 8 * hour, hours = hours)
    assertEquals("con l'app di oggi dall'inizio", 1, always.startAt(noon + 3 * hour))
    for (at in listOf(65, 130)) {
      val said = new(old(noon + 5 * minute, noon + (at - 5) * minute, hours = hours), noon + at * minute, noon + 8 * hour, hours = hours)
      assertEquals("aggiornando dopo $at minuti: $said", 1, said.startAt(noon + 3 * hour))
    }
  }

  /** Il radar, letto a ogni giro, vede arrivare la pioggia alle [arrives]. */
  private fun radarArriving(arrives: Long) = { now: Long ->
    val frame = now - 5 * minute
    val raining = now >= arrives
    val eta = ((arrives - frame) / minute).toInt()
    RainCorrection(now, GeoPoint(43.77, 11.25)).withRadar(now, RadarReading(
      frameTimeMillis = frame, frameAgeMin = 5, boxKm = 30, atPointDbz = if (raining) 32 else 0, nearest = NearestEcho(if (raining) 0.0 else 12.0, 270, 32), searchedKm = 30.0,
      areaRainingPct = 20, maxDbz = 32, trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0,
      motion = Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0),
      eta = if (raining || eta > 60) null else Eta(eta, 32, null, 60), nowcastAtPoint = emptyList(), coverage = 1.0, confidence = 0.9, notes = emptyList(),
      geographicCoverage = GeographicCoverage.SUPPORTED, sampledAtMillis = now, manifestDownloadedAtMillis = now, tilesDownloadedAtMillis = now, coverageDownloadedAtMillis = now, complete = true))
  }

  /** Forte dalle 14 per i modelli, e cosi' l'ha annunciata la 2.1.3: il radar la vede arrivare piu' tardi, ma e' la stessa. */
  @Test fun `una forte gia' annunciata non risuona se il radar la vede arrivare dopo`() {
    val hours = { _: Long -> day("..LLLL......") }
    for (late in 0..55 step 5) for (at in listOf(65, 95, 110, 125, 140, 170)) {
      val left = old(noon + 5 * minute, noon + (at - 5) * minute, hours = hours)
      val said = new(left, noon + at * minute, noon + 6 * hour, radar = radarArriving(noon + 2 * hour + late * minute), hours = hours)
      assertEquals("radar +$late, aggiornando dopo $at minuti: $said", 0, said.count { it.kind == TransitionKind.ONSET })
    }
  }

  /** Forte dalle 14, un'ora di pioviggine e poi di nuovo forte: chi aggiorna alle 14:30, o alle 15:30, sa gia' che e' forte. */
  @Test fun `una forte gia' cominciata non risuona dopo una pausa leggera`() {
    for (levels in listOf("..LlLL......", "..LLlLL.....")) for (at in listOf(125, 150, 165, 185, 210)) {
      val hours = { _: Long -> day(levels) }
      val said = new(old(noon + 5 * minute, noon + (at - 5) * minute, hours = hours), noon + at * minute, noon + 9 * hour, hours = hours)
      assertEquals("$levels, aggiornando dopo $at minuti: $said", 0, said.count { it.kind == TransitionKind.ONSET })
    }
  }

  /** La 2.1.3 leggeva certe ore con un'ora di ritardo: la forte delle 14 l'aveva annunciata per le 15. */
  @Test fun `la stessa forte, annunciata un'ora dopo, non risuona`() {
    val hours = { _: Long -> day("..LlLL......") }
    val late = { _: Long -> day("...LlLL.....") }
    for (at in listOf(115, 125, 150)) {
      val left = old(noon + 5 * minute, noon + (at - 5) * minute, hours = late)
      assertEquals(noon + 3 * hour, left.precipitationOnsetMillis)
      val said = new(left, noon + at * minute, noon + 9 * hour, hours = hours)
      assertEquals("aggiornando dopo $at minuti: $said", 0, said.count { it.kind == TransitionKind.ONSET })
    }
  }

  /** Piove da ore, si aggiorna, e i primi due giri sono senza rete. */
  @Test fun `quella in corso non si riannuncia nemmeno se i dati arrivano tardi`() {
    val rain = day(".LLLLLLLL.....")
    val left = old(noon + 5 * minute, noon + 4 * hour, hours = { rain })
    val said = new(left, noon + 245 * minute, noon + 12 * hour, hours = { now -> if (now < noon + 270 * minute) emptyList() else rain })
    assertEquals("$said", 0, said.count { it.kind == TransitionKind.ONSET })
    assertEquals("$said", 1, said.count { it.kind == TransitionKind.END })
  }

  // --- previsioni vere (la stessa raccolta di RainEndTest)

  private fun JsonElement?.numbers() = (this as JsonArray).map { if (it is JsonNull) null else (it as JsonPrimitive).doubleOrNull }
  private fun cities(): Map<String, List<FusedHour>> {
    val text = javaClass.classLoader!!.getResourceAsStream("rain-12-cities-2026-12-22.json")!!.bufferedReader().readText()
    return (Json.parseToJsonElement(text) as JsonObject).mapValues { (_, city) ->
      city as JsonObject
      val start = city.getValue("start").jsonPrimitive.long * 1_000L
      val mm = city["mm"].numbers(); val pop = city["pop"].numbers(); val code = city["code"].numbers()
      (0 until mm.size - 1).map { i -> fused(start + i * hour, pop[i + 1], mm[i + 1], if (code[i + 1]?.toInt() in 51..99) WeatherKind.RAIN else WeatherKind.CLOUDY) }
    }
  }

  /** Si aggiorna a ogni ora di ogni giorno, su previsioni vere: nessuna fine per una pioggia che non c'e' da un'ora e mezza. */
  @Test fun `sulle previsioni vere niente fini false, e quella in corso si riannuncia molto meno`() {
    var updates = 0
    var again = 0
    var againBefore = 0
    val falseEnds = mutableListOf<String>()
    for ((city, hours) in cities()) {
      val first = hours.first().timestampMillis
      var ledger = NotificationLedger()
      for (u in 12 until hours.size - 6) {
        ledger = old(if (u == 12) first + 7 * minute else first + (u - 1) * hour + 7 * minute, first + u * hour, ledger) { hours }
        updates++
        val start = first + u * hour + 10 * minute
        val rained = { at: Long -> hours.any { it.rainLevel != RainLevel.DRY && it.timestampMillis + hour > at - 90 * minute && it.timestampMillis <= at } }
        val said = new(ledger, start, start + 3 * hour) { hours }
        val without = new(ledger, start, start + 3 * hour, fix = false) { hours }
        falseEnds += said.filter { it.kind == TransitionKind.END && !rained(it.at) }.map { "$city ${clock(it.at)} ${it.text}" }
        again += said.count { it.kind == TransitionKind.ONSET && it.event <= it.at }
        againBefore += without.count { it.kind == TransitionKind.ONSET && it.event <= it.at }
      }
    }
    println("aggiornamenti $updates; pioggia in corso riannunciata $again, senza ricordarla $againBefore; fini false ${falseEnds.size}")
    assertEquals(emptyList<String>(), falseEnds)
    assertTrue("$again contro $againBefore", again * 3 <= againBefore)
  }
}
