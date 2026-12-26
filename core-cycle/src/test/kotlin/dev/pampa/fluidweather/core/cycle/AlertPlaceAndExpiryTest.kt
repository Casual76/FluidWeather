package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.OnsetNotice
import dev.pampa.fluidweather.core.model.OnsetWord
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.ResolvedWeatherZone
import dev.pampa.fluidweather.core.model.RoutineOccurrence
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.RoutineWindowAssessment
import dev.pampa.fluidweather.core.model.WeatherEvidence
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherInterval
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C1, C5, C12 · Un avviso dice di che posto parla, con l'ora di quel posto, e sa quando smette di essere vero. */
class AlertPlaceAndExpiryTest {

  private val rome: ZoneId = ZoneId.of("Europe/Rome")
  private val tokyo: ZoneId = ZoneId.of("Asia/Tokyo")
  private val hour = 3_600_000L

  /** 2026-06-15 12:00 a Roma, 19:00 a Tokyo. */
  private val now = 1_781_517_600_000L

  private fun rain(offset: Int, probability: Double) = FusedHour(
    now + offset * hour,
    mapOf(
      FusionVariables.PRECIP_PROBABILITY to FusedValue(probability, emptyList()),
      FusionVariables.PRECIPITATION to FusedValue(if (probability > 50) 1.5 else 0.0, emptyList()),
    ),
    if (probability > 50) WeatherKind.RAIN else null,
  )

  private val starting = listOf(rain(0, 5.0), rain(1, 90.0), rain(2, 90.0))
  private val ending = listOf(rain(0, 90.0), rain(1, 5.0), rain(2, 5.0))
  /** Pioggia da mezz'ora a un'ora e mezza, a passi da cinque minuti come quelli veri. */
  private val episode = (0..120 step 5).map {
    val wet = it in 30..90
    ShortRangeRainStep(now + it * 60_000L, it, if (wet) 85.0 else 5.0, if (wet) 1.0 else 0.0, null, ShortRangeSourceWeights(0.33, 0.33, 0.34), emptySet())
  }

  private val alert = OfficialAlert(
    id = "a1", source = OfficialAlertSource.METEOALARM, event = "Orange Thunderstorm Warning", severity = "Moderate",
    headline = "Orange Thunderstorm Warning issued for Italy - Lazio", description = null, instruction = null,
    areaDescription = "Lazio", sender = null, onsetMillis = now, expiresMillis = now + 5 * hour, link = null,
  )

  private fun decide(
    hours: List<FusedHour> = emptyList(),
    alerts: List<OfficialAlert> = emptyList(),
    steps: List<ShortRangeRainStep> = emptyList(),
    routines: List<RoutineWindowAssessment> = emptyList(),
    verdict: NowcastVerdict? = null,
    ledger: NotificationLedger = NotificationLedger(),
    place: String? = null,
    placeZone: ZoneId = rome,
    placeId: Long = dev.pampa.fluidweather.core.model.Place.GPS_ID,
  ) = AlertPolicy.decide(
    AlertInputs(
      now, rome, NotificationSettings(officialAlerts = true, dailyOrdinaryBudget = 0), ledger, verdict, hours, alerts,
      shortRangeSteps = steps, routineAssessments = routines, placeName = place, placeZone = placeZone, placeId = placeId,
    ),
    ItalianTexts,
  )

  private val gym: RoutineWindowAssessment
    get() {
      val interval = WeatherInterval(now + hour, now + 2 * hour)
      val occurrence = RoutineOccurrence(
        RoutineWindow("r", "Palestra", DayOfWeek.entries.toSet(), LocalTime.of(13, 0), LocalTime.of(14, 0)),
        interval, ResolvedWeatherZone(rome, WeatherZoneSource.PLACE),
      )
      return RoutineWindowAssessment(
        occurrence, now, PrecipitationState.WET, hour, 2.5, 80.0, 16.0, 19.0,
        listOf(WeatherEvidence(sourceId = "fused", type = WeatherEvidenceType.MODEL, effectiveInterval = interval)), emptySet(), interval, RainLevel.LIKELY,
      )
    }

  private fun everyKind(place: String?): List<AppNotification> = listOf(
    decide(hours = starting, place = place),
    decide(hours = ending, place = place, ledger = NotificationLedger(rainOnset = OnsetNotice(OnsetWord.LIKELY, now - hour, shown = null))), decide(steps = episode, place = place),
    decide(routines = listOf(gym), place = place), decide(alerts = listOf(alert), place = place),
  ).map { it.notifications.single() }

  @Test fun ilToccoSegueIlPostoAncheNeiMomentiENelleFinestreSuccessive() {
    val routine = decide(routines = listOf(gym), placeId = -42L).notifications.single()
    assertEquals("fluidweather://open/hourly?placeId=-42", WeatherNotifyChannels.toMessage(routine).open)
    val later = alert.copy(id = "a2", onsetMillis = now + 6 * hour, expiresMillis = now + 7 * hour)
    val feed = listOf(alert, later)
    val sent = decide(alerts = feed, placeId = 42L)
    val first = sent.notifications.single()
    assertEquals("fluidweather://open/home?placeId=42", first.openDeepLink)
    assertEquals(first.openDeepLink, first.next?.openDeepLink)
    val update = decide(alerts = feed, ledger = sent.ledger).refreshed.single()
    assertEquals("fluidweather://open/home?placeId=gps", update.openDeepLink)
    assertEquals(update.openDeepLink, update.next?.openDeepLink)
  }

  @Test fun `ogni avviso su un altro posto ne porta il nome e non dice mai dove sei`() {
    for (notification in everyKind("Roma")) {
      assertTrue(notification.title, notification.title.endsWith(" · Roma"))
      assertFalse(notification.text, "dove sei" in notification.text)
    }
    for (notification in everyKind(null)) assertFalse(notification.title, "Roma" in notification.title)
    assertTrue("dove sei" in decide(hours = starting).notifications.single().text)
  }

  @Test fun `un nome salvato con caratteri nascosti non rigira il titolo`() {
    val title = decide(hours = starting, place = "Ro\u202Ema\n").notifications.single().title
    assertTrue(title, title.endsWith(" · Roma"))
  }

  @Test fun `gli orari sono quelli del posto, la fascia silenziosa quella del telefono`() {
    val onset = decide(hours = starting, place = "Tokyo", placeZone = tokyo).notifications.single()
    assertTrue(onset.text, "20:00" in onset.text)
    val official = decide(alerts = listOf(alert), place = "Tokyo", placeZone = tokyo).notifications.single()
    assertTrue(official.text, "00:00" in official.text)

    // Le 19 di Tokyo cadono nella fascia 18-20, ma il telefono e' a Roma e sono le 12.
    val quiet = AlertPolicy.decide(
      AlertInputs(
        now, rome, NotificationSettings(quietHoursEnabled = true, quietStartHour = 18, quietEndHour = 20), NotificationLedger(),
        null, starting, emptyList(), placeName = "Tokyo", placeZone = tokyo,
      ),
      ItalianTexts,
    )
    assertEquals(1, quiet.notifications.size)
  }

  @Test fun `ogni avviso scade quando smette di essere vero`() {
    val (onset, end, episodeOnset, routine, official) = everyKind(null)
    assertEquals(now + 2 * hour, onset.expiresAtMillis)
    assertEquals(now + 2 * hour, end.expiresAtMillis)
    assertTrue(episodeOnset.expiresAtMillis!! in (now + hour)..(now + 2 * hour))
    assertEquals(now + 2 * hour, routine.expiresAtMillis)
    assertEquals(alert.expiresMillis, official.expiresAtMillis)

    fun barometer(window: String) = decide(
      verdict = NowcastVerdict(listOf(WindowVerdict(window, 0.9, 0.8, 0.95, emptyList())), AlertLevel.ALLERTA),
    ).notifications.single().expiresAtMillis
    assertEquals(now + hour, barometer("0-1h"))
    assertEquals(now + 3 * hour, barometer("1-3h"))
    assertEquals(now + 6 * hour, barometer("3-6h"))
  }

  @Test fun `il livello viene per primo, poi area e scadenza, poi il testo originale`() {
    val official = decide(alerts = listOf(alert)).notifications.single()
    assertEquals("ORANGE · THUNDERSTORM", official.title)
    assertEquals("Lazio · Scade: 17:00", official.text)
    assertTrue(official.bigText!!.startsWith("Lazio · Scade: 17:00\n\nOrange Thunderstorm Warning issued for Italy - Lazio"))
  }

  @Test fun `un'allerta prolungata aggiorna in silenzio la notifica che c'e' gia'`() = runTest {
    val first = decide(alerts = listOf(alert))
    val longer = alert.copy(id = "a2", expiresMillis = now + 9 * hour, msgType = "Update")
    val second = decide(alerts = listOf(longer), ledger = first.ledger)
    assertTrue("non suona di nuovo", second.notifications.isEmpty())
    val refreshed = second.refreshed.single()
    assertEquals(first.notifications.single().id, refreshed.id)
    assertEquals(longer.expiresMillis, refreshed.expiresAtMillis)
    assertTrue(refreshed.onlyAlertOnce)
    val seen = mutableListOf<Int>()
    BackgroundCycle.deliverDecision(second, deliver = { error("niente da consegnare") }, cancel = {}, refresh = { seen += it.id })
    assertEquals(listOf(refreshed.id), seen)
    // Al giro dopo non c'e' piu' niente da aggiornare.
    assertTrue(decide(alerts = listOf(longer), ledger = second.ledger).refreshed.isEmpty())
  }

  @Test fun soloIlPostoInTendinaCorreggeORitiraLaFine() = runTest {
    val first = NotificationLedger(
      rainPlaceKey = "place-1", rainEndSaid = true, precipitationEndMillis = now + 2 * hour,
      rainSeenAtMillis = now,
    )
    val other = decide(hours = starting, ledger = first.forPlace("place-2", now))
    assertEquals("place-2", other.ledger.rainTrayPlaceKey)
    val rejected = BackgroundCycle.deliverDecision(other, deliver = { false }, cancel = {}).ledger
    assertEquals("place-1", rejected.rainTrayPlaceKey)
    val wet = listOf(rain(0, 90.0), rain(1, 90.0))
    val back = other.ledger.forPlace("place-1", now)
    assertTrue(decide(hours = ending, ledger = back).refreshed.isEmpty())
    assertFalse(decide(hours = wet, ledger = back).cancelPrecipitationAlert)
    val owner = rejected.forPlace("place-1", now)
    assertEquals(1, decide(hours = ending, ledger = owner).refreshed.size)
    assertTrue(decide(hours = wet, ledger = owner).cancelPrecipitationAlert)
  }

  @Test fun ilGpsConservaIlSuoAvvisoSoloVicinoAlPuntoDiPartenza() {
    val sent = decide(hours = starting, ledger = NotificationLedger().forPlace("gps@0.00,0.00", now)).ledger
    assertTrue(AlertPolicy.ownsRainAlert(sent.copy(rainPlaceKey = "gps@0.01,0.00")))
    assertFalse(AlertPolicy.ownsRainAlert(sent.copy(rainPlaceKey = "gps@1.00,0.00")))
  }

  @Test fun `la pioggia annunciata altrove non zittisce quella di qui`() {
    val inRome = decide(hours = starting, place = "Roma", ledger = NotificationLedger().forPlace("place-7", now)).ledger
    assertTrue(decide(hours = starting, ledger = inRome.forPlace("place-7", now), place = "Roma").notifications.isEmpty())
    val here = inRome.forPlace("gps", now)
    assertNull(here.precipitationOnsetMillis)
    assertEquals(1, decide(hours = starting, ledger = here).notifications.size)
    // Un giro senza posto in mezzo non cambia il posto della memoria: a Roma si tace ancora, qui no.
    val lost = inRome.copy(lastCyclePlaceKey = NotificationLedger.NO_PLACE)
    assertEquals(inRome.precipitationOnsetMillis, lost.forPlace("place-7", now).precipitationOnsetMillis)
    assertNull(lost.forPlace("gps", now).precipitationOnsetMillis)
  }

  @Test fun `tornando in un posto si ritrova quello che vi si era gia' detto`() {
    val here = decide(hours = starting, ledger = NotificationLedger().forPlace("gps", now)).ledger.copy(rainEpisodeActive = true)
    val away = here.forPlace("place-7", now)
    assertFalse(away.rainEpisodeActive)
    val back = away.copy(precipitationEndMillis = now).forPlace("gps", now)
    assertEquals(here.precipitationOnsetMillis, back.precipitationOnsetMillis)
    assertTrue(back.rainEpisodeActive)
    assertNull(back.precipitationEndMillis)
    assertEquals(now, back.forPlace("place-7", now).precipitationEndMillis)
    // Il registro di prima conosceva solo il posto dell'ultimo giro.
    val old = NotificationLedger(precipitationOnsetMillis = now, lastCyclePlaceKey = "place-7")
    assertNull(old.forPlace("gps", now).precipitationOnsetMillis)
    assertEquals(now, old.forPlace("place-7", now).precipitationOnsetMillis)
  }

  /** Un episodio lasciato aperto non deve zittire la pioggia di due giorni dopo, qui o in un altro posto. */
  @Test fun `una pioggia che nessuno guarda da ore non resta aperta`() {
    fun radar(at: Long, ledger: NotificationLedger) = AlertPolicy.decide(
      AlertInputs(at, rome, NotificationSettings(dailyOrdinaryBudget = 0), ledger, null, emptyList(), emptyList(),
        shortRangeSteps = episode.map { it.copy(timestampMillis = at + it.leadMinutes * 60_000L) }), ItalianTexts,
    )
    val first = radar(now, NotificationLedger().forPlace("gps", now))
    assertEquals(1, first.notifications.size)
    val left = first.ledger.copy(lastCycleAtMillis = now, lastCyclePlaceKey = "gps")
    assertTrue("mezz'ora dopo e' la stessa", radar(now + hour / 2, left.forPlace("gps", now + hour / 2)).notifications.isEmpty())
    val later = now + 48 * hour
    assertEquals("telefono spento due giorni", 1, radar(later, left.forPlace("gps", later)).notifications.size)
    val away = left.forPlace("place-7", now + hour).copy(lastCycleAtMillis = later, lastCyclePlaceKey = "place-7")
    assertEquals("due giorni altrove", 1, radar(later, away.forPlace("gps", later)).notifications.size)
    // L'episodio annunciato per piu' tardi resta suo finche' non e' ora.
    val evening = left.copy(rainEpisodeActive = true, rainEpisodeEtaMillis = now + 6 * hour)
    assertTrue(evening.forPlace("gps", now + 8 * hour).rainEpisodeActive)
    assertFalse(evening.forPlace("gps", now + 10 * hour).rainEpisodeActive)
    // Il registro non cresce con i posti visitati.
    val many = (1..9L).fold(left) { ledger, id -> ledger.forPlace("place-$id", now) }
    assertEquals(NotificationLedger.MAX_RAIN_PLACES, many.rainElsewhere.size)
    assertTrue("restano gli ultimi", "place-8" in many.rainElsewhere && "gps" !in many.rainElsewhere)
  }

  @Test fun `il riepilogo parla del giorno del posto e scade alla sua mezzanotte`() {
    // Le 20:00 di Roma del 15 sono le 3 del 16 a Tokyo.
    val evening = now + 8 * hour
    // Le due giornate intere (la massima di un giorno a meta' non si dice): i gradi sono le ore da `now`.
    val hours = (-12..28).map { rain(it, 5.0).copy(values = mapOf(FusionVariables.TEMPERATURE to FusedValue(it.toDouble(), emptyList()))) }
    fun compose(zone: ZoneId) = DailySummary.compose(evening, zone, hours, null, null, "Tokyo", ItalianTexts)!!
    assertTrue(compose(tokyo).text, "max 28°" in compose(tokyo).text)
    assertTrue(compose(rome).text, "max 11°" in compose(rome).text)
    assertEquals(evening + 21 * hour, compose(tokyo).expiresAtMillis)
  }
}
