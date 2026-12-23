package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.graphics.Color
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-2 · «Cielo vivo»: le uniform dello shader si calcolano in Kotlin, con funzioni pure. Lo shader fa solo il
 * disegno, quindi tutto cio' che decide «quanto», «da dove» e «di che colore» si prova qui, senza un pixel.
 */
class LiveSkyUniformsTest {

  // --------------------------------------------------------------------------------------------- il vento

  @Test
  fun `il vettore del vento segue u = -v sin(dir) e w = -v cos(dir)`() {
    // 36 km/h = 10 m/s. Da nord (0°): soffia verso sud, nessuna componente est-ovest.
    val north = LiveSkyWindPolicy.of(speedKmh = 36.0, gustKmh = null, directionFromDegrees = 0.0)
    assertEquals(0f, north.eastwardMs, 1e-4f)
    assertEquals(-10f, north.northwardMs, 1e-4f)
    // Da ovest (270°): soffia verso est, u positivo.
    val west = LiveSkyWindPolicy.of(36.0, null, 270.0)
    assertEquals(10f, west.eastwardMs, 1e-4f)
    assertEquals(0f, west.northwardMs, 1e-4f)
    // Da sud-ovest (225°): verso nord-est, tutte e due positive e uguali.
    val southWest = LiveSkyWindPolicy.of(36.0, null, 225.0)
    assertEquals(10f / kotlin.math.sqrt(2f), southWest.eastwardMs, 1e-3f)
    assertEquals(10f / kotlin.math.sqrt(2f), southWest.northwardMs, 1e-3f)
  }

  @Test
  fun `la pioggia pende col vento vero, con l'est a sinistra come l'alba della scena`() {
    // 7,2 km/h da ovest = 2 m/s verso est: sulla tela l'est e' a sinistra, quindi la goccia va a sinistra.
    val light = LiveSkyWindPolicy.of(7.2, null, 270.0)
    assertEquals(-2f / LiveSkyWindPolicy.RAIN_FALL_MS, light.rainSlant, 1e-4f)
    assertTrue(light.cloudDrift < 0f)
    // Da est: verso destra.
    val east = LiveSkyWindPolicy.of(7.2, null, 90.0)
    assertTrue(east.rainSlant > 0f)
    assertTrue(east.cloudDrift > 0f)
    // La neve cade piano: lo stesso vento la porta molto piu' di traverso.
    assertTrue(abs(east.snowSlant) > abs(east.rainSlant))
  }

  @Test
  fun `una burrasca non mette la pioggia in orizzontale e non fa correre le nuvole`() {
    val gale = LiveSkyWindPolicy.of(120.0, 160.0, 90.0)
    assertEquals(LiveSkyWindPolicy.MAX_RAIN_SLANT, gale.rainSlant, 1e-6f)
    assertEquals(LiveSkyWindPolicy.MAX_SNOW_SLANT, gale.snowSlant, 1e-6f)
    assertEquals(LiveSkyWindPolicy.MAX_DRIFT, gale.cloudDrift, 1e-6f)
    val galeFromWest = LiveSkyWindPolicy.of(120.0, 160.0, 270.0)
    assertEquals(-LiveSkyWindPolicy.MAX_RAIN_SLANT, galeFromWest.rainSlant, 1e-6f)
    assertEquals(-LiveSkyWindPolicy.MAX_DRIFT, galeFromWest.cloudDrift, 1e-6f)
  }

  @Test
  fun `le raffiche valgono quanto superano il vento medio`() {
    assertEquals(0f, LiveSkyWindPolicy.of(20.0, null, 180.0).gust, 0f)
    assertEquals(0f, LiveSkyWindPolicy.of(20.0, 15.0, 180.0).gust, 0f)
    assertEquals(5f / 30f, LiveSkyWindPolicy.of(20.0, 25.0, 180.0).gust, 1e-4f)
    assertEquals(1f, LiveSkyWindPolicy.of(20.0, 60.0, 180.0).gust, 0f)
  }

  @Test
  fun `senza direzione o con numeri rotti il vento non inventa una pendenza`() {
    val noDirection = LiveSkyWindPolicy.of(30.0, 50.0, null)
    assertEquals(0f, noDirection.rainSlant, 0f)
    assertEquals(0f, noDirection.snowSlant, 0f)
    assertEquals(LiveSkyWindPolicy.DEFAULT_DRIFT, noDirection.cloudDrift, 0f)
    assertTrue(noDirection.gust > 0f)
    assertEquals(LiveSkyWind.Calm, LiveSkyWindPolicy.of(null, null, null))
    assertEquals(LiveSkyWind.Calm, LiveSkyWindPolicy.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NaN))
    assertEquals(LiveSkyWind.Calm, LiveSkyWindPolicy.of(-5.0, null, 90.0))
  }

  // ----------------------------------------------------------------------------------------- la precipitazione

  @Test
  fun `il sereno non piove e la pioggia ha l'intensita' del suo tipo`() {
    assertEquals(LiveSkyPrecipitation.None, LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.CLEAR)))
    assertEquals(LiveSkyPrecipitation.None, LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.CLOUDY)))
    val drizzle = LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.DRIZZLE))
    val rain = LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.RAIN))
    val heavy = LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.HEAVY_RAIN))
    val storm = LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.THUNDERSTORM))
    assertTrue(drizzle.intensity > 0f)
    assertTrue(rain.intensity > drizzle.intensity)
    assertTrue(heavy.intensity > rain.intensity)
    assertTrue(storm.intensity >= heavy.intensity)
    assertTrue(storm.intensity <= 1f)
    listOf(drizzle, rain, heavy, storm).forEach { assertEquals(0f, it.snow, 0f) }
  }

  @Test
  fun `neve e nevischio dicono quanta neve c'e' nella precipitazione`() {
    assertEquals(1f, LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.SNOW)).snow, 0f)
    assertEquals(1f, LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.HEAVY_SNOW)).snow, 0f)
    assertEquals(0.5f, LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.SLEET)).snow, 0f)
    assertTrue(
      LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.HEAVY_SNOW)).intensity >
        LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.SNOW)).intensity,
    )
  }

  @Test
  fun `un codice di pioggia non fa piovere adesso se la valutazione dice asciutto`() {
    val dry = sky(WeatherKind.RAIN).copy(assessmentKnown = true, precipitation = PrecipitationState.DRY)
    assertEquals(LiveSkyPrecipitation.None, LiveSkyPrecipitationPolicy.forScene(dry))
  }

  @Test
  fun `la forza della precipitazione dell'evidenza scala le gocce come fa il Canvas`() {
    val full = LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.RAIN))
    val faint = LiveSkyPrecipitationPolicy.forScene(
      sky(WeatherKind.RAIN).copy(atmosphere = SkyAtmosphere(precipitationStrength = 0.25f)),
    )
    assertEquals(full.intensity * 0.25f, faint.intensity, 1e-5f)
    val none = LiveSkyPrecipitationPolicy.forScene(sky(WeatherKind.RAIN).copy(atmosphere = SkyAtmosphere()))
    assertEquals(0f, none.intensity, 0f)
  }

  // --------------------------------------------------------------------------------------------- la luce

  @Test
  fun `il sole alto illumina pieno e bianco dalla sua posizione`() {
    val body = CelestialBody(CelestialBody.Kind.SUN, x = 0.5f, y = 0.12f, illuminated = 1f, waxing = true, altitudeDegrees = 55.0)
    val light = LiveSkyLighting.of(body, sunAltitudeDegrees = 55.0, sunAzimuthDegrees = 180.0, latitude = 43.8)
    assertEquals(0.5f, light.x, 0f)
    assertEquals(0.12f, light.y, 0f)
    assertEquals(1f, light.power, 1e-6f)
    assertEquals(SkyPalette.SunGlowHigh, light.tint)
  }

  @Test
  fun `il sole al tramonto e' piu' debole e piu' caldo`() {
    val body = CelestialBody(CelestialBody.Kind.SUN, x = 0.86f, y = 0.44f, illuminated = 1f, waxing = true, altitudeDegrees = 2.0)
    val high = LiveSkyLighting.of(body.copy(altitudeDegrees = 55.0), 55.0, 250.0, 43.8)
    val low = LiveSkyLighting.of(body, 2.0, 255.0, 43.8)
    assertTrue(low.power in 0.1f..0.8f)
    assertTrue(low.tint.red - low.tint.blue > high.tint.red - high.tint.blue)
  }

  @Test
  fun `col sole appena sotto l'orizzonte la luce arriva da sotto e accende le pance`() {
    val dusk = LiveSkyLighting.of(body = null, sunAltitudeDegrees = -4.0, sunAzimuthDegrees = 262.0, latitude = 43.8)
    assertTrue("da sotto le nuvole: ${dusk.y}", dusk.y > 0.5f)
    assertTrue("a ovest, quindi a destra: ${dusk.x}", dusk.x > 0.5f)
    assertTrue(dusk.power > 0f && dusk.power < 0.5f)
    assertEquals(SkyPalette.SunGlowLow, dusk.tint)
    val dawn = LiveSkyLighting.of(body = null, sunAltitudeDegrees = -4.0, sunAzimuthDegrees = 95.0, latitude = 43.8)
    assertTrue("a est, quindi a sinistra: ${dawn.x}", dawn.x < 0.5f)
  }

  @Test
  fun `di notte resta al piu' la luna, fredda e debole`() {
    val moon = CelestialBody(CelestialBody.Kind.MOON, x = 0.3f, y = 0.2f, illuminated = 1f, waxing = true, altitudeDegrees = 40.0)
    val lit = LiveSkyLighting.of(moon, sunAltitudeDegrees = -30.0, sunAzimuthDegrees = 0.0, latitude = 43.8)
    assertTrue(lit.power > 0f && lit.power <= LiveSkyLighting.MOON_MAX_POWER)
    assertEquals(SkyPalette.MoonHalo, lit.tint)
    assertEquals(0.3f, lit.x, 0f)
    val dark = LiveSkyLighting.of(null, -30.0, 0.0, 43.8)
    assertEquals(0f, dark.power, 0f)
  }

  @Test
  fun `l'azimut dice se il sole sta oltre le nuvole o alle spalle di chi guarda`() {
    // Nell'emisfero nord la scena guarda a sud: il sole di mezzogiorno sta di fronte, in controluce.
    val noon = LiveSkyLighting.of(null, 30.0, 180.0, 43.8)
    assertTrue(noon.backlight > 0.5f)
    // Una mattina d'estate il sole sorge a nord-est: alle spalle, le nuvole sono illuminate in faccia.
    val summerMorning = LiveSkyLighting.of(null, 10.0, 60.0, 43.8)
    assertTrue(summerMorning.backlight < 0f)
    // Nell'emisfero sud la scena guarda a nord.
    val sydneyNoon = LiveSkyLighting.of(null, 50.0, 0.0, -33.9)
    assertTrue(sydneyNoon.backlight > 0.5f)
    // Senza azimut o senza latitudine nessuna ipotesi.
    assertEquals(0f, LiveSkyLighting.of(null, 30.0, null, 43.8).backlight, 0f)
    assertEquals(0f, LiveSkyLighting.of(null, 30.0, 180.0, null).backlight, 0f)
  }

  // --------------------------------------------------------------------------------------------- la tinta

  @Test
  fun `la tinta delle nuvole viene dai crepuscoli continui di SkyPalette`() {
    val state = sky(WeatherKind.PARTLY_CLOUDY).copy(sunAltitudeDegrees = -1.0, solarMorning = false)
    val palette = SkyPalette.sky(state)
    val tint = LiveSkyTinting.of(palette, state.forRendering(), LiveSkyPrecipitation.None)
    assertEquals(palette.cloudColor, tint.cloudLit)
    assertEquals(palette.cloudShadow, tint.cloudShadow)
    assertEquals(palette.hazeColor, tint.haze)
  }

  @Test
  fun `nebbia e pioggia forte velano, il sereno no`() {
    fun haze(kind: WeatherKind): Float {
      val state = sky(kind)
      return LiveSkyTinting.of(SkyPalette.sky(state), state.forRendering(), LiveSkyPrecipitationPolicy.forScene(state)).hazeAmount
    }
    assertEquals(0f, haze(WeatherKind.CLEAR), 0f)
    assertTrue(haze(WeatherKind.HEAVY_RAIN) > 0f)
    assertTrue(haze(WeatherKind.FOG) > haze(WeatherKind.HEAVY_RAIN))
    assertTrue(haze(WeatherKind.FOG) <= 1f)
  }

  @Test
  fun `la foschia dell'aria umida e' gia' nel gradiente, lo shader non la rivela sopra la testata`() {
    val misty = sky(WeatherKind.PARTLY_CLOUDY).copy(atmosphere = SkyAtmosphere(cloudCoverage = 0.5f, haze = 0.8f))
    val tint = LiveSkyTinting.of(SkyPalette.sky(misty), misty.forRendering(), LiveSkyPrecipitation.None)
    assertEquals(0f, tint.hazeAmount, 0f)
  }

  @Test
  fun `il velo sotto la testata cresce con la luminanza delle nuvole e non tocca quelle scure`() {
    val day = sky(WeatherKind.PARTLY_CLOUDY).copy(sunAltitudeDegrees = 40.0)
    val night = sky(WeatherKind.PARTLY_CLOUDY).copy(sunAltitudeDegrees = -30.0)
    val dayTint = LiveSkyTinting.of(SkyPalette.sky(day), day.forRendering(), LiveSkyPrecipitation.None)
    val nightTint = LiveSkyTinting.of(SkyPalette.sky(night), night.forRendering(), LiveSkyPrecipitation.None)
    assertTrue(dayTint.headerVeil > 0f)
    assertEquals(0f, nightTint.headerVeil, 0f)
  }

  // ------------------------------------------------------------------------------------------- le uniform

  @Test
  fun `il sereno non ha nuvole ne' gocce e non chiede fotogrammi`() {
    val uniforms = uniforms(sky(WeatherKind.CLEAR))
    assertEquals(0f, uniforms.cover, 0f)
    assertEquals(0f, uniforms.precipitation, 0f)
    assertFalse(uniforms.hasMotion)
    assertFalse(uniforms(sky(WeatherKind.FOG)).cover > 0f)
  }

  @Test
  fun `la copertura cresce col cielo e la pioggia porta il suo banco di nuvole`() {
    val partly = uniforms(sky(WeatherKind.PARTLY_CLOUDY, cover = 40.0))
    val cloudy = uniforms(sky(WeatherKind.CLOUDY, cover = 95.0))
    val rain = uniforms(sky(WeatherKind.RAIN, cover = 30.0))
    assertTrue(partly.cover > 0f)
    assertTrue(cloudy.cover > partly.cover)
    assertTrue(rain.cover >= LiveSkyUniforms.WET_COVER_FLOOR)
    assertTrue(rain.precipitation > 0f)
    assertTrue(rain.hasMotion)
    assertTrue(partly.hasMotion)
  }

  /** Simbolo e copertura vengono anche da due fonti: il cielo disegna il simbolo, e dove vanno d'accordo non cambia niente. */
  @Test
  fun `la copertura disegnata non passa quella che il simbolo ammette`() {
    fun measured(kind: WeatherKind, cover: Double) = sky(kind, cover = cover).copy(
      atmosphere = SkyAtmospherePolicy.derive(SkyAtmosphereInput(1L, SkyAtmosphereSample(1L, 1L, cloudCoverPercent = cover, relativeHumidityPercent = 85.0))),
    )
    for ((kind, most) in listOf(WeatherKind.CLEAR to 20.0, WeatherKind.MOSTLY_CLEAR to 50.0, WeatherKind.PARTLY_CLOUDY to 80.0)) for (known in listOf(true, false)) {
      for (cover in listOf(0.0, most / 2, most)) measured(kind, cover).copy(assessmentKnown = known).let { assertEquals("$kind al $cover%", it, it.forRendering()) }
      val full = measured(kind, most).copy(assessmentKnown = known)
      for (cover in listOf(most + 5, 100.0)) {
        val drawn = measured(kind, cover).copy(assessmentKnown = known)
        // Lo stesso cielo per tutti e due i disegni, della Home, dei widget e dell'orologio.
        assertEquals("$kind al $cover%", SkyPalette.sky(full).stops, SkyPalette.sky(drawn).stops)
        assertEquals("$kind al $cover%", SkyPalette.sky(full).atmosphere!!.cloudDepth, SkyPalette.sky(drawn).atmosphere!!.cloudDepth, 1e-4f)
        assertEquals("$kind al $cover%", uniforms(full).cover, uniforms(drawn).cover, 1e-4f)
        assertEquals("$kind al $cover%, senza atmosfera", SkyPalette.sky(full.copy(atmosphere = null)), SkyPalette.sky(drawn.copy(atmosphere = null)))
      }
    }
    for (kind in listOf(WeatherKind.CLOUDY, WeatherKind.RAIN, WeatherKind.SNOW, WeatherKind.FOG)) assertEquals(100.0, measured(kind, 100.0).forRendering().cloudCoverPercent!!, 0.0)
  }

  /** Il parzialmente nuvoloso arriva all'80%, ma le sue nuvole restano nuvole: da li' in su lo shader farebbe una coltre. */
  @Test
  fun `un cielo aperto non si chiude`() {
    for (kind in listOf(WeatherKind.MOSTLY_CLEAR, WeatherKind.PARTLY_CLOUDY)) for (cover in 0..100 step 10) {
      val drawn = uniforms(sky(kind, cover = cover.toDouble())).cover
      assertEquals("$kind al $cover%", 0f, LiveSkyUniforms.closed(drawn), 0f)
    }
    assertTrue(LiveSkyUniforms.closed(uniforms(sky(WeatherKind.CLOUDY, cover = 80.0)).cover) > 0.2f)
  }

  /** Il varco del sole c'e' gia' quando arrivano le prime nuvole: aprendosi insieme a loro, a meta' il disco era a pezzi. */
  @Test
  fun `da sereno a poche nuvole il varco e' sempre aperto`() {
    val sun = CelestialBody(CelestialBody.Kind.SUN, 0.5f, 0.3f, 1f, true, 40.0)
    fun of(kind: WeatherKind) = sky(kind).let { LiveSkyUniforms.of(SkyPalette.sky(it), it, sun, 180.0, LiveSkyWind.Calm, SceneQuality.FULL) }
    for (kind in listOf(WeatherKind.MOSTLY_CLEAR, WeatherKind.PARTLY_CLOUDY)) for (t in 0..10) assertEquals(1f, LiveSkyUniforms.lerp(of(WeatherKind.CLEAR), of(kind), t / 10f).gap, 0f)
    assertEquals(0f, of(WeatherKind.CLOUDY).gap, 0f)
  }

  @Test
  fun `la qualita' del budget decide ottave e piani`() {
    val full = uniforms(sky(WeatherKind.RAIN), SceneQuality.FULL)
    val reduced = uniforms(sky(WeatherKind.RAIN), SceneQuality.REDUCED)
    val still = uniforms(sky(WeatherKind.RAIN), SceneQuality.STATIC)
    assertEquals(5f, full.detail, 0f)
    assertEquals(3f, full.layers, 0f)
    assertEquals(3f, reduced.detail, 0f)
    assertEquals(2f, reduced.layers, 0f)
    assertEquals(reduced.detail, still.detail, 0f)
    assertEquals(reduced.layers, still.layers, 0f)
  }

  @Test
  fun `il vento passa nelle uniform, e senza vento noto resta la deriva del Canvas`() {
    val windy = LiveSkyWindPolicy.of(30.0, 55.0, 90.0)
    val u = uniforms(sky(WeatherKind.RAIN), wind = windy)
    assertEquals(windy.rainSlant, u.rainSlant, 0f)
    assertEquals(windy.snowSlant, u.snowSlant, 0f)
    assertEquals(windy.gust, u.gust, 0f)
    assertEquals(windy.cloudDrift, u.cloudDrift, 0f)
    val calm = uniforms(
      sky(WeatherKind.CLOUDY).copy(atmosphere = SkyAtmosphere(cloudCoverage = 0.9f, windSpeedFactor = 2f)),
    )
    assertEquals(LiveSkyWindPolicy.DEFAULT_DRIFT * 2f, calm.cloudDrift, 1e-6f)
  }

  @Test
  fun `un vento misurato a zero e' calma anche se le componenti valgono meno zero`() {
    // -v*sin(0) con v = 0 da' -0.0f: per equals di una data class e' diverso da 0.0f, per il cielo no.
    val zero = LiveSkyWindPolicy.of(0.0, null, 0.0)
    assertTrue(zero.isCalm)
    assertTrue(LiveSkyWind.Calm.isCalm)
    assertFalse(LiveSkyWindPolicy.of(20.0, null, 90.0).isCalm)
    val u = uniforms(
      sky(WeatherKind.CLOUDY).copy(atmosphere = SkyAtmosphere(cloudCoverage = 0.9f, windSpeedFactor = 2f)),
      wind = zero,
    )
    assertEquals(LiveSkyWindPolicy.DEFAULT_DRIFT * 2f, u.cloudDrift, 1e-6f)
  }

  @Test
  fun `numeri rotti in ingresso non arrivano allo shader`() {
    // La tavolozza arriva sana da SkyPalette; lo stato che le uniform leggono da sole e' rotto ovunque si puo'.
    val broken = sky(WeatherKind.RAIN, cover = Double.NaN).copy(
      atmosphere = SkyAtmosphere(cloudCoverage = Float.NaN, cloudDepth = Float.POSITIVE_INFINITY, precipitationStrength = Float.NaN),
      sunAltitudeDegrees = Double.NaN,
      latitude = Double.NaN,
    )
    val u = LiveSkyUniforms.of(
      sky = SkyPalette.sky(sky(WeatherKind.RAIN)),
      state = broken,
      body = null,
      sunAzimuthDegrees = Double.NaN,
      wind = LiveSkyWindPolicy.of(Double.NaN, Double.NaN, Double.NaN),
      quality = SceneQuality.FULL,
    )
    listOf(u.cover, u.cloudDepth, u.cloudDrift, u.precipitation, u.snow, u.rainSlant, u.snowSlant, u.gust,
      u.lightX, u.lightY, u.backlight, u.lightPower, u.hazeAmount, u.headerVeil).forEach {
      assertTrue("$it", it.isFinite())
    }
  }

  @Test
  fun `l'interpolazione delle uniform va dritta da un cielo all'altro`() {
    val a = uniforms(sky(WeatherKind.CLEAR))
    val b = uniforms(sky(WeatherKind.HEAVY_SNOW, cover = 100.0), wind = LiveSkyWindPolicy.of(40.0, 70.0, 90.0))
    assertEquals(a, LiveSkyUniforms.lerp(a, b, 0f))
    assertEquals(b, LiveSkyUniforms.lerp(a, b, 1f))
    val mid = LiveSkyUniforms.lerp(a, b, 0.5f)
    assertEquals((a.cover + b.cover) / 2f, mid.cover, 1e-6f)
    assertEquals((a.precipitation + b.precipitation) / 2f, mid.precipitation, 1e-6f)
    assertEquals((a.snow + b.snow) / 2f, mid.snow, 1e-6f)
    assertEquals((a.rainSlant + b.rainSlant) / 2f, mid.rainSlant, 1e-6f)
    assertEquals((a.cloudLit.red + b.cloudLit.red) / 2f, mid.cloudLit.red, 0.01f)
    // Fuori da 0..1 si resta agli estremi.
    assertEquals(b, LiveSkyUniforms.lerp(a, b, 3f))
    assertEquals(a, LiveSkyUniforms.lerp(a, b, -1f))
  }

  // ------------------------------------------------------------------------------------------- aiuti

  private fun sky(kind: WeatherKind, cover: Double? = null) = SkyState(
    phase = DayPhase.DAY,
    kind = kind,
    cloudCoverPercent = cover,
  )

  private fun uniforms(
    state: SkyState,
    quality: SceneQuality = SceneQuality.FULL,
    wind: LiveSkyWind = LiveSkyWind.Calm,
    body: CelestialBody? = CelestialBody(CelestialBody.Kind.SUN, 0.6f, 0.2f, 1f, true, 40.0),
  ): LiveSkyUniforms {
    val rendered = state.forRendering()
    return LiveSkyUniforms.of(
      sky = SkyPalette.sky(rendered),
      state = rendered,
      body = body,
      sunAzimuthDegrees = 200.0,
      wind = wind,
      quality = quality,
    )
  }

  @Suppress("unused")
  private fun Color.luma(): Float = LiveSkyTinting.luminance(this)
}
