package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.radar.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.EmptyCoroutineContext

/** Application-owned input cache. Every consumption runs the pure temporal policy again. */
class WeatherBriefService(
  private val scope: CoroutineScope,
  private val radarLoader: suspend (Double, Double) -> RadarSample,
  private val clock: () -> Long = System::currentTimeMillis,
  private val evaluator: LocalPrecipitationEvaluator = LocalPrecipitationEvaluator(),
  private val loadTimeoutMillis: Long = 2_500L,
  private val inputTtlMillis: Long = 60_000L,
  private val maxEntries: Int = 16,
  private val radarCache: RadarAssessmentCache? = null,
  wipeGuard: DataWipeGuard? = null,
) : CachedWeatherBriefSource {
  private val guard = wipeGuard ?: radarCache?.wipeGuard
  init {
    require(loadTimeoutMillis > 0 && inputTtlMillis > 0 && maxEntries > 0)
    require(wipeGuard == null || radarCache == null || wipeGuard === radarCache.wipeGuard)
  }
  private data class Cached(val point: GeoPoint, val sample: RadarSample, val loadedAt: Long)
  private data class Pending(val point: GeoPoint, val task: Deferred<RadarSample>)
  private data class Epoch(val clear: Long, val wipe: Long?, val disk: RadarAssessmentCache.Epoch?, val origin: WeatherWipeEpoch?)
  private val mutex = Mutex()
  private val publicationMutex = Mutex()
  private var loadSerial = 0L
  private val latestLoad = mutableMapOf<GeoPoint, Long>()
  private val cache = linkedMapOf<String, Cached>()
  private val pending = mutableMapOf<String, Pending>()
  private val localUpdates = MutableStateFlow(0L)
  override val cachedInputUpdates: StateFlow<Long> = radarCache?.updates ?: localUpdates.asStateFlow()
  @Volatile private var generation = 0L
  private var memoryWipe = guard?.generation()
  private var memoryGuard = guard
  private suspend fun epoch(): Epoch {
    val origin = weatherWipeEpoch(guard)
    origin?.checkCurrent()
    return Epoch(generation, origin?.observed, radarCache?.epoch(), origin).also { check(it) }
  }
  private fun check(e: Epoch) {
    if (e.clear != generation) throw CancellationException("Assessment invalidated")
    e.origin?.checkCurrent()
  }
  // Global lock order is guard -> service mutex. clear takes only service -> disk mutex,
  // allowing it to be called inside wipe without reentering the shared guard.
  private suspend fun <T : Any> publish(e: Epoch, block: suspend () -> T): T {
    suspend fun locked(): T = mutex.withLock {
      check(e)
      if (memoryWipe != e.wipe || memoryGuard !== e.origin?.guard) {
        pending.values.forEach { it.task.cancel() }; pending.clear(); cache.clear(); memoryWipe = e.wipe
        memoryGuard = e.origin?.guard
      }
      currentCoroutineContext().ensureActive()
      block()
    }
    return if (e.origin == null) locked() else e.origin.write { locked() }
  }

  suspend fun brief(place: Place, coordinates: GeoPoint?, snapshot: WeatherSnapshot?): WeatherBrief {
    val e = epoch()
    val sample = coordinates?.let { load(it, LocalPrecipitationEvaluator.revision(place, it, snapshot), e) }
    return publish(e) { evaluator.evaluate(place, coordinates, snapshot, sample, clock()) }
  }

  /** Existing nowcast callback can reuse this path and the pure RadarObservations.of(sample). */
  suspend fun radarSample(latitude: Double, longitude: Double): RadarSample {
    val point = GeoPoint(latitude, longitude)
    val e = epoch()
    val result = load(point, "radar:${latitude.toRawBits()}:${longitude.toRawBits()}", e, sharePoint = true)
    return publish(e) { result }
  }

  override suspend fun cachedBrief(place: Place, coordinates: GeoPoint?, snapshot: WeatherSnapshot?): WeatherBrief {
    val e = epoch()
    val disk = coordinates?.let { radarCache?.read(it, e.disk!!) }
    return publish(e) {
      val memory = cache.values.lastOrNull { it.point == coordinates }
        ?.takeIf { clock() - it.loadedAt in 0..inputTtlMillis }?.sample
      evaluator.evaluate(place, coordinates, snapshot, if (radarCache != null) disk else memory, clock())
    }
  }

  /**
   * Ondata 2c-1 · La lettura del radar gia' fatta per [coordinates] (disco o memoria, come [cachedBrief]), **senza
   * rete**: la timeline «prossime 2 ore» della home la fonde con le ore dei modelli e col barometro. In memoria vale
   * [inputTtlMillis]; **sul disco non scade**: l'eta' la giudica chi la usa (`RadarReading.isUsableAt`, dentro
   * `ShortRangeRainFusion.fuse`, scarta un fotogramma troppo vecchio). Null se non c'e' o se i dati sono stati
   * cancellati nel frattempo.
   */
  suspend fun cachedRadarSample(coordinates: GeoPoint): RadarSample? {
    val e = epoch()
    val disk = radarCache?.read(coordinates, e.disk!!)
    var result: RadarSample? = null
    // Come cachedBrief: la lettura si pubblica solo se nel frattempo i dati non sono stati cancellati.
    publish(e) {
      result = if (radarCache != null) {
        disk
      } else {
        cache.values.lastOrNull { it.point == coordinates }
          ?.takeIf { clock() - it.loadedAt in 0..inputTtlMillis }?.sample
      }
    }
    return result
  }

  private suspend fun load(point: GeoPoint, key: String, e: Epoch, sharePoint: Boolean = false): RadarSample {
    currentCoroutineContext().ensureActive()
    var immediate: RadarSample? = null
    var task: Deferred<RadarSample>? = null
    publish(e) {
      val now = clock()
      cache.entries.removeAll { now - it.value.loadedAt !in 0..inputTtlMillis }
      immediate = (cache[key] ?: cache.entries.lastOrNull { it.value.point == point && (sharePoint || it.key.startsWith("radar:")) }?.value)?.sample
      if (immediate == null) {
        task = pending[key]?.task ?: pending.entries.firstOrNull { it.value.point == point && (sharePoint || it.key.startsWith("radar:")) }?.value?.task
        if (task == null && pending.size < maxEntries) {
          latestLoad.keys.retainAll(pending.values.map { it.point }.toSet() + cache.values.map { it.point }.toSet())
          val serial = ++loadSerial
          latestLoad[point] = serial
          val created = scope.async(start = CoroutineStart.LAZY) {
            try {
              // The application-owned job must retain the caller's originating refresh epoch.
              // A new coroutine must not renew stale work after a wipe in a nested HTTP/tile load.
              val result = withContext(e.origin ?: EmptyCoroutineContext) {
                check(e)
                try {
                  withTimeoutOrNull(loadTimeoutMillis) { radarLoader(point.latitude, point.longitude) }
                    ?: RadarSample.Unavailable(TIMED_OUT)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { RadarSample.Unavailable(LOAD_FAILED) }
              }
              currentCoroutineContext().ensureActive()
              check(e)
              if (result.gaveNoAnswer) lastGood(point, e)?.let { return@async it }
              publicationMutex.withLock {
                // A newer request supersedes older in-flight work for persistence only;
                // its original caller still receives its own correctly matched assessment.
                val latest = publish(e) { latestLoad[point] == serial }
                if (latest) {
                  radarCache?.put(point, result, e.disk!!)
                  publish(e) {
                    if (latestLoad[point] == serial) {
                      cache.entries.removeAll { it.value.point == point }
                      if (result is RadarSample.Ok) {
                        cache[key] = Cached(point, result, clock())
                        while (cache.size > maxEntries) cache.remove(cache.keys.first())
                      }
                      if (radarCache == null) localUpdates.value++
                    }
                  }
                }
              }
              result
            } finally {
              withContext(NonCancellable) { mutex.withLock { if (generation == e.clear && memoryWipe == e.wipe) pending.remove(key) } }
            }
          }
          pending[key] = Pending(point, created)
          task = created
        }
      }
    }
    task?.start()
    return immediate ?: if (task != null) {
      withTimeoutOrNull(loadTimeoutMillis) { task!!.await() } ?: lastGood(point, e) ?: RadarSample.Unavailable(TIMED_OUT)
    } else RadarSample.Unavailable("assessment-capacity")
  }

  /** Vero se si e' smesso di aspettare: diverso dal radar che risponde «non disponibile», che vale piu' di una lettura di prima. */
  private val RadarSample.gaveNoAnswer: Boolean
    get() = this is RadarSample.Unavailable && (reason == TIMED_OUT || reason == LOAD_FAILED)

  /** L'ultima lettura buona di questo posto, finche' il suo fotogramma vale ancora: due secondi di rete lenta non la cancellano. */
  private suspend fun lastGood(point: GeoPoint, e: Epoch): RadarSample? =
    radarCache?.read(point, e.disk!!)?.takeIf { (it as? RadarSample.Ok)?.reading?.isUsableAt(clock()) == true }

  /** No guard acquisition here: safe inside the parent's shared wipe callback. */
  suspend fun clear(): Unit = mutex.withLock {
    generation++
    pending.values.forEach { it.task.cancel(CancellationException("Assessment invalidated")) }
    pending.clear(); cache.clear(); latestLoad.clear()
    radarCache?.clear()
    if (radarCache == null) localUpdates.value++
  }

  private companion object {
    const val TIMED_OUT = "assessment-timeout"
    const val LOAD_FAILED = "assessment-load-failed"
  }
}
