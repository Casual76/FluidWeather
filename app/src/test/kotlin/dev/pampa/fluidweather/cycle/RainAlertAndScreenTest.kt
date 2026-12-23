package dev.pampa.fluidweather.cycle

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.cycle.AlertInputs
import dev.pampa.fluidweather.core.cycle.AlertPolicy
import dev.pampa.fluidweather.core.cycle.LedgerMutation
import dev.pampa.fluidweather.core.cycle.PrecipitationTransitions
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.NearestEcho
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.feature.appwidget.AppWidgetModelBuilder
import dev.pampa.fluidweather.feature.appwidget.AppWidgetTier
import dev.pampa.fluidweather.feature.home.DecisionChipSpec
import dev.pampa.fluidweather.feature.home.HomeDecisionChips
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.atTime
import dev.pampa.fluidweather.feature.home.withSnapshot
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * La notifica e lo schermo, nello stesso istante e con gli stessi dati, dicono lo stesso livello e la stessa ora: ore, quarti
 * d'ora, radar e barometro in ogni combinazione, dalla politica vera degli avvisi allo stato vero della Home e del widget.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "it-rIT")
class RainAlertAndScreenTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val texts = ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.METRIC, Locale.ITALIAN) }
  private val settings = NotificationSettings(precipitation = true, nowcastAlert = false, officialAlerts = false, dailyOrdinaryBudget = 0)
  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val midnight = LocalDate.of(2026, 7, 10).atStartOfDay(rome).toInstant().toEpochMilli()
  private val point = GeoPoint(43.77, 11.25)
  private fun at(h: Int, minute: Int = 0) = midnight + h * hour + minute * 60_000L

  private fun reading(now: Long, dbz: Int) = RadarReading(frameTimeMillis = now - 5 * 60_000L, frameAgeMin = 5, boxKm = 30, atPointDbz = dbz,
    nearest = if (dbz > 0) NearestEcho(0.0, 0, dbz) else null, searchedKm = 30.0, areaRainingPct = if (dbz > 0) 60 else 0, maxDbz = dbz, trend = RadarTrend.STEADY,
    trendDbzPer10Min = 0.0, motion = null, eta = null, nowcastAtPoint = emptyList(), coverage = 1.0, confidence = 0.9, notes = emptyList(),
    geographicCoverage = GeographicCoverage.SUPPORTED, sampledAtMillis = now, manifestDownloadedAtMillis = now, tilesDownloadedAtMillis = now,
    coverageDownloadedAtMillis = now, complete = true)

  /** Percentuale e millimetri di un'ora: asciutta, possibile, appena probabile, certa. */
  private enum class Hour(val pop: Double, val mm: Double, val kind: WeatherKind) {
    DRY(5.0, 0.0, WeatherKind.PARTLY_CLOUDY), MAYBE(45.0, 0.1, WeatherKind.CLOUDY), LIGHT(75.0, 0.3, WeatherKind.RAIN), SURE(95.0, 2.0, WeatherKind.RAIN)
  }

  @Test
  fun `la notifica e lo schermo dicono lo stesso livello e la stessa ora`() {
    var checked = 0; var sure = 0; var possible = 0; var ends = 0; var silent = 0
    for (minute in listOf(0, 20, 50)) for (first in Hour.entries) for (then in Hour.entries) for (later in listOf(Hour.DRY, Hour.SURE))
      for (quarterMm in listOf(null, 0.0, 0.6)) for (dbz in listOf(null, 0, 35)) for (barometer in listOf(null, 0.03, 0.5, 0.9)) {
        val now = at(14, minute)
        val hours = (0..40).map { h ->
          val it = when (h) { 14 -> first; 15 -> then; 16, 17, 18 -> later; else -> Hour.DRY }
          FusedHour(at(h), mapOf(FusionVariables.TEMPERATURE to FusedValue(20.0, emptyList()), FusionVariables.PRECIP_PROBABILITY to FusedValue(it.pop, emptyList()),
            FusionVariables.PRECIPITATION to FusedValue(it.mm, emptyList())), it.kind)
        }
        val quarter = now - Math.floorMod(now, 900_000L)
        val bundle = quarterMm?.let { mm -> ForecastBundle(ProviderRegistry.OPEN_METEO, now, point.latitude, point.longitude, emptyList(),
          minutely = (-4..12).map { MinutePoint(quarter + it * 900_000L, if (it <= 1) mm else 0.0) }, minutelyPrecipitation = PrecipitationAccumulation(900_000L, AccumulationAnchor.PRECEDING)) }
        var rain: RainCorrection? = null
        if (barometer != null) rain = RainCorrection(now, point).withBarometer(now, NowcastVerdict(
          listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, barometer, barometer, barometer, emptyList()) }, AlertLevel.QUIETE), 24.0)
        if (dbz != null) rain = (rain ?: RainCorrection(now, point)).withRadar(now, reading(now, dbz))
        val snapshot = WeatherSnapshot(WeatherSnapshot.GPS_KEY, point.latitude, point.longitude, now, emptyList(), FusedForecast(hours, emptyMap()), bundle, zoneId = rome.id, rain = rain)
        val brief = LocalPrecipitationEvaluator().evaluate(Place.gps(), point, snapshot, dbz?.let { RadarSample.Ok(reading(now, it)) }, now)
        val where = "14:$minute ore $first $then $later, quarto $quarterMm, radar $dbz, barometro $barometer"

        // Lo schermo.
        val home = HomeUiState(weatherBrief = brief).withSnapshot(snapshot, now).atTime(now)
        val chips = HomeDecisionChips.evaluate(home, now, rome)
        val headline = WeatherBriefPresentation.headline(home.weatherBrief)
        assertEquals(where, headline, AppWidgetModelBuilder.of(snapshot, "Firenze", null, now, AppWidgetTier.MEDIUM, rome, brief).headline)
        val rainsNow = chips.any { it is DecisionChipSpec.RainNow }
        val from = chips.filterIsInstance<DecisionChipSpec.UmbrellaFrom>().singleOrNull()?.atMillis
        val maybe = chips.filterIsInstance<DecisionChipSpec.RainPossible>().singleOrNull()
        assertEquals(where, rainsNow, headline.isWet)
        // Una pioggia certa (95%, 2 mm) entro due ore lo schermo la dice, anche se il barometro e' contrario. La smentisce solo il radar.
        val certain = Hour.SURE in listOf(first, then) || later == Hour.SURE && now + 2 * hour >= at(16)
        if (certain && dbz != 0) assertTrue("$where: $chips", rainsNow || from != null)
        home.nextHours?.let { chart ->
          assertEquals(where, rainsNow, chart.now == NextHoursState.WET)
          if (from != null && from < at(16, minute)) assertEquals(where, from, chart.steps[chart.firstWetIndex!!].timestampMillis)
        }

        // L'avviso, come lo decide il ciclo.
        val seen = bundle?.let { RainObservations.fromMinutely(it, now) }?.rainingNow == true
        fun decide(ledger: NotificationLedger) = AlertPolicy.decide(AlertInputs(now, rome, settings, ledger, null, snapshot.hoursAt(now), emptyList(), rainingNow = seen,
          shortRangeSteps = NextHoursTimelineModel.fuse(now, hours, rain, horizonMinutes = 180)), texts)
        val decision = decide(NotificationLedger())
        val plan = decision.planned.singleOrNull()
        val said = plan?.notification?.let { "${it.title} · ${it.text}" }
        val all = "$where: «$said», $chips, $headline"
        val heavyAt = home.rainOutlook!!.stretches.firstOrNull { it.strong }?.startMillis
        when (val change = plan?.mutation) {
          is LedgerMutation.PrecipitationOnset -> {
            val title = plan.notification.title
            val clock = TimeFormats.time(change.atMillis, rome)
            if (title.endsWith("possibile")) {
              possible++
              assertTrue(all, from != change.atMillis && !rainsNow)
              assertTrue(all, !certain || dbz == 0)
              if (change.atMillis > now) assertTrue(all, clock in plan.notification.text) else assertTrue(all, headline == BriefRainHeadline.POSSIBLE || headline == BriefRainHeadline.CONFLICT)
              // La stessa ora anche sullo schermo, dove la pioggia possibile non c'era gia' prima.
              if (maybe?.atMillis != null) assertEquals(all, maybe.atMillis, change.atMillis) else assertTrue(all, maybe != null || from != null)
            } else {
              sure++
              assertTrue(all, title.endsWith("in arrivo"))
              // L'ora dello schermo; se sta gia' piovendo piano, quella della forte che segue.
              if (change.atMillis > now) { assertEquals(all, from ?: heavyAt, change.atMillis); assertTrue(all, clock in plan.notification.text) }
              // Gia' cominciata: «adesso», non «verso le 14:20».
              else assertTrue(all, rainsNow && clock !in plan.notification.text)
              // Il numero e' quello dell'ora sullo schermo.
              Regex("(\\d+)%").find(plan.notification.text)?.let { percent ->
                assertEquals(all, home.fusedHours.hourContaining(change.atMillis)!!.values.getValue(FusionVariables.PRECIP_PROBABILITY).value, percent.groupValues[1].toDouble(), 0.51)
              }
            }
          }
          else -> {
            silent++
            // La fine di una pioggia di cui nessuno ha letto l'inizio non si dice.
            assertNull(all, change)
            // Se lo schermo promette una pioggia probabile fra poco l'avviso c'e'.
            assertTrue(all, from == null || from - now > PrecipitationTransitions.LEAD_MILLIS)
            // Ne' tace una forte che deve cominciare entro due ore, anche se pioviggina gia'.
            assertTrue(all, heavyAt == null || heavyAt <= now || heavyAt > now + 2 * hour)
          }
        }
        // La fine, per chi ne ha letto l'inizio un'ora fa.
        decide(NotificationLedger(rainOnset = OnsetNotice(OnsetWord.LIKELY, now - hour, shown = null))).planned.forEach { told ->
          val end = (told.mutation as? LedgerMutation.PrecipitationEnd)?.atMillis ?: return@forEach
          val why = "$where: «${told.notification.text}», $chips, $headline"
          ends++
          assertTrue(why, rainsNow && TimeFormats.time(end, rome) in told.notification.text)
          chips.filterIsInstance<DecisionChipSpec.DryWindow>().singleOrNull()?.let { assertEquals(why, it.startMillis, end) }
          home.nextHours?.takeIf { it.outlook == NextHoursOutlook.RAIN_UNTIL }?.let { assertEquals(why, it.dryWindow!!.startMillis, end) }
        }
        checked++
      }
    println("Notifica e schermo: $checked combinazioni, $sure «in arrivo», $possible «possibile», $ends fini, $silent silenzi")
    assertEquals(3 * 4 * 4 * 2 * 3 * 3 * 4, checked)
    assertTrue("$sure $possible $ends $silent", listOf(sure, possible, ends, silent).all { it > 50 })
  }

  @Test
  fun `le parole degli avvisi`() {
    assertEquals("Pioggia possibile", texts.onsetPossibleTitle(WeatherKind.RAIN))
    assertEquals("Verso le 15:00 dove sei.", texts.onsetPossibleText("15:00", here = true))
    assertEquals("Verso le 15:00.", texts.onsetPossibleText("15:00", here = false))
    assertEquals("Anche adesso.", texts.onsetPossibleText(null, here = true))
    assertEquals("Probabile adesso (95%)", texts.episodeNowText(95))
    assertEquals("Dovrebbe smettere verso le 15:00.", texts.endText("15:00"))
    assertEquals("Dovrebbe aver già smesso.", texts.endedText())
    assertEquals("Piove adesso", app.getString(R.string.chip_rain_now))
  }
}
