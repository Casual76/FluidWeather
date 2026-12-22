package dev.pampa.fluidweather.cycle

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.location.Address
import android.location.LocationManager
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.net.EngineHttp
import dev.pampa.fluidweather.core.cycle.AppVisibility
import dev.pampa.fluidweather.core.cycle.BackgroundCycle
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.InAppAlertBus
import dev.pampa.fluidweather.core.cycle.NotificationExpiryReceiver
import dev.pampa.fluidweather.core.cycle.PlaceContextResolver
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import dev.pampa.fluidweather.core.cycle.SystemNotifier
import dev.pampa.fluidweather.core.data.BarometerBaselineStore
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.LearningStore
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.NotificationSettingsStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.PRUNE_CHUNK_ROWS
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.RoomRainEventStore
import dev.pampa.fluidweather.core.data.RoomVerificationStore
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.OfficialAlertsClient
import dev.pampa.fluidweather.core.weather.ProviderFetch
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.RoundSource
import dev.pampa.fluidweather.core.weather.UrlCache
import dev.pampa.fluidweather.core.weather.WeatherRound
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.learning.AnalogPolicy
import dev.pampa.fluidweather.nowcast.learning.NowcastEngine
import dev.pampa.fluidweather.strings.UnitFormatter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** C1, C2, C5, C6, C12, S7 · Il ciclo vero: di che posto parla quando la posizione c'e', manca o viene tolta, e che cosa pulisce. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT")
class BackgroundPlaceTest {

  private val app: Application = ApplicationProvider.getApplicationContext()
  private val hour = 3_600_000L
  private val rome = ZoneId.of("Europe/Rome")

  /** 2026-06-15 12:00 a Roma, 19:00 a Tokyo. */
  private var now = 1_781_517_600_000L
  private val directory = Files.createTempDirectory("ciclo").toFile()
  private lateinit var db: FluidWeatherDatabase
  private val lastFix = LastFixStore(app)
  private val activity = LatestActivityStore(app)
  private val ledger = NotificationLedgerStore(app)
  private val settings = NotificationSettingsStore(app)
  private lateinit var places: SavedLocationsRepository

  private var online = true

  /** Piove dalla prossima ora ovunque si chieda; le ore passate completano la giornata. */
  private val rounds = object : RoundSource {
    override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
      if (!online) throw IOException("rete assente")
      val descriptor = ProviderRegistry.all.first()
      val hours = (-24..30).map {
        val wet = it >= 1
        FusedHour(
          now + it * hour,
          mapOf(
            FusionVariables.TEMPERATURE to FusedValue(10.0 + it, emptyList()),
            FusionVariables.PRECIP_PROBABILITY to FusedValue(if (wet) 90.0 else 5.0, emptyList()),
            FusionVariables.PRECIPITATION to FusedValue(if (wet) 2.0 else 0.0, emptyList()),
          ),
          if (wet) WeatherKind.RAIN else WeatherKind.CLOUDY,
        )
      }
      return WeatherRound(
        listOf(ProviderFetch(descriptor, ForecastBundle(descriptor.id, now, latitude, longitude, emptyList()), null)),
        FusedForecast(hours, mapOf(descriptor.id to 1.0)),
      )
    }
  }

  private lateinit var cycle: BackgroundCycle
  private val visibility = AppVisibility()
  private var geocoder: (Locale) -> Address? = { null }
  /** I provider a cui il ciclo ha chiesto la posizione; nessuno risponde. */
  private val asked = mutableListOf<String>()
  /** Il feed di Meteoalarm; null = la rete non risponde. */
  private var feed: String? = null

  @Before fun setUp() {
    db = Room.inMemoryDatabaseBuilder(app, FluidWeatherDatabase::class.java).allowMainThreadQueries().build()
    places = SavedLocationsRepository(db.savedLocationsDao())
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    manager.allProviders.forEach { shadowOf(manager).setProviderEnabled(it, false) }
    runBlocking {
      lastFix.clear()
      activity.clear()
      ledger.update { NotificationLedger() }
      settings.replace(NotificationSettings(dailyOrdinaryBudget = 0))
    }
    cycle = BackgroundCycle(
      locationProvider = LocationProvider(app, lastFix, clock = { now }, request = { name -> asked += name; null }),
      savedLocations = places,
      refresher = WeatherSnapshotRefresher(rounds, WeatherSnapshotStore(File(directory, "snapshots")), clock = { now }),
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      samplingSettings = SamplingSettingsStore(app),
      notificationSettings = settings,
      ledgerStore = ledger,
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      verificationStore = RoomVerificationStore(db.verificationDao()),
      nowcastUseCase = NowcastUseCase(
        pressureRepository = PressureRepository(db.pressureDao()),
        cleaningPipeline = CleaningPipeline(),
        calibrationStore = CalibrationStore(app),
        learningRepository = LearningRepository(db.learningDao()),
        learningStore = LearningStore(app),
        nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
        baselineStore = BarometerBaselineStore(app),
        engine = NowcastEngine.trained(analogPolicy = AnalogPolicy.OFF),
        sensorAvailable = { false },
      ),
      lastFixStore = lastFix,
      latestActivityStore = activity,
      rainEventStore = RoomRainEventStore(db.rainEventDao()),
      officialAlerts = OfficialAlertsClient(
        ProviderHttp(
          object : EngineHttp() {
            override suspend fun readText(url: String, headers: Map<String, String>): String = feed ?: throw java.io.IOException("senza rete")
          },
          UrlCache(File(directory, "cache"), clock = { now }), { now },
        ),
        { now },
      ),
      placeContext = PlaceContextResolver { _, _, locale -> geocoder(locale) },
      notifier = SystemNotifier(app),
      inAppAlerts = InAppAlertBus(),
      // In primo piano la consegna e' il banner: niente tendina di mezzo.
      appVisibility = visibility.apply { set(true) },
      texts = ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) },
      clock = { now },
      zone = { rome },
    )
  }

  @After fun close() = db.close()

  private fun saved(name: String, zone: String) = runBlocking { places.save(Place(7, name, null, 41.9, 12.5, zone)); Unit }
  private fun allow(granted: Boolean) = shadowOf(app).run {
    if (granted) grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION) else denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
  }

  @Test fun senzaPermessoLAvvisoPortaIlNomeDellaLocalitaSalvata() = runBlocking {
    saved("Roma", "Europe/Rome")
    val notification = cycle.run(CycleTrigger.SAMPLING_PASS).delivered.single()
    assertEquals("Pioggia in arrivo · Roma", notification.title)
    assertFalse(notification.text, "dove sei" in notification.text)
    assertEquals(WeatherSnapshot.keyFor(7), ledger.current().lastCyclePlaceKey)
  }

  @Test fun colPermessoToltoMentreLAppGiraIlGiroDopoCambiaPostoELoDice() = runBlocking {
    saved("Roma", "Europe/Rome")
    allow(true)
    lastFix.record(LastFix(43.8, 11.2, now - hour))
    val here = cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals("Pioggia in arrivo", here.delivered.single().title)
    assertTrue("dove sei" in here.delivered.single().text)
    assertEquals(WeatherSnapshot.GPS_KEY, ledger.current().lastCyclePlaceKey)
    assertTrue(here.gps?.point != null)

    allow(false)
    now += 60_000L
    val elsewhere = cycle.run(CycleTrigger.SAMPLING_PASS)
    assertNull("il telefono non sa piu' dov'e'", elsewhere.gps?.point)
    // La pioggia gia' annunciata qui e' di un altro posto: a Roma e' una notizia, e ha il suo nome.
    assertEquals("Pioggia in arrivo · Roma", elsewhere.delivered.single().title)

    // Di nuovo qui: e' la stessa pioggia di prima, gia' detta.
    allow(true)
    now += 60_000L
    assertTrue(cycle.run(CycleTrigger.SAMPLING_PASS).delivered.isEmpty())
  }

  @Test fun aggiornaDalPolsoSenzaPosizioneNonFaTacereLaPioggiaDiQui() = runBlocking {
    saved("Roma", "Europe/Rome")
    allow(true)
    assertEquals("Pioggia in arrivo · Roma", cycle.run(CycleTrigger.SAMPLING_PASS).delivered.single().title)
    now += 60_000L
    assertNull(cycle.manualGps { null }?.point)
    assertEquals("una localita' c'e': la Diagnostica non deve negarlo", WeatherSnapshot.keyFor(7), ledger.current().lastCyclePlaceKey)
    lastFix.record(LastFix(43.8, 11.2, now))
    now += 60_000L
    assertEquals(listOf("Pioggia in arrivo"), cycle.run(CycleTrigger.SAMPLING_PASS).delivered.map { it.title })
  }

  @Test fun unaPosizioneDiQuattroOreFaNonEDoveSei() = runBlocking {
    saved("Roma", "Europe/Rome")
    allow(true)
    lastFix.record(LastFix(43.8, 11.2, now - 4 * hour))
    assertEquals("Pioggia in arrivo · Roma", cycle.run(CycleTrigger.SAMPLING_PASS).delivered.single().title)
  }

  /** La posizione l'ha appena presa la passata del barometro: il ciclo non la chiede una seconda volta. */
  @Test fun ilCicloRiusaLaPosizioneDellaPassata() = runBlocking {
    allow(true)
    shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
    lastFix.record(LastFix(43.8, 11.2, now))
    now += 30_000L
    assertTrue(cycle.run(CycleTrigger.SAMPLING_PASS).gps?.point != null)
    // In sorveglianza, a telefono fermo: un giro al minuto per mezz'ora e nessuna domanda.
    repeat(30) {
      now += 60_000L
      activity.store(LatestActivity(ActivityKind.STILL, 85, now))
      assertTrue(cycle.run(CycleTrigger.SURVEILLANCE_TICK).gps?.point != null)
    }
    assertTrue("$asked", asked.isEmpty())
    // Chi tocca «Aggiorna» invece la vuole nuova.
    cycle.run(CycleTrigger.MANUAL)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
  }

  @Test fun senzaPosizioneNeLocalitaIlGiroTaceELoScrive() = runBlocking {
    allow(true)
    val outcome = cycle.run(CycleTrigger.SAMPLING_PASS)
    assertTrue(outcome.delivered.isEmpty())
    assertEquals(NotificationLedger.NO_PLACE, ledger.current().lastCyclePlaceKey)
    assertTrue(ledger.current().lastCycleAtMillis != null)
  }

  @Test fun ilRiepilogoDiTokyoParlaDelGiornoDiTokyo() = runBlocking {
    saved("Tokyo", "Asia/Tokyo")
    settings.replace(NotificationSettings(precipitation = false, dailySummary = true))
    val summary = cycle.run(CycleTrigger.DAILY_SUMMARY).delivered.single { it.channel == NotificationChannelKind.DAILY_SUMMARY }
    assertTrue(summary.title, "Tokyo" in summary.title)
    // Alle 19 di Tokyo mancano cinque ore a mezzanotte: la massima e' 14, non i 21 delle 23 di Roma.
    assertTrue(summary.text, "14°" in summary.text)
    assertFalse(summary.text, "21°" in summary.text)
    assertEquals(now + 5 * hour, summary.expiresAtMillis)
  }

  // --- S7: il riepilogo quando manca la rete ---

  private fun List<AppNotification>.summaries() = filter { it.channel == NotificationChannelKind.DAILY_SUMMARY }

  @Test fun seAllOraDelRiepilogoMancaLaReteEsceAppenaTorna() = runBlocking {
    saved("Roma", "Europe/Rome")
    settings.replace(NotificationSettings(precipitation = false, dailySummary = true))
    online = false
    val silent = cycle.run(CycleTrigger.DAILY_SUMMARY)
    assertTrue(silent.delivered.summaries().isEmpty())
    assertTrue("si deve riprovare", silent.summaryMissing)

    online = true
    now += 10 * 60_000L
    val retried = cycle.run(CycleTrigger.DAILY_SUMMARY)
    assertEquals(1, retried.delivered.summaries().size)
    assertFalse(retried.summaryMissing)
    // Uscito una volta, per oggi basta.
    val again = cycle.run(CycleTrigger.DAILY_SUMMARY)
    assertTrue(again.delivered.summaries().isEmpty())
    assertFalse(again.summaryMissing)
  }

  @Test fun ancheSenzaPosizioneIlRiepilogoSiRiprovaMaNonSeESpento() = runBlocking {
    settings.replace(NotificationSettings(dailySummary = true))
    assertTrue(cycle.run(CycleTrigger.DAILY_SUMMARY).summaryMissing)
    assertFalse("un giro qualsiasi non e' il riepilogo", cycle.run(CycleTrigger.SAMPLING_PASS).summaryMissing)
    settings.replace(NotificationSettings(dailySummary = false))
    assertFalse(cycle.run(CycleTrigger.DAILY_SUMMARY).summaryMissing)
  }

  // --- C2: la pulizia degli archivi ---

  private val day = 24 * hour
  private val pressure get() = PressureRepository(db.pressureDao())
  private fun readings(vararg ages: Long) = ages.map {
    PressureSample(timestampMillis = now - it, pressureHpa = 1013.0, source = SampleSource.PERIODIC, latitude = 43.8, longitude = 11.2)
  }
  private suspend fun ages() = pressure.samplesSince(0L).map { (now - it.timestampMillis) / day }

  @Test fun colRiepilogoSpentoGliArchiviSiPulisconoLoStessoUnaVoltaAlGiorno() = runBlocking {
    saved("Roma", "Europe/Rome")
    assertFalse(settings.current().dailySummary)
    pressure.record(readings(400 * day, 31 * day, 29 * day, hour))
    val history = NowcastHistoryStore(db.nowcastHistoryDao())
    history.record(NowcastVerdictRecord(now - 90 * day, 0.1, 0.1, 0.1, "QUIETE"))
    history.record(NowcastVerdictRecord(now - 10 * day, 0.1, 0.1, 0.1, "QUIETE"))

    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(listOf(29L, 0L), ages())
    assertEquals(listOf(10L), history.since(0L).map { (now - it.timestampMillis) / day })
    assertEquals(now, ledger.current().archivesPrunedAtMillis)

    // Nello stesso giorno non si ripassa; il giorno dopo si'.
    pressure.record(readings(60 * day))
    now += hour
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertTrue(60L in ages())
    now += day
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertFalse(ages().any { it > 30 })
  }

  @Test fun siPulisceAncheSenzaPosizioneESenzaBarometro() = runBlocking {
    pressure.record(readings(400 * day, hour))
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(NotificationLedger.NO_PLACE, ledger.current().lastCyclePlaceKey)
    assertEquals(listOf(0L), ages())

    // Senza barometro il giro periodico non c'e': ci pensa l'apertura dell'app.
    now += 2 * day
    pressure.record(readings(400 * day))
    cycle.pruneArchivesIfDue()
    assertFalse(ages().any { it > 30 })
  }

  @Test fun unArchivioDiMesiSiPulisceTuttoESiPuoLeggereIntanto() = runBlocking {
    pressure.record((0 until 2 * PRUNE_CHUNK_ROWS + 500).map {
      PressureSample(now - 200 * day + it * 1_000L, 1013.0, SampleSource.PERIODIC)
    } + readings(hour))
    cycle.pruneArchivesIfDue()
    assertEquals(listOf(0L), ages())
    assertEquals(now, ledger.current().archivesPrunedAtMillis)
  }

  @Test fun lePrevisioniVecchieEscono() = runBlocking {
    saved("Roma", "Europe/Rome")
    cycle.run(CycleTrigger.SAMPLING_PASS)
    val files = { File(directory, "snapshots").listFiles().orEmpty().map { it.nameWithoutExtension } }
    assertEquals(listOf(WeatherSnapshot.keyFor(7)), files())
    // Un luogo tolto dall'elenco: nessun giro ripassa di li', e oltre i sette giorni la sua previsione non si mostra piu'.
    places.remove(7)
    now += 8 * day
    cycle.pruneArchivesIfDue()
    assertTrue(files().toString(), files().isEmpty())
  }

  // --- tendina ---

  private val notifications = app.getSystemService(NotificationManager::class.java)
  private val alarms = app.getSystemService(AlarmManager::class.java)
  private fun shown() = shadowOf(Looper.getMainLooper()).idle().let { notifications.activeNotifications.map { it.tag }.filter { "fw-" in it.orEmpty() } }
  private fun rain(expires: Long?, text: String = "Inizia verso le 13.") =
    AppNotification(NotificationChannelKind.PRECIPITATION, 200, "Pioggia in arrivo", text, expiresAtMillis = expires)

  @Test fun lAvvisoScadutoSparisceDallaTendinaSenzaAspettareUnGiro() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val notifier = SystemNotifier(app)
    assertTrue(notifier.post(rain(now + 2 * hour)))
    assertEquals(1, shown().size)
    val alarm = shadowOf(alarms).scheduledAlarms.single()
    assertEquals(now + 2 * hour, alarm.triggerAtMs)
    NotificationExpiryReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)
    assertTrue(shown().isEmpty())

    // Un avviso nuovo sullo stesso posto sposta la scadenza, ritirarlo la toglie.
    notifier.post(rain(now + 3 * hour))
    assertEquals(now + 3 * hour, shadowOf(alarms).scheduledAlarms.single().triggerAtMs)
    notifier.cancel(200)
    assertTrue(shadowOf(alarms).scheduledAlarms.isEmpty())
  }

  /** Due finestre della stessa allerta: alla fine della prima la sveglia mette la seconda, e solo alla fine toglie tutto. */
  @Test fun allaFineDiUnaFinestraLaTendinaPassaAllaSuccessiva() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val evening = AppNotification(
      NotificationChannelKind.OFFICIAL_ALERTS, 300, "Gialla · Temporali", "Inizia: 18:00", "Il testo lungo",
      onlyAlertOnce = true, expiresAtMillis = now + 11 * hour,
    )
    val notifier = SystemNotifier(app)
    notifier.post(evening.copy(title = "Arancione · Temporali", onlyAlertOnce = false, next = evening, nextAtMillis = now + 3 * hour))
    fun ring() {
      val alarm = shadowOf(alarms).scheduledAlarms.single()
      NotificationExpiryReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)
    }
    fun titles() = shown().let { notifications.activeNotifications.filter { "fw-" in it.tag.orEmpty() }.map { it.notification.extras.getString("android.title") } }
    assertEquals(listOf("Arancione · Temporali"), titles())
    assertEquals(now + 3 * hour, shadowOf(alarms).scheduledAlarms.single().triggerAtMs)
    ring()
    assertEquals(listOf("Gialla · Temporali"), titles())
    assertEquals(now + 11 * hour, shadowOf(alarms).scheduledAlarms.single().triggerAtMs)
    ring()
    assertTrue(titles().isEmpty())
  }

  // --- le allerte ufficiali nel giro vero ---

  private fun iso(millis: Long) = java.time.Instant.ofEpochMilli(millis).toString()
  private fun entry(id: String, color: String, from: Int, to: Int) = """
    <entry><id>$id</id><title>$color Wind Warning issued for Italy - Toscana</title>
      <cap:identifier>$id</cap:identifier><cap:areaDesc>Toscana</cap:areaDesc><cap:event>$color Wind Warning</cap:event>
      <cap:severity>Moderate</cap:severity><cap:message_type>Update</cap:message_type><cap:status>Actual</cap:status>
      <cap:sent>${iso(now)}</cap:sent><cap:onset>${iso(now + from * hour)}</cap:onset><cap:expires>${iso(now + to * hour)}</cap:expires>
    </entry>"""
  private fun atom(vararg entries: String) =
    """<feed xmlns="http://www.w3.org/2005/Atom" xmlns:cap="urn:oasis:names:tc:emergency:cap:1.2">${entries.joinToString("")}</feed>"""

  private fun inTuscany() = runBlocking {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    visibility.set(false)
    allow(true)
    lastFix.record(LastFix(43.8, 11.2, now))
    settings.replace(NotificationSettings(precipitation = false, nowcastAlert = false, officialAlerts = true))
    geocoder = { locale -> Address(locale).apply { countryCode = "IT"; adminArea = "Toscana"; locality = "Firenze" } }
  }

  private fun officialAlarm() = shadowOf(alarms).scheduledAlarms.map { it.triggerAtMs }

  @Test fun unAllertaProlungataCambiaScadenzaInTendina() = runBlocking {
    inTuscany()
    feed = atom(entry("a", "Yellow", 0, 3))
    assertEquals(1, cycle.run(CycleTrigger.SAMPLING_PASS).delivered.size)
    val end = now + 3 * hour
    assertEquals(1, shown().size)
    assertEquals(listOf(end), officialAlarm())

    now += hour
    feed = atom(entry("b", "Yellow", -1, 8))
    assertTrue("non risuona", cycle.run(CycleTrigger.SAMPLING_PASS).delivered.isEmpty())
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(now + 8 * hour), officialAlarm())
    assertFalse(ledger.current().officialAlertsUnverified)
  }

  /** Con l'app davanti l'avviso e' un banner, ma quello gia' in tendina non deve restare al livello di prima. */
  @Test fun unAggravamentoConLAppApertaCorreggeAncheLaTendina() = runBlocking {
    inTuscany()
    feed = atom(entry("a", "Yellow", 0, 9))
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(1, shown().size)
    visibility.set(true)
    now += hour
    feed = atom(entry("b", "Orange", -1, 8))
    assertEquals("Arancione · Vento", cycle.run(CycleTrigger.SAMPLING_PASS).delivered.single().title)
    shadowOf(Looper.getMainLooper()).idle()
    val inTray = notifications.activeNotifications.single { "fw-" in it.tag.orEmpty() }
    assertEquals("Arancione · Vento", inTray.notification.extras.getString("android.title"))
  }

  /** Geocoder muto, rete assente, area non riconosciuta: il registro lo dice, e le Notifiche lo mostrano. */
  @Test fun unControlloNonRiuscitoSiSegna() = runBlocking {
    inTuscany()
    feed = null
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertTrue(ledger.current().officialAlertsUnverified)
    feed = atom(entry("a", "Yellow", 0, 3))
    now += hour
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertFalse(ledger.current().officialAlertsUnverified)

    lastFix.record(LastFix(45.0, 9.0, now))
    geocoder = { null }
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertTrue(ledger.current().officialAlertsUnverified)
    settings.replace(NotificationSettings(officialAlerts = false))
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertFalse("canale spento, niente da verificare", ledger.current().officialAlertsUnverified)
  }

  @Test fun inGermaniaIlGeocoderDaIlComuneComeLoScriveIlFeed() = runBlocking {
    val before = Locale.getDefault()
    try {
      Locale.setDefault(Locale.ITALY)
      val resolver = PlaceContextResolver { _, _, locale ->
        Address(locale).apply {
          countryCode = "DE"
          adminArea = if (locale.language == "de") "Bayern" else "Baviera"
          subAdminArea = if (locale.language == "de") "Oberbayern" else "Alta Baviera"
          locality = if (locale.language == "de") "München" else "Monaco di Baviera"
        }
      }
      val munich = resolver.resolve(48.14, 11.58)!!
      assertEquals(listOf("Stadt München"), munich.areaCandidates)
      assertEquals("Monaco di Baviera", munich.locality)
    } finally {
      Locale.setDefault(before)
    }
  }

  @Test fun chiHaChiusoLaNotificaNonSeLaRitrova() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val notifier = SystemNotifier(app)
    notifier.refresh(rain(now + hour))
    assertTrue(shown().isEmpty())
    notifier.post(rain(now + hour))
    notifier.refresh(rain(now + 5 * hour))
    assertEquals(1, shown().size)
    assertEquals(now + 5 * hour, shadowOf(alarms).scheduledAlarms.single().triggerAtMs)
  }

  // --- C6: i nomi delle aree nella lingua del paese, con il telefono in due lingue ---

  @Test fun iNomiDelleAreeNonDipendonoDallaLinguaDelTelefono() = runBlocking {
    val asked = mutableListOf<String>()
    fun resolver() = PlaceContextResolver { _, _, locale ->
      asked += locale.language
      Address(locale).apply {
        countryCode = "IT"
        adminArea = if (locale.language == "it") "Toscana" else "Tuscany"
        subAdminArea = if (locale.language == "it") "Città metropolitana di Firenze" else "Metropolitan City of Florence"
        locality = if (locale.language == "it") "Firenze" else "Florence"
      }
    }
    val before = Locale.getDefault()
    try {
      Locale.setDefault(Locale.ITALY)
      val italian = resolver().resolve(43.77, 11.25)!!
      Locale.setDefault(Locale.US)
      val english = resolver().resolve(43.77, 11.25)!!
      assertEquals(listOf("Toscana", "Città metropolitana di Firenze"), italian.areaCandidates)
      assertEquals(italian.areaCandidates, english.areaCandidates)
      assertEquals("il nome mostrato resta nella lingua del telefono", "Florence", english.locality)
      assertEquals("in italiano basta una domanda", listOf("it", "en", "it"), asked)
    } finally {
      Locale.setDefault(before)
    }
  }

  @Test fun seIlGeocoderNonRispondeNellaLinguaDelPaeseNonSiInventaNiente() = runBlocking {
    val before = Locale.getDefault()
    try {
      Locale.setDefault(Locale.US)
      val resolver = PlaceContextResolver { _, _, locale ->
        if (locale.language == "it") null else Address(locale).apply { countryCode = "IT"; adminArea = "Tuscany" }
      }
      assertTrue(resolver.resolve(43.77, 11.25)!!.areaCandidates.isEmpty())
    } finally {
      Locale.setDefault(before)
    }
  }
}
