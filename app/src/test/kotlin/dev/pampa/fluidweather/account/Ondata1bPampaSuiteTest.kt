package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.PeopleRowEntry
import dev.antigravity.fluidengine.account.PeopleRowKind
import dev.antigravity.fluidengine.account.Place as PampaSharedPlace
import dev.antigravity.fluidengine.account.PlacesAccess
import dev.antigravity.fluidengine.account.PlacesResult
import dev.antigravity.fluidengine.account.ShareKind
import dev.antigravity.fluidengine.account.SharedItem
import dev.antigravity.fluidengine.foundation.lab.FluidLab
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.lab.WeatherExperiments
import dev.pampa.fluidweather.mergeReceivedForecastsIfUnchanged
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ondata1bPampaSuiteTest {

  private val fixedNowMillis = 1_781_517_600_000L

  @Test
  fun `SharedWeatherPayload arrotonda coordinate a 2 decimali, omette GPS e decodifica fail-closed`() {
    val payload = SharedWeatherPayload.fromHomeState(
      state = HomeUiState(
        latitude = 43.76956,
        longitude = 11.25581,
        temperatureC = 19.36,
        minC = 12.14,
        maxC = 23.87,
        kind = WeatherKind.RAIN,
        dataAtMillis = fixedNowMillis,
      ),
      place = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.76956, longitude = 11.25581),
      placeLabel = "Firenze\n\u202E\u200BCentro\u0007",
      summary = "Pioggia moderata nel pomeriggio",
      nowMillis = fixedNowMillis,
    )
    val encoded = payload.encode()
    assertTrue(encoded.contains("\"lat\":43.77"))
    assertTrue(encoded.contains("\"lon\":11.26"))
    assertFalse("Nessun a capo nel JSON sanitizzato", encoded.contains("\n"))
    assertFalse("Nessun carattere bidi/zero-width/controllo", encoded.contains('\u202E') || encoded.contains('\u200B') || encoded.contains('\u0007'))

    val decoded = SharedWeatherPayload.decode(encoded, nowMillis = fixedNowMillis)
    assertNotNull(decoded)
    assertEquals(SharedWeatherType.FORECAST, decoded!!.type)
    assertEquals("Firenze Centro", decoded.place)
    assertEquals(43.77, decoded.lat!!, 1e-6)
    assertEquals(11.26, decoded.lon!!, 1e-6)
    assertEquals(19.4, decoded.tempC!!, 1e-6)
    assertEquals(WeatherKind.RAIN, decoded.kind)

    // Privacy GPS: condividere dalla posizione GPS omette lat/lon dal JSON.
    val gpsPayload = SharedWeatherPayload.fromHomeState(
      state = HomeUiState(latitude = 43.76956, longitude = 11.25581, temperatureC = 20.0, dataAtMillis = fixedNowMillis),
      place = Place.gps(),
      placeLabel = "Firenze",
      summary = "Sereno",
      nowMillis = fixedNowMillis,
    )
    assertNull("GPS non deve incorporare lat", gpsPayload.lat)
    assertNull("GPS non deve incorporare lon", gpsPayload.lon)
    assertFalse(gpsPayload.encode().contains("\"lat\""))

    // Fail-closed su payload malformati, versioni sconosciute, coordinate fuori scala o timestamp troppo nel futuro.
    assertNull(SharedWeatherPayload.decode("{", nowMillis = fixedNowMillis))
    assertNull(SharedWeatherPayload.decode("""{"v":99,"type":"forecast","place":"Roma","at":1000}""", nowMillis = fixedNowMillis))
    assertNull(SharedWeatherPayload.decode("""{"v":1,"type":"unknown","place":"Roma","at":1000}""", nowMillis = fixedNowMillis))
    assertNull(SharedWeatherPayload.decode("""{"v":1,"type":"forecast","place":"Roma","at":1000,"lat":95.0,"lon":11.0}""", nowMillis = fixedNowMillis))
    assertNull(SharedWeatherPayload.decode("""{"v":1,"type":"forecast","place":"Roma","at":1000,"lat":43.7}""", nowMillis = fixedNowMillis))
    val farFuture = fixedNowMillis + SharedWeatherPayload.MAX_FUTURE_SKEW_MILLIS + 60_000L
    assertNull(
      "Timestamp oltre +24h deve essere respinto",
      SharedWeatherPayload.decode("""{"v":1,"type":"forecast","place":"Roma","at":$farFuture}""", nowMillis = fixedNowMillis),
    )

    // Troncamento sicuro su coppie surrogate (emoji) senza spezzare il code point.
    val emojiTruncated = SharedWeatherPayload.sanitizeText("🌧️🌧️🌧️🌧️", maxChars = 2)
    assertFalse("Nessun surrogate spaiato", emojiTruncated.any { Character.isHighSurrogate(it) && emojiTruncated.last() == it })
  }

  @Test
  fun `la cartolina racconta l'allerta piu' grave ancora valida`() {
    fun alert(color: String, expires: Long) = OfficialAlert(
      id = color, source = OfficialAlertSource.METEOALARM, event = "$color Wind Warning", severity = "Moderate",
      headline = "$color Wind Warning issued for Italy - Toscana", description = null, instruction = null, areaDescription = "Toscana",
      sender = null, onsetMillis = null, expiresMillis = expires, link = null,
    )
    fun summary(vararg alerts: OfficialAlert) = SharedWeatherPayload.fromHomeState(
      HomeUiState(officialAlerts = alerts.toList()), Place.gps(), "Firenze", "Sereno", fixedNowMillis,
    ).summary
    val later = fixedNowMillis + 3_600_000L
    assertEquals("Orange Wind Warning issued for Italy - Toscana", summary(alert("Yellow", later), alert("Orange", later)))
    assertEquals("Yellow Wind Warning issued for Italy - Toscana", summary(alert("Red", fixedNowMillis - 1), alert("Yellow", later)))
    assertEquals("Sereno", summary(alert("Red", fixedNowMillis - 1)))
    // «Invia a un amico» e' una ridistribuzione: il testo viaggia con la sua fonte e l'ora di emissione.
    fun sent(vararg alerts: OfficialAlert) = SharedWeatherPayload.decode(
      SharedWeatherPayload.fromHomeState(HomeUiState(officialAlerts = alerts.toList()), Place.gps(), "Firenze", "Sereno", fixedNowMillis).encode(), fixedNowMillis,
    )!!
    val shared = sent(alert("Orange", later).copy(sentMillis = fixedNowMillis - 60_000L))
    assertEquals("EUMETNET – MeteoAlarm", shared.alertSource)
    assertEquals(fixedNowMillis - 60_000L, shared.alertSentMillis)
    assertNull(sent().alertSource)
  }

  @Test
  fun `ShareStagingPolicy preserva il PNG dopo hand-off esterno e lo cancella su annullamento o wipe`() {
    assertFalse(
      "Dopo hand-off a chooser/app esterna il PNG deve sopravvivere al dismiss del foglio",
      ShareStagingPolicy.shouldDeleteFileOnDismiss(handedOff = true, forced = false),
    )
    assertFalse(
      "Dopo hand-off il PNG deve sopravvivere anche a onDispose",
      ShareStagingPolicy.shouldDeleteFileOnDispose(handedOff = true),
    )
    assertTrue(
      "Chiusura senza condivisione (tasto X) deve cancellare il PNG",
      ShareStagingPolicy.shouldDeleteFileOnDismiss(handedOff = false, forced = false),
    )
    assertTrue(
      "Wipe remoto o cambio account (forced=true) cancella sempre il PNG",
      ShareStagingPolicy.shouldDeleteFileOnDismiss(handedOff = true, forced = true),
    )
    assertTrue(
      "onDispose senza hand-off cancella il PNG",
      ShareStagingPolicy.shouldDeleteFileOnDispose(handedOff = false),
    )
  }

  @Test
  fun `PampaSharedForecastsStore isola account A da B e scarta race onReceived attraverso un wipe`() = runBlocking {
    val guard = DataWipeGuard()
    val store = PampaSharedForecastsStore(guard)
    val sender = PeopleRowEntry("p1", PeopleRowKind.PERSON, "Marco", "M", null, verified = true)
    val validJson = SharedWeatherPayload(
      type = SharedWeatherType.RAIN_WINDOW,
      place = "Firenze",
      lat = 43.77,
      lon = 11.25,
      atMillis = fixedNowMillis,
      tempC = 18.0,
      precipPct = 75,
    ).encode()
    val itemA = SharedItem("i1", sender, ShareKind.COPY, "Firenze · 18°", validJson, receivedAt = 1000L)
    val malformed = SharedItem("bad", sender, ShareKind.COPY, "Corrotto", """{"v":1,"type":"bad"}""", receivedAt = 2000L)

    val gen0 = guard.snapshotGeneration()
    store.mergeIncoming("acc-A", gen0, listOf(itemA, malformed))
    assertEquals("acc-A", store.state.value.accountId)
    assertEquals(listOf("i1"), store.state.value.items.map { it.id })

    // Cambio account A -> B sostituisce completamente (mai mescolare A e B).
    val itemB = SharedItem("i2", sender, ShareKind.COPY, "Roma · 24°", validJson, receivedAt = 3000L)
    store.mergeIncoming("acc-B", gen0, listOf(itemB))
    assertEquals("acc-B", store.state.value.accountId)
    assertEquals(listOf("i2"), store.state.value.items.map { it.id })

    // Race onReceived durante un wipe: mergeReceivedForecastsIfUnchanged legge genBefore, poi il
    // wipe avanza la generazione mentre snapshotGeneration() attende -> gli item pre-wipe vengono scartati!
    val wipeEntered = CompletableDeferred<Unit>()
    val allowWipeFinish = CompletableDeferred<Unit>()
    val wipeJob = launch {
      guard.wipe {
        store.clear()
        wipeEntered.complete(Unit)
        allowWipeFinish.await()
      }
    }
    wipeEntered.await()
    val mergeJob = launch {
      mergeReceivedForecastsIfUnchanged(
        wipeGuard = guard,
        accountIdProvider = { "acc-A" },
        store = store,
        items = listOf(itemA),
      )
    }
    // Lascia che mergeJob chiami generation() (pre-wipe) e si blocchi su snapshotGeneration().
    kotlinx.coroutines.yield()
    allowWipeFinish.complete(Unit)
    wipeJob.join()
    mergeJob.join()

    assertTrue("Gli item catturati prima del wipe non devono mai entrare con la generazione post-wipe", store.state.value.items.isEmpty())
  }

  @Test
  fun `PampaPlacesLoader putPlaceIfWriteGranted gestisce consenso, deduplica fail-closed, wipe e rifiuto GPS`() = runBlocking {
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    var written: PampaSharedPlace? = null

    // Con READ chiede consenso scrittura.
    assertEquals(
      PutPlaceOutcome.NeedsWriteConsent,
      PampaPlacesLoader.putPlaceIfWriteGranted(
        place = firenze,
        readAccess = { PlacesAccess.READ },
        putPlace = { written = it; PlacesResult.Ok(listOf(it), canWrite = true) },
      ),
    )
    assertNull(written)

    // Se readPlaces fallisce durante la deduplica -> fail-closed Unavailable (mai consentire duplicati).
    assertEquals(
      PutPlaceOutcome.Unavailable,
      PampaPlacesLoader.putPlaceIfWriteGranted(
        place = firenze,
        readAccess = { PlacesAccess.READ_WRITE },
        readPlaces = { PlacesResult.NoStore },
        putPlace = { written = it; PlacesResult.Ok(listOf(it), canWrite = true) },
      ),
    )
    assertNull(written)

    // Se interviene un wipe o cambio account prima di putPlace -> Unavailable (MAI NeedsWriteConsent!).
    var valid = true
    assertEquals(
      PutPlaceOutcome.Unavailable,
      PampaPlacesLoader.putPlaceIfWriteGranted(
        place = firenze,
        readAccess = {
          valid = false
          PlacesAccess.READ_WRITE
        },
        readPlaces = { PlacesResult.Ok(emptyList(), canWrite = true) },
        isContextValid = { valid },
        putPlace = { written = it; PlacesResult.Ok(listOf(it), canWrite = true) },
      ),
    )
    assertNull(written)

    // Con READ_WRITE ma luogo gia' presente entro 0,5 km -> AlreadyPresent, zero doppioni.
    val existingNearby = PampaSharedPlace("home-1", "Casa", PampaSharedPlace.HOME, 43.7705, 11.2505)
    assertEquals(
      PutPlaceOutcome.AlreadyPresent,
      PampaPlacesLoader.putPlaceIfWriteGranted(
        place = firenze,
        readAccess = { PlacesAccess.READ_WRITE },
        readPlaces = { PlacesResult.Ok(listOf(existingNearby), canWrite = true) },
        putPlace = { written = it; PlacesResult.Ok(listOf(it), canWrite = true) },
      ),
    )
    assertNull(written)

    // Con READ_WRITE e nessun duplicato vicino -> Saved!
    assertEquals(
      PutPlaceOutcome.Saved,
      PampaPlacesLoader.putPlaceIfWriteGranted(
        place = firenze,
        readAccess = { PlacesAccess.READ_WRITE },
        readPlaces = { PlacesResult.Ok(emptyList(), canWrite = true) },
        putPlace = { written = it; PlacesResult.Ok(listOf(it), canWrite = true) },
      ),
    )
    assertNotNull(written)
    assertEquals("fluidweather:10", written!!.id)
    assertEquals("Firenze", written!!.name)

    // GPS mai condiviso come luogo fisso.
    assertEquals(
      PutPlaceOutcome.InvalidPlace,
      PampaPlacesLoader.putPlaceIfWriteGranted(
        place = Place.gps(),
        readAccess = { PlacesAccess.READ_WRITE },
        putPlace = { PlacesResult.Ok(emptyList(), canWrite = true) },
      ),
    )
  }

  @Test
  fun `WeatherExperiments sono tutti spenti di serie e validi per FluidLab`() {
    WeatherExperiments.all.forEach { exp ->
      assertTrue("Chiave valida: ${exp.key}", FluidLab.isValidKey(exp.key))
      assertFalse("Default spento per ${exp.key}", exp.defaultEnabled)
    }
  }
}
