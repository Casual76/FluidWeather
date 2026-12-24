package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.RainCorrection
import dev.pampa.fluidweather.core.weather.RainOutlook
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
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

/**
 * L'inizio e la fine della pioggia si annunciano una volta sola, e cio' che resta in tendina segue lo schermo in silenzio: la
 * politica vera, giro dopo giro, col suo registro.
 */
class RainEndTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val minute = 60_000L
  private val noon = 1_781_517_600_000L

  private fun fused(t: Long, pop: Double?, mm: Double?, kind: WeatherKind? = WeatherKind.CLOUDY) = FusedHour(t, buildMap {
    pop?.let { put(FusionVariables.PRECIP_PROBABILITY, FusedValue(it, emptyList())) }
    mm?.let { put(FusionVariables.PRECIPITATION, FusedValue(it, emptyList())) }
  }, kind)

  /** Le ore da mezzogiorno in poi, una lettera per ora: L certa, u appena sicura (85%, 0,6 mm), l e m leggere (80 e 65%), P possibile, S neve, T temporale, `.` asciutta. */
  private fun day(levels: String) = (-6..-1).map { fused(noon + it * hour, 5.0, 0.0) } + levels.mapIndexed { i, c ->
    when (c) {
      'L' -> fused(noon + i * hour, 90.0, 2.0, WeatherKind.RAIN)
      'u' -> fused(noon + i * hour, 85.0, 0.6, WeatherKind.RAIN)
      'l' -> fused(noon + i * hour, 80.0, 0.3, WeatherKind.DRIZZLE)
      'm' -> fused(noon + i * hour, 65.0, 0.3, WeatherKind.DRIZZLE)
      'P' -> fused(noon + i * hour, 45.0, 0.1)
      'S' -> fused(noon + i * hour, 90.0, 2.0, WeatherKind.SNOW)
      'T' -> fused(noon + i * hour, 95.0, 9.0, WeatherKind.THUNDERSTORM)
      else -> fused(noon + i * hour, 5.0, 0.0)
    }
  }

  private data class Said(val at: Long, val kind: TransitionKind, val event: Long)

  /** I giri del ciclo ogni [every] minuti; [hours] puo' cambiare da un giro all'altro. [place] null = un giro senza posizione. */
  private fun rounds(from: Long, to: Long, every: Int, settings: NotificationSettings = quietless, tray: Tray = Tray(),
    start: NotificationLedger = NotificationLedger(), place: (Long) -> String? = { "gps" }, rain: (Long) -> RainCorrection? = { null },
    raining: (Long) -> Boolean = { false }, seenBefore: (Long) -> Boolean = { false }, hours: (Long) -> List<FusedHour>): List<Said> {
    var ledger = start
    val said = mutableListOf<Said>()
    var now = from
    while (now <= to) {
      val here = place(now)
      if (here != null) {
        val models = hours(now)
        val sensed = rain(now)
        val shown = sensed?.applyTo(models, now) ?: models
        val steps = NextHoursTimelineModel.fuse(now, models, sensed, horizonMinutes = 180)
        val decision = AlertPolicy.decide(texts = ItalianTexts, inputs = AlertInputs(now, rome, settings, ledger.forPlace(here, now, BackgroundCycle::sameRainPlace), null,
          shown, emptyList(), rainingNow = raining(now), shortRangeSteps = steps, rainSeenBefore = seenBefore(now)))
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
        tray.round(now, decision, RainOutlook.of(NextHoursTimelineModel.of(steps), shown, now))
      }
      ledger = ledger.copy(lastCycleAtMillis = now, lastCyclePlaceKey = here ?: NotificationLedger.NO_PLACE)
      now += every * minute
    }
    return said
  }

  /** La tendina, come la vede chi non la tocca: un avviso nuovo suona, uno corretto cambia in silenzio e solo se c'e' ancora. */
  private inner class Tray {
    val sounds = mutableListOf<String>()
    /** Che cosa c'era scritto dopo ogni giro. */
    val seen = linkedMapOf<Long, String?>()
    /** Dove la tendina e lo schermo dello stesso istante non andavano d'accordo. */
    val clashes = mutableListOf<String>()
    private var showing: AppNotification? = null

    fun round(now: Long, decision: AlertDecision, screen: RainOutlook) {
      if ((showing?.expiresAtMillis ?: Long.MAX_VALUE) <= now) showing = null
      if (decision.cancelPrecipitationAlert) showing = null
      decision.refreshed.forEach { assertTrue("in silenzio", it.onlyAlertOnce); if (showing != null) showing = it }
      decision.planned.forEach { showing = it.notification; sounds += "${clock(now)} ${it.notification.title} · ${it.notification.text}" }
      seen[now] = showing?.let { "${it.title} · ${it.text}" }
      clash(seen[now].orEmpty(), screen)?.let { clashes += "${clock(now)} «${seen[now]}»: $it" }
    }

    private fun clash(said: String, screen: RainOutlook): String? {
      val time = Regex("(?:verso|tra) le (\\d\\d:\\d\\d)", RegexOption.IGNORE_CASE).find(said)?.groupValues?.get(1)
      val next = screen.likely
      return when {
        "in arrivo" in said && next == null -> "lo schermo dice ${screen.now}, senza un inizio"
        "in arrivo" in said && screen.now != RainLevel.LIKELY && time != clock(next!!.startMillis) -> "lo schermo dice dalle ${clock(next.startMillis)}"
        "possibile" in said && (screen.now == RainLevel.LIKELY || next?.sure == true && next.startMillis <= screen.nowMillis + 2 * hour) -> "lo schermo dice che e' probabile"
        "smesso" in said && screen.now == RainLevel.LIKELY -> "lo schermo dice che piove"
        else -> null
      }
    }

    fun at(millis: Long): String? = seen.entries.last { it.key <= millis }.value
  }

  private fun clock(millis: Long) = Instant.ofEpochMilli(millis).atZone(rome).toLocalTime().toString().take(5)
  private fun gps(latitude: Double, longitude: Double) = BackgroundCycle.summaryPlaceKey("gps", latitude, longitude)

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
    // Un'ora asciutta in mezzo: la fine detta per le 15 vale anche per lo strascico delle 17, se e' leggero.
    walk("..L.l......").let { assertEquals(listOf(2.0), it.onsets()); assertEquals(listOf(3.0), it.ends()) }
    // Una pioggia forte invece, a chi ha letto «dovrebbe smettere», si dice: una volta, con la sua fine.
    walk("..l.TT......").let { assertEquals(listOf(2.0, 4.0), it.onsets()); assertEquals(listOf(3.0, 6.0), it.ends()) }
    // Anche se era forte anche la prima, due ore prima.
    walk("..L.L......").let { assertEquals(listOf(2.0, 4.0), it.onsets()); assertEquals(listOf(3.0, 5.0), it.ends()) }
    // Un temporale di sera e' un'altra pioggia, con la sua fine.
    walk("..L......LP.....").let { assertEquals(listOf(2.0, 9.0), it.onsets()); assertEquals(listOf(3.0, 11.0), it.ends()) }
    walk("..LL...L......").let { assertEquals(listOf(2.0, 7.0), it.onsets()); assertEquals(listOf(4.0, 8.0), it.ends()) }
    // Anche se finisce a due ore dalla fine di prima: l'inizio e' stato detto, la fine gli spetta.
    walk("..LL.L......").let { assertEquals(listOf(2.0, 5.0), it.onsets()); assertEquals(listOf(4.0, 6.0), it.ends()) }
  }

  /** Per i modelli piove dalle 14 alle 20 all'80%, leggera. */
  private fun drizzle(pop: Double = 80.0) = (-6..14).map { h -> if (h in 2..7) fused(noon + h * hour, pop, 0.3, WeatherKind.RAIN) else fused(noon + h * hour, 5.0, 0.0) }
  private val spot = GeoPoint(43.77, 11.25)
  private fun barometer(p: Double) = { now: Long -> RainCorrection(now, spot).withBarometer(now, NowcastVerdict(
    listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, p, p, p, emptyList()) }, AlertLevel.QUIETE), 24.0) }
  private fun radar(dbz: Int, frameAgeMinutes: Int = 5) = { now: Long -> RainCorrection(now, spot).withRadar(now, RadarReading(
    frameTimeMillis = now - frameAgeMinutes * minute, frameAgeMin = frameAgeMinutes, boxKm = 30, atPointDbz = dbz, nearest = null, searchedKm = 30.0, areaRainingPct = 0, maxDbz = dbz,
    trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0, motion = null, eta = null, nowcastAtPoint = emptyList(), coverage = 1.0, confidence = 0.9, notes = emptyList(),
    geographicCoverage = GeographicCoverage.SUPPORTED, complete = true)) }

  @Test
  fun `il barometro contrario non zittisce l'inizio, e l'avviso dice possibile come lo schermo`() {
    val quiet = Tray()
    val said = rounds(noon + 7 * minute, noon + 9 * hour, 15, tray = quiet, rain = barometer(0.03)) { drizzle() }
    assertEquals(listOf(2.0), said.onsets())
    // Senza barometro suona alla stessa pioggia, e dice «in arrivo».
    val sure = Tray()
    assertEquals(listOf(2.0), rounds(noon + 7 * minute, noon + 9 * hour, 15, tray = sure) { drizzle() }.onsets())
    assertTrue("${sure.sounds}", sure.sounds.first().contains("Pioggia in arrivo"))
    // Annunciata quando sullo schermo le 14 sono gia' scese sotto il 60%: le parole sono le stesse.
    val near = Tray()
    rounds(noon + 65 * minute, noon + 65 * minute, 15, tray = near, rain = barometer(0.03)) { drizzle() }
    assertEquals(listOf("13:05 Pioggia possibile · Verso le 14:00 dove sei."), near.sounds)
    // E se per i modelli piove gia'.
    val started = Tray()
    rounds(noon + 140 * minute, noon + 140 * minute, 15, tray = started, rain = barometer(0.03)) { drizzle() }
    assertEquals(listOf("14:20 Pioggia possibile · Anche adesso."), started.sounds)
    // Un'ora sola: nessun'altra ora piu' avanti la terrebbe viva.
    val single = Tray()
    rounds(noon + 140 * minute, noon + 140 * minute, 15, tray = single, rain = barometer(0.03)) {
      (-6..14).map { h -> if (h == 2) fused(noon + h * hour, 80.0, 0.3, WeatherKind.RAIN) else fused(noon + h * hour, 5.0, 0.0) }
    }
    assertEquals(listOf("14:20 Pioggia possibile · Anche adesso."), single.sounds)
  }

  /** Il barometro dice [first] fino a [change], poi [then]. */
  private fun swing(first: Double, change: Long, then: Double) = { now: Long -> barometer(if (now < change) first else then)(now) }

  @Test
  fun `l'avviso d'inizio in tendina segue lo schermo in silenzio`() {
    for (every in listOf(5, 15, 30)) {
      fun follow(rain: (Long) -> RainCorrection? = { null }, hours: (Long) -> List<FusedHour>) = Tray().also {
        rounds(noon + 7 * minute, noon + 5 * hour, every, tray = it, rain = rain, hours = hours)
        assertEquals("ogni $every", emptyList<String>(), it.clashes)
        assertEquals("ogni $every: ${it.sounds}", 1, it.sounds.count { s -> "arrivo" in s || "possibile" in s })
      }
      // A dati fermi, col barometro contrario tutto il giorno: annunciata da lontano, avvicinandosi scende a «possibile».
      val lowered = follow(barometer(0.05)) { day("..llll.....") }
      assertTrue("${lowered.sounds}", "in arrivo" in lowered.sounds.first())
      assertEquals("Pioviggine possibile · Verso le 14:00 dove sei.", lowered.at(noon + 118 * minute))
      assertEquals("Pioviggine possibile · Anche adesso.", lowered.at(noon + 145 * minute))
      // Il barometro cambia idea, nei due versi: il livello cambia, e non suona.
      val raised = follow(swing(0.03, noon + 100 * minute, 0.7)) { day("..llll.....") }
      assertTrue("${raised.seen}", raised.at(noon + 145 * minute)!!.startsWith("Pioviggine in arrivo · Probabile adesso ("))
      val sunk = follow(swing(0.7, noon + 100 * minute, 0.03)) { day("..llll.....") }
      assertEquals("Pioviggine possibile · Anche adesso.", sunk.at(noon + 145 * minute))
      // L'inizio slitta di un'ora, e la pioviggine diventa neve.
      assertEquals("Pioggia in arrivo · Inizia verso le 14:00 dove sei.", follow { if (it < noon + 50 * minute) day(".LLL........") else day("..LLL.......") }.at(noon + 100 * minute))
      assertEquals("Neve in arrivo · Inizia verso le 14:00 dove sei.", follow { now ->
        day("..lll.......").map { if (now >= noon + 70 * minute && it.kind == WeatherKind.DRIZZLE) it.copy(kind = WeatherKind.SNOW) else it } }.at(noon + 100 * minute))
      // Passata la sua ora l'avviso d'inizio se ne va: non resta «in arrivo» finche' piove.
      assertEquals(null, follow { day("..LLLLLLLL..") }.at(noon + 4 * hour))
    }
  }

  @Test
  fun `la scadenza dell'avviso segue la pioggia anche se le parole restano quelle`() {
    // Cominciata alle 14 e data per finita alle 15; alle 14:37 la previsione la allunga di un'ora. Dalle 13 la fascia silenziosa
    // tace la fine, quindi in tendina resta l'inizio: vale finche' piove.
    val tray = Tray()
    rounds(noon + 7 * minute, noon + 270 * minute, 15, quietless.copy(quietHoursEnabled = true, quietStartHour = 13, quietEndHour = 22), tray) {
      if (it < noon + 150 * minute) day("..L.........") else day("..LL........")
    }
    assertEquals("${tray.sounds}", 1, tray.sounds.size)
    assertTrue("${tray.seen}", "adesso" in tray.at(noon + 232 * minute).orEmpty())
    assertEquals(null, tray.at(noon + 247 * minute))
  }

  @Test
  fun `un avviso scaduto si toglie, non resta a dire cio' che diceva prima`() {
    // Un giro ogni mezz'ora. Alle 14:37 e' solo possibile, fino alle 16. Alle 15:07 e' di nuovo probabile e senza una fine in vista:
    // «probabile adesso» vale un'ora dalle 14, quindi non si scrive piu', ma nemmeno «possibile» e' vero.
    val tray = Tray()
    rounds(noon + 7 * minute, noon + 260 * minute, 30, tray = tray) {
      if (it < noon + 150 * minute) day("..LL........") else if (it < noon + 180 * minute) day("..PP........") else day("..LLLLLLLLLL")
    }
    assertTrue("${tray.seen}", "possibile" in tray.at(noon + 157 * minute).orEmpty())
    assertEquals(emptyList<String>(), tray.clashes)
    assertEquals("${tray.sounds}", 1, tray.sounds.size)
  }

  @Test
  fun `se da possibile diventa forte si avvisa di nuovo, una volta sola`() {
    for (every in listOf(5, 15, 30)) for (p in listOf(0.0, 0.05, 0.3)) {
      // Pioviggine al 65% dalle 14 e temporale al 95%, 9 mm, dalle 15: il barometro abbassa la prima, il secondo no.
      val tray = Tray()
      rounds(noon + 35 * minute, noon + 4 * hour, every, tray = tray, rain = barometer(p)) { day("..mTTT.....") }
      val (possible, storm) = tray.sounds.filter { "arrivo" in it || "possibile" in it }.partition { "possibile" in it }
      assertEquals("ogni $every, $p: ${tray.sounds}", 1, storm.size)
      assertTrue("${tray.sounds}", "Temporale in arrivo" in storm.single() && "15:00" in storm.single() && possible.size <= 1)
      assertEquals("ogni $every, $p", emptyList<String>(), tray.clashes)
    }
    // Chi guarda per la prima volta mentre pioviggina sente subito del temporale fra quaranta minuti.
    val first = Tray()
    rounds(noon + 140 * minute, noon + 140 * minute, 15, tray = first, rain = barometer(0.05)) { day("..mTTT.....") }
    assertEquals(1, first.sounds.size)
    assertTrue("${first.sounds}", "Temporale in arrivo · Inizia verso le 15:00" in first.sounds.single())
    // Annunciata debole, scesa in tendina a possibile e poi forte: chi ha sentito della debole sente anche di lei (D-27).
    val again = Tray()
    rounds(noon + 7 * minute, noon + 4 * hour, 15, tray = again, rain = barometer(0.05)) { if (it < noon + 110 * minute) day("..llll.....") else day("..llLL.....") }
    assertEquals(listOf("Pioviggine in arrivo", "Pioggia più forte in arrivo"), again.sounds.map { it.drop(6).substringBefore(" ·") })
    assertEquals(emptyList<String>(), again.clashes)
    // Mezzo millimetro invece non e' forte: la tendina dice da quando, ma non suona, nemmeno se e' passato da un pezzo il primo avviso.
    for (day in listOf("..mu......", "..mmmu......")) for (p in listOf(0.0, 0.05)) {
      val faint = Tray()
      rounds(noon + 35 * minute, noon + 7 * hour, 15, tray = faint, rain = barometer(p)) { day(day) }
      assertEquals("$day $p: ${faint.sounds}", 1, faint.sounds.count { "arrivo" in it || "possibile" in it })
      assertEquals("$day $p", emptyList<String>(), faint.clashes)
    }
    // Se invece si era gia' sentita forte, il barometro che oscilla non la fa risuonare; ne' risuona una che torna solo probabile.
    var k = 0
    val known = Tray()
    rounds(noon + 7 * minute, noon + 4 * hour, 15, tray = known, rain = { barometer(if (k++ % 2 == 0) 0.02 else 0.9)(it) }) { day("..LL......") }
    assertEquals("${known.sounds}", 1, known.sounds.count { "arrivo" in it || "possibile" in it })
    // Passata la notte in silenzio, un temporale che dura da ore non «arriva» piu'.
    val night = Tray()
    rounds(noon + 35 * minute, noon + 9 * hour, 15, quietless.copy(quietHoursEnabled = true, quietStartHour = 13, quietEndHour = 20), tray = night, rain = barometer(0.05)) { day("..mTTTTTTTTT....") }
    assertEquals("${night.sounds}", 1, night.sounds.size)
    // Le prime gocce le vede gia' il quarto d'ora: il temporale delle 15 deve ancora arrivare, e si dice. Quello di adesso no.
    val wet = Tray()
    rounds(noon + 35 * minute, noon + 4 * hour, 15, tray = wet, rain = barometer(0.05), raining = { it >= noon + 60 * minute }) { day("..mTTT.....") }
    assertEquals("${wet.sounds}", listOf("Pioviggine possibile", "Temporale in arrivo"), wet.sounds.map { it.drop(6).substringBefore(" ·") })
    assertTrue("${wet.sounds}", "15:00" in wet.sounds.last())
    val under = Tray()
    rounds(noon + 35 * minute, noon + 4 * hour, 15, tray = under, rain = barometer(0.05), raining = { it >= noon + 60 * minute }) { if (it < noon + 125 * minute) day("..m........") else day("..TTT......") }
    assertTrue("${under.sounds}", under.sounds.none { "in arrivo" in it })
  }

  // ------------------------------------------------------------------------ il tetto del giorno

  /** Gia' usati i due avvisi di oggi, dal barometro o da chiunque. */
  private val spent = NotificationLedger(ordinarySentEpochDay = Instant.ofEpochMilli(noon).atZone(rome).toLocalDate().toEpochDay(), ordinarySentCount = 2)
  private val two = quietless.copy(dailyOrdinaryBudget = 2)

  private fun capped(levels: String, settings: NotificationSettings = two, start: NotificationLedger = spent, every: Int = 15, rain: (Long) -> RainCorrection? = { null }) =
    Tray().also { rounds(noon + 7 * minute, noon + (levels.length - 1) * hour, every, settings, tray = it, start = start, rain = rain) { day(levels) } }.sounds

  @Test
  fun `a tetto pieno la pioggia forte suona, quella debole tace`() {
    for (every in listOf(5, 15, 30)) {
      // Una volta sola, per quanto la si rilegga, e con la sua fine.
      assertEquals("ogni $every", listOf("Pioggia in arrivo", "Pioggia in esaurimento"), capped("....LLL.....", every = every).map { it.drop(6).substringBefore(" ·") })
      for (weak in listOf("....l.......", "....u.......", "....P.......")) assertEquals("$weak ogni $every", emptyList<String>(), capped(weak, every = every))
      // Comincia debole, e tace; poi si fa forte: si dice da quando.
      val growing = capped("....lllTT....", every = every)
      assertEquals("ogni $every: $growing", 2, growing.size)
      assertTrue("ogni $every: $growing", "Temporale in arrivo" in growing.first() && "19:00" in growing.first())
      // Finche' la debole deve ancora cominciare lo schermo dice la sua ora, e lei tace; cominciata, si dice da quando e' forte.
      val both = Tray()
      rounds(noon + 125 * minute, noon + 9 * hour, every, two, tray = both, start = spent) { day("....uTT.....") }
      assertEquals("ogni $every: ${both.sounds}", 1, both.sounds.count { "in arrivo" in it })
      assertTrue("ogni $every: ${both.sounds}", both.sounds.first().startsWith("16:") && "17:00" in both.sounds.first())
      assertEquals("ogni $every", emptyList<String>(), both.clashes)
    }
    // Sentita solo come «possibile» prima di finire gli avvisi: forte, e' una notizia.
    assertEquals(1, capped("..mTTT.....", start = spent.copy(ordinarySentCount = 1), rain = barometer(0.05)).count { "Temporale in arrivo" in it })
    // Con un avviso ancora da spendere la debole suona, e la forte che viene dopo un'altra mezza giornata pure.
    assertEquals(2, capped("..l.....LL....", start = spent.copy(ordinarySentCount = 1)).count { "in arrivo" in it })
    // Anche la forte conta: speso con lei l'ultimo avviso, la debole di sera tace.
    assertEquals(1, capped("..LL.......l...", start = spent.copy(ordinarySentCount = 1)).count { "in arrivo" in it })
    // Detta quella delle 13, ore possibili, alle 19 un'altra debole che il tetto tace: si fa forte alle 21, e nessuno lo sapeva.
    for (every in listOf(5, 15, 30)) {
      val second = capped(".lPPPPPulLL...", start = spent.copy(ordinarySentCount = 1), every = every).filter { "in arrivo" in it }
      assertEquals("ogni $every: $second", 2, second.size)
      assertTrue("ogni $every: $second", "Pioggia in arrivo" in second.last() && "21:00" in second.last())
    }
    // Vista forte solo per tre quarti d'ora, mentre in tendina l'avviso delle 13 era gia' passato in silenzio a lei: si dice.
    val brief = Tray().also { rounds(noon + 7 * minute, noon + 8 * hour, 15, two, tray = it, start = spent.copy(ordinarySentCount = 1)) { now ->
      day(if (now in noon + 180 * minute..noon + 225 * minute) ".lPPPL..." else ".lPPPu...") } }
    assertEquals("${brief.sounds}", listOf("13:00", "17:00"), brief.sounds.filter { "in arrivo" in it }.map { it.substringAfter("erso le ").take(5) })
    // Lo stesso se in tendina non c'era piu' niente.
    val expired = spent.copy(rainOnset = OnsetNotice(OnsetWord.LIKELY, noon - hour, shown = null), precipitationOnsetMillis = noon - hour, rainOpenAtMillis = noon - hour,
      rainSeenAtMillis = noon, rainPlaceKey = "gps", rainEpisodeActive = true)
    assertEquals(listOf("Pioggia in arrivo", "Pioggia in esaurimento"), capped("PPPPPulLL...", start = expired).map { it.drop(6).substringBefore(" ·") })
  }

  @Test
  fun `la fascia silenziosa e posticipa valgono anche per la pioggia forte`() {
    assertEquals(emptyList<String>(), capped("..LL........", two.copy(quietHoursEnabled = true, quietStartHour = 11, quietEndHour = 22)))
    assertEquals(emptyList<String>(), capped("..LL........", start = spent.copy(snoozedUntilMillis = noon + 5 * hour)))
    // Finito «Posticipa» a pioggia non ancora arrivata, si dice.
    val late = capped("....LL......", start = spent.copy(snoozedUntilMillis = noon + 3 * hour))
    assertTrue("$late", late.first().startsWith("15:0") && "Pioggia in arrivo" in late.first())
  }

  @Test
  fun `il tetto non ferma la pioggia forte, il resto si'`() {
    // Il barometro e le finestre personali non passano: solo la pioggia che lo schermo chiama probabile, da un millimetro.
    assertEquals(1.0, RainLevels.STRONG_MM, 0.0)
    fun planned(mm: Double, start: NotificationLedger = spent) = AlertPolicy.decide(AlertInputs(noon, rome, two.copy(nowcastAlert = true), start.copy(rainPlaceKey = "gps"), NowcastVerdict(
      listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, 0.95, 0.95, 0.95, emptyList()) }, AlertLevel.ALLERTA),
      day("") + fused(noon, 5.0, 0.0) + fused(noon + hour, 90.0, mm, WeatherKind.RAIN), emptyList()), ItalianTexts).planned
    assertEquals(listOf(0, 0, 1, 1), listOf(0.3, 0.9, 1.0, 5.0).map { planned(it).size })
    // Se l'avviso di pioggia non arriva (canale spento in Android) il barometro ne prende il posto solo sotto il tetto.
    assertEquals(null, planned(5.0).single().fallbackOnUndelivered)
    assertEquals(AlertPolicy.NOWCAST_ID, planned(5.0, spent.copy(ordinarySentCount = 1)).single().fallbackOnUndelivered?.notification?.id)
  }

  // ------------------------------------------------------------------------ una regola sola per la pioggia forte (D-24, D-27)

  private fun Tray.arrivals() = sounds.filter { "in arrivo" in it }
  /** Il tetto libero, con un avviso speso, pieno, e senza tetto. */
  private val budgets = listOf(two to NotificationLedger(), two to spent.copy(ordinarySentCount = 1), two to spent, quietless to NotificationLedger())

  @Test
  fun `annunciata una pioviggine, il temporale di ore dopo suona, e una volta sola`() {
    for ((settings, start) in budgets) for (every in listOf(5, 15, 30)) for (seen in listOf(false, true)) for (levels in listOf(".lllllTTT...", ".llT........", ".uLuLuL.....")) {
      val tray = Tray()
      rounds(noon + 7 * minute, noon + 11 * hour, every, settings, tray = tray, start = start, raining = { seen && it >= noon + hour }) { day(levels) }
      val why = "$levels, spesi ${start.ordinarySentCount}, ogni $every, vista $seen: ${tray.sounds}"
      // A tetto pieno la pioviggine tace; la forte, che la segue senza che smetta mai di piovere, no.
      val full = start.ordinarySentCount == 2
      assertEquals(why, if (full) 1 else 2, tray.arrivals().size)
      val strongAt = levels.indexOfFirst { it in "TL" } + 12
      assertTrue(why, "$strongAt:00" in tray.arrivals().last())
      // Mentre pioviggina la tendina resta su quella forte: non torna a dire della debole di adesso.
      assertTrue("$why ${tray.seen}", "$strongAt:00" in tray.at(noon + (strongAt - 12) * hour - 40 * minute)!!)
      assertEquals(why, emptyList<String>(), tray.clashes)
    }
  }

  @Test
  fun `dopo una forte e ore possibili, la debole taciuta dal tetto che si fa forte suona`() {
    // Detta quella delle 13, mai asciutto; alle 19 un'altra, che la tendina sa gia' in silenzio. Alle 21 e' un temporale, ed e' un'altra notizia.
    for (every in listOf(5, 15, 30)) for (settings in listOf(two, quietless)) {
      val tray = Tray()
      rounds(noon + 7 * minute, noon + 12 * hour, every, settings, tray = tray, start = spent.copy(ordinarySentCount = 1)) { day(".LPPPPPllTT...") }
      assertTrue("ogni $every: ${tray.sounds}", tray.arrivals().count { "Temporale" in it } == 1 && "21:00" in tray.arrivals().last())
    }
    // Slittata di due ore, invece, e' sempre la stessa: anche se poi riprende forte.
    val late = Tray()
    rounds(noon + 7 * minute, noon + 9 * hour, 15, two, tray = late) { day(if (it < noon + 100 * minute) "..LlL......" else "....LlL....") }
    assertEquals("${late.sounds}", 1, late.arrivals().size)
  }

  @Test
  fun `una pioggia debole gia' annunciata che adesso e' forte non e' piu' in arrivo`() {
    // Alle 14:10 il radar la vede forte, o la previsione alza l'ora in corso: chi legge ci sta gia' sotto.
    for (every in listOf(5, 15, 30)) {
      val tray = Tray()
      rounds(noon + 7 * minute, noon + 4 * hour, every, tray = tray, rain = { if (it < noon + 125 * minute) null else radar(45)(it) }) { day("..uu......") }
      assertEquals("ogni $every: ${tray.sounds}", 1, tray.arrivals().size)
    }
    // Nemmeno se l'episodio non risulta aperto: l'inizio l'ha letto un'ora fa.
    val told = NotificationLedger(rainOnset = OnsetNotice(OnsetWord.LIKELY, noon - hour, shown = null), precipitationOnsetMillis = noon - hour, rainPlaceKey = "gps")
    assertEquals(emptyList<String>(), Tray().also { rounds(noon + 7 * minute, noon + 2 * hour, 15, tray = it, start = told) { day("LLLLLLLL") } }.sounds)
  }

  @Test
  fun `una previsione che oscilla intorno a un millimetro non fa suonare piu' volte`() {
    for ((settings, start) in budgets) for (every in listOf(5, 15, 30)) for (period in listOf(1, 2)) {
      val tray = Tray()
      var k = 0
      rounds(noon + 7 * minute, noon + 7 * hour, every, settings, tray = tray, start = start) {
        val mm = if (k++ / period % 2 == 0) 0.9 else 1.1
        day("...") + (3..5).map { h -> fused(noon + h * hour, 85.0, mm, WeatherKind.RAIN) } + (6..12).map { h -> fused(noon + h * hour, 5.0, 0.0) }
      }
      // Al piu' una come debole e una come forte.
      assertTrue("spesi ${start.ordinarySentCount}, ogni $every: ${tray.sounds}", tray.arrivals().size in 1..if (start.ordinarySentCount == 2) 1 else 2)
    }
  }

  private fun Tray.titles() = arrivals().map { it.drop(6).substringBefore(" ·") }

  @Test
  fun `il secondo avviso dice che e' piu' forte, il primo no`() {
    for (every in listOf(5, 15, 30)) {
      fun titles(raining: Boolean = false, hours: (Long) -> List<FusedHour>) =
        Tray().also { rounds(noon + 7 * minute, noon + 8 * hour, every, tray = it, raining = { raining }, hours = hours) }.titles()
      fun snow(levels: String) = day(levels).map { if (it.kind == WeatherKind.RAIN) it.copy(kind = WeatherKind.SNOW) else it }
      assertEquals(listOf("Pioggia in arrivo", "Pioggia più forte in arrivo"), titles { day("..uuLL....") })
      assertEquals(listOf("Neve in arrivo", "Neve più forte in arrivo"), titles { snow("..uuLL....") })
      assertEquals("lo dice gia' il nome", listOf("Pioviggine in arrivo", "Temporale in arrivo"), titles { day("..llTT....") })
      assertEquals("era gia' forte", listOf("Pioggia in arrivo"), titles { day("..LL......") })
      assertEquals("della pioviggine di adesso non aveva detto niente nessuno", listOf("Pioggia in arrivo"), titles(raining = true) { day("llLL......") })
      assertEquals("e' un'altra pioggia, dopo la fine della prima", listOf("Pioviggine in arrivo", "Pioggia in arrivo"), titles { day("..l...LL..") })
    }
    // Da «possibile» a «in arrivo» si capisce da solo perche' suona, e puo' essere aumentata solo la certezza.
    val possible = Tray().also { rounds(noon + 35 * minute, noon + 4 * hour, 15, tray = it, rain = barometer(0.05)) { day("..mLL.....") } }
    assertEquals(listOf("Pioviggine possibile", "Pioggia in arrivo"), possible.sounds.map { it.drop(6).substringBefore(" ·") }.take(2))
  }

  @Test
  fun `dopo il secondo avviso la tendina non torna a pioggia in arrivo, finche' e' la stessa`() {
    for (every in listOf(5, 15, 30)) {
      // Risuona come forte; poi ogni giro la sposta di un'ora o la abbassa, e alle 14 comincia.
      var k = 0
      val tray = Tray()
      rounds(noon + 7 * minute, noon + 160 * minute, every, tray = tray) {
        day(if (it < noon + 40 * minute) "..uu......" else if (it > noon + 110 * minute) "..LL......" else listOf("..LL......", "...LL.....", "..uu......")[k++ % 3])
      }
      assertEquals("ogni $every", listOf("Pioggia in arrivo", "Pioggia più forte in arrivo"), tray.titles())
      val after = tray.seen.filterKeys { it >= noon + (40 + every) * minute }.values.filterNotNull()
      assertTrue("ogni $every: $after", after.any { "Probabile adesso" in it } && after.all { it.startsWith("Pioggia più forte in arrivo · ") })
      // Quella sparisce, e la tendina passa in silenzio a una debole di stasera: e' un'altra.
      val other = Tray()
      rounds(noon + 7 * minute, noon + 2 * hour, every, two, tray = other, start = spent.copy(ordinarySentCount = 1)) {
        day(if (it < noon + 40 * minute) "..uu......" else if (it < noon + 80 * minute) "..LL......" else "......uu..")
      }
      assertEquals(listOf("Pioggia in arrivo", "Pioggia più forte in arrivo"), other.titles())
      val evening = other.seen.values.filterNotNull().filter { "18:00" in it }
      assertTrue("ogni $every: ${other.seen}", evening.isNotEmpty() && evening.all { it.startsWith("Pioggia in arrivo · ") })
    }
  }

  @Test
  fun `una pioggia forte gia' annunciata tace, anche se va e viene nella previsione o prima cadono due gocce`() {
    for ((settings, start) in budgets) for (every in listOf(5, 15, 30)) {
      fun arrivals(raining: (Long) -> Boolean = { false }, hours: (Long) -> List<FusedHour>) =
        Tray().also { rounds(noon + 7 * minute, noon + 11 * hour, every, settings, tray = it, start = start, raining = raining, hours = hours) }.arrivals()
      val why = "spesi ${start.ordinarySentCount}, ogni $every"
      for (levels in listOf("..LLLLLL....", "..LlLlLlL...", "..TuTuuT....")) arrivals { day(levels) }.let { assertEquals("$why, $levels: $it", 1, it.size) }
      // Un giro si' e uno no scende a «possibile», e la tendina con lei: chi l'ha sentita forte non la risente.
      var turn = 0
      arrivals { day(if (turn++ % 2 == 0) "......TT...." else "......PP....") }.let { assertEquals("$why: $it", 1, it.size) }
      // Un giro si' e uno no la prima sparisce, e la tendina passa in silenzio a quella delle 21: sono due piogge, due avvisi.
      for (gap in listOf("P", ".")) {
        var k = 0
        val two = arrivals { day(if (k++ % 2 == 0) "......T..TT." else "......$gap..TT.") }
        assertEquals("$why, «$gap»: $two", listOf("18:00", "21:00"), two.map { it.substringAfter("erso le ").take(5) })
      }
      // Annunciata per le 14; dalle 12:20 due gocce, che finiscono: non era lei, e non si dice che ha smesso.
      val drops = Tray()
      rounds(noon + 7 * minute, noon + 6 * hour, every, settings, tray = drops, start = start, raining = { it in noon + 20 * minute..noon + 40 * minute }) { day("..TT........") }
      assertEquals("$why: ${drops.sounds}", listOf("Temporale in arrivo", "Temporale in esaurimento"), drops.sounds.map { it.drop(6).substringBefore(" ·") })
    }
  }

  @Test
  fun `pioviggina gia' e nessuno l'ha detto, il temporale che segue suona con ogni tetto`() {
    for ((settings, start) in budgets) for (every in listOf(5, 15, 30)) for (home in listOf(false, true)) {
      val tray = Tray()
      // La vede il quarto d'ora, o l'ha vista la Home aperta: di quella di adesso non si avvisa, di quello delle 15 si'.
      rounds(noon + 65 * minute, noon + 6 * hour, every, settings, tray = tray, start = start, raining = { !home }, seenBefore = { home }) { day(".llTT.......") }
      assertEquals("spesi ${start.ordinarySentCount}, ogni $every: ${tray.sounds}", 1, tray.arrivals().size)
      assertTrue("${tray.sounds}", "Temporale in arrivo" in tray.arrivals().single() && "15:00" in tray.arrivals().single())
    }
  }

  @Test
  fun `fascia silenziosa e posticipa valgono anche per chi ha sentito solo la debole`() {
    fun arrivals(settings: NotificationSettings = two, start: NotificationLedger = NotificationLedger()) =
      Tray().also { rounds(noon + 7 * minute, noon + 9 * hour, 15, settings, tray = it, start = start) { day(".lllllTT....") } }.arrivals()
    assertEquals(1, arrivals(two.copy(quietHoursEnabled = true, quietStartHour = 14, quietEndHour = 23)).size)
    // Finita la fascia a temporale non ancora arrivato si dice; «Posticipa» uguale.
    assertTrue(arrivals(two.copy(quietHoursEnabled = true, quietStartHour = 14, quietEndHour = 17)).last().startsWith("17:0"))
    val heard = NotificationLedger(rainOnset = OnsetNotice(OnsetWord.LIKELY, noon + hour, shown = null), precipitationOnsetMillis = noon + hour, rainPlaceKey = "gps", rainEpisodeActive = true)
    assertEquals(emptyList<String>(), arrivals(start = heard.copy(snoozedUntilMillis = noon + 20 * hour)))
    assertTrue(arrivals(start = heard.copy(snoozedUntilMillis = noon + 290 * minute)).single().startsWith("16:5"))
  }

  @Test
  fun `un registro di prima dell'aggiornamento non fa risuonare la stessa pioggia, e non zittisce la prossima`() {
    // Si sa l'ora che ha suonato, non se l'avviso la diceva forte.
    val old = NotificationLedger(precipitationOnsetMillis = noon + 2 * hour, rainPlaceKey = "gps", rainEpisodeActive = true, rainSeenAtMillis = noon)
    fun arrivals(levels: String) = Tray().also { rounds(noon + 7 * minute, noon + 11 * hour, 15, two, tray = it, start = old) { day(levels) } }.arrivals()
    assertEquals(emptyList<String>(), arrivals("..TT........"))
    assertEquals(1, arrivals("..TT....TT..").size)
  }

  // ------------------------------------------------------------------------ chi non ha letto un inizio

  @Test
  fun `la fine si dice solo a chi ha letto l'inizio`() {
    // La pioggia c'era gia', o l'inizio si e' perso nella fascia silenziosa o nel tetto: nessuna fine.
    val quiet = quietless.copy(quietHoursEnabled = true, quietStartHour = 11, quietEndHour = 15)
    assertEquals(emptyList<String>(), Tray().also { rounds(noon + 7 * minute, noon + 9 * hour, 15, quiet, tray = it) { day("..llll......") } }.sounds)
    assertEquals(emptyList<String>(), capped("..llll......"))
    assertEquals(emptyList<Said>(), rounds(noon + 127 * minute, noon + 9 * hour, 15, seenBefore = { it < noon + 4 * hour }) { day("..llll......") })
    // Annunciata quella delle 19, alle 18:20 passano due gocce e alle 18:52 non piu': «dovrebbe aver gia' smesso» sembrerebbe di quella.
    val between = Tray()
    rounds(noon + 7 * minute, noon + 10 * hour, 15, tray = between, raining = { it in noon + 380 * minute..noon + 400 * minute }) { day(".l.....LL...") }
    assertEquals("${between.sounds}", listOf("12:07 Pioviggine in arrivo", "13:07 Pioviggine in esaurimento", "17:07 Pioggia in arrivo", "19:52 Pioggia in esaurimento"),
      between.sounds.map { it.substringBefore(" ·") })
    // Quella delle 13 e' finita da ore: le due gocce delle 18:20 non le ha annunciate nessuno.
    val drops = Tray()
    rounds(noon + 7 * minute, noon + 10 * hour, 15, tray = drops, raining = { it in noon + 380 * minute..noon + 400 * minute }) { day(".l.........") }
    assertEquals(listOf("12:07 Pioviggine in arrivo", "13:07 Pioviggine in esaurimento"), drops.sounds.map { it.substringBefore(" ·") })
    // La pioggia dopo ha la sua coppia.
    assertEquals(listOf(9.0) to listOf(10.0), rounds(noon + 7 * minute, noon + 13 * hour, 15, quiet) { day("..llll...l....") }.let { it.onsets() to it.ends() })
  }

  @Test
  fun `se il radar la vedeva gia', che piova adesso non e' un arrivo`() {
    // Il rovescio l'ha visto la Home aperta dieci minuti fa: al giro dopo il radar lo vede ancora, i modelli no.
    val shower = radar(40)
    fun said(seen: Boolean) = Tray().also { rounds(noon + 135 * minute, noon + 135 * minute, 15, tray = it, rain = shower, seenBefore = { seen }) { day("...........") } }.sounds
    assertEquals(emptyList<String>(), said(seen = true))
    assertEquals(1, said(seen = false).size)
    // Quella che deve ancora arrivare invece si dice.
    assertEquals(1, Tray().also { rounds(noon + 135 * minute, noon + 195 * minute, 15, tray = it, seenBefore = { true }) { day("....TT.....") } }.sounds.size)
  }

  @Test
  fun `un temporale non tace perche' la mattina si era gia' annunciata una pioggia`() {
    // Rovescio alle 13, ore possibili, alle 20 una pioviggine che il barometro abbassa, dalle 21 il temporale.
    for (every in listOf(5, 15, 30, 60)) for (start in 0 until every step 5) {
      val tray = Tray()
      rounds(noon + start * minute, noon + 12 * hour, every, tray = tray, rain = barometer(0.05)) { day(".LPPPPPPmTTT..") }
      assertEquals("ogni $every da :$start: ${tray.sounds}", 1, tray.sounds.count { "Temporale in arrivo" in it })
    }
    // Lo stesso se l'avviso delle 13 non e' piu' in tendina, l'episodio non si e' mai chiuso e nessun giro ha visto da sola la pioviggine.
    val gone = NotificationLedger(rainOnset = OnsetNotice(OnsetWord.LIKELY, noon + hour, shown = null), precipitationOnsetMillis = noon + hour, rainOpenAtMillis = noon + 2 * hour,
      rainSeenAtMillis = noon + 3 * hour, rainPlaceKey = "gps", rainEpisodeActive = true)
    val hourly = Tray()
    rounds(noon + 187 * minute, noon + 12 * hour, 60, tray = hourly, rain = barometer(0.05), start = gone) {
      day(".LPPPPPPmTTT..").map { if (it.timestampMillis in noon + 2 * hour..noon + 7 * hour) fused(it.timestampMillis, 50.0, 0.1) else it }
    }
    assertEquals("${hourly.sounds}", 1, hourly.sounds.count { "Temporale in arrivo" in it })
  }

  @Test
  fun `gia' detta in arrivo per le 15, se diventa forte si dice una volta`() {
    // Alle 14 una pioviggine che il barometro fa «possibile», alle 15 la pioggia annunciata: passa da 0,9 a 1,1 mm (D-27).
    fun hours(now: Long) = day("..m") + (3..4).map { fused(noon + it * hour, 85.0, if (now < noon + 140 * minute) 0.9 else 1.1, WeatherKind.RAIN) } + (5..9).map { fused(noon + it * hour, 5.0, 0.0) }
    val tray = Tray()
    rounds(noon + 65 * minute, noon + 3 * hour, 15, tray = tray, rain = barometer(0.05), hours = ::hours)
    assertEquals("${tray.sounds}", listOf("Pioggia in arrivo", "Pioggia più forte in arrivo"), tray.sounds.map { it.drop(6).substringBefore(" ·") })
    assertTrue("${tray.sounds}", tray.sounds.all { "15:00" in it })
  }

  @Test
  fun `sotto il sessanta per cento la percentuale non si scrive`() {
    val seen = mutableListOf<String>()
    for (p in listOf(null, 0.03, 0.4)) for (levels in listOf("..TTT......", "....TTT....", "..uuu......")) {
      val tray = Tray()
      // I millimetri bastano a dirla probabile; la percentuale dei modelli, o quella corretta, e' un'altra cosa.
      rounds(noon + 7 * minute, noon + 8 * hour, 15, tray = tray, rain = { p?.let { v -> barometer(v)(it) } }) { day(levels).map { h -> if ((h.values[FusionVariables.PRECIPITATION]?.value ?: 0.0) > 0) h.copy(values = h.values + (FusionVariables.PRECIP_PROBABILITY to FusedValue(35.0, emptyList()))) else h } }
      seen += tray.seen.values.filterNotNull()
    }
    assertTrue("$seen", seen.any { it.endsWith("in arrivo · Probabile adesso.") } && seen.any { "in arrivo · Inizia verso le" in it })
    assertEquals(emptyList<String>(), seen.filter { "%" in it })
    // Ne' al 55%, che e' ancora sotto la soglia di «probabile».
    val almost = Tray().also { rounds(noon + 7 * minute, noon + 4 * hour, 15, tray = it) { day("..") + (2..3).map { h -> fused(noon + h * hour, 55.0, 2.0, WeatherKind.RAIN) } + fused(noon + 4 * hour, 5.0, 0.0) } }
    assertTrue("${almost.seen}", almost.sounds.isNotEmpty() && almost.seen.values.filterNotNull().none { "%" in it })
    // Dal 60% in su resta.
    val sure = Tray().also { rounds(noon + 7 * minute, noon + 5 * hour, 15, tray = it) { day("..LL.......") } }
    assertTrue("${sure.sounds}", "(90%)" in sure.sounds.first())
  }

  @Test
  fun `se dopo la fine detta arriva un temporale la tendina resta sua, e anche lui ha la sua fine`() {
    // Il barometro la fa possibile; per un giro tace, e' probabile e si dice la fine delle 15; poi alle 14:20 il temporale.
    fun wavering(now: Long) = if (now in noon + 120 * minute..noon + 130 * minute) null else barometer(0.05)(now)
    val after = Tray()
    rounds(noon + 35 * minute, noon + 9 * hour, 15, tray = after, rain = ::wavering) { day("..m.TT......") }
    assertEquals(listOf("Pioviggine possibile", "Pioviggine in esaurimento", "Temporale in arrivo", "Temporale in esaurimento"), after.sounds.map { it.drop(6).substringBefore(" ·") })
    assertTrue("${after.seen}", "Temporale in arrivo" in after.at(noon + 200 * minute)!!)
    assertEquals(emptyList<String>(), after.clashes)
    // E se comincia proprio quando doveva smettere, la fine detta non vale piu': la sua si dice.
    val instead = Tray()
    rounds(noon + 35 * minute, noon + 9 * hour, 15, tray = instead, rain = ::wavering) { if (it < noon + 132 * minute) day("..m.........") else day("..mTTT......") }
    assertEquals(listOf("Pioviggine possibile", "Pioviggine in esaurimento", "Temporale in arrivo", "Temporale in esaurimento"), instead.sounds.map { it.drop(6).substringBefore(" ·") })
    assertTrue("${instead.sounds}", instead.sounds.last().endsWith("Dovrebbe smettere verso le 18:00."))
    assertEquals(emptyList<String>(), instead.clashes)
  }

  @Test
  fun `la fine porta il nome della pioggia che finisce, non della prossima`() {
    fun names(hours: (Long) -> List<FusedHour>) = Tray().also { rounds(noon + 7 * minute, noon + 5 * hour, 15, tray = it, hours = hours) }
      .seen.values.filterNotNull().filter { "esaurimento" in it }.map { it.substringBefore(" in ") }.distinct()
    assertEquals(listOf("Neve"), names { day("..S.........") })
    assertEquals("un temporale la sera non c'entra", listOf("Pioggia"), names { day("..L...T.....") })
    assertEquals("ha smesso prima del previsto", listOf("Neve"), names { if (it < noon + 140 * minute) day("..SSSS......") else day("............") })
  }

  @Test
  fun `se riprende poco dopo la tendina non dice piu' che ha smesso`() {
    // Detta per le 15; alle 15:07 e' asciutto, alle 15:22 la previsione la rimette fino alle 18.
    val tray = Tray()
    rounds(noon + 7 * minute, noon + 8 * hour, 15, tray = tray) { if (it < noon + 200 * minute) day("..L.........") else day("..LLLL......") }
    assertEquals(emptyList<String>(), tray.clashes)
    assertTrue("${tray.seen}", "smesso" in tray.at(noon + 187 * minute)!!)
    assertEquals(null, tray.at(noon + 202 * minute))
    // Un inizio, una fine (D-29): di quella ripresa in silenzio non si racconta anche la seconda.
    assertEquals("${tray.sounds}", 2, tray.sounds.size)
  }

  /** Detta la fine per le 17; alle 16:07 la previsione mette una pausa, e una forte dalle 17 alle 20. E' un'altra pioggia, e ha la sua fine. */
  @Test
  fun `la pioggia annunciata per l'ora in cui l'altra doveva smettere ha la sua fine`() {
    val said = rounds(noon + 7 * minute, noon + 11 * hour, 15) { day(if (it < noon + 4 * hour) "..LLL......" else "..LL.LLL...") }
    assertEquals("$said", 2 to 2, said.onsets().size to said.ends().size)
  }

  /** D-29: Firenze, 21 ottobre. Una pioggia sola che va e viene: un inizio, una fine, e la forte che arriva dopo suona lo stesso. */
  @Test
  fun `una pioggia che va e viene si dice finita una volta`() {
    val pauses = listOf(187, 367, 547)
    fun forecast(it: Long, tail: String) = ((it - noon) / minute).toInt().let { m -> ".llllllllllll$tail".let { d -> if (m in pauses) d.replaceRange(m / 60, m / 60 + 1, ".") else d } }
    val tray = Tray()
    val said = rounds(noon + 7 * minute, noon + 15 * hour, 15, tray = tray) { day(forecast(it, "....")) }
    assertEquals("$said", 1 to 1, said.onsets().size to said.ends().size)
    assertEquals(emptyList<String>(), tray.clashes)
    val heavier = rounds(noon + 7 * minute, noon + 17 * hour, 15) { day(forecast(it, "..LL...")) }
    assertEquals("$heavier", 2 to 2, heavier.onsets().size to heavier.ends().size)
  }

  @Test
  fun `il radar contrario zittisce l'inizio finche' la sua lettura vale`() {
    val now = noon + 90 * minute
    fun sounds(rain: (Long) -> RainCorrection?) = Tray().also { rounds(now, now, 15, tray = it, rain = rain) { day("..") + fused(noon + 2 * hour, 70.0, 0.3, WeatherKind.RAIN) + fused(noon + 3 * hour, 5.0, 0.0) } }.sounds
    assertEquals(1, sounds { null }.size)
    assertEquals(emptyList<String>(), sounds(radar(0)))
    assertEquals("un fotogramma troppo vecchio non smentisce niente", 1, sounds { radar(0)(now - 41 * minute) }.size)
    // Insieme: il barometro non conta, il radar si'.
    assertEquals(emptyList<String>(), sounds { radar(0)(it).withBarometer(it, barometer(0.03)(it).verdict, 24.0) })
  }

  @Test
  fun `un barometro che oscilla non fa finire e ricominciare la pioggia`() {
    var k = 0
    val said = rounds(noon + 7 * minute, noon + 9 * hour, 15, rain = { now -> barometer(if (k++ % 4 < 2) 0.05 else 0.70)(now) }) { drizzle(62.0) }
    assertTrue("$said", said.onsets().size == 1 && said.ends().size <= 1)
  }

  @Test
  fun `la fine e' una previsione, e se la pioggia dura di piu' si corregge in silenzio`() {
    // Alle 13:52 la previsione la fa finire alle 15; alle 14:50 si allunga fino alle 17.
    val tray = Tray()
    rounds(noon + 7 * minute, noon + 8 * hour, 15, tray = tray) { now -> if (now < noon + 170 * minute) day("..L.........") else day("..LLL.......") }
    assertEquals(2, tray.sounds.size)
    assertTrue("${tray.sounds}", tray.sounds[1].endsWith("Pioggia in esaurimento · Dovrebbe smettere verso le 15:00."))
    assertEquals("Pioggia in esaurimento · Dovrebbe smettere verso le 17:00.", tray.at(noon + 3 * hour))
    // Finita davvero, non si parla piu' al futuro; poi la notifica scade da sola.
    assertEquals("Pioggia in esaurimento · Dovrebbe aver già smesso.", tray.at(noon + 5 * hour + 10 * minute))
    assertEquals(null, tray.at(noon + 7 * hour))
  }

  @Test
  fun `se della fine detta non si vede piu' niente l'avviso si ritira e non risuona`() {
    val tray = Tray()
    val said = rounds(noon + 7 * minute, noon + 12 * hour, 15, tray = tray) { now -> if (now < noon + 170 * minute) day("..L.........") else day("..LLLLLLLLL...") }
    assertEquals(listOf(3.0), said.ends())
    assertEquals(null, tray.at(noon + 3 * hour))
    assertEquals(2, tray.sounds.size)
    // La pioggia dopo ha di nuovo la sua fine.
    val next = rounds(noon + 7 * minute, noon + 18 * hour, 15) { now -> if (now < noon + 170 * minute) day("..L.........") else day("..LLLLL......LL....") }
    assertEquals(listOf(3.0, 15.0), next.ends())
    assertEquals(listOf(2.0, 13.0), next.onsets())
  }

  @Test
  fun `la fine detta resta in tendina per la sua ora, e l'episodio che si chiude non la porta via`() {
    for (every in listOf(5, 15, 30)) {
      val tray = Tray()
      rounds(noon + 7 * minute, noon + 6 * hour, every, tray = tray) { day("..L........") }
      assertTrue("ogni $every: ${tray.seen}", tray.at(noon + 3 * hour + 45 * minute).orEmpty().contains("esaurimento"))
    }
  }

  @Test
  fun `in viaggio non si racconta la fine della pioggia di un'altra citta'`() {
    // Alle 14 piove a Firenze; alle 15 il telefono e' a Bologna, dove e' asciutto da stamattina.
    fun trip(there: String) = rounds(noon + 127 * minute, noon + 5 * hour, 15, place = { now -> if (now < noon + 3 * hour) gps(43.77, 11.25) else there }) { now ->
      if (now < noon + 3 * hour) day("..LLLLLL...") else day("...........")
    }.ends()
    assertEquals(emptyList<Double>(), trip(gps(44.49, 11.34)))
    // Chi si e' spostato di un paio di chilometri invece la legge.
    assertEquals(1, trip(gps(43.79, 11.25)).size)
    // E un registro di prima, senza coordinate, e' di qui.
    assertTrue(BackgroundCycle.sameRainPlace("gps", gps(43.77, 11.25)))
  }

  @Test
  fun `con due posti alternati ognuno ha il suo inizio e la sua fine, anche se smette prima`() {
    val said = rounds(noon + 7 * minute, noon + 6 * hour, 15, place = { if (((it - noon) / (30 * minute)) % 2 == 0L) "gps" else "place-7" }) { now ->
      if (now < noon + 200 * minute) day("..LLLLLL...") else day("...........")
    }
    assertEquals("$said", 2, said.onsets().size)
    assertEquals("$said", 2, said.ends().size)
  }

  @Test
  fun `un giro senza posizione in mezzo non cancella la fine`() {
    val dark = noon + 142 * minute
    val said = rounds(noon + 7 * minute, noon + 6 * hour, 15, place = { if (it == dark) null else "gps" }) { now -> if (now < noon + 140 * minute) day("..LLLLLL...") else day("...........") }
    assertEquals(1, said.ends().size)
  }

  @Test
  fun `dopo ore senza uno sguardo non si racconta la fine di prima, e la pioggia dopo ha la sua`() {
    // Senza rete le ore non dicono niente: quei giri non hanno guardato, e alle 16 non si sa quando abbia smesso.
    val blind = rounds(noon + 127 * minute, noon + 7 * hour, 15) { now ->
      if (now < noon + 140 * minute) day("..LLLLLL...") else if (now < noon + 4 * hour) emptyList() else day("...........")
    }
    assertEquals(emptyList<Double>(), blind.ends())
    // Detta la fine delle 15, il telefono resta spento fino alle 19, quando piove di nuovo: non e' piu' quella pioggia.
    val asleep = rounds(noon + 7 * minute, noon + 11 * hour, 15, place = { if (it in noon + 140 * minute..noon + 7 * hour) null else "gps" }) { now ->
      if (now < noon + 3 * hour) day("..L........") else day("..L....LL.....")
    }
    assertEquals(listOf(3.0, 9.0), asleep.ends())
  }

  @Test
  fun `posticipa rimanda la fine, non la cancella`() {
    val raining = NotificationLedger(rainOpenAtMillis = noon + 2 * hour, rainSeenAtMillis = noon + 2 * hour, rainPlaceKey = "gps", rainOnset = OnsetNotice(OnsetWord.LIKELY, noon + 2 * hour, shown = null))
    val tray = Tray()
    val said = rounds(noon + 125 * minute, noon + 6 * hour, 15, tray = tray, start = raining.copy(snoozedUntilMillis = noon + 165 * minute)) { now -> if (now < noon + 140 * minute) day("..LLLLLL...") else day("...........") }
    assertEquals(listOf(noon + 170 * minute), said.filter { it.kind == TransitionKind.END }.map { it.at })
    assertEquals(listOf("14:50 Pioggia in esaurimento · Dovrebbe aver già smesso."), tray.sounds)
  }

  @Test
  fun `se smette prima del previsto si dice al primo giro che lo vede`() {
    // Fino alle 14:20 le ore dicono pioggia fino a sera; il giro dopo e' tutto asciutto.
    val said = rounds(noon + 7 * minute, noon + 6 * hour, 15) { now -> if (now < noon + 140 * minute) day("..LLLLLL...") else day("...........") }
    assertEquals(listOf(noon + 142 * minute), said.filter { it.kind == TransitionKind.END }.map { it.event })
    val tray = Tray()
    rounds(noon + 7 * minute, noon + 6 * hour, 15, tray = tray) { now -> if (now < noon + 140 * minute) day("..LLLLLL...") else day("...........") }
    assertTrue("${tray.sounds}", tray.sounds.last().endsWith("Dovrebbe aver già smesso."))
    // Dopo una notte senza giri invece non si racconta una fine di chissa' quando.
    val asleep = rounds(noon + 127 * minute, noon + 20 * hour, 17 * 60) { now -> if (now < noon + 3 * hour) day("..LLL") else day(".".repeat(24)) }
    assertTrue("$asleep", asleep.none { it.kind == TransitionKind.END })
  }

  @Test
  fun `tornando in un posto non si racconta la fine della pioggia di quando si e' partiti`() {
    fun ends(ledger: NotificationLedger, now: Long) =
      AlertPolicy.decide(AlertInputs(now, rome, quietless, ledger, null, day("L.........."), emptyList()), ItalianTexts).planned.size
    val raining = NotificationLedger(rainOpenAtMillis = noon, rainSeenAtMillis = noon, rainPlaceKey = "gps", rainOnset = OnsetNotice(OnsetWord.LIKELY, noon, shown = null))
    val away = raining.forPlace("place-7", noon)
    assertEquals(null, away.rainOpenAtMillis)
    fun back(at: Long) = away.copy(rainSeenAtMillis = at).forPlace("gps", at)
    assertEquals(noon, back(noon + 2 * hour).rainOpenAtMillis)
    // L'ultimo giro e' di un quarto d'ora fa, ma era altrove.
    assertEquals(0, ends(back(noon + 2 * hour), noon + 2 * hour + 15 * minute))
    // Ne' vale uno sguardo «di domani», di quando il telefono era avanti.
    assertEquals(0, ends(raining.copy(rainSeenAtMillis = noon + 29 * hour), noon + 5 * hour + 15 * minute))
    // Chi non si e' mosso la legge.
    assertEquals(1, ends(raining.copy(rainSeenAtMillis = noon + 5 * hour), noon + 5 * hour + 15 * minute))
    // Dopo ore che nessuno guarda, quella pioggia e' finita chissa' quando: non resta aperta per il giro dopo ancora.
    assertEquals(null, back(noon + 5 * hour).rainOpenAtMillis)
  }

  @Test
  fun `chi vede piovere non legge che ha smesso, e nella fascia silenziosa si aspetta`() {
    val raining = AlertInputs(noon, rome, quietless, NotificationLedger(rainOpenAtMillis = noon - 15 * minute, rainSeenAtMillis = noon - 15 * minute, rainOnset = OnsetNotice(OnsetWord.LIKELY, noon - hour, shown = null)),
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
