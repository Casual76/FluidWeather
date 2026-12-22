package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** La fine della pioggia si annuncia quando si arriva all'asciutto, una volta sola: la politica vera, giro dopo giro, col suo registro. */
class RainEndTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val minute = 60_000L
  private val noon = 1_781_517_600_000L

  private fun fused(t: Long, pop: Double?, mm: Double?, kind: WeatherKind? = WeatherKind.CLOUDY) = FusedHour(t, buildMap {
    pop?.let { put(FusionVariables.PRECIP_PROBABILITY, FusedValue(it, emptyList())) }
    mm?.let { put(FusionVariables.PRECIPITATION, FusedValue(it, emptyList())) }
  }, kind)

  /** Le ore da mezzogiorno in poi, una lettera per ora: L probabile, P possibile, `.` asciutta. */
  private fun day(levels: String) = (-6..-1).map { fused(noon + it * hour, 5.0, 0.0) } + levels.mapIndexed { i, c ->
    when (c) {
      'L' -> fused(noon + i * hour, 90.0, 2.0, WeatherKind.RAIN)
      'P' -> fused(noon + i * hour, 45.0, 0.1)
      else -> fused(noon + i * hour, 5.0, 0.0)
    }
  }

  private data class Said(val at: Long, val kind: TransitionKind, val event: Long)

  /** I giri del ciclo ogni [every] minuti; [hours] puo' cambiare da un giro all'altro. */
  private fun rounds(from: Long, to: Long, every: Int, settings: NotificationSettings = quietless, hours: (Long) -> List<FusedHour>): List<Said> {
    var ledger = NotificationLedger()
    val said = mutableListOf<Said>()
    var now = from
    while (now <= to) {
      val seen = hours(now)
      val decision = AlertPolicy.decide(texts = ItalianTexts, inputs = AlertInputs(now, rome, settings, ledger, null, seen, emptyList(),
        shortRangeSteps = NextHoursTimelineModel.fuse(now, seen, null, horizonMinutes = 180)))
      ledger = decision.baseLedger
      decision.planned.forEach { plan ->
        ledger = plan.applyToLedger(ledger)
        when (val m = plan.mutation) {
          is LedgerMutation.PrecipitationOnset -> said += Said(now, TransitionKind.ONSET, m.atMillis)
          is LedgerMutation.PrecipitationEnd -> said += Said(now, TransitionKind.END, m.atMillis)
          else -> Unit
        }
      }
      if (decision.cancelPrecipitationAlert) assertTrue("mai ritirare cio' che si e' appena detto", decision.planned.isEmpty())
      ledger = ledger.copy(lastCycleAtMillis = now)
      now += every * minute
    }
    return said
  }

  private val quietless = NotificationSettings(precipitation = true, nowcastAlert = false, officialAlerts = false, dailyOrdinaryBudget = 0)
  private fun List<Said>.ends() = filter { it.kind == TransitionKind.END }.map { (it.event - noon) / hour.toDouble() }
  private fun List<Said>.onsets() = filter { it.kind == TransitionKind.ONSET }.map { (it.event - noon) / hour.toDouble() }
  private fun walk(levels: String, every: Int = 15) = rounds(noon + 7 * minute, noon + levels.length * hour - hour, every) { day(levels) }

  @Test
  fun `la pioggia che sfuma passando da possibile si annuncia finita una volta, con qualunque passo del ciclo`() {
    for (every in listOf(5, 15, 20, 30, 60)) {
      assertEquals("ogni $every", listOf(3.0), walk("..L.......", every).ends())
      assertEquals("ogni $every", listOf(4.0), walk("..LP......", every).ends())
      assertEquals("ogni $every", listOf(5.0), walk("..LPP.....", every).ends())
      assertEquals("ogni $every", listOf(9.0), walk("..LPPPPPP......", every).ends())
      assertEquals("ogni $every", listOf(2.0), walk("..LPP.....", every).onsets())
    }
  }

  @Test
  fun `se la pioggia riprende non si ripete ne' l'inizio ne' la fine`() {
    // Una pausa solo possibile: la stessa pioggia, un inizio e una fine.
    walk("..LLPLLP.....").let { assertEquals(listOf(2.0), it.onsets()); assertEquals(listOf(8.0), it.ends()) }
    // Un'ora asciutta in mezzo: la fine detta per le 15 vale anche per lo strascico delle 17.
    walk("..L.L......").let { assertEquals(listOf(2.0), it.onsets()); assertEquals(listOf(3.0), it.ends()) }
    // Un temporale di sera e' un'altra pioggia, con la sua fine.
    walk("..L......LP.....").let { assertEquals(listOf(2.0, 9.0), it.onsets()); assertEquals(listOf(3.0, 11.0), it.ends()) }
    walk("..LL...L......").let { assertEquals(listOf(2.0, 7.0), it.onsets()); assertEquals(listOf(4.0, 8.0), it.ends()) }
    // Anche se finisce a due ore dalla fine di prima: l'inizio e' stato detto, la fine gli spetta.
    walk("..LL.L......").let { assertEquals(listOf(2.0, 5.0), it.onsets()); assertEquals(listOf(4.0, 6.0), it.ends()) }
  }

  @Test
  fun `dove la correzione dei sensori si attenua non comincia nessuna pioggia`() {
    // Per i modelli piove dalle 15; il barometro abbassa le 15 e le 16, le 17 sono fuori dalla sua portata.
    fun hours(model: RainLevel?) = day("...PPL....").map { if (it.rainLevel == RainLevel.POSSIBLE) it.copy(modelRainLevel = model) else it }
    val now = noon + 3 * hour + 50 * minute
    assertEquals(null, PrecipitationTransitions.next(hours(RainLevel.LIKELY), now))
    assertEquals(noon + 5 * hour, PrecipitationTransitions.next(hours(null), now)?.atMillis)
  }

  @Test
  fun `se smette prima del previsto si dice al primo giro che lo vede`() {
    // Fino alle 14:20 le ore dicono pioggia fino a sera; il giro dopo e' tutto asciutto.
    val said = rounds(noon + 7 * minute, noon + 6 * hour, 15) { now -> if (now < noon + 140 * minute) day("..LLLLLL...") else day("...........") }
    assertEquals(listOf(noon + 142 * minute), said.filter { it.kind == TransitionKind.END }.map { it.event })
    // Dopo una notte senza giri invece non si racconta una fine di chissa' quando.
    val asleep = rounds(noon + 127 * minute, noon + 20 * hour, 17 * 60) { now -> if (now < noon + 3 * hour) day("..LLL") else day(".".repeat(24)) }
    assertTrue("$asleep", asleep.none { it.kind == TransitionKind.END })
  }

  @Test
  fun `tornando in un posto non si racconta la fine della pioggia di quando si e' partiti`() {
    fun ends(ledger: NotificationLedger, now: Long) =
      AlertPolicy.decide(AlertInputs(now, rome, quietless, ledger, null, day("L.........."), emptyList()), ItalianTexts).planned.size
    val raining = NotificationLedger(rainOpenAtMillis = noon, lastCycleAtMillis = noon, lastCyclePlaceKey = "gps", rainPlaceKey = "gps")
    val away = raining.forPlace("place-7", noon)
    assertEquals(null, away.rainOpenAtMillis)
    fun back(at: Long) = away.copy(lastCycleAtMillis = at, lastCyclePlaceKey = "place-7").forPlace("gps", at)
    assertEquals(noon, back(noon + 2 * hour).rainOpenAtMillis)
    // L'ultimo giro e' di un quarto d'ora fa, ma era altrove.
    assertEquals(0, ends(back(noon + 2 * hour), noon + 2 * hour + 15 * minute))
    // Chi non si e' mosso la legge.
    assertEquals(1, ends(raining.copy(lastCycleAtMillis = noon + 5 * hour), noon + 5 * hour + 15 * minute))
    // Un giro «di domani» e' di quando il telefono era avanti: da allora puo' essere passato di tutto.
    assertEquals(0, ends(raining.copy(lastCycleAtMillis = noon + 29 * hour), noon + 5 * hour + 15 * minute))
    // Dopo ore che nessuno guarda, quella pioggia e' finita chissa' quando: non resta aperta per il giro dopo ancora.
    assertEquals(null, back(noon + 5 * hour).rainOpenAtMillis)
  }

  @Test
  fun `chi vede piovere non legge che ha smesso, e nella fascia silenziosa si aspetta`() {
    val raining = AlertInputs(noon, rome, quietless, NotificationLedger(rainOpenAtMillis = noon - 15 * minute, lastCycleAtMillis = noon - 15 * minute),
      null, day("....."), emptyList(), rainingNow = true)
    assertTrue(AlertPolicy.decide(raining, ItalianTexts).planned.isEmpty())
    assertEquals(noon, AlertPolicy.decide(raining, ItalianTexts).baseLedger.rainOpenAtMillis)
    assertEquals(1, AlertPolicy.decide(raining.copy(rainingNow = false), ItalianTexts).planned.size)
    // Mezzogiorno e' in fascia fino alle 16: la fine delle 15 non suona, ne' allora ne' dopo.
    val quiet = quietless.copy(quietHoursEnabled = true, quietStartHour = 11, quietEndHour = 16)
    assertEquals(emptyList<Double>(), rounds(noon, noon + 9 * hour, 15, quiet) { day("..L.......") }.ends())
  }

  @Test
  fun `una pioggia solo possibile non suona, e l'ora detta e' quella delle altre schermate`() {
    fun light(pop: Double, mm: Double) = rounds(noon + 7 * minute, noon + 6 * hour, 15) {
      (0..10).map { if (it == 2) fused(noon + it * hour, pop, mm, WeatherKind.DRIZZLE) else fused(noon + it * hour, 5.0, 0.0) }
    }
    assertEquals(RainLevel.POSSIBLE, RainLevels.of(30.0, 0.3, WeatherKind.DRIZZLE))
    assertEquals(emptyList<Said>(), light(30.0, 0.3))
    val said = light(90.0, 2.0).first()
    assertEquals(TransitionKind.ONSET, said.kind)
    // Annunciata alle 12:07 per le 14:00, non per le 14:07.
    assertEquals(noon + 7 * minute, said.at)
    assertEquals(noon + 2 * hour, said.event)
  }

  // ------------------------------------------------------------------------ previsioni vere

  private fun JsonElement?.numbers() = (this as JsonArray).map { if (it is JsonNull) null else (it as JsonPrimitive).doubleOrNull }

  /** Open-Meteo, 12 citta', 7 giorni, scaricate il 22/12/2026 per la review: millimetri e percentuale dell'ora **prima** della riga. */
  private fun cities(): Map<String, List<FusedHour>> {
    val text = javaClass.classLoader!!.getResourceAsStream("rain-12-cities-2026-12-22.json")!!.bufferedReader().readText()
    return (Json.parseToJsonElement(text) as JsonObject).mapValues { (_, city) ->
      city as JsonObject
      val start = city.getValue("start").jsonPrimitive.long * 1_000L
      val mm = city["mm"].numbers(); val pop = city["pop"].numbers(); val code = city["code"].numbers()
      (0 until mm.size - 1).map { i ->
        val wet = code[i + 1]?.toInt() in 51..99
        fused(start + i * hour, pop[i + 1], mm[i + 1], if (wet) WeatherKind.RAIN else WeatherKind.CLOUDY)
      }
    }
  }

  @Test
  fun `sulle previsioni vere di dodici citta' ogni pioggia che arriva all'asciutto si annuncia finita`() {
    // Le fini che contano: la pioggia smette di essere probabile e si arriva all'asciutto prima di altra pioggia.
    val expected = cities().mapValues { (_, hours) ->
      hours.indices.drop(1).filter { i -> hours[i - 1].rainLevel == RainLevel.LIKELY && hours[i].rainLevel != RainLevel.LIKELY }
        .mapNotNull { i -> hours.drop(i).firstOrNull { it.rainLevel != RainLevel.POSSIBLE }?.takeIf { it.rainLevel == RainLevel.DRY }?.timestampMillis }
    }
    assertEquals(22, expected.values.sumOf { it.size })
    for (every in listOf(15, 30, 60)) {
      val said = cities().mapValues { (_, hours) ->
        rounds(hours.first().timestampMillis + 7 * minute, hours.last().timestampMillis, every) { hours }
      }
      val ends = said.mapValues { (_, s) -> s.filter { it.kind == TransitionKind.END }.map { it.event } }
      println("Fine pioggia, giri ogni $every minuti: ${ends.values.sumOf { it.size }} avvisi su ${expected.values.sumOf { it.size }} fini; inizi ${said.values.sumOf { s -> s.count { it.kind == TransitionKind.ONSET } }}")
      for ((city, hours) in expected) assertEquals("$city, ogni $every: ${ends.getValue(city).map(Instant::ofEpochMilli)}", hours, ends.getValue(city))
    }
  }
}
