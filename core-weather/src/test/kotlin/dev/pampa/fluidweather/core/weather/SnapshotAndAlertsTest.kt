package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.pampa.fluidweather.core.model.ArchivedHour
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DayArchive
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WeatherPoint
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotAndAlertsTest {

  private val now = 1_781_431_200_000L

  private fun snapshot(): WeatherSnapshot {
    val hours = (0..3).map { h ->
      FusedHour(
        timestampMillis = now + h * 3_600_000L,
        values = mapOf(
          FusionVariables.TEMPERATURE to FusedValue(
            20.0 + h,
            listOf(Contribution("open-meteo", 0.6, 20.5 + h), Contribution("met-norway", 0.4, 19.25 + h)),
          ),
          FusionVariables.PRECIP_PROBABILITY to FusedValue(10.0 * h, emptyList()),
        ),
        kind = if (h == 2) WeatherKind.RAIN else WeatherKind.PARTLY_CLOUDY,
        windDirectionDeg = if (h == 0) 210.0 else null,
      )
    }
    val context = ForecastBundle(
      providerId = "open-meteo",
      fetchedAtMillis = now,
      latitude = 43.832,
      longitude = 11.199,
      hourly = listOf(
        HourlyPoint(now - 3_600_000L, temperatureC = 19.0, relativeHumidityPercent = 70.0, precipitationMm = 0.0, windDirectionDeg = 200.0),
        HourlyPoint(now, temperatureC = 20.0, dewPointC = 12.0, cloudCoverPercent = 40.0, windSpeedKmh = 12.0, kind = WeatherKind.CLEAR),
      ),
      minutely = listOf(
        dev.pampa.fluidweather.core.model.MinutePoint(now - 15 * 60_000L, precipitationMm = 0.4, precipitationProbabilityPercent = 80.0),
        dev.pampa.fluidweather.core.model.MinutePoint(now, precipitationMm = 0.1),
      ),
    )
    return WeatherSnapshot(
      placeKey = WeatherSnapshot.GPS_KEY,
      latitude = 43.832,
      longitude = 11.199,
      fetchedAtMillis = now,
      fetches = listOf(ProviderFetchSummary("open-meteo", 246, null), ProviderFetchSummary("nws", 0, "fuori copertura")),
      fused = FusedForecast(hours, mapOf("open-meteo" to 0.6, "met-norway" to 0.4)),
      context = context,
      predictionsRegisteredAtMillis = now - 10 * 60_000L,
    )
  }

  @Test
  fun oldSnapshotErrorsAreCleanBeforeDiagnosticsAndAriaReadThem() {
    val old = WeatherSnapshotCodec.encode(snapshot()).replace(
      "fuori copertura", "rete: timeout https://example.invalid/a?lat=0.0&key=prova",
    )
    val decoded = WeatherSnapshotCodec.decode(old)!!
    assertEquals("rete: timeout", decoded.fetches.last().error)
    assertFalse("key=prova" in WeatherSnapshotCodec.encode(decoded))

    val response = snapshot().copy(
      fetches = listOf(ProviderFetchSummary("nws", 0, """Formato inatteso. JSON input: {"longitude":0.0}""")),
    )
    val cleaned = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(response))!!
    assertEquals("Formato inatteso.", cleaned.fetches.single().error)
  }

  @Test
  fun `optional zones roundtrip without refreshing carried context timestamps`() {
    val old = snapshot()
    assertNull(WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(old))!!.zoneId)
    val original = old.copy(zoneId = "Europe/Rome",
      context = old.context!!.copy(zoneId = "Europe/Rome", fetchedAtMillis = now - 60_000, elevationMeters = 59.0),
      contextCarriedFromMillis = now - 60_000)
    val decoded = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(original))!!
    assertEquals(original, decoded)
    assertEquals(now - 60_000, decoded.context!!.fetchedAtMillis)
    assertEquals(now - 60_000, decoded.contextCarriedFromMillis)
    val invalid = WeatherSnapshotCodec.encode(original).replace("Europe/Rome", "invalid")
    assertNull(WeatherSnapshotCodec.decode(invalid)!!.zoneId)
    assertNull(WeatherSnapshotCodec.decode(invalid)!!.context!!.zoneId)
  }

  @Test
  fun `incomplete context is unknown instead of zero coordinates or download time`() {
    val root = Json.parseToJsonElement(WeatherSnapshotCodec.encode(snapshot())).jsonObject
    for (field in listOf("latitude", "longitude", "fetchedAtMillis")) {
      val context = JsonObject(root.getValue("context").jsonObject - field)
      val incomplete = JsonObject(root + ("context" to context)).toString()
      val decoded = WeatherSnapshotCodec.decode(incomplete)!!
      assertNull(decoded.context)
      assertEquals(snapshot().fused, decoded.fused)
    }
  }

  @Test
  fun `l'istantanea sopravvive intera al giro per il JSON`() {
    val original = snapshot()
    val decoded = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(original))!!
    assertEquals(original, decoded)
    assertEquals(1, decoded.providersResponding)
    assertTrue(decoded.distanceKmTo(43.832, 11.199) < 0.001)
    assertTrue(decoded.distanceKmTo(43.90, 11.199) > 7.0)
  }

  @Test
  fun `il quarto d'ora sopravvive al giro, e la sua assenza non rompe niente`() {
    val original = snapshot()
    val decoded = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(original))!!
    assertEquals(2, decoded.context!!.minutely.size)
    // Il punto marca la FINE del suo quarto d'ora: quello stampato "adesso" copre gli ultimi
    // quindici minuti, ed e' l'unica riga della risposta che parla del presente.
    assertEquals(0.1, decoded.context!!.rainNowMm(now)!!, 1e-9)

    // Un'istantanea scritta prima che il quarto d'ora esistesse: si legge lo stesso, e la chiave
    // semplicemente non c'e'. E' il motivo per cui non e' stata alzata la versione del formato:
    // alzarla avrebbe svuotato la home di tutti all'aggiornamento.
    val old = original.copy(context = original.context!!.copy(minutely = emptyList()))
    val text = WeatherSnapshotCodec.encode(old)
    assertFalse("la chiave non si scrive quando non c'e' niente da scrivere", text.contains("minutely"))
    assertEquals(old, WeatherSnapshotCodec.decode(text))
  }

  @Test
  fun `una versione ignota o un JSON rotto valgono null, non un crash`() {
    assertNull(WeatherSnapshotCodec.decode("{\"version\": 99}"))
    assertNull(WeatherSnapshotCodec.decode("non e' json"))
  }

  @Test
  fun `il magazzino scrive su disco, rilegge e avvisa chi osserva`() = runTest {
    val directory = Files.createTempDirectory("snapshots").toFile()
    val store = WeatherSnapshotStore(directory)
    assertNull(store.read(WeatherSnapshot.GPS_KEY))
    store.write(snapshot())
    assertEquals(now, store.updates.value[WeatherSnapshot.GPS_KEY])

    // Un secondo magazzino sulla stessa cartella legge il file, non la memoria.
    val reopened = WeatherSnapshotStore(directory)
    assertEquals(snapshot(), reopened.read(WeatherSnapshot.GPS_KEY))
  }

  /** C2 · Le 72 ore promesse in «Dati e privacy» valgono anche per un posto che nessuno aggiorna piu'. */
  @Test
  fun `la pulizia toglie i posti dimenticati e le ore passate oltre le settantadue, senza svegliare la Home`() = runTest {
    val hour = 3_600_000L
    val directory = Files.createTempDirectory("snapshots").toFile()
    val store = WeatherSnapshotStore(directory)
    val hours = (1L..100L).map { ArchivedHour(now - it * hour, 20.0, 0.0) }
    store.write(snapshot().copy(dayArchive = DayArchive(43.832, 11.199, hours)))
    val old = DataAge.SHOWABLE_AGE_MILLIS + 1
    fun oldFused() = snapshot().fused.let { fused -> fused.copy(hours = fused.hours.map { it.copy(timestampMillis = it.timestampMillis - old) }) }
    store.write(snapshot().copy(placeKey = "place-7", fetchedAtMillis = now - old, fused = oldFused()))
    // La data dice sette giorni fa, ma le ore cominciano adesso: era il telefono indietro, la previsione e' di oggi.
    store.write(snapshot().copy(placeKey = "place-8", fetchedAtMillis = now - old))
    val seen = store.updates.value

    store.prune(now)
    val kept = WeatherSnapshotStore(directory)
    assertEquals(72, kept.read(WeatherSnapshot.GPS_KEY)!!.dayArchive!!.hours.size)
    assertEquals("la previsione resta com'era", snapshot().fused, kept.read(WeatherSnapshot.GPS_KEY)!!.fused)
    assertNull(kept.read("place-7"))
    assertNotNull(kept.read("place-8"))
    assertEquals(seen, store.updates.value)

    // Quattro giorni dopo, senza un solo giro nuovo, dell'archivio non resta niente.
    store.prune(now + 96 * hour)
    assertNull(WeatherSnapshotStore(directory).read(WeatherSnapshot.GPS_KEY)!!.dayArchive)
  }

  @Test
  fun `il refresher semina le verifiche al piu' una volta l'ora`() = runTest {
    val registered = mutableListOf<Boolean>()
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    // Un provider che risponde davvero: un giro a vuoto ora lancia (e non scrive), quindi un
    // finto vuoto qui misurerebbe il fallimento invece della semina.
    val coordinator = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        registered += registerPredictions
        return WeatherRound(listOf(fetchOf(latitude, longitude, clock)), FusedForecast(emptyList(), emptyMap()))
      }
    }
    val refresher = WeatherSnapshotRefresher(coordinator, store) { clock }
    refresher.refresh("gps", 43.8, 11.2)
    clock += 20 * 60_000L
    refresher.refresh("gps", 43.8, 11.2)
    clock += 40 * 60_000L
    refresher.refresh("gps", 43.8, 11.2)
    assertEquals(listOf(true, false, true), registered)

    assertNotNull(refresher.fresh("gps", 43.8, 11.2, maxAgeMillis = 60_000L))
    // Undici km piu' a nord e' un altro posto: l'istantanea non vale.
    assertNull(refresher.fresh("gps", 43.9, 11.2, maxAgeMillis = 60_000L))
    clock += 2 * 60_000L
    assertNull(refresher.fresh("gps", 43.8, 11.2, maxAgeMillis = 60_000L))
  }

  @Test
  fun `il gancio del registratore parte una volta, sui giri del telefono che seminano`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    val hooked = mutableListOf<RegisteredRound>()
    val sorgente = roundSourceOf({ at -> WeatherRound(listOf(fetchOf(43.8, 11.2, at)), FusedForecast(emptyList(), emptyMap())) }) { clock }
    val refresher = WeatherSnapshotRefresher(sorgente, store, onGpsRoundRegistered = { hooked += it }) { clock }

    refresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2)
    // Una localita' salvata semina per i provider, ma non e' il posto del barometro.
    refresher.refresh(WeatherSnapshot.keyFor(1), 45.4, 9.2)
    // Venti minuti dopo il giro non semina: niente iscrizione.
    clock += 20 * 60_000L
    refresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2)

    val round = hooked.single()
    assertEquals(now, round.roundId)
    assertEquals(now, round.snapshot.fetchedAtMillis)
    assertEquals(now, round.snapshot.predictionsRegisteredAtMillis)
    assertEquals(1, round.fetches.size)
  }

  @Test
  fun `un gancio che lancia non fa fallire il giro`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    val sorgente = roundSourceOf({ at -> WeatherRound(listOf(fetchOf(43.8, 11.2, at)), FusedForecast(emptyList(), emptyMap())) }) { now }
    val refresher = WeatherSnapshotRefresher(sorgente, store, onGpsRoundRegistered = { error("registratore rotto") }) { now }

    val snapshot = refresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2)

    assertEquals(now, snapshot.fetchedAtMillis)
    assertNotNull(store.read(WeatherSnapshot.GPS_KEY))
  }

  @Test
  fun `due giri insieme sullo stesso posto si coalizzano in una sola chiamata di rete e seminano una volta sola`() = runTest {
    // La home e il ciclo in background che chiedono lo stesso posto nello stesso istante:
    // con in-flight coalescing condividono UN solo giro di rete e ricevono la stessa istantanea!
    val registered = mutableListOf<Boolean>()
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    val lenta = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        registered += registerPredictions
        delay(1_000L)
        return WeatherRound(listOf(fetchOf(latitude, longitude, now)), FusedForecast(emptyList(), emptyMap()))
      }
    }
    val refresher = WeatherSnapshotRefresher(lenta, store) { now }

    val first = async { refresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2) }
    val second = async { refresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2) }
    val snap1 = first.await()
    val snap2 = second.await()

    assertEquals("Due richieste concorrenti per lo stesso posto devono fare UN solo giro rete", listOf(true), registered)
    assertEquals(snap1, snap2)
  }

  @Test
  fun `coalizione in-flight non fonde coordinate distanti e riprende se il chiamante leader viene cancellato`() = runTest {
    val calls = mutableListOf<Pair<Double, Double>>()
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var attempt = 0
    val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
    val releaseSecond = kotlinx.coroutines.CompletableDeferred<Unit>()
    val source = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        calls += latitude to longitude
        val idx = ++attempt
        if (idx == 1) {
          firstStarted.complete(Unit)
          kotlinx.coroutines.awaitCancellation()
        }
        releaseSecond.await()
        return WeatherRound(listOf(fetchOf(latitude, longitude, now)), FusedForecast(emptyList(), emptyMap()))
      }
    }
    val refresher = WeatherSnapshotRefresher(source, store) { now }

    // 1. Il leader entra in volo, il follower si aggancia; se il leader viene cancellato,
    //    il follower riprende da solo il giro e porta a casa l'istantanea!
    val leader = async { refresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2) }
    firstStarted.await()
    val follower = async { refresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2) }
    kotlinx.coroutines.yield()
    leader.cancel()
    releaseSecond.complete(Unit)
    val snap = follower.await()
    assertEquals(now, snap.fetchedAtMillis)
    assertEquals(2, calls.size)

    // 2. Coordinate oltre COALESCE_MAX_DISTANCE_KM (es. 2,5 km, che Home scarterebbe a 2 km)
    //    sullo stesso placeKey NON si fondono: girano serializzate cosi' Home non si svuota mai.
    val distantCalls = mutableListOf<Double>()
    val distantSource = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        distantCalls += latitude
        delay(200L)
        return WeatherRound(listOf(fetchOf(latitude, longitude, now)), FusedForecast(emptyList(), emptyMap()))
      }
    }
    val distantRefresher = WeatherSnapshotRefresher(distantSource, store) { now }
    val a = async { distantRefresher.refresh(WeatherSnapshot.GPS_KEY, 43.800, 11.2) }
    val b = async { distantRefresher.refresh(WeatherSnapshot.GPS_KEY, 43.8225, 11.2) } // ~2.5 km
    a.await()
    b.await()
    assertEquals(listOf(43.800, 43.8225), distantCalls)

    // 3. Un follower con registerPredictions=null (es. BackgroundCycle) NON si aggancia a un leader
    //    con registerPredictions=false (es. AI / taratura): aspetta e fa il proprio giro registrato!
    val regCalls = mutableListOf<Boolean>()
    val falseStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
    val releaseFalse = kotlinx.coroutines.CompletableDeferred<Unit>()
    val regSource = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        regCalls += registerPredictions
        if (!registerPredictions) {
          falseStarted.complete(Unit)
          releaseFalse.await()
        }
        return WeatherRound(listOf(fetchOf(latitude, longitude, now)), FusedForecast(emptyList(), emptyMap()))
      }
    }
    val regStore = WeatherSnapshotStore(Files.createTempDirectory("snapshots-reg").toFile())
    val regRefresher = WeatherSnapshotRefresher(regSource, regStore) { now }
    val aiLeader = async { regRefresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2, registerPredictions = false) }
    falseStarted.await()
    val cycleFollower = async { regRefresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2, registerPredictions = null) }
    kotlinx.coroutines.yield()
    releaseFalse.complete(Unit)
    aiLeader.await()
    cycleFollower.await()
    assertEquals(listOf(false, true), regCalls)
  }

  /** Un provider che ha risposto: quel che basta perche' il giro non sia a vuoto. */
  private fun fetchOf(
    latitude: Double,
    longitude: Double,
    fetchedAtMillis: Long,
    providerId: String = ProviderRegistry.OPEN_METEO,
    hourly: List<HourlyPoint> = listOf(HourlyPoint(fetchedAtMillis, temperatureC = 20.0)),
  ) = ProviderFetch(
    descriptor = ProviderRegistry.all.first { it.id == providerId },
    bundle = ForecastBundle(providerId, fetchedAtMillis, latitude, longitude, hourly),
    error = null,
  )

  /** Un provider che non ha risposto. */
  private fun failureOf(providerId: String) =
    ProviderFetch(ProviderRegistry.all.first { it.id == providerId }, bundle = null, error = "niente rete")

  /** Un finto coordinatore che restituisce sempre lo stesso giro. */
  private fun roundSourceOf(round: (Long) -> WeatherRound, clock: () -> Long) = object : RoundSource {
    override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean) = round(clock())
  }

  @Test
  fun `un giro senza risposte lascia l'istantanea dov'era`() = runTest {
    // Il difetto della 1.1.0: la fusione senza bundle restituisce una previsione VUOTA, non un
    // errore, e quella finiva salvata sopra l'ultima buona. Una volta sola, e la cache era persa.
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    val buono = roundSourceOf({ at -> WeatherRound(listOf(fetchOf(43.8, 11.2, at)), FusedForecast(emptyList(), emptyMap())) }) { clock }
    WeatherSnapshotRefresher(buono, store) { clock }.refresh("gps", 43.8, 11.2)
    val salvata = store.read("gps")
    assertNotNull(salvata)

    clock += 60_000L
    val aVuoto = roundSourceOf({ WeatherRound(listOf(failureOf(ProviderRegistry.OPEN_METEO)), FusedForecast(emptyList(), emptyMap())) }) { clock }
    val refresher = WeatherSnapshotRefresher(aVuoto, store) { clock }

    val esito = runCatching { refresher.refresh("gps", 43.8, 11.2) }

    assertTrue("un giro a vuoto deve fallire, non restituire il vuoto", esito.exceptionOrNull() is EmptyRoundException)
    assertEquals("l'istantanea salvata e' cambiata", salvata!!.fetchedAtMillis, store.read("gps")?.fetchedAtMillis)
  }

  @Test
  fun `un giro senza risposte non consuma la semina delle verifiche`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    val aVuoto = roundSourceOf({ WeatherRound(listOf(failureOf(ProviderRegistry.OPEN_METEO)), FusedForecast(emptyList(), emptyMap())) }) { clock }
    runCatching { WeatherSnapshotRefresher(aVuoto, store) { clock }.refresh("gps", 43.8, 11.2) }

    // Se il fallimento avesse scritto, `predictionsRegisteredAtMillis` sarebbe avanzato e il giro
    // buono successivo non avrebbe seminato: un'ora di verifiche persa per una mancanza di rete.
    val seminato = mutableListOf<Boolean>()
    val buono = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        seminato += registerPredictions
        return WeatherRound(listOf(fetchOf(latitude, longitude, clock)), FusedForecast(emptyList(), emptyMap()))
      }
    }
    WeatherSnapshotRefresher(buono, store) { clock }.refresh("gps", 43.8, 11.2)

    assertEquals(listOf(true), seminato)
  }

  @Test
  fun `il contesto si riporta avanti quando Open-Meteo non risponde`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    val conContesto = roundSourceOf({ at ->
      WeatherRound(
        listOf(fetchOf(43.8, 11.2, at, hourly = listOf(HourlyPoint(at, temperatureC = 20.0)))),
        FusedForecast(emptyList(), emptyMap()),
      )
    }) { clock }
    WeatherSnapshotRefresher(conContesto, store) { clock }.refresh("gps", 43.8, 11.2)

    // Un'ora dopo Open-Meteo tace, MET Norway no: le ore fuse sono di adesso, il contesto e' quello
    // di prima — dichiarato, non spacciato.
    clock += 3_600_000L
    val senzaOpenMeteo = roundSourceOf({ at ->
      WeatherRound(
        listOf(failureOf(ProviderRegistry.OPEN_METEO), fetchOf(43.8, 11.2, at, providerId = "met-norway")),
        FusedForecast(emptyList(), emptyMap()),
      )
    }) { clock }
    val dopo = WeatherSnapshotRefresher(senzaOpenMeteo, store) { clock }.refresh("gps", 43.8, 11.2)

    assertNotNull("il contesto non doveva sparire", dopo.context)
    assertEquals(now, dopo.contextCarriedFromMillis)
    assertEquals(clock, dopo.fetchedAtMillis)
  }

  @Test
  fun `un contesto troppo vecchio non si riporta`() = contextAfter(WeatherSnapshotRefresher.CONTEXT_CARRY_MAX_AGE_MILLIS + 60_000L)

  /** Preso col telefono avanti di un'ora: quanto sia vecchio davvero non si sa. */
  @Test
  fun `un contesto di domani non si riporta`() = contextAfter(-3_600_000L)

  @Test
  fun `il GPS spostato non eredita il contesto ancora fresco del posto precedente`() =
    contextAfter(60_000L, spostamento = 0.1)

  /** Due passi da due chilometri e mezzo: ognuno e' vicino al precedente, ma non al posto del contesto. */
  @Test
  fun `il contesto non segue chi si allontana un pezzo alla volta`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    val hours = (-24..24).map { HourlyPoint(now + it * 3_600_000L, temperatureC = 20.0) }
    suspend fun round(latitude: Double, openMeteo: Boolean) = WeatherSnapshotRefresher(roundSourceOf({ at ->
      val fetches = if (openMeteo) listOf(fetchOf(latitude, 0.0, at, hourly = hours))
      else listOf(failureOf(ProviderRegistry.OPEN_METEO), fetchOf(latitude, 0.0, at, providerId = "met-norway"))
      WeatherRound(fetches, FusedForecast(emptyList(), emptyMap()))
    }) { clock }, store) { clock }.refresh("gps", latitude, 0.0)

    round(0.0, openMeteo = true)
    clock += 60_000L
    assertNotNull(round(0.0225, openMeteo = false).context)
    clock += 60_000L
    assertNull(round(0.045, openMeteo = false).context)
  }

  private fun contextAfter(passedMillis: Long, spostamento: Double = 0.0) = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    // Le ore coprono tutte e due le volte: contano solo eta' e distanza.
    val hours = (-24..24).map { HourlyPoint(now + it * 3_600_000L, temperatureC = 20.0) }
    val conContesto = roundSourceOf({ at -> WeatherRound(listOf(fetchOf(0.0, 0.0, at, hourly = hours)), FusedForecast(emptyList(), emptyMap())) }) { clock }
    WeatherSnapshotRefresher(conContesto, store) { clock }.refresh("gps", 0.0, 0.0)

    clock += passedMillis
    val senzaOpenMeteo = roundSourceOf({ at ->
      WeatherRound(
        listOf(failureOf(ProviderRegistry.OPEN_METEO), fetchOf(spostamento, 0.0, at, providerId = "met-norway")),
        FusedForecast(emptyList(), emptyMap()),
      )
    }) { clock }
    val dopo = WeatherSnapshotRefresher(senzaOpenMeteo, store) { clock }.refresh("gps", spostamento, 0.0)

    assertNull(dopo.context)
    assertNull(dopo.contextCarriedFromMillis)
  }

  @Test
  fun `un giro completo non riporta avanti niente`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    val sorgente = roundSourceOf({ at -> WeatherRound(listOf(fetchOf(43.8, 11.2, at)), FusedForecast(emptyList(), emptyMap())) }) { clock }
    WeatherSnapshotRefresher(sorgente, store) { clock }.refresh("gps", 43.8, 11.2)
    clock += 3_600_000L
    val dopo = WeatherSnapshotRefresher(sorgente, store) { clock }.refresh("gps", 43.8, 11.2)

    assertNotNull(dopo.context)
    assertNull("il contesto e' di questo giro: non c'e' niente da dichiarare", dopo.contextCarriedFromMillis)
  }

  @Test
  fun `un JSON senza i campi nuovi si legge ancora`() {
    // La compatibilita' all'indietro non e' teoria: chi aggiorna ha su disco file scritti dalla
    // 1.1.0, e buttarli sarebbe proprio il danno che questa fase ripara.
    val vecchio = WeatherSnapshotCodec.encode(snapshot().copy(contextCarriedFromMillis = null))
    assertFalse(vecchio.contains("contextCarriedFromMillis"))
    val riletto = WeatherSnapshotCodec.decode(vecchio)

    assertNotNull(riletto)
    assertNull(riletto!!.contextCarriedFromMillis)
    assertEquals(snapshot().fetchedAtMillis, riletto.fetchedAtMillis)
  }

  @Test
  fun `il contesto riportato sopravvive al giro per il JSON`() {
    val con = snapshot().copy(contextCarriedFromMillis = now - 3_600_000L)
    val riletto = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(con))

    assertEquals(now - 3_600_000L, riletto?.contextCarriedFromMillis)
  }

  // ------------------------------------------------------------------- allerte ufficiali

  @Test
  fun `le allerte NWS vere si leggono con testo, area e scadenza`() {
    val root = Json.parseToJsonElement(javaClass.getResource("/nws-alerts.json")!!.readText())
    val alerts = NwsAlertsParser.parse(root)
    assertEquals(2, alerts.size)
    val flood = alerts.first()
    assertEquals(OfficialAlertSource.NWS, flood.source)
    assertEquals("Flash Flood Warning", flood.event)
    assertEquals("Severe", flood.severity)
    assertTrue(flood.areaDescription!!.contains("Jefferson, TX"))
    assertTrue(flood.description!!.contains("Flash Flood Warning"))
    assertEquals("Turn around, don't drown when encountering flooded roads. Most flood\ndeaths occur in vehicles.", flood.instruction)
    assertEquals("NWS Lake Charles LA", flood.sender)
    assertEquals("l'ora di emissione serve in ogni ridistribuzione", java.time.Instant.parse("2026-09-02T05:58:00Z").toEpochMilli(), flood.sentMillis)
    // 2026-09-02T04:00:00-05:00
    assertEquals(1_788_339_600_000L, flood.expiresMillis)
    assertTrue(flood.isActive(flood.expiresMillis!! - 1))
    assertFalse(flood.isActive(flood.expiresMillis!! + 1))
  }

  @Test
  fun `il feed ATOM di Meteoalarm diventa allerte per area`() {
    val xml = javaClass.getResource("/meteoalarm-italy.xml")!!.readText()
    val alerts = MeteoalarmFeedParser.parse(xml)
    assertEquals(3, alerts.size)
    val sardinia = alerts.first()
    assertEquals(OfficialAlertSource.METEOALARM, sardinia.source)
    assertEquals("Yellow High-temperature Warning", sardinia.event)
    assertEquals("Sardegna", sardinia.areaDescription)
    assertEquals("Moderate", sardinia.severity)
    assertEquals("2.49.0.0.380.3.IT.260901111745.042@Sardegna", sardinia.id)
    assertEquals("https://meteoalarm.org?geocode=EMMA_ID:IT019", sardinia.link)
    // 2026-09-03T17:59:00+00:00
    assertEquals(1_788_458_340_000L, sardinia.expiresMillis)
    assertTrue(alerts.map { it.id }.toSet().size == 3)
  }

  @Test
  fun `l'abbinamento per area perdona accenti, trattini e particelle`() {
    assertTrue(MeteoalarmAreas.matches("IT", "Emilia e Romagna", listOf("Emilia-Romagna")))
    assertTrue(MeteoalarmAreas.matches("IT", "Trentino Alto Adige", listOf("Trentino-Alto Adige/Südtirol")))
    assertTrue(MeteoalarmAreas.matches("FR", "Hérault", listOf("Occitanie", "Herault")))
    assertTrue(MeteoalarmAreas.matches("IT", "Toscana", listOf("Toscana", "Firenze")))
    assertFalse(MeteoalarmAreas.matches("IT", "Sardegna", listOf("Toscana", "Firenze")))
    assertFalse(MeteoalarmAreas.matches("IT", null, listOf("Toscana")))
  }

  @Test
  fun `Meteoalarm accetta la richiesta di produzione e restituisce il feed Atom`() = runTest {
    val feed = javaClass.getResource("/meteoalarm-italy.xml")!!.readText()
    val engine = object : EngineHttp() {
      override suspend fun get(
        url: String,
        headers: Map<String, String>,
        ifNoneMatch: String?,
        ifModifiedSince: String?,
      ): EngineHttpResponse {
        assertEquals("https://feeds.meteoalarm.org/feeds/meteoalarm-legacy-atom-italy", url)
        // Il feed reale risponde 406 sia al JSON predefinito sia ad Atom da solo.
        assertEquals("*/*", headers["Accept"])
        return EngineHttpResponse(200, emptyMap(), feed, null, null, false)
      }
    }
    val dir = Files.createTempDirectory("meteoalarm").toFile()
    try {
      val http = ProviderHttp(engine, UrlCache(dir), conditionalRequests = true)
      val client = OfficialAlertsClient(http, clock = { 1_788_350_400_000L })
      val alerts = client.forPoint(40.1, 9.0, "IT", listOf("Sardegna"))
      assertEquals(2, alerts.size)
      assertEquals(OfficialAlertSource.METEOALARM, alerts.first().source)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `il client sceglie il servizio dal paese e filtra per area`() = runTest {
    val xml = javaClass.getResource("/meteoalarm-italy.xml")!!.readText()
    val http = ProviderHttp(FakeHttp(xml), UrlCache(Files.createTempDirectory("cache").toFile()))
    // L'orologio del feed (2026-09-02 12:00 UTC): il risolutore CAP scarta le voci gia' scadute.
    val client = OfficialAlertsClient(http, clock = { 1_788_350_400_000L })
    assertEquals(2, client.forPoint(40.1, 9.0, "IT", listOf("Sardegna", "Cagliari")).size)
    assertTrue(client.forPoint(43.8, 11.2, "IT", listOf("Toscana")).isEmpty())
    assertTrue(client.forPoint(43.8, 11.2, null, listOf("Toscana")).isEmpty())
    assertTrue(client.forPoint(43.8, 11.2, "ZZ", listOf("Nowhere")).isEmpty())
    suspend fun coverage(country: String?) = client.forPointResolved(43.8, 11.2, country, listOf("Toscana")).coverage
    assertEquals(AlertCoverage.UNKNOWN, coverage(null))
    assertEquals(AlertCoverage.NOT_COVERED, coverage("ZZ"))
    assertEquals(AlertCoverage.COVERED, coverage("it"))
    assertEquals("italy", MeteoalarmFeeds.slugFor("it"))
    assertNull(MeteoalarmFeeds.slugFor("US"))
  }

  @Test
  fun `le coordinate di un punto meteo si arrotondano a cento metri`() {
    assertEquals(43.832 to 11.199, WeatherPoint.round(43.8319876, 11.1991234))
  }

  @Test fun ilSegnapostoNonConfermaUnaVerifica() {
    assertEquals(AlertCoverage.UNKNOWN, CapResolution(emptyList()).coverage)
  }

  private fun client(body: String, clock: () -> Long = { now }): OfficialAlertsClient {
    val cache = UrlCache(Files.createTempDirectory("alerts").toFile(), clock)
    return OfficialAlertsClient(ProviderHttp(FakeHttp(body), cache, clock), clock)
  }

  @Test fun unaRispostaIlleggibileNonEUnFeedVuoto() = runTest {
    for ((country, body) in listOf("IT" to "<feed", "IT" to "<html/>", "US" to "{}")) {
      val result = runCatching { client(body).forPointResolved(43.8, 11.2, country, listOf("Toscana")) }
      assertTrue(result.isFailure || result.getOrNull()?.coverage == AlertCoverage.UNKNOWN)
    }
  }

  @Test fun unFeedAtomVuotoValeAncheSenzaNomiDArea() = runTest {
    val result = client("""<feed xmlns="http://www.w3.org/2005/Atom"/>""")
      .forPointResolved(43.8, 11.2, "IT", emptyList())
    assertEquals(AlertCoverage.COVERED, result.coverage)
    assertTrue(result.active.isEmpty())
    assertEquals(now, result.downloadedAtMillis)
  }

  @Test fun senzaNomiNePoligoniNonSiConosceLaCopertura() = runTest {
    val xml = javaClass.getResource("/meteoalarm-italy.xml")!!.readText()
    val result = client(xml).forPointResolved(43.8, 11.2, "IT", listOf("", " "))
    assertEquals(AlertCoverage.UNKNOWN, result.coverage)
    val polygon = """<feed xmlns="http://www.w3.org/2005/Atom" xmlns:cap="urn:oasis:names:tc:emergency:cap:1.2">
      <entry><id>1</id><title>Vento</title><cap:polygon>42,10 45,10 45,13 42,13 42,10</cap:polygon></entry></feed>"""
    val matched = client(polygon).forPointResolved(43.8, 11.2, "IT", emptyList())
    assertEquals(AlertCoverage.COVERED, matched.coverage)
    assertEquals("Vento", matched.active.single().event)
  }

  @Test fun nwsCopreAncheITerritori() = runTest {
    for (country in listOf("US", "PR", "GU", "vi", "AS", "MP")) {
      val result = client("""{"features":[]}""").forPointResolved(18.4, -66.1, country, emptyList())
      assertEquals(country, AlertCoverage.COVERED, result.coverage)
    }
  }

  @Test fun laCacheNonRinnovaIlControlloDelleAllerte() = runTest {
    for ((country, body) in listOf("IT" to """<feed xmlns="http://www.w3.org/2005/Atom"/>""", "US" to """{"features":[]}""")) {
      var clock = now
      val alerts = client(body) { clock }
      suspend fun check() = alerts.forPointResolved(43.8, 11.2, country, listOf("Toscana")).downloadedAtMillis
      assertEquals(now, check())
      clock += 9 * 60_000
      assertEquals(now, check())
      clock += 2 * 60_000
      assertEquals(clock, check())
    }
  }

  private class FakeHttp(private val body: String) : EngineHttp() {
    override suspend fun readText(url: String, headers: Map<String, String>): String = body
  }
}
