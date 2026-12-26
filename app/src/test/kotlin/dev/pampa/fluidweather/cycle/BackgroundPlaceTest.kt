package dev.pampa.fluidweather.cycle

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.location.Address
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.live.FluidLiveOutcome
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdate
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdateSink
import dev.antigravity.fluidengine.net.EngineHttp
import dev.pampa.fluidweather.core.cycle.AppVisibility
import dev.pampa.fluidweather.core.cycle.BackgroundCycle
import dev.pampa.fluidweather.core.cycle.CycleOutcome
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.InAppAlertBus
import dev.pampa.fluidweather.core.cycle.NotificationExpiryReceiver
import dev.pampa.fluidweather.core.cycle.PlaceContextResolver
import dev.pampa.fluidweather.core.cycle.RainFollowController
import dev.pampa.fluidweather.core.cycle.RainFollowSnapshot
import dev.pampa.fluidweather.core.cycle.RainFollowStage
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import dev.pampa.fluidweather.core.cycle.SystemNotifier
import dev.pampa.fluidweather.core.data.BarometerBaselineStore
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.LearningDao
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.LearningStore
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.NotificationSettingsStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.PRUNE_CHUNK_ROWS
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.ProvenClock
import dev.pampa.fluidweather.core.data.RoomRainEventStore
import dev.pampa.fluidweather.core.data.RoomVerificationStore
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.AccumulationAnchor
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.MinutePoint
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.NowcastIssueRecord
import dev.pampa.fluidweather.core.model.NowcastOutcomeRecord
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.PendingCalibrationBurst
import dev.pampa.fluidweather.core.model.OnsetNotice
import dev.pampa.fluidweather.core.model.OnsetWord
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PlattMapRecord
import dev.pampa.fluidweather.core.model.PrecipitationAccumulation
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.RainEventPending
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.VerificationSemantics
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.MaximaAlarm
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.OfficialAlertsClient
import dev.pampa.fluidweather.core.weather.ProviderFetch
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.RoundSource
import dev.pampa.fluidweather.core.weather.UrlCache
import dev.pampa.fluidweather.core.weather.WeatherRound
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.idleSamplingEngine
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationReferenceSample
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.learning.AnalogPolicy
import dev.pampa.fluidweather.nowcast.learning.NowcastEngine
import dev.pampa.fluidweather.nowcast.learning.PlattRefitPolicy
import dev.pampa.fluidweather.nowcast.learning.PlattVariant
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.ModelVersions
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.dataAgeLabel
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import org.robolectric.shadows.ShadowAlarmManager
import dev.pampa.fluidweather.core.weather.radar.Eta
import dev.pampa.fluidweather.core.weather.radar.Motion
import dev.pampa.fluidweather.core.weather.radar.NearestEcho

/** C1, C2, C5, C6, C12, S7 · Il ciclo vero: di che posto parla quando la posizione c'e', manca o viene tolta, e che cosa pulisce. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT")
class BackgroundPlaceTest {

  private val app: Application = ApplicationProvider.getApplicationContext()
  private val hour = 3_600_000L
  private val rome = ZoneId.of("Europe/Rome")

  /** 2026-06-15 12:00 a Roma, 19:00 a Tokyo. */
  private var now = 1_781_517_600_000L
  /** Di quanto sbaglia l'orologio del telefono, e quando e' stato acceso. */
  private var skew = 0L
  private var bootedAt = now - 100 * hour
  private val phone get() = now + skew
  private val proven by lazy { ProvenClock(app, clock = { phone }, uptime = { now - bootedAt }) }

  private val directory = Files.createTempDirectory("ciclo").toFile()
  private lateinit var db: FluidWeatherDatabase
  private val lastFix = LastFixStore(app) { phone }
  private val activity = LatestActivityStore(app) { phone }
  private val ledger = NotificationLedgerStore(app) { phone }
  private val settings = NotificationSettingsStore(app)
  private lateinit var places: SavedLocationsRepository

  private var online = true
  /** La pioggia ora per ora, se la prova la vuole diversa: percentuale, millimetri, condizione. */
  private var forecast: ((Long) -> Triple<Double, Double, WeatherKind>)? = null
  /** Per i servizi piove da un'ora, quarto d'ora per quarto d'ora, e smette adesso. */
  private var servicesSayRain = false

  /** Piove dalla prossima ora ovunque si chieda; le ore passate completano la giornata. */
  private val rounds = object : RoundSource {
    override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
      if (!online) throw IOException("rete assente")
      val descriptor = ProviderRegistry.all.first()
      val hours = forecast?.let { rain ->
        (-24..30).map { h ->
          val at = now - Math.floorMod(now, hour) + h * hour
          val (pop, mm, kind) = rain(at)
          FusedHour(at, mapOf(FusionVariables.TEMPERATURE to FusedValue(10.0, emptyList()), FusionVariables.PRECIP_PROBABILITY to FusedValue(pop, emptyList()),
            FusionVariables.PRECIPITATION to FusedValue(mm, emptyList()), FusionVariables.PRESSURE_MSL to FusedValue(1013.0, emptyList())), kind)
        }
      } ?: (-24..30).map {
        val wet = it >= 1
        FusedHour(
          now + it * hour,
          mapOf(
            FusionVariables.TEMPERATURE to FusedValue(10.0 + it, emptyList()),
            FusionVariables.PRECIP_PROBABILITY to FusedValue(if (wet) 90.0 else 5.0, emptyList()),
            FusionVariables.PRECIPITATION to FusedValue(if (wet) 2.0 else 0.0, emptyList()),
            FusionVariables.PRESSURE_MSL to FusedValue(1013.0, emptyList()),
          ),
          if (wet) WeatherKind.RAIN else WeatherKind.CLOUDY,
        )
      }
      return WeatherRound(
        listOf(ProviderFetch(descriptor, ForecastBundle(descriptor.id, now, latitude, longitude, emptyList(),
          minutely = if (servicesSayRain) (-4..12).map { MinutePoint(now - Math.floorMod(now, 900_000L) + it * 900_000L, if (it <= 0) 0.6 else 0.0) } else emptyList(),
          minutelyPrecipitation = PrecipitationAccumulation(900_000L, AccumulationAnchor.PRECEDING)), null)),
        FusedForecast(hours, mapOf(descriptor.id to 1.0)),
      )
    }
  }

  private lateinit var cycle: BackgroundCycle
  private val visibility = AppVisibility()
  private val banners = InAppAlertBus()
  private val host = CoroutineScope(Dispatchers.Unconfined).launch { banners.listen { true } }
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
    proven.heard(now)
    cycle = cycleOver()
  }

  private fun cycleOver(
    learning: LearningDao = db.learningDao(),
    radar: (suspend (Double, Double) -> RadarReading?)? = null,
    follow: RainFollowController? = null,
  ) = BackgroundCycle(
    locationProvider = LocationProvider(app, lastFix, clock = { now }, request = { name -> asked += name; null }),
    savedLocations = places,
    refresher = WeatherSnapshotRefresher(rounds, WeatherSnapshotStore(File(directory, "snapshots")), clock = { phone }, expiryNow = proven::expiryNow),
    pressureRepository = PressureRepository(db.pressureDao()) { phone },
    cleaningPipeline = CleaningPipeline(),
    calibrationStore = CalibrationStore(app) { phone },
    learningRepository = LearningRepository(learning) { phone },
    samplingSettings = SamplingSettingsStore(app),
    notificationSettings = settings,
    ledgerStore = ledger,
    nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()) { phone },
    verificationStore = RoomVerificationStore(db.verificationDao()) { phone },
    nowcastUseCase = NowcastUseCase(
      pressureRepository = PressureRepository(db.pressureDao()) { phone },
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app) { phone },
      learningRepository = LearningRepository(db.learningDao()) { phone },
      learningStore = LearningStore(app),
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()) { phone },
      baselineStore = BarometerBaselineStore(app),
      engine = NowcastEngine.trained(analogPolicy = AnalogPolicy.OFF),
      sensorAvailable = { false },
    ),
    lastFixStore = lastFix,
    latestActivityStore = activity,
    rainEventStore = RoomRainEventStore(db.rainEventDao()) { phone },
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
    notifier = SystemNotifier(app) { phone },
    inAppAlerts = banners,
    // In primo piano la consegna e' il banner: niente tendina di mezzo.
    appVisibility = visibility.apply { set(true) },
    texts = ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) },
    expiryNow = proven::expiryNow,
    redateReadings = { proven.bootedAtMillis()?.let { pressure.redate(it, bootCount = 7) } },
    clock = { phone },
    zone = { rome },
    radarReadingProvider = radar,
    rainFollowController = follow,
  )

  @After fun close() {
    host.cancel()
    db.close()
  }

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
    assertEquals("fluidweather://open/precipitation?placeId=gps", here.delivered.single().openDeepLink)
    assertEquals(WeatherSnapshot.GPS_KEY, ledger.current().lastCyclePlaceKey)
    assertTrue(here.gps?.point != null)

    allow(false)
    now += 60_000L
    val elsewhere = cycle.run(CycleTrigger.SAMPLING_PASS)
    assertNull("il telefono non sa piu' dov'e'", elsewhere.gps?.point)
    assertEquals("fluidweather://open/precipitation?placeId=7", elsewhere.delivered.single().openDeepLink)
    // La pioggia gia' annunciata qui e' di un altro posto: a Roma e' una notizia, e ha il suo nome.
    assertEquals("Pioggia in arrivo · Roma", elsewhere.delivered.single().title)

    // Di nuovo qui: e' la stessa pioggia di prima, gia' detta.
    allow(true)
    now += 60_000L
    assertTrue(cycle.run(CycleTrigger.SAMPLING_PASS).delivered.isEmpty())
  }

  /** Un chilometro piu' in la' il telefono e' ancora qui: la stessa pioggia non suona di nuovo. */
  @Test fun spostandosiDiPocoLaPioggiaGiaAnnunciataNonSiRipete() = runBlocking {
    allow(true)
    lastFix.record(LastFix(43.80, 11.20, now))
    assertEquals(1, cycle.run(CycleTrigger.SAMPLING_PASS).delivered.size)
    now += 15 * 60_000L
    lastFix.record(LastFix(43.815, 11.20, now))
    assertTrue(cycle.run(CycleTrigger.SAMPLING_PASS).delivered.isEmpty())
  }

  private val dry = Triple(5.0, 0.0, WeatherKind.CLOUDY)
  private fun clearRadar(dbz: Int = 0, age: Int = 5) = RadarReading(frameTimeMillis = now - age * 60_000L, frameAgeMin = age, boxKm = 30, atPointDbz = dbz, nearest = null, searchedKm = 30.0,
    areaRainingPct = if (dbz > 0) 60 else 0, maxDbz = dbz, trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0, motion = null, eta = null, nowcastAtPoint = emptyList(), coverage = 1.0,
    confidence = 0.9, notes = emptyList(), geographicCoverage = GeographicCoverage.SUPPORTED, complete = true)

  /** Pioggia leggera al 70% dalle 13: il radar che non vede niente la smentisce, e l'avviso tace. */
  @Test fun ilRadarContrarioZittisceLAvvisoDelCiclo() = runBlocking {
    allow(true)
    now += 30 * 60_000L
    lastFix.record(LastFix(43.80, 11.20, now))
    val from = now + 30 * 60_000L
    forecast = { if (it == from) Triple(70.0, 0.3, WeatherKind.RAIN) else dry }
    assertEquals(listOf("Pioggia in arrivo"), cycle.run(CycleTrigger.MANUAL).delivered.map { it.title })
    ledger.update { NotificationLedger() }
    val seen = cycleOver(radar = { _, _ -> clearRadar() }).run(CycleTrigger.MANUAL)
    assertEquals(0, seen.snapshot!!.rain!!.radar!!.atPointDbz)
    assertTrue("${seen.delivered}", seen.delivered.isEmpty())
  }

  /** Chi aggiorna: la forte delle 14 l'ha gia' annunciata la 2.1.3. Il radar la vede arrivare alle 14:50, ma e' quella: non risuona. */
  @Test fun laForteAnnunciataDallaVersioneDiPrimaNonRisuonaSeIlRadarLaSposta() = runBlocking {
    allow(true)
    val from = now + 2 * hour
    forecast = { if (it in from until from + 4 * hour) Triple(90.0, 2.0, WeatherKind.RAIN) else dry }
    now = from + 5 * 60_000L
    ledger.update { NotificationLedger(precipitationOnsetMillis = from, lastCycleAtMillis = now - 15 * 60_000L) }
    val arrives = from + 50 * 60_000L
    val watching = cycleOver(radar = { _, _ ->
      val eta = ((arrives - (now - 5 * 60_000L)) / 60_000L).toInt()
      if (now >= arrives) clearRadar(32) else clearRadar().copy(nearest = NearestEcho(12.0, 270, 32), eta = Eta(eta, 32, null, 60),
        motion = Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0))
    })
    repeat(5) {
      lastFix.record(LastFix(43.80, 11.20, now))
      val round = watching.run(CycleTrigger.SAMPLING_PASS)
      assertTrue("${round.delivered}", round.delivered.isEmpty())
      now += 15 * 60_000L
    }
  }

  /** Senza rete da tre ore: il temporale fra un'ora lo dicono solo i modelli di allora, il radar non vede niente. Non si annuncia. */
  @Test fun unaPrevisioneVecchiaDaSolaNonSuona() = runBlocking {
    allow(true)
    lastFix.record(LastFix(43.80, 11.20, now))
    val storm = now + 4 * hour
    forecast = { if (it >= storm) Triple(95.0, 9.0, WeatherKind.THUNDERSTORM) else dry }
    assertTrue(cycle.run(CycleTrigger.MANUAL).delivered.isEmpty())
    online = false
    now += 3 * hour
    lastFix.record(LastFix(43.80, 11.20, now))
    WeatherSnapshotStore(File(directory, "snapshots")).correctRain(WeatherSnapshot.GPS_KEY, GeoPoint(43.80, 11.20)) { it.withRadar(now, clearRadar()) }
    val late = cycleOver().run(CycleTrigger.MANUAL)
    assertEquals(0, late.snapshot!!.rain!!.radar!!.atPointDbz)
    assertTrue("${late.delivered}", late.delivered.isEmpty())
    // Coi dati di adesso invece si'.
    online = true
    assertEquals(listOf("Temporale in arrivo"), cycle.run(CycleTrigger.MANUAL).delivered.map { it.title })
  }

  /** Detta la fine per le 13, la previsione si allunga: prima l'avviso si corregge, poi se ne va. «Segui la pioggia» no. */
  @Test fun laFineRitirataEsceDallaTendinaENonChiudeSeguiLaPioggia() = runBlocking {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    allow(true)
    val sink = FakeLiveSink()
    val follow = RainFollowController({ sink }, ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) }, { 10_000L }, { now })
    val followed = cycleOver(follow = follow)
    visibility.set(false)
    var until = now + hour
    forecast = { if (it in now - 2 * hour until until) Triple(90.0, 2.0, WeatherKind.RAIN) else dry }
    now += 5 * 60_000L
    lastFix.record(LastFix(43.80, 11.20, now))
    follow.start(RainFollowSnapshot(RainFollowStage.RAINING, null, 0.5f))
    ledger.update { it.copy(rainOnset = OnsetNotice(OnsetWord.LIKELY, now - 2 * hour, shown = null)) }
    assertEquals(listOf("Dovrebbe smettere verso le 13:00."), followed.run(CycleTrigger.MANUAL).delivered.map { it.text })
    fun tray() = shown().let { notifications.activeNotifications.filter { "fw-" in it.tag.orEmpty() }.map { it.notification.extras.getCharSequence("android.text").toString() } }
    assertEquals(listOf("Dovrebbe smettere verso le 13:00."), tray())

    now += 15 * 60_000L
    until += hour
    assertTrue(followed.run(CycleTrigger.MANUAL).delivered.isEmpty())
    assertEquals(listOf("Dovrebbe smettere verso le 14:00."), tray())

    now += 15 * 60_000L
    until = now + 10 * hour
    assertTrue(followed.run(CycleTrigger.MANUAL).delivered.isEmpty())
    assertTrue("${shown()}", shown().isEmpty())
    assertTrue(follow.isFollowing())
    assertEquals("nessuno la vede: e' prevista", "Pioggia prevista adesso", sink.published.last().text)
    assertTrue(sink.finished.isEmpty())

    // Asciutto davvero, e per piu' di venti minuti: adesso si chiude.
    until = 0L
    repeat(3) { now += 15 * 60_000L; followed.run(CycleTrigger.MANUAL) }
    assertFalse(follow.isFollowing())
    assertEquals(1, sink.finished.size)
  }

  /**
   * Un rovescio che i modelli non davano, visto dalla Home aperta alle 14:05 e finito alle 14:15: il ciclo rilegge il radar, e
   * widget, orologio e Aria smettono di dirlo al primo giro. Nessuno annuncia in arrivo una pioggia che sta finendo.
   */
  @Test fun finitoIlRovescioIlRadarSiRileggeENessunoDicePiuChePiove() = showerSeenByHome(alerts = true)

  /** Widget, orologio e Aria lo dicono anche a chi ha spento gli avvisi di pioggia. */
  @Test fun conGliAvvisiDiPioggiaSpentiIlRadarSiRileggeLoStesso() = showerSeenByHome(alerts = false)

  private fun showerSeenByHome(alerts: Boolean) = runBlocking {
    settings.replace(NotificationSettings(precipitation = alerts, dailyOrdinaryBudget = 0))
    allow(true)
    lastFix.record(LastFix(43.80, 11.20, now))
    forecast = { dry }
    var reads = 0
    val store = WeatherSnapshotStore(File(directory, "snapshots"))
    fun raining() = now < 1_781_517_600_000L + 15 * 60_000L
    fun watching() = cycleOver(radar = { _, _ -> reads++; clearRadar(if (raining()) 40 else 0) })
    watching().run(CycleTrigger.SAMPLING_PASS)
    assertEquals("coi modelli asciutti il radar non si guarda", 0, reads)
    now += 5 * 60_000L
    store.correctRain(WeatherSnapshot.GPS_KEY, GeoPoint(43.80, 11.20)) { it.withRadar(now, clearRadar(40)) }
    suspend fun level(outcome: CycleOutcome) = outcome.snapshot!!.hoursAt(now).hourContaining(now)!!.rainLevel

    now += 5 * 60_000L
    lastFix.record(LastFix(43.80, 11.20, now))
    val watched = watching()
    val still = watched.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(1 to RainLevel.LIKELY, reads to level(still))
    now += 10 * 60_000L
    val over = watched.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(2 to RainLevel.DRY, reads to level(over))
    assertTrue("${still.delivered + over.delivered}", (still.delivered + over.delivered).isEmpty())
    // Visto che non piove piu', il radar torna a riposo.
    repeat(3) { now += 15 * 60_000L; watched.run(CycleTrigger.SAMPLING_PASS) }
    assertEquals(2, reads)
  }

  /** Un rovescio che nessuno aveva ancora visto: al giro che lo trova si annuncia, e una volta sola. */
  @Test fun unRovescioCheIlRadarVedeAdessoPerLaPrimaVoltaSiAnnuncia() = runBlocking {
    allow(true)
    lastFix.record(LastFix(43.80, 11.20, now))
    // Le ore possibili bastano a far guardare il radar, non ad avvisare.
    forecast = { Triple(45.0, 0.0, WeatherKind.CLOUDY) }
    val watching = cycleOver(radar = { _, _ -> clearRadar(40) })
    assertTrue(watching.run(CycleTrigger.SAMPLING_PASS).delivered.single().text.startsWith("Probabile adesso"))
    now += 15 * 60_000L
    lastFix.record(LastFix(43.80, 11.20, now))
    assertTrue(watching.run(CycleTrigger.SAMPLING_PASS).delivered.isEmpty())
  }

  /** La schiarita fra due ore e mezza e la pioggia che sfuma: «Segui la pioggia» le sa, e dice «piove» solo se qualcuno la vede. */
  @Test fun seguiLaPioggiaSaDellaSchiaritaLontanaEDellaPioggiaCheSfuma() = runBlocking {
    allow(true)
    val sink = FakeLiveSink()
    val follow = RainFollowController({ sink }, ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) }, { 10_000L }, { now })
    var dbz: Int? = null
    var age = 5
    val followed = cycleOver(radar = { _, _ -> dbz?.let { clearRadar(it, age) } }, follow = follow)
    val noon = now
    // Certa fino alle 15; dopo, asciutto o un'ora al 45%.
    var tail = dry
    forecast = { if (it in noon until noon + 3 * hour) Triple(90.0, 2.0, WeatherKind.RAIN) else if (it == noon + 3 * hour) tail else dry }
    suspend fun told(minutes: Int): String {
      now = noon + minutes * 60_000L
      lastFix.record(LastFix(43.80, 11.20, now))
      followed.run(CycleTrigger.MANUAL)
      return sink.published.last().text.toString()
    }
    follow.start(RainFollowSnapshot(RainFollowStage.EXPECTED, null, 0.35f))
    assertEquals("Pioggia prevista adesso · schiarita tra circa 150 min", told(30))
    dbz = 35
    assertEquals("Piove · schiarita tra circa 145 min", told(35))
    // Un fotogramma di quaranta minuti fa non la vede adesso: e' di nuovo prevista, come nel titolo della Home.
    age = 40
    assertEquals("Pioggia prevista adesso · schiarita tra circa 100 min", told(80))
    dbz = null
    tail = Triple(45.0, 0.1, WeatherKind.CLOUDY)
    told(170)
    assertEquals("nessuno l'ha vista in quest'ora: non puo' finire", "Pioggia possibile adesso", told(185))
    dbz = 35
    age = 5
    assertTrue(told(190).let { "Piove" in it || "Sta piovendo" in it })
    dbz = 0
    assertEquals("Pioggia in esaurimento", told(195))
    assertTrue(follow.isFollowing())
  }

  /** Senza permesso si segue la localita' salvata: la pioggia che il radar vede la', col suo nome. */
  @Test fun seguiLaPioggiaDellaLocalitaSalvataDicePioveCoiSuoiDati() = runBlocking {
    saved("Roma", "Europe/Rome")
    val sink = FakeLiveSink()
    val follow = RainFollowController({ sink }, ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) }, { 10_000L }, { now })
    val followed = cycleOver(radar = { _, _ -> clearRadar(35) }, follow = follow)
    val noon = now
    forecast = { if (it in noon until noon + 3 * hour) Triple(90.0, 2.0, WeatherKind.RAIN) else dry }
    follow.start(RainFollowSnapshot(RainFollowStage.EXPECTED, null, 0.35f))
    now = noon + 30 * 60_000L
    followed.run(CycleTrigger.MANUAL)
    assertEquals("Roma · Piove · schiarita tra circa 150 min", sink.published.last().let { "${it.title} · ${it.text}" }.substringAfter(" · "))
  }

  /** Lo stesso quarto d'ora vale per la localita' salvata: valutata come se si fosse li' non lo si troverebbe, e si smetterebbe di seguire. */
  @Test fun seguiLaPioggiaDellaLocalitaSalvataConosceIlSuoQuartoDOra() = runBlocking {
    saved("Roma", "Europe/Rome")
    val sink = FakeLiveSink()
    val follow = RainFollowController({ sink }, ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) }, { 10_000L }, { now })
    val followed = cycleOver(follow = follow)
    servicesSayRain = true
    forecast = { dry }
    follow.start(RainFollowSnapshot(RainFollowStage.EXPECTED, null, 0.35f))
    followed.run(CycleTrigger.MANUAL)
    assertEquals("Pioggia possibile adesso", sink.published.last().text.toString())
    assertTrue(follow.isFollowing())
  }

  /** Il quarto d'ora dei servizi e' un modello: non basta per dire «piove», e dove le ore dicono asciutto e' «possibile», come nella Home. */
  @Test fun seguiLaPioggiaNonDicePioveColSoloQuartoDOraDeiServizi() = runBlocking {
    allow(true)
    val sink = FakeLiveSink()
    val follow = RainFollowController({ sink }, ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) }, { 10_000L }, { now })
    val followed = cycleOver(follow = follow)
    servicesSayRain = true
    var hours = dry
    forecast = { hours }
    suspend fun told(): String {
      lastFix.record(LastFix(43.80, 11.20, now))
      followed.run(CycleTrigger.MANUAL)
      return sink.published.last().text.toString()
    }
    follow.start(RainFollowSnapshot(RainFollowStage.EXPECTED, null, 0.35f))
    assertEquals("Pioggia possibile adesso", told())
    // Con lo storico del barometro il verdetto porta con se' «piove adesso» dei servizi.
    pressure.record((0..80).map { PressureSample(now - it * 15 * 60_000L, 1013.0, SampleSource.PERIODIC, altitudeMeters = 0.0, latitude = 43.8, longitude = 11.2) })
    hours = Triple(90.0, 2.0, WeatherKind.RAIN)
    now += 60_000L
    assertEquals("Pioggia prevista adesso", told())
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
    assertEquals("fluidweather://open/daily?placeId=7", summary.openDeepLink)
    assertTrue(summary.title, "Tokyo" in summary.title)
    // Alle 19 di Tokyo mancano cinque ore a mezzanotte: la massima e' 14, non i 21 delle 23 di Roma.
    assertTrue(summary.text, "14°" in summary.text)
    assertFalse(summary.text, "21°" in summary.text)
    assertEquals(now + 5 * hour, summary.expiresAtMillis)
    // Domani si confronta con questa: la massima di oggi a Tokyo, non quella delle ore rimaste a Roma.
    assertEquals(14.0, ledger.current().lastSummaryMaxTempC!!, 0.0)
    assertEquals(java.time.Instant.ofEpochMilli(now).atZone(rome).toLocalDate().toEpochDay(), ledger.current().lastSummaryMaxTempDay)
  }

  // --- S7: il riepilogo quando manca la rete ---

  private fun List<AppNotification>.summaries() = filter { it.channel == NotificationChannelKind.DAILY_SUMMARY }

  @Test fun riepilogoProntoMaRespintoDaAndroid() = runBlocking {
    saved("A", "UTC")
    visibility.set(false)
    settings.replace(NotificationSettings(precipitation = false, dailySummary = true))
    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val refused = cycle.run(CycleTrigger.DAILY_SUMMARY)
    assertTrue(refused.summaryMissing)
    assertTrue(refused.summaryBlocked)
    assertNull(ledger.current().summaryEpochDay)
    assertEquals(now, ledger.current().summaryBlockedAtMillis)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    assertEquals(1, cycle.run(CycleTrigger.DAILY_SUMMARY, retry = true).delivered.summaries().size)
    assertNull(ledger.current().summaryBlockedAtMillis)
    assertTrue(cycle.run(CycleTrigger.DAILY_SUMMARY, retry = true).delivered.summaries().isEmpty())
  }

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

  /** Scelto alle 21 e silenzio dalle 22: alle 21 esce, un nuovo tentativo in piena notte no. */
  @Test fun ilRiepilogoRiprovatoRispettaLaFasciaSilenziosa() = runBlocking {
    saved("Roma", "Europe/Rome")
    settings.replace(NotificationSettings(precipitation = false, dailySummary = true, quietHoursEnabled = true, summaryHour = 21, summaryMinute = 0))
    now = LocalDate.parse("2026-06-15").atTime(21, 0).atZone(rome).toInstant().toEpochMilli()
    online = false
    assertTrue(cycle.run(CycleTrigger.DAILY_SUMMARY).summaryMissing)
    online = true
    now += hour
    val late = cycle.run(CycleTrigger.DAILY_SUMMARY, retry = true)
    assertTrue("alle 22 si tace", late.delivered.summaries().isEmpty())
    assertTrue("ma si aspetta", late.summaryMissing)

    // Scelto alle 6:30, dentro la fascia: lo vuole a quell'ora, anche se la sveglia suona venti minuti dopo (e' cosi' che
    // Android sveglia un telefono che dorme). Un nuovo tentativo, invece, aspetta le 7.
    settings.replace(NotificationSettings(precipitation = false, dailySummary = true, quietHoursEnabled = true, summaryHour = 6, summaryMinute = 30))
    val chosen = LocalDate.parse("2026-06-16").atTime(6, 30).atZone(rome).toInstant().toEpochMilli()
    now = chosen + 5 * 60_000L
    assertTrue(cycle.run(CycleTrigger.DAILY_SUMMARY, retry = true).delivered.summaries().isEmpty())
    now = chosen + 40 * 60_000L
    assertEquals(1, cycle.run(CycleTrigger.DAILY_SUMMARY, retry = true).delivered.summaries().size)
    for ((days, lateMinutes) in listOf(1 to 5, 2 to 20)) {
      now = chosen + days * day + lateMinutes * 60_000L
      assertEquals("$lateMinutes minuti dopo", 1, cycle.run(CycleTrigger.DAILY_SUMMARY).delivered.summaries().size)
    }
  }

  /** I dati li ha scaricati il telefono, a Roma: «dati delle 19» alle tre del pomeriggio sembrerebbero del futuro. */
  @Test fun lOraDeiDatiNelRiepilogoDiTokyoEQuellaDelTelefono() = runBlocking {
    saved("Tokyo", "Asia/Tokyo")
    settings.replace(NotificationSettings(precipitation = false, dailySummary = true))
    cycle.run(CycleTrigger.SAMPLING_PASS)
    online = false
    now += 3 * hour
    val text = cycle.run(CycleTrigger.DAILY_SUMMARY).delivered.summaries().single().bigText!!
    assertTrue(text, "Dati delle 12:00" in text)
  }

  // --- B1: la ritaratura senza rete, con un giro in mezzo ---

  /** La raffica nuova finita dieci minuti fa senza rete, la taratura di sei mesi fa e un barometro che misura da due giorni. */
  private suspend fun retuneOffline(measuredAt: Long?) {
    allow(true)
    lastFix.record(LastFix(43.8, 11.2, now))
    tuning.clear()
    tuning.save(CalibrationRecord(biasHpa = 3.0, confidence = 0.5, calibratedAtMillis = now - 180 * day, sampleCount = 600,
      localMslHpa = 1016.0, referenceMslHpa = 1013.0, altitudeMeters = 0.0, segmentCount = 1, spreadHpa = 0.1, measuredAtMillis = measuredAt))
    pressure.record((0..(48 * 6)).map {
      PressureSample(now - it * 10 * 60_000L, 1016.0, SampleSource.PERIODIC, altitudeMeters = 0.0, latitude = 43.8, longitude = 11.2)
    })
    pressure.record((0 until 600).map {
      PressureSample(now - 20 * 60_000L + it * 1_000L, 1018.0, SampleSource.CALIBRATION, "nuova", altitudeMeters = 0.0,
        latitude = 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 90)
    })
    tuning.setPendingBurst(PendingCalibrationBurst("nuova", now - 20 * 60_000L, now - 10 * 60_000L))
  }

  private val tuning = CalibrationStore(app) { phone }
  private fun retry() = runBlocking {
    CalibrationController(app, idleSamplingEngine(), pressure, tuning, reference = { null }, scope = CoroutineScope(Dispatchers.Unconfined)) { _, at ->
      CalibrationReferenceSample(at, 1013.0, 15.0, 43.8, 11.2)
    }.retryPendingEstimate()
  }

  @Test fun unGiroConLaReteNonFaButtareLaRitaratura() = runBlocking {
    // La seconda e' di chi ha tarato con una versione di prima: una data sola, che ogni ritocco riscrive.
    for (measuredAt in listOf(now - 180 * day, null)) {
      retuneOffline(measuredAt)
      cycle.run(CycleTrigger.SAMPLING_PASS)
      val touched = tuning.current()!!
      assertEquals("il giro ha ritoccato la taratura vecchia", now, touched.calibratedAtMillis)
      assertEquals(measuredAt, touched.measuredAtMillis)
      assertTrue("la raffica nuova vince", retry())
      assertEquals(5.0, tuning.current()!!.biasHpa, 0.2)
      assertNull(tuning.pendingBurst.first())
      now += 2 * hour
    }
  }

  @Test fun dopoUnaTaraturaPiuNuovaUnGiroNonRiportaInVitaLaRafficaVecchia() = runBlocking {
    retuneOffline(measuredAt = now - 180 * day)
    tuning.saveMeasured(tuning.current()!!.copy(measuredAtMillis = now - 60_000L))
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertFalse(retry())
    assertNull(tuning.pendingBurst.first())
    assertEquals(3.0, tuning.current()!!.biasHpa, 0.2)
    // Tarato quando il telefono segnava l'anno prossimo, e poi rifatta la raffica: vince lei.
    retuneOffline(measuredAt = now + 365 * day)
    assertNull("quella data non si mostra", tuning.current()!!.measuredAtMillis)
    assertTrue(retry())
  }

  // --- C2: la pulizia degli archivi ---

  private val day = 24 * hour
  private val pressure get() = PressureRepository(db.pressureDao()) { phone }
  private fun readings(vararg ages: Long) = ages.map {
    PressureSample(timestampMillis = now - it, pressureHpa = 1013.0, source = SampleSource.PERIODIC, latitude = 43.8, longitude = 11.2)
  }
  private suspend fun ages() = pressure.samplesSince(0L).map { (now - it.timestampMillis) / day }

  @Test fun colRiepilogoSpentoGliArchiviSiPulisconoLoStessoUnaVoltaAlGiorno() = runBlocking {
    saved("Roma", "Europe/Rome")
    assertFalse(settings.current().dailySummary)
    pressure.record(readings(400 * day, 31 * day, 29 * day, hour))
    val history = NowcastHistoryStore(db.nowcastHistoryDao()) { phone }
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

  /** Tutti gli archivi, uno per uno: le righe vecchie escono e quelle recenti restano. */
  private inner class Archives {
    val verdicts = NowcastHistoryStore(db.nowcastHistoryDao()) { phone }
    val checks = RoomVerificationStore(db.verificationDao()) { phone }
    val learning = LearningRepository(db.learningDao()) { phone }
    val rain = RoomRainEventStore(db.rainEventDao()) { phone }

    suspend fun fill(vararg ages: Long) {
      pressure.record(readings(*ages))
      for (age in ages) {
        val at = now - age
        verdicts.record(NowcastVerdictRecord(at, 0.1, 0.1, 0.1, "QUIETE"))
        checks.addVerifications(listOf(check(at)))
        learning.recordIssue(NowcastIssueRecord(at, List(20) { 0.0 }, 0.1, 0.1, 0.1, ModelVersions.TAG, "FRESH", at))
        learning.recordOutcome(NowcastOutcomeRecord(at, "0-1h", false))
        rain.settle(listOf(RainEventVerification(waiting(at), false, 0.0, 3, "pannello", at)))
      }
      rain.addPending(listOf(waiting(now - hour)))
    }

    fun check(at: Long) = ForecastVerification("open-meteo", FusionVariables.TEMPERATURE, HorizonBucket.entries.first(), 1.0, at,
      VerificationSemantics.of(FusionVariables.TEMPERATURE))
    private fun waiting(at: Long) =
      RainEventPending("gps", 43.8, 11.2, at, RainBoardIds.BAROMETER, "0-1h", at, 0.4, ModelVersions.TAG, "FRESH")

    suspend fun kept(): Map<String, List<Long>> {
      fun List<Long>.days() = map { (now - it) / day }.sortedDescending()
      return mapOf(
        "letture" to pressure.samplesSince(0L).map { it.timestampMillis }.days(),
        "verdetti" to verdicts.since(0L).map { it.timestampMillis }.days(),
        "verifiche" to checks.allVerifications(0L).map { it.verifiedAtMillis }.days(),
        "apprendimento" to learning.issuesSince(0L).map { it.issuedAtMillis }.days(),
        "esiti" to learning.outcomesSince(0L).map { it.issuedAtMillis }.days(),
        "pioggia" to rain.allVerifications().map { it.prediction.issuedAtMillis }.days(),
        "pioggia in attesa" to rain.pendingIssuedBefore(Long.MAX_VALUE).map { it.issuedAtMillis }.days(),
      )
    }
  }

  @Test fun ogniArchivioPerdeIlSuoVecchioENientAltro() = runBlocking {
    val archives = Archives()
    archives.fill(800 * day, 200 * day, 70 * day, 20 * day, day)
    cycle.pruneArchivesIfDue()
    assertEquals(
      mapOf(
        "letture" to listOf(20L, 1L), "verdetti" to listOf(20L, 1L), "verifiche" to listOf(70L, 20L, 1L),
        "apprendimento" to listOf(200L, 70L, 20L, 1L), "esiti" to listOf(200L, 70L, 20L, 1L),
        "pioggia" to listOf(70L, 20L, 1L), "pioggia in attesa" to listOf(0L),
      ),
      archives.kept(),
    )
  }

  /** Le righe da togliere stanno davanti: cercarle in fondo, con migliaia di recenti dietro, non ne trova nessuna. */
  @Test fun leVerificheVecchieSiTrovanoAncheSottoMigliaiaDiRecenti() = runBlocking {
    val archives = Archives()
    archives.checks.addVerifications(List(10) { archives.check(now - 200 * day) } + List(PRUNE_CHUNK_ROWS) { archives.check(now - day) })
    cycle.pruneArchivesIfDue()
    assertEquals(PRUNE_CHUNK_ROWS, archives.checks.allVerifications(0L).size)
  }

  /** Il tempo finisce a meta': la data non si scrive, e il giro dopo riprende invece di aspettare domani. */
  @Test fun unaPuliziaInterrottaDalTempoRiprendeAlGiroDopo() = runTest {
    val archives = Archives()
    archives.fill(800 * day, day)
    val real = db.learningDao()
    val stuck = cycleOver(object : LearningDao by real {
      override suspend fun pruneIssues(beforeMillis: Long) { awaitCancellation() }
    })
    stuck.pruneArchivesIfDue()
    assertNull(ledger.current().archivesPrunedAtMillis)
    runBlocking { cycle.pruneArchivesIfDue() }
    assertEquals(listOf(1L), archives.kept()["apprendimento"])
    assertEquals(now, ledger.current().archivesPrunedAtMillis)
  }

  // --- L'orologio che salta ---

  private suspend fun fullPhone(): Archives {
    saved("Roma", "Europe/Rome")
    cycle.run(CycleTrigger.SAMPLING_PASS)
    // Radar e barometro hanno corretto la pioggia di quel posto: il loro file vive quanto la previsione.
    val store = WeatherSnapshotStore(File(directory, "snapshots"))
    val key = WeatherSnapshot.keyFor(7)
    val spot = store.read(key)!!.let { GeoPoint(it.latitude, it.longitude) }
    val verdict = NowcastVerdict(listOf(WindowVerdict("0-1h", 0.9, 0.9, 0.9, emptyList())), AlertLevel.QUIETE)
    store.correctRain(key, spot) { it.withBarometer(now, verdict, 24.0) }
    now += 24 * hour
    return Archives().apply { fill(25 * day, 5 * day, hour) }
  }
  private fun forecasts() = File(directory, "snapshots").listFiles().orEmpty().map { it.extension }.sorted()
  private fun reboot(offFor: Long) { now += offFor; bootedAt = now }

  @Test fun unSaltoDellOrologioNonCancellaNienteNemmenoColRiavvioInMezzo() = runBlocking {
    val archives = fullPhone()
    val before = archives.kept()
    for (jump in listOf(365 * day, -365 * day)) {
      skew = jump
      online = false
      cycle.pruneArchivesIfDue()
      reboot(offFor = 60_000L)
      cycle.pruneArchivesIfDue()
      // Con la rete il servizio dice l'ora vera, e il ciclo gira davvero.
      online = true
      proven.heard(now)
      cycle.run(CycleTrigger.SAMPLING_PASS)
      skew = 0L
      cycle.pruneArchivesIfDue()
      assertEquals("$jump", before - "verdetti", archives.kept() - "verdetti")
      assertTrue("$jump", archives.kept()["verdetti"]!!.containsAll(listOf(25L, 5L, 0L)))
      assertEquals("$jump", listOf("json", "rain"), forecasts())
    }
  }

  /** Letture di oggi, prese mentre il telefono segnava l'anno scorso: per la data sono vecchie, ma non lo sono. */
  @Test fun laPuliziaRimetteAPostoLeDatePrimaDiButtare() = runBlocking {
    pressure.record(listOf(
      PressureSample(now - hour - 365 * day, 1013.0, SampleSource.PERIODIC, elapsedRealtimeNanos = (now - hour - bootedAt) * 1_000_000L, bootCount = 7),
      PressureSample(now - 40 * day, 1013.0, SampleSource.PERIODIC),
    ))
    cycle.pruneArchivesIfDue()
    assertEquals(listOf(now - hour), pressure.allSamples().map { it.timestampMillis })
  }

  /** Cio' che si e' calcolato «domani» non vale fino a domani. */
  @Test fun laNormaleELApprendimentoDiDomaniSiRifannoAdesso() = runBlocking {
    tuning.clear()
    pressure.record((0..20).map { PressureSample(now - it * day, 1013.0, SampleSource.PERIODIC, altitudeMeters = 0.0, latitude = 43.8, longitude = 11.2) })
    val baseline = BarometerBaselineStore(app)
    val learned = LearningStore(app)
    val nowcast = NowcastUseCase(pressure, CleaningPipeline(), CalibrationStore(app) { phone }, LearningRepository(db.learningDao()) { phone }, learned,
      NowcastHistoryStore(db.nowcastHistoryDao()) { phone }, baseline, engine = NowcastEngine.v3(analogPolicy = AnalogPolicy.OFF), sensorAvailable = { true })
    baseline.saveNormal(990.0, now + 365 * day)
    assertEquals(1013.0, nowcast.evaluate(null, now).normalHpa!!, 0.5)

    learned.clear()
    assertTrue(nowcast.learningState(now + 365 * day).plattByVariant.isEmpty())
    learned.replaceAll(PlattRefitPolicy.VERSION, listOf(PlattMapRecord(PlattVariant.FRESH.key, "0-1h", 1.1, 0.1, 240, 60, 180, "ACTIVE", active = true, fittedAtMillis = now)), now)
    assertFalse(nowcast.learningState(now).plattByVariant.isEmpty())
  }

  @Test fun massimaConservaLaScadenzaFraProcessiERiparteDopoScattoOSpegnimento() {
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    fun minutes(value: Long) = java.time.Duration.ofMinutes(value)
    fun arm() {
      MaximaAlarm.scheduleNext(app, 5)
    }
    arm()
    shadowOf(Looper.getMainLooper()).idleFor(minutes(2))
    arm()
    assertEquals(listOf(3 * 60_000L), endsIn())
    android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 17)
    arm()
    assertEquals(listOf(5 * 60_000L), endsIn())
    shadowOf(Looper.getMainLooper()).idleFor(minutes(1))
    MaximaAlarm.scheduleNext(app, 5, reset = true)
    assertEquals(listOf(5 * 60_000L), endsIn())
    shadowOf(Looper.getMainLooper()).idleFor(minutes(1))
    MaximaAlarm.cancel(app)
    arm()
    assertEquals(listOf(5 * 60_000L), endsIn())
    org.robolectric.shadows.ShadowSystemClock.advanceBy(minutes(6))
    arm()
    assertEquals("in ritardo: parte subito, non fra altri cinque minuti", listOf(-60_000L), endsIn())
  }

  @Test fun laPassataDopoNonDipendeDallOraDelTelefono() {
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    MaximaAlarm.scheduleNext(app, 5)
    assertEquals(listOf(5 * 60_000L), endsIn())
  }

  /** «Aggiornato adesso», per un anno. */
  @Test fun diUnaPrevisioneDiDomaniNonSiDiceQuandoEStataScaricata() {
    assertEquals("Ultimi dati: ora sconosciuta", dataAgeLabel(app.resources, now + 365 * day, now))
    assertNull(dataAgeLabel(app.resources, now + 60_000L, now))
  }

  @Test fun spentoPerSettimaneLaPuliziaRiparteAppenaUnServizioConfermaLOra() = runBlocking {
    val archives = fullPhone()
    reboot(offFor = 28 * day)
    online = false
    now += 30 * hour
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals("nessuno l'ha confermato: tutto resta", listOf(54L, 34L, 29L), archives.kept()["letture"])
    assertEquals(listOf("json", "rain"), forecasts())

    proven.heard(now)
    cycle.pruneArchivesIfDue()
    assertEquals(listOf(29L), archives.kept()["letture"])
    assertEquals("oltre i sette giorni la previsione esce", emptyList<String>(), forecasts())
  }

  @Test fun finoAllaPrimaRispostaDiUnServizioNonSiCancella() = runBlocking {
    app.getSharedPreferences("proven_clock", Context.MODE_PRIVATE).edit().clear().commit()
    pressure.record(readings(400 * day, hour))
    cycle.pruneArchivesIfDue()
    assertEquals(listOf(400L, 0L), ages())
    assertNull(ledger.current().archivesPrunedAtMillis)
    proven.heard(now)
    cycle.pruneArchivesIfDue()
    assertEquals(listOf(0L), ages())
  }

  // --- tendina ---

  private val notifications = app.getSystemService(NotificationManager::class.java)
  private val alarms = app.getSystemService(AlarmManager::class.java)
  private fun shown() = shadowOf(Looper.getMainLooper()).idle().let { notifications.activeNotifications.map { it.tag }.filter { "fw-" in it.orEmpty() } }
  /** Fra quanto scatta la sveglia che toglie l'avviso, al minuto, se nessuno tocca piu' l'ora. */
  private fun endsIn() = shadowOf(alarms).scheduledAlarms.map {
    val remaining = it.triggerAtMs - (if (it.type == AlarmManager.RTC) phone else SystemClock.elapsedRealtime())
    (remaining + 30_000L).floorDiv(60_000L) * 60_000L
  }
  private fun rain(expires: Long?, text: String = "Inizia verso le 13.") =
    AppNotification(NotificationChannelKind.PRECIPITATION, 200, "Pioggia in arrivo", text, expiresAtMillis = expires)

  @Test fun lAvvisoScadutoSparisceDallaTendinaSenzaAspettareUnGiro() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val notifier = SystemNotifier(app) { phone }
    assertTrue(notifier.post(rain(now + 2 * hour)))
    assertEquals(1, shown().size)
    val alarm = shadowOf(alarms).scheduledAlarms.single()
    assertEquals(listOf(2 * hour), endsIn())
    NotificationExpiryReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)
    assertTrue(shown().isEmpty())

    // Un avviso nuovo sullo stesso posto sposta la scadenza, ritirarlo la toglie.
    notifier.post(rain(now + 3 * hour))
    assertEquals(listOf(3 * hour), endsIn())
    notifier.cancel(200)
    assertTrue(shadowOf(alarms).scheduledAlarms.isEmpty())
  }

  /** Due finestre della stessa allerta: alla fine della prima la sveglia mette la seconda, e solo alla fine toglie tutto. */
  @Test fun allaFineDiUnaFinestraLaTendinaPassaAllaSuccessiva() {
    now = System.currentTimeMillis()
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val night = AppNotification(
      NotificationChannelKind.OFFICIAL_ALERTS, 300, "Gialla · Vento", "Inizia: 22:00", "Il testo lungo",
      onlyAlertOnce = true, expiresAtMillis = now + 14 * hour, openDeepLink = "fluidweather://open/home?placeId=7",
    )
    val evening = night.copy(title = "Gialla · Temporali", text = "Inizia: 18:00", next = night, nextAtMillis = now + 11 * hour)
    val notifier = SystemNotifier(app) { phone }
    notifier.post(evening.copy(title = "Arancione · Temporali", onlyAlertOnce = false, next = evening, nextAtMillis = now + 3 * hour))
    fun ring() {
      // Fra una finestra e l'altra passano ore: tutte nello stesso secondo l'engine le metterebbe in fila.
      shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
      val alarm = shadowOf(alarms).scheduledAlarms.single()
      NotificationExpiryReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)
    }
    fun titles() = shown().let { notifications.activeNotifications.filter { "fw-" in it.tag.orEmpty() }.map { it.notification.extras.getString("android.title") } }
    assertEquals(listOf("Arancione · Temporali"), titles())
    assertEquals(listOf(3 * hour), endsIn())
    ring()
    assertEquals(listOf("Gialla · Temporali"), titles())
    assertEquals(listOf(11 * hour), endsIn())
    ring()
    assertEquals("anche la terza finestra", listOf("Gialla · Vento"), titles())
    val last = notifications.activeNotifications.single { it.tag == "fluid.msg/fw-300" }.notification
    assertEquals(AppDestination.Home(7L), AppDeepLink.parse(shadowOf(requireNotNull(last.contentIntent)).savedIntent.data))
    assertEquals(listOf(14 * hour), endsIn())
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

  @Test fun unAllertaProlungataCambiaScadenzaInTendina() = runBlocking {
    inTuscany()
    feed = atom(entry("a", "Yellow", 0, 3))
    assertEquals(1, cycle.run(CycleTrigger.SAMPLING_PASS).delivered.size)
    assertEquals(1, shown().size)
    assertEquals(listOf(3 * hour), endsIn())

    now += hour
    feed = atom(entry("b", "Yellow", -1, 8))
    assertTrue("non risuona", cycle.run(CycleTrigger.SAMPLING_PASS).delivered.isEmpty())
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(8 * hour), endsIn())
    assertFalse(ledger.current().officialAlertsUnverified)
  }

  /**
   * Arrivata col telefono avanti di un giorno e poi rimesso a posto, un'allerta di un giorno e mezzo resta in tendina fino alla fine
   * che ha scritto chi l'ha emessa. Un avviso nostro invece dura il tempo che gli si era dato.
   */
  @Test fun unAllertaArrivataColTelefonoSbagliatoRestaFinoAllaSuaFine() = runBlocking {
    for ((jump, lasts) in listOf(24 * hour to 36, 3 * hour to 12, -3 * hour to 12, 0L to 12)) {
      now += 48 * hour
      ledger.update { NotificationLedger() }
      notifications.cancelAll()
      inTuscany()
      skew = jump
      lastFix.record(LastFix(43.8, 11.2, phone))
      feed = atom(entry("a$jump", "Yellow", -4, lasts))
      // Nello stesso secondo l'engine metterebbe gli avvisi in fila.
      shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
      assertEquals("$jump", 1, cycle.run(CycleTrigger.SAMPLING_PASS).delivered.size)
      assertEquals(1, shown().size)
      skew = 0L
      assertEquals("$jump", listOf(lasts * hour), endsIn())
      SystemNotifier(app).cancel(shadowOf(shadowOf(alarms).scheduledAlarms.single().operation).savedIntent.getIntExtra("notification_id", 0))
    }
    skew = 24 * hour
    SystemNotifier(app) { phone }.post(rain(phone + 2 * hour))
    skew = 0L
    assertEquals(listOf(2 * hour), endsIn())
  }

  @Test fun senzaSchermataLAllertaGraveVaInTendina() = runBlocking {
    inTuscany()
    visibility.set(true)
    host.cancel()
    feed = atom(entry("a", "Orange", 0, 9))
    val outcome = cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(1, outcome.delivered.size)
    assertEquals(1, shown().size)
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

  /** Meteoalarm non manda i `Cancel`: un'allerta annullata sparisce dal feed, e al secondo controllo anche dalla tendina. */
  @Test fun unAllertaAnnullataEsceDallaTendinaUnControlloFallitoNo() = runBlocking {
    inTuscany()
    feed = atom(entry("a", "Orange", 0, 9))
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(1, shown().size)
    now += hour
    feed = null
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals("senza rete non si sa: resta", 1, shown().size)
    now += hour
    feed = atom()
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertFalse(ledger.current().officialAlertsUnverified)
    assertEquals("un feed puo' sbagliare un giro", 1, shown().size)
    now += 5 * 60_000L
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals("la stessa copia riletta non e' un secondo controllo", 1, shown().size)
    now += 15 * 60_000L
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertTrue(shown().isEmpty())
    assertTrue("e la sveglia con lei", endsIn().isEmpty())
  }

  /** Il feed la perde per mezz'ora e poi la ridice: torna com'era, senza suonare. Chi l'aveva chiusa non la rivede. */
  @Test fun unAllertaCheRicompareTornaInTendinaSenzaSuonare() = runBlocking {
    inTuscany()
    val alert = atom(entry("a", "Orange", 0, 9))
    feed = alert
    cycle.run(CycleTrigger.SAMPLING_PASS)
    suspend fun lost() {
      feed = atom()
      repeat(2) {
        now += 15 * 60_000L
        cycle.run(CycleTrigger.SAMPLING_PASS)
      }
      assertTrue(shown().isEmpty())
      feed = alert
      now += 15 * 60_000L
      // Da un altro filo, come nell'app: cio' che l'engine pubblica aspetta il principale.
      assertTrue("non e' una notizia", withContext(Dispatchers.IO) { cycle.run(CycleTrigger.SAMPLING_PASS) }.delivered.isEmpty())
    }
    lost()
    assertEquals("prima una muta", Notification.GROUP_ALERT_SUMMARY, notifications.activeNotifications.single().notification.groupAlertBehavior)
    assertEquals(1, shown().size)
    val back = notifications.activeNotifications.single { "fw-" in it.tag.orEmpty() }.notification
    assertEquals("Arancione · Vento", back.extras.getString("android.title"))
    assertTrue(back.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    assertEquals(1, endsIn().size)
    notifications.cancelAll()
    lost()
    assertTrue(shown().isEmpty())
  }

  /** Android fa tacere solo l'aggiornamento di cio' che c'e' gia': prima dell'avviso vero ce ne deve essere uno muto. */
  @Test fun rimettereInTendinaNonSuona() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val notifier = SystemNotifier(app)
    val alert = AppNotification(NotificationChannelKind.OFFICIAL_ALERTS, 40_123, "Arancione · Vento", "Fino alle 21.")
    // Da un altro filo l'engine aspetta il principale: si vede in tendina cio' che c'e' prima di lui.
    val first = runBlocking(Dispatchers.IO) { assertTrue(notifier.restore(alert)); notifications.activeNotifications.single().notification }
    assertEquals(Notification.GROUP_ALERT_SUMMARY, first.groupAlertBehavior)
    assertEquals(0, first.flags and Notification.FLAG_GROUP_SUMMARY)
    val after = shown().size.let { notifications.activeNotifications.single().notification }
    assertEquals("Fino alle 21.", after.extras.getString("android.text"))
    assertTrue("e' lo stesso avviso, aggiornato", after.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    assertTrue(notifier.isShowing(40_123))
  }

  /** Chi ha chiuso l'arancione non se la ritrova gialla: ne' dal giro, ne' dalla sveglia di fine finestra. */
  @Test fun unAllertaChiusaNonTornaDaSola() = runBlocking {
    inTuscany()
    feed = atom(entry("a", "Orange", 0, 2), entry("b", "Yellow", 0, 9))
    cycle.run(CycleTrigger.SAMPLING_PASS)
    assertEquals(1, shown().size)
    notifications.cancelAll()
    val alarm = shadowOf(alarms).scheduledAlarms.single()
    NotificationExpiryReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)
    assertTrue("la sveglia aggiorna, non pubblica", shown().isEmpty())
    now += hour
    feed = atom(entry("c", "Yellow", -1, 8))
    assertTrue(cycle.run(CycleTrigger.SAMPLING_PASS).delivered.isEmpty())
    assertTrue(shown().isEmpty())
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
    val notifier = SystemNotifier(app) { phone }
    notifier.refresh(rain(now + hour))
    assertTrue(shown().isEmpty())
    notifier.post(rain(now + hour))
    notifier.refresh(rain(now + 5 * hour))
    assertEquals(1, shown().size)
    assertEquals(listOf(5 * hour), endsIn())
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

  /** La sessione «Segui la pioggia» come la vedrebbe il sistema. */
  private class FakeLiveSink : FluidLiveUpdateSink {
    val published = mutableListOf<FluidLiveUpdate>()
    val finished = mutableListOf<FluidLiveOutcome>()
    override fun publish(update: FluidLiveUpdate) { published += update }
    override fun finish(id: String, outcome: FluidLiveOutcome) { finished += outcome }
    override fun remove(id: String) = Unit
    override val outside: StateFlow<Boolean> = MutableStateFlow(true)
    override val sampleMillis: Long = 1_000L
  }
}
