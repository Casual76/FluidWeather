package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.PendingPrediction
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.RainEventPending
import dev.pampa.fluidweather.core.weather.radar.RadarTileStore
import dev.pampa.fluidweather.core.weather.radar.Raster
import dev.pampa.fluidweather.core.weather.radar.TileDecoder
import dev.pampa.fluidweather.core.weather.radar.TileResult
import dev.pampa.fluidweather.nowcast.verdict.ModelVersions
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** L'ora del telefono salta: niente si cancella per quello, e al ritorno niente resta fermo. */
class ClockJumpTest {
  @get:Rule val temporary = TemporaryFolder()

  private val day = 24 * HOUR
  private val truth = MIDNIGHT + 12 * HOUR
  /** L'ora che segna il telefono. */
  private var phone = truth
  /** L'ora provata: null finche' nessuno l'ha confermata. */
  private var proven: Long? = truth

  // --- L'ora scritta nelle risposte ---

  private class Dated(private val headers: Map<String, List<String>>) : EngineHttp() {
    var calls = 0
    override suspend fun get(url: String, headers: Map<String, String>, ifNoneMatch: String?, ifModifiedSince: String?): EngineHttpResponse {
      calls++
      return EngineHttpResponse(200, this.headers, "corpo $calls", null, null, false)
    }
  }

  private fun heardFrom(vararg headers: Pair<String, String>): List<Pair<String, Long>> {
    val heard = mutableListOf<Pair<String, Long>>()
    val http = Dated(headers.associate { (name, value) -> name to listOf(value) })
    runTest {
      val provider = ProviderHttp(http, UrlCache(temporary.newFolder(), { phone }), { phone }, conditionalRequests = true, onServiceTime = { host, millis -> heard += host to millis })
      // La seconda viene dalla cache: non dice che ore sono.
      repeat(2) { provider.readText("https://servizio/previsioni?luogo=1", HOUR) }
    }
    assertEquals(1, http.calls)
    return heard
  }

  @Test fun `una risposta fresca dice che ore sono per il suo servizio`() {
    val fresh = listOf("servizio" to MIDNIGHT)
    assertEquals(fresh, heardFrom("Date" to "Tue, 01 Sep 2026 00:00:00 GMT"))
    assertEquals(fresh, heardFrom("Date" to "Tue, 01 Sep 2026 00:00:00 GMT", "Age" to "0"))
    assertEquals(emptyList<Any>(), heardFrom())
    assertEquals(emptyList<Any>(), heardFrom("Date" to "ieri"))
  }

  /** MET Norway manda `Date` di adesso e `Age` di mezz'ora: sommarli dava un'ora avanti fino a trentuno minuti. */
  @Test fun `una copia tenuta per strada non dice che ore sono`() {
    assertEquals(emptyList<Any>(), heardFrom("Date" to "Tue, 01 Sep 2026 00:00:00 GMT", "Age" to "1860"))
  }

  // --- Le cartelle ---

  @Test fun `le risposte in cache escono solo per l'ora provata, e al ritorno non restano fresche`() = runTest {
    val cache = UrlCache(temporary.newFolder(), { phone }, { proven })
    cache.write("https://prima", "1")
    proven = null
    phone += 365 * day
    cache.write("https://avanti", "2")
    assertNotNull("nessuno ha confermato il salto", cache.readEntry("https://prima"))
    proven = truth + HOUR
    phone += 2 * HOUR
    cache.write("https://avanti2", "3")
    assertNotNull(cache.readEntry("https://prima"))

    // Il telefono torna a posto: la risposta "dell'anno prossimo" non e' fresca, o lo resterebbe per un anno.
    phone = truth + 2 * HOUR
    assertNull(cache.readTimed("https://avanti", HOUR))
    val http = Dated(emptyMap())
    val provider = ProviderHttp(http, cache, { phone }, conditionalRequests = true)
    assertEquals("corpo 1", provider.readText("https://avanti", HOUR))

    // Il tempo passa davvero.
    phone = truth + 8 * day
    proven = phone
    cache.write("https://dopo", "4")
    assertNull(cache.readEntry("https://prima"))
  }

  @Test fun `le tessere del radar escono solo per l'ora provata`() = runTest {
    var online = true
    val http = object : EngineHttp() {
      override suspend fun download(url: String, target: File, expectedBytes: Long, headers: Map<String, String>, onProgress: (Float, Long, Long) -> Unit): File {
        if ("assente" in url) throw IllegalStateException("HTTP 404")
        if (!online) throw IOException("senza rete")
        return target.apply { writeBytes(byteArrayOf(1)) }
      }
    }
    val dir = File(temporary.newFolder(), "tessere")
    val store = RadarTileStore(dir, http, TileDecoder { Raster(1, 1, IntArray(1)) }, { phone }, null, { proven })
    val tile = "https://radar/1.png"
    val mask = "https://radar/v2/coverage/0/256/7/1/2/0/0_0.png"
    val missing = "https://radar/assente.png"
    store.raster(tile)
    store.raster(mask)
    assertTrue(store.raster(missing) is TileResult.Empty)

    online = false
    phone += 365 * day
    for (known in listOf(null, truth + HOUR)) {
      proven = known
      store.prune()
      assertTrue("$known", store.raster(tile) is TileResult.Ok)
      assertTrue("$known", store.raster(mask) is TileResult.Ok)
    }
    // Il segno «questa tessera non esiste» fatto adesso non deve valere un anno quando il telefono torna a posto.
    assertTrue(store.raster(missing) is TileResult.Empty)
    val marks = { dir.listFiles().orEmpty().filter { it.extension == "404" } }
    val ahead = marks().single().lastModified()
    phone = truth + HOUR
    store.raster(missing)
    assertTrue(marks().single().lastModified() < ahead)

    phone = truth + 2 * day
    proven = phone
    assertTrue("la maschera si rinnova una volta al giorno", store.raster(mask) is TileResult.Missing)
    store.prune()
    assertTrue(store.raster(tile) is TileResult.Missing)
  }

  // --- Le previsioni salvate ---

  private var online = true
  private val registered = mutableListOf<Boolean>()
  private val rounds = object : RoundSource {
    override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
      if (!online) throw IOException("senza rete")
      registered += registerPredictions
      // Il servizio parla del tempo vero, qualunque cosa segni il telefono.
      val hours = (-3..3).map { FusedHour(served + it * HOUR, mapOf(FusionVariables.TEMPERATURE to FusedValue(15.0, emptyList())), null) }
      return WeatherRound(listOf(fetch(0, served, latitude, longitude)), FusedForecast(hours, emptyMap()))
    }
  }
  private var served = truth

  private fun fetch(index: Int, at: Long, latitude: Double = 43.8, longitude: Double = 11.2): ProviderFetch {
    val descriptor = ProviderRegistry.all[index]
    val hours = (-6..24).map { HourlyPoint(at + it * HOUR, temperatureC = 20.0) }
    return ProviderFetch(descriptor, ForecastBundle(descriptor.id, at, latitude, longitude, hours), null)
  }

  private fun refresher() = WeatherSnapshotRefresher(rounds, WeatherSnapshotStore(temporary.newFolder()), clock = { phone }, expiryNow = { proven })

  @Test fun `le ore passate restano se il telefono va avanti o indietro`() = runTest {
    val refresher = refresher()
    refresher.refresh("gps", 43.8, 11.2)
    val seen = (-3..0).map { truth + it * HOUR }
    fun WeatherSnapshot.archived() = dayArchive!!.hours.map { it.timestampMillis }

    for (jump in listOf(365 * day, -365 * day)) {
      phone = truth + jump
      proven = if (jump > 0) truth else null
      assertTrue("$jump", refresher.refresh("gps", 43.8, 11.2).archived().containsAll(seen))
    }

    // Passati davvero quattro giorni, le ore di oggi escono.
    served = truth + 4 * day
    phone = served
    proven = served
    assertTrue(refresher.refresh("gps", 43.8, 11.2).archived().none { it in seen })
  }

  @Test fun `una previsione datata l'anno prossimo non e' fresca quando il telefono torna a posto`() = runTest {
    val refresher = refresher()
    phone = truth + 365 * day
    refresher.refresh("gps", 43.8, 11.2)
    phone = truth
    assertNull(refresher.fresh("gps", 43.8, 11.2, maxAgeMillis = 12 * HOUR))
    refresher.refresh("gps", 43.8, 11.2)
    assertNotNull(refresher.fresh("gps", 43.8, 11.2, maxAgeMillis = 12 * HOUR))
  }

  @Test fun `le verifiche si iscrivono di nuovo appena il telefono torna a posto`() = runTest {
    val refresher = refresher()
    phone = truth + 365 * day
    refresher.refresh("gps", 43.8, 11.2)
    phone = truth
    refresher.refresh("gps", 43.8, 11.2)
    assertEquals(listOf(true, true), registered)
  }

  // --- Le verifiche ---

  @Test fun `le previsioni in attesa non si giudicano ne' si buttano per un salto`() = runTest {
    val store = InMemoryVerificationStore()
    val verifier = ForecastVerifier(store, clock = { proven })
    val waiting = PendingPrediction(ProviderRegistry.all[0].id, FusionVariables.TEMPERATURE, truth + 3 * HOUR, 18.0, truth, 43.8, 11.2)
    store.pending += waiting
    val fetches = (0..2).map { fetch(it, truth) }
    for (known in listOf(null, truth)) {
      proven = known
      verifier.settle(fetches)
      assertEquals("$known", listOf(waiting), store.pending)
    }
    proven = null
    verifier.registerPending(fetches)
    assertEquals("un orizzonte contato da un'ora ignota sarebbe falso", listOf(waiting), store.pending)

    proven = truth + 3 * HOUR
    verifier.settle(fetches)
    assertEquals(2.0, store.verifications.single().absoluteError, 1e-9)
  }

  @Test fun `le finestre di pioggia non si giudicano ne' scadono per un salto`() = runTest {
    val store = InMemoryRainEventStore()
    val http = RecordingHttp { throw IllegalStateException("HTTP 500") }
    val settler = TruthPanelSettler(providerHttpOf(http) { phone }, store, observations = { emptyList() }, clock = { proven })
    store.addPending(listOf(RainEventPending("gps", 43.8, 11.2, truth, RainBoardIds.BAROMETER, "1-3h", truth, 0.4, ModelVersions.TAG, "FRESH")))
    phone += 365 * day
    for (known in listOf(null, truth + HOUR)) {
      proven = known
      settler.settle()
      assertEquals("$known", 1, store.pendingCount())
      assertTrue("nessun archivio chiesto troppo presto", http.urls.isEmpty())
    }
    proven = truth + TruthPanelSettler.PENDING_MAX_AGE_MILLIS + HOUR
    assertEquals(1, settler.settle().expired)
  }
}
