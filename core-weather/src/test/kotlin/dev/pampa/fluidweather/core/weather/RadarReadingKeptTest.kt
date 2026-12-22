package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.radar.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** S6 · Una lettura buona del radar non si perde perche' il GPS si e' spostato di qualche metro o la rete ha tardato. */
@OptIn(ExperimentalCoroutinesApi::class)
class RadarReadingKeptTest {
  @get:Rule val temporary = TemporaryFolder()
  private val f = AssessmentFixture()
  private val minute = 60_000L

  /** Circa 11 metri piu' a nord: lo stesso posto, un altro fix. */
  private val fewMetresAway = GeoPoint(f.point.latitude + 0.0001, f.point.longitude)
  private val otherTown = GeoPoint(f.point.latitude + 0.02, f.point.longitude)

  @Test fun `la lettura si ritrova a pochi metri, non in un altro paese`() = runTest {
    val cache = RadarAssessmentCache(temporary.newFolder(), DataWipeGuard()) { f.noon }
    cache.put(f.point, f.radar(30), cache.epoch())
    assertEquals(f.radar(30), cache.read(fewMetresAway))
    assertNull(cache.read(otherTown))
  }

  @Test fun `di un posto resta una lettura sola, la piu' recente`() = runTest {
    var now = f.noon
    val dir = temporary.newFolder()
    val cache = RadarAssessmentCache(dir, DataWipeGuard()) { now }
    cache.put(f.point, f.radar(0), cache.epoch())
    cache.put(otherTown, f.radar(10), cache.epoch())
    now += minute
    cache.put(fewMetresAway, f.radar(30), cache.epoch())
    assertEquals(f.radar(30), cache.read(f.point))
    assertEquals(f.radar(10), cache.read(otherTown))
    assertEquals(2, dir.listFiles()!!.size)
  }

  private var now = 0L
  private var answer: suspend () -> RadarSample = { f.radar(30) }
  private fun TestScope.service(cache: RadarAssessmentCache) =
    WeatherBriefService(backgroundScope, { _, _ -> answer() }, { now }, loadTimeoutMillis = 2_500L, radarCache = cache)

  private suspend fun TestScope.brief(service: WeatherBriefService, point: GeoPoint = f.point): WeatherBrief {
    val waiting = async { service.brief(f.place, point, null) }
    advanceTimeBy(2_600)
    runCurrent()
    return waiting.await()
  }

  @Test fun `una rete lenta non scrive non disponibile sopra una lettura di pochi minuti fa`() = runTest {
    now = f.noon + 2 * minute
    val service = service(RadarAssessmentCache(temporary.newFolder(), DataWipeGuard()) { now })
    assertEquals(PrecipitationState.WET, brief(service).precipitation.state)

    now += 5 * minute
    answer = { delay(10_000); f.radar(30) }
    assertEquals("attesa finita", PrecipitationState.WET, brief(service, fewMetresAway).precipitation.state)
    answer = { throw IOException("connessione caduta") }
    assertEquals("connessione caduta", PrecipitationState.WET, brief(service).precipitation.state)
    assertTrue(service.cachedRadarSample(f.point) is RadarSample.Ok)
  }

  @Test fun `passati venti minuti la lettura non vale piu', e una risposta vera la sostituisce subito`() = runTest {
    now = f.noon + 2 * minute
    val service = service(RadarAssessmentCache(temporary.newFolder(), DataWipeGuard()) { now })
    brief(service)
    answer = { throw IOException("connessione caduta") }
    now = f.noon + 21 * minute
    assertEquals(PrecipitationState.UNAVAILABLE, brief(service).precipitation.state)

    now = f.noon + 2 * minute
    val covered = service(RadarAssessmentCache(temporary.newFolder(), DataWipeGuard()) { now })
    answer = { f.radar(30) }
    brief(covered)
    now += 2 * minute
    answer = { RadarSample.Unavailable("fuori copertura", GeographicCoverage.OUTSIDE) }
    assertEquals(PrecipitationState.UNAVAILABLE, brief(covered).precipitation.state)
    assertTrue(covered.cachedRadarSample(f.point) is RadarSample.Unavailable)
  }
}
