package dev.pampa.fluidweather.core.ui

import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidThermal
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.MoonEphemeris
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.WeatherKind
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-2 · La politica di animazione del cielo vivo (fps dal budget, fermo col movimento ridotto, niente lavoro
 * quando la Home non si vede), la scelta fra shader e Canvas, e «Il cielo nel tempo»: quale cielo per l'istante t.
 */
class LiveSkyMotionAndTimelineTest {

  // ------------------------------------------------------------------------------------------- il passo

  @Test
  fun `il cielo vivo segue il budget 30, 20, 15 fps e poi si ferma`() {
    val auto = AppearanceSettings(autoGlass = true, reduceOnPowerSave = true)
    fun fps(conditions: FluidConditions, decorative: Boolean = true): Int {
      val budget = SceneBudgetPolicy.resolve(auto, GlassLevel.FULL, conditions, decorativeMotionAllowed = decorative)
      val interval = LiveSkyMotion.frameIntervalMillis(
        quality = budget.quality,
        budgetIntervalMillis = budget.frameIntervalMillis,
        decorativeMotion = decorative,
        running = true,
        resumed = true,
        hasMotion = true,
      )
      return if (interval <= 0L) 0 else (1000L / interval).toInt()
    }
    assertEquals(30, fps(FluidConditions(known = true)))
    assertEquals(20, fps(FluidConditions(thermal = FluidThermal.Fair, known = true)))
    assertEquals(14, fps(FluidConditions(thermal = FluidThermal.Serious, known = true))) // 67 ms: 14,9 fotogrammi
    assertEquals(14, fps(FluidConditions(powerSave = true, known = true)))
    assertEquals(0, fps(FluidConditions(thermal = FluidThermal.Critical, known = true)))
    assertEquals(0, fps(FluidConditions(known = true), decorative = false))
  }

  @Test
  fun `il ciclo dorme fra due fotogrammi e ne disegna gli stessi`() {
    for (hertz in listOf(60, 90, 120)) for (step in listOf(33L, 50L, 67L)) {
      val vsync = 1_000_000_000L / hertz
      fun frames(sleeps: Boolean): Pair<List<Long>, Int> = runBlocking {
        var clock = 0L
        var asked = 0
        val drawn = mutableListOf<Long>()
        val beat = LiveSkyMotion.Beat()
        repeat(40) {
          drawn += LiveSkyMotion.nextFrame(drawn.lastOrNull() ?: 0L, step * 1_000_000L,
            // Un risveglio arriva sempre un po' tardi.
            sleep = { if (sleeps) clock += it * 1_000_000L + 400_000L },
            frame = { draw -> asked++; clock = (clock / vsync + 1) * vsync; draw(clock) }, beat = beat)
        }
        drawn to asked
      }
      val (every, allAsked) = frames(sleeps = false)
      val (some, asked) = frames(sleeps = true)
      assertEquals("$hertz Hz, $step ms", every, some)
      assertTrue("$hertz Hz, $step ms: $asked richieste contro $allAsked", asked <= 2 * some.size && asked < allAsked)
    }
  }

  @Test
  fun `il cielo e le icone si disegnano negli stessi fotogrammi`() = runBlocking {
    for (hertz in listOf(60, 90, 120)) {
      val vsync = 1_000_000_000L / hertz
      var clock = 0L
      val beat = LiveSkyMotion.Beat()
      suspend fun loop(drawn: MutableList<Long>) {
        while (true) drawn += LiveSkyMotion.nextFrame(drawn.lastOrNull() ?: 0L, 33_000_000L,
          sleep = { millis -> val until = clock + millis * 1_000_000L; while (clock < until) yield() },
          frame = { draw -> val next = (clock / vsync + 1) * vsync; while (clock < next) yield(); draw(next) },
          beat = beat)
      }
      val sky = mutableListOf<Long>()
      val icons = mutableListOf<Long>()
      val skyLoop = launch { loop(sky) }
      var iconLoop: Job? = null
      // Il tempo passa un millisecondo alla volta; le icone partono dopo, a meta' del passo del cielo.
      repeat(2_000) { millis ->
        clock += 1_000_000L
        if (millis == 20) iconLoop = launch { loop(icons) }
        repeat(4) { yield() }
      }
      skyLoop.cancel()
      iconLoop!!.cancel()
      val last = (sky + icons).filter { it > clock - 1_000_000_000L }.toSet()
      assertTrue("$hertz Hz: ${last.size} fotogrammi al secondo", last.size in 28..31)
      assertEquals("$hertz Hz", sky.filter { it in last }, icons.filter { it in last })
    }
  }

  /** La perla di Aria respira a trenta con un orologio suo, da un vsync qualunque. */
  @Test
  fun `il battito va insieme a chi disegna gia' al suo passo`() = runBlocking {
    for (hertz in listOf(60, 90, 120)) for (late in 0 until hertz / 30) {
      val vsync = 1_000_000_000L / hertz
      var clock = 0L
      val beat = LiveSkyMotion.Beat()
      val sky = mutableListOf<Long>()
      val pearl = (0L..100L).map { (it * (hertz / 30) + late) * vsync }.toSet()
      val loop = launch {
        while (true) sky += LiveSkyMotion.nextFrame(sky.lastOrNull() ?: 0L, 33_000_000L,
          sleep = { millis -> val until = clock + millis * 1_000_000L; while (clock < until) yield() },
          frame = { draw -> val next = (clock / vsync + 1) * vsync; while (clock < next) yield(); draw(next) }, beat = beat)
      }
      var seen = 0L
      repeat(3_000) {
        clock += 1_000_000L
        repeat(4) { yield() }
        // La finestra disegna alla fine del vsync, e l'ora che dice e' al millisecondo.
        val now = clock / vsync * vsync
        if (now != seen && (now in pearl || now == sky.lastOrNull())) beat.drawn(now / 1_000_000L * 1_000_000L)
        seen = now
      }
      loop.cancel()
      val last = sky.filter { it > 1_000_000_000L }
      val alone = last.count { it !in pearl }
      assertTrue("$hertz Hz, $late vsync dopo: $alone fotogrammi in piu' su ${last.size}", alone <= 1)
      assertTrue("$hertz Hz, $late vsync dopo: ${last.size} in due secondi", last.size >= 56)
    }
  }

  @Test
  fun `chi scorre disegna a ogni vsync e il cielo tiene il suo passo`() = runBlocking {
    val vsync = 1_000_000_000L / 60
    var clock = 0L
    val beat = LiveSkyMotion.Beat()
    val sky = mutableListOf<Long>()
    repeat(60) {
      sky += LiveSkyMotion.nextFrame(sky.lastOrNull() ?: 0L, 33_000_000L, sleep = {},
        frame = { draw -> clock += vsync; draw(clock).also { beat.drawn(clock) } }, beat = beat)
    }
    val steps = sky.zipWithNext { a, b -> (b - a) / vsync }
    assertTrue("$steps", steps.count { it != 2L } <= 2)
  }

  @Test
  fun `chi ha un passo piu' lungo disegna lo stesso, coi fotogrammi dell'altro`() = runBlocking {
    val vsync = 1_000_000_000L / 60
    var clock = 0L
    val beat = LiveSkyMotion.Beat()
    suspend fun loop(step: Long, drawn: MutableList<Long>) {
      while (true) drawn += LiveSkyMotion.nextFrame(drawn.lastOrNull() ?: 0L, step * 1_000_000L,
        sleep = { millis -> val until = clock + millis * 1_000_000L; while (clock < until) yield() },
        frame = { draw -> val next = (clock / vsync + 1) * vsync; while (clock < next) yield(); draw(next) }, beat = beat)
    }
    val slow = mutableListOf<Long>()
    val fast = mutableListOf<Long>()
    val loops = listOf(launch { loop(67L, slow) }, launch { loop(33L, fast) })
    repeat(3_000) {
      clock += 1_000_000L
      repeat(4) { yield() }
    }
    loops.forEach(Job::cancel)
    assertTrue("67 ms: ${slow.size} fotogrammi in 3 secondi", slow.size >= 30)
    assertTrue("33 ms: ${fast.size} fotogrammi in 3 secondi", fast.size in 80..92)
    assertTrue("il lento non ne aggiunge: ${slow - fast.toSet()}", (slow - fast.toSet()).size <= 1)
  }

  @Test
  fun `il passo e' quello del budget quando tutto lo permette`() {
    assertEquals(33L, interval())
    assertEquals(50L, interval(budget = 50L))
    assertEquals(67L, interval(quality = SceneQuality.REDUCED, budget = 67L))
  }

  @Test
  fun `fotogramma fisso col movimento ridotto, a scena ferma, coperta, in pausa o senza niente che si muova`() {
    assertEquals(0L, interval(decorative = false))
    assertEquals(0L, interval(quality = SceneQuality.STATIC))
    assertEquals(0L, interval(budget = 0L))
    assertEquals(0L, interval(running = false))
    assertEquals(0L, interval(resumed = false))
    assertEquals(0L, interval(hasMotion = false))
  }

  @Test
  fun `un passo sotto i 16 ms non passa, il cielo non insegue i 120 Hz`() {
    assertEquals(LiveSkyMotion.MIN_FRAME_MILLIS, interval(budget = 4L))
  }

  // ------------------------------------------------------------------------------------- le transizioni

  @Test
  fun `lo scrub ritinge subito, il rilascio torna morbido, il meteo cambia con calma`() {
    assertEquals(SkyTransition.SCRUB, LiveSkyMotion.transition(previewing = true, wasPreviewing = false))
    assertEquals(SkyTransition.SCRUB, LiveSkyMotion.transition(previewing = true, wasPreviewing = true))
    assertEquals(SkyTransition.RELEASE, LiveSkyMotion.transition(previewing = false, wasPreviewing = true))
    assertEquals(SkyTransition.WEATHER, LiveSkyMotion.transition(previewing = false, wasPreviewing = false))
    val scrub = LiveSkyMotion.transitionMillis(SkyTransition.SCRUB, animated = true)
    val release = LiveSkyMotion.transitionMillis(SkyTransition.RELEASE, animated = true)
    val weather = LiveSkyMotion.transitionMillis(SkyTransition.WEATHER, animated = true)
    assertTrue(scrub in 1..250)
    assertTrue(release in 600..1000)
    assertEquals(1200, weather)
  }

  @Test
  fun `col movimento ridotto o la scena ferma ogni passaggio e' istantaneo`() {
    for (transition in SkyTransition.entries) {
      assertEquals(0, LiveSkyMotion.transitionMillis(transition, animated = false))
    }
  }

  @Test
  fun `scrub e rilascio si animano anche a scena in pausa, il meteo solo a scena viva, mai col movimento ridotto`() {
    fun animated(t: SkyTransition, scene: Boolean, quality: SceneQuality = SceneQuality.FULL, decorative: Boolean = true, resumed: Boolean = true) =
      LiveSkyMotion.transitionAnimated(t, sceneAnimated = scene, quality = quality, decorativeMotion = decorative, resumed = resumed)
    // Il meteo che cambia resta com'era: si dissolve solo se la scena e' viva.
    assertTrue(animated(SkyTransition.WEATHER, scene = true))
    assertEquals(false, animated(SkyTransition.WEATHER, scene = false))
    // Lo scrub e il ritorno ad adesso si vedono anche con la griglia scorsa (cielo in pausa) ...
    assertTrue(animated(SkyTransition.SCRUB, scene = false))
    assertTrue(animated(SkyTransition.RELEASE, scene = false))
    // ... ma mai col movimento ridotto, a scena ferma per il budget o fuori dal ciclo di vita.
    for (t in SkyTransition.entries) {
      assertEquals(false, animated(t, scene = true, decorative = false))
      assertEquals(false, animated(t, scene = true, quality = SceneQuality.STATIC))
      assertEquals(false, animated(t, scene = true, resumed = false))
    }
  }

  // ------------------------------------------------------------------------------------------- l'orologio

  @Test
  fun `il tempo dello shader gira su un periodo fisso e non perde precisione`() {
    assertEquals(0f, LiveSkyClock.shaderSeconds(0f), 0f)
    assertEquals(12.5f, LiveSkyClock.shaderSeconds(12.5f), 1e-6f)
    assertEquals(5f, LiveSkyClock.shaderSeconds(LiveSkyClock.PERIOD_SECONDS + 5f), 1e-3f)
    val late = LiveSkyClock.shaderSeconds(36_000f + 7f) // dieci ore di cielo
    assertTrue(late >= 0f && late < LiveSkyClock.PERIOD_SECONDS)
    assertEquals(7f, late, 0.01f)
    assertEquals(0f, LiveSkyClock.shaderSeconds(Float.NaN), 0f)
    assertEquals(0f, LiveSkyClock.shaderSeconds(-3f), 0f)
  }

  @Test
  fun `la deriva delle nuvole si integra, cosi' un vento nuovo non le fa saltare`() {
    val clock = LiveSkyClock()
    assertEquals(0f, clock.cloudShift(seconds = 10f, drift = 0.01f), 0f) // il primo fotogramma fissa l'origine
    assertEquals(0.01f, clock.cloudShift(seconds = 11f, drift = 0.01f), 1e-6f)
    // Il vento cambia: la posizione resta dov'era e da li' riparte con la velocita' nuova.
    assertEquals(0.01f, clock.cloudShift(seconds = 11f, drift = -0.02f), 1e-6f)
    assertEquals(-0.01f, clock.cloudShift(seconds = 12f, drift = -0.02f), 1e-6f)
    // Un fotogramma fermo (movimento ridotto) o un salto all'indietro non spostano niente.
    assertEquals(-0.01f, clock.cloudShift(seconds = 12f, drift = 0.5f), 1e-6f)
    assertEquals(-0.01f, clock.cloudShift(seconds = 4f, drift = 0.5f), 1e-6f)
    // Dopo una pausa lunga il tempo riparte senza recuperare la strada persa.
    assertEquals(-0.01f, clock.cloudShift(seconds = 4f + 30f, drift = 0.5f), 1e-6f)
    assertTrue(clock.cloudShift(seconds = 34.1f, drift = 0.5f) > -0.01f)
  }

  // ---------------------------------------------------------------------------------- shader o Canvas

  @Test
  fun `senza shader resta il Canvas, e il Canvas resta anche dove il cielo vivo non e' chiesto`() {
    assertEquals(SkyRenderPath.SHADER, LiveSkyRenderPath.choose(liveSky = true, shaderAvailable = true))
    assertEquals(SkyRenderPath.CANVAS, LiveSkyRenderPath.choose(liveSky = true, shaderAvailable = false))
    assertEquals(SkyRenderPath.CANVAS, LiveSkyRenderPath.choose(liveSky = false, shaderAvailable = true))
    assertEquals(SkyRenderPath.CANVAS, LiveSkyRenderPath.choose(liveSky = false, shaderAvailable = false))
  }

  @Test
  fun `dopo un errore del cielo vivo resta il Canvas, per sempre`() {
    assertEquals(SkyRenderPath.CANVAS, LiveSkyRenderPath.choose(liveSky = true, shaderAvailable = true, failed = true))
    assertEquals(SkyRenderPath.SHADER, LiveSkyRenderPath.choose(liveSky = true, shaderAvailable = true, failed = false))
  }

  @Test
  fun `durante la dissolvenza verso il sereno la pioggia che sfuma continua a cadere`() {
    // Il cielo d'arrivo e' fermo, ma quello di partenza si muoveva e il passaggio e' in corso: il ciclo resta acceso.
    assertTrue(LiveSkyMotion.needsMotion(targetHasMotion = false, fromHasMotion = true, transitioning = true))
    // Finito il passaggio, il sereno torna un fotogramma solo.
    assertEquals(false, LiveSkyMotion.needsMotion(targetHasMotion = false, fromHasMotion = true, transitioning = false))
    assertEquals(false, LiveSkyMotion.needsMotion(targetHasMotion = false, fromHasMotion = false, transitioning = true))
    assertTrue(LiveSkyMotion.needsMotion(targetHasMotion = true, fromHasMotion = false, transitioning = false))
  }

  // ---------------------------------------------------------------------------- il cielo nel tempo

  private val zone = ZoneId.of("Europe/Rome")
  private val lat = 43.83
  private val lon = 11.2

  /** 2024-03-20T12:00:00Z: equinozio. Sesto Fiorentino: alba ~05:05 UTC, tramonto ~17:15 UTC. */
  private val noon = 1_710_936_000_000L
  private val hour = 3_600_000L

  private fun fused(
    at: Long,
    kind: WeatherKind?,
    cloud: Double? = null,
    rain: Double? = null,
    temperature: Double? = null,
    wind: Double? = null,
    gust: Double? = null,
    direction: Double? = null,
  ): FusedHour {
    fun v(value: Double) = FusedValue(value, listOf(Contribution("test", 1.0, value)))
    val values = buildMap {
      cloud?.let { put(FusionVariables.CLOUD_COVER, v(it)) }
      rain?.let { put(FusionVariables.PRECIPITATION, v(it)) }
      temperature?.let { put(FusionVariables.TEMPERATURE, v(it)) }
      wind?.let { put(FusionVariables.WIND_SPEED, v(it)) }
      gust?.let { put(FusionVariables.WIND_GUST, v(it)) }
    }
    return FusedHour(at, values, kind, windDirectionDeg = direction)
  }

  @Test
  fun `il cielo di un'ora prende sole, copertura, pioggia e vento di quell'ora`() {
    val evening = noon + 5 * hour + 30 * 60_000L // 17:30Z, poco dopo il tramonto
    val hours = listOf(
      fused(noon, WeatherKind.CLEAR, cloud = 5.0, rain = 0.0, temperature = 18.0, wind = 5.0, direction = 180.0),
      fused(evening, WeatherKind.RAIN, cloud = 95.0, rain = 4.0, temperature = 12.0, wind = 30.0, gust = 55.0, direction = 270.0),
    )
    val moment = LiveSkyTimeline.at(evening, hours, lat, lon, zone)!!
    assertEquals(evening, moment.atMillis)
    val state = moment.state
    assertEquals(SolarEphemeris.elevationDegrees(evening, lat, lon), state.sunAltitudeDegrees!!, 1e-9)
    assertEquals(false, state.solarMorning)
    assertEquals(DayPhase.DUSK, state.phase)
    assertEquals(WeatherKind.RAIN, state.kind)
    assertEquals(95.0, state.cloudCoverPercent!!, 0.0)
    assertEquals(PrecipitationState.WET, state.precipitation)
    assertTrue(state.assessmentKnown)
    assertTrue(state.atmosphere!!.precipitationStrength > 0f)
    assertTrue(state.atmosphere!!.cloudCoverage > 0.9f)
    assertEquals(LiveSkyWindPolicy.of(30.0, 55.0, 270.0), moment.wind)
    // Lo stesso stato, passato alle uniform, fa piovere.
    assertTrue(LiveSkyPrecipitationPolicy.forScene(state).intensity > 0f)
  }

  @Test
  fun `a mezzogiorno sereno il sole e' alto e non piove`() {
    val hours = listOf(fused(noon, WeatherKind.CLEAR, cloud = 3.0, rain = 0.0, temperature = 18.0))
    val state = LiveSkyTimeline.at(noon, hours, lat, lon, zone)!!.state
    assertTrue(state.sunAltitudeDegrees!! > 40.0)
    assertEquals(DayPhase.DAY, state.phase)
    assertEquals(PrecipitationState.DRY, state.precipitation)
    assertEquals(LiveSkyPrecipitation.None, LiveSkyPrecipitationPolicy.forScene(state))
  }

  @Test
  fun `un codice di pioggia con zero millimetri resta nuvoloso e i millimetri senza codice diventano pioggia o neve`() {
    val dryCode = LiveSkyTimeline.at(noon, listOf(fused(noon, WeatherKind.RAIN, cloud = 90.0, rain = 0.0)), lat, lon, zone)!!
    assertEquals(WeatherKind.CLOUDY, dryCode.state.kind)
    assertEquals(PrecipitationState.DRY, dryCode.state.precipitation)
    val warm = LiveSkyTimeline.at(noon, listOf(fused(noon, WeatherKind.CLOUDY, cloud = 90.0, rain = 2.0, temperature = 9.0)), lat, lon, zone)!!
    assertEquals(WeatherKind.RAIN, warm.state.kind)
    val cold = LiveSkyTimeline.at(noon, listOf(fused(noon, null, cloud = 90.0, rain = 2.0, temperature = -1.0)), lat, lon, zone)!!
    assertEquals(WeatherKind.SNOW, cold.state.kind)
    val nearZero = LiveSkyTimeline.at(noon, listOf(fused(noon, WeatherKind.CLOUDY, cloud = 90.0, rain = 2.0, temperature = 1.5)), lat, lon, zone)!!
    assertEquals(WeatherKind.SLEET, nearZero.state.kind)
    // Un codice di neve resta neve: il modello lo sa meglio della nostra soglia.
    val snowCode = LiveSkyTimeline.at(noon, listOf(fused(noon, WeatherKind.HEAVY_SNOW, cloud = 100.0, rain = 3.0, temperature = 2.5)), lat, lon, zone)!!
    assertEquals(WeatherKind.HEAVY_SNOW, snowCode.state.kind)
  }

  @Test
  fun `un istante senza un'ora fusa vicina non inventa un cielo`() {
    val hours = listOf(fused(noon, WeatherKind.CLEAR))
    assertNull(LiveSkyTimeline.at(noon + 3 * hour, hours, lat, lon, zone))
    assertNull(LiveSkyTimeline.at(noon, emptyList(), lat, lon, zone))
    assertNotNull(LiveSkyTimeline.at(noon + 20 * 60_000L, hours, lat, lon, zone))
  }

  @Test
  fun `senza coordinate la fase la dice l'orologio della zona`() {
    val hours = listOf(fused(noon, WeatherKind.CLEAR), fused(noon + 11 * hour, WeatherKind.CLEAR))
    val day = LiveSkyTimeline.at(noon, hours, null, null, zone)!!.state
    assertEquals(DayPhase.DAY, day.phase)
    assertNull(day.sunAltitudeDegrees)
    val night = LiveSkyTimeline.at(noon + 11 * hour, hours, null, null, zone)!!.state // 00:00 a Roma
    assertEquals(DayPhase.NIGHT, night.phase)
  }

  @Test
  fun `il sorgere della luna si calcola una volta per giorno, anche con lo scrub che passa per ventiquattro ore`() {
    var moonDays = 0
    val days = CelestialDays { day, zone, la, lo -> moonDays++; MoonEphemeris.riseSet(day, zone, la, lo) }
    for (h in 0 until 24) {
      val t = noon - 12 * hour + h * hour
      assertEquals(Celestial.at(t, lat, lon, zone), Celestial.at(t, lat, lon, zone, days))
    }
    // Ventiquattro ore toccano al massimo due giorni locali: due conti, non ventiquattro.
    assertTrue("luna $moonDays", moonDays in 1..2)
  }

  @Test
  fun `il vento di adesso viene dall'ora fusa piu' vicina, altrimenti calma`() {
    val hours = listOf(
      fused(noon, WeatherKind.CLEAR, wind = 20.0, gust = 40.0, direction = 90.0),
      fused(noon + hour, WeatherKind.CLEAR, wind = 50.0, direction = 270.0),
    )
    assertEquals(LiveSkyWindPolicy.of(20.0, 40.0, 90.0), LiveSkyTimeline.windNow(hours, noon + 10 * 60_000L))
    assertEquals(LiveSkyWindPolicy.of(50.0, null, 270.0), LiveSkyTimeline.windNow(hours, noon + 50 * 60_000L))
    assertEquals(LiveSkyWind.Calm, LiveSkyTimeline.windNow(hours, noon + 5 * hour))
    assertEquals(LiveSkyWind.Calm, LiveSkyTimeline.windNow(emptyList(), noon))
  }

  @Test
  fun `lo scrub sceglie l'ora sotto il dito, con due dita la seconda, al rilascio niente`() {
    val times = listOf(noon, noon + hour, noon + 2 * hour, noon + 3 * hour)
    assertEquals(noon + hour, LiveSkyTimeline.scrubbedInstant(1..1, times))
    assertEquals(noon + 3 * hour, LiveSkyTimeline.scrubbedInstant(0..3, times))
    assertNull(LiveSkyTimeline.scrubbedInstant(null, times))
    assertNull(LiveSkyTimeline.scrubbedInstant(7..7, times))
    assertNull(LiveSkyTimeline.scrubbedInstant(-1..-1, times))
    assertNull(LiveSkyTimeline.scrubbedInstant(0..0, emptyList()))
  }

  private fun interval(
    quality: SceneQuality = SceneQuality.FULL,
    budget: Long = 33L,
    decorative: Boolean = true,
    running: Boolean = true,
    resumed: Boolean = true,
    hasMotion: Boolean = true,
  ): Long = LiveSkyMotion.frameIntervalMillis(quality, budget, decorative, running, resumed, hasMotion)
}
