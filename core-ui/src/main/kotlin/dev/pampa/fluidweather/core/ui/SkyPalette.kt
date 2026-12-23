package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.util.lerp
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlin.math.sqrt

/**
 * I colori del cielo: la funzione pura dietro la scena. Fase del giorno -> gradiente base;
 * condizione e copertura -> quanto il cielo si incupisce (o si sbianca, per neve e nebbia).
 * Tutto qui dentro e' collaudabile senza un pixel.
 *
 * Il gradiente ha **cinque fermate**, non tre: un cielo vero non e' una rampa lineare. Lo zenit e'
 * saturo e scuro, a meta' si apre, e verso l'orizzonte si sbianca in una fascia di foschia che al
 * tramonto diventa la striscia calda. Con tre fermate quella fascia non esisteva, e il gradiente
 * si vedeva a bande.
 */
object SkyPalette {

  data class Sky(
    /** Le fermate del gradiente, dall'alto (0) all'orizzonte (1). */
    val stops: List<Pair<Float, Color>>,
    /** Zenit, meta' cielo, orizzonte: le tre tinte rappresentative, per chi ne vuole tre. */
    val gradient: List<Color>,
    /** 0 = niente stelle; sale solo di notte e con cielo pulito. */
    val starAlpha: Float,
    /** La faccia illuminata delle nuvole. */
    val cloudColor: Color,
    /** La pancia delle nuvole, in ombra. */
    val cloudShadow: Color,
    /** La foschia: nebbia, veli di pioggia, aria umida all'orizzonte. */
    val hazeColor: Color,
    /** Quanto e' cupo il cielo (0 sereno, 1 piombo): guida anche l'alert del contrasto. */
    val gloom: Float,
    /** Quanto neve e nebbia sbiancano tutto. */
    val whiteout: Float,
    val phase: DayPhase,
    /** Internal optical controls, absent for legacy callers. */
    val atmosphere: SkyAtmosphere? = null,
  )

  /**
   * Il disco del sole quando e' alto: bianco appena caldo. Non giallo — il giallo e' il colore
   * del sole in un disegno per bambini, non di quello che si guarda a mezzogiorno.
   */
  val SunCoreHigh: Color = Color(0xFFFFFBEE)
  val SunGlowHigh: Color = Color(0xFFFFE6A8)

  /** Il disco e la luce del sole basso sull'orizzonte: arancio pieno, e la luce diventa rossastra. */
  val SunCoreLow: Color = Color(0xFFFFC479)
  val SunGlowLow: Color = Color(0xFFFF7B2E)

  /** Il disco della luna: freddo, appena azzurrato, mai bianco puro (che sembra un buco). */
  val MoonColor: Color = Color(0xFFF1F3FA)
  val MoonLimb: Color = Color(0xFFC4CBDC)
  val MoonMaria: Color = Color(0xFF8E97AD)
  val MoonHalo: Color = Color(0xFFCAD5F2)

  /** Il cielo di [state], con le nuvole del suo tempo: le stesse per la Home, i widget e l'orologio. */
  fun sky(state: SkyState): Sky {
    val rendered = state.forRendering()
    return weathered(air(rendered), LiveSkyPrecipitationPolicy.forScene(rendered))
  }

  /**
   * La pioggia porta nuvole d'ardesia, sempre piu' scure fino al temporale, la neve nuvole chiare: con le stesse forme, coperto,
   * neve, pioggia e temporale si distinguono a colpo d'occhio. Di notte il chiaro resta quello della notte.
   */
  private fun weathered(sky: Sky, fall: LiveSkyPrecipitation): Sky {
    if (fall.intensity <= 0f) return sky
    fun slate(color: Color, amount: Float) = Color(
      color.red * lerp(1f, 0.50f, amount), color.green * lerp(1f, 0.54f, amount), color.blue * lerp(1f, 0.62f, amount), color.alpha,
    )
    val pale = fall.whiteness * (1.2f * sqrt(sky.cloudColor.luminance())).coerceAtMost(1f)
    val lit = lerp(slate(sky.cloudColor, fall.storm), Color.White, pale * 0.55f)
    return sky.copy(
      cloudColor = lit,
      cloudShadow = lerp(slate(sky.cloudShadow, fall.storm * 0.6f), lit, pale * 0.45f),
      hazeColor = lerp(slate(sky.hazeColor, fall.storm), Color.White, pale * 0.3f),
    )
  }

  /** Atmospheric depth follows present shared evidence, using the existing paint pass. */
  private fun air(rendered: SkyState): Sky {
    val sunAlt = rendered.sunAltitudeDegrees?.takeIf { it.isFinite() }
    val morning = rendered.solarMorning ?: (rendered.phase == DayPhase.DAWN)
    val base = if (sunAlt != null) {
      atAltitude(sunAlt, rendered.kind, rendered.cloudCoverPercent, morning = morning)
    } else {
      sky(rendered.phase, rendered.kind, rendered.cloudCoverPercent)
    }
    rendered.atmosphere?.boundedForPainting()?.let { a ->
      // Coverage is area; depth is optical thickness. Thin stratus can cover the sky without
      // turning it into a thunderhead. Snow/fog retain the existing whitening semantics.
      val density = a.cloudCoverage * a.cloudDepth
      val shade = (density * a.cloudDarkness * 0.85f).coerceIn(0f, 1f)
      val frame = if (sunAlt != null) sampleSolarFrame(sunAlt, morning) else discreteFrame(rendered.phase)
      val clear = if (sunAlt != null) {
        atAltitude(sunAlt, WeatherKind.CLEAR, 0.0, morning = morning)
      } else {
        sky(rendered.phase, WeatherKind.CLEAR, 0.0)
      }
      val stops = clear.stops.map { (at, color) ->
        val overcast = lerp(frame.neutral, frame.underside, shade * (1f - at * 0.45f))
        // A closed ceiling removes blue skylight even when its clouds are optically thin.
        // Geometry stays high; this broad light field makes overcast read as overcast.
        val closure = ((a.cloudCoverage - 0.55f) / 0.4f).coerceIn(0f, 1f)
        val mix = maxOf(a.cloudCoverage * (0.32f + a.cloudDepth * 0.68f), closure * 0.9f)
        val air = lerp(color, overcast, mix.coerceIn(0f, 1f))
        at to lerp(air, base.hazeColor, (a.haze * at * at * 0.65f + base.whiteout * 0.5f).coerceIn(0f, 1f))
      }
      return base.copy(
        stops = stops,
        gradient = listOf(stops[0].second, stops[2].second, stops[4].second),
        cloudColor = lerp(frame.litCloud, frame.neutral, a.diffuseLight * 0.55f + shade * 0.25f),
        cloudShadow = lerp(frame.shadowCloud, frame.underside, a.cloudDarkness * a.cloudDepth),
        starAlpha = clear.starAlpha * (1f - a.cloudCoverage) * (1f - a.haze),
        gloom = (density * 0.45f + shade * 0.55f).coerceIn(0f, 1f),
        atmosphere = a,
      )
    }
    if (!rendered.assessmentKnown) return base
    return when (rendered.precipitation) {
      dev.pampa.fluidweather.core.model.PrecipitationState.WET -> base.copy(
        cloudShadow = lerp(base.cloudShadow, base.gradient.first(), 0.16f),
        hazeColor = lerp(base.hazeColor, base.cloudColor, 0.18f),
      )
      null, dev.pampa.fluidweather.core.model.PrecipitationState.UNAVAILABLE,
      dev.pampa.fluidweather.core.model.PrecipitationState.UNCERTAIN -> base.copy(
        cloudColor = lerp(base.cloudColor, base.hazeColor, 0.18f),
        cloudShadow = lerp(base.cloudShadow, base.hazeColor, 0.12f),
      )
      else -> base
    }
  }

  /**
   * Rampa crepuscolare continua in funzione dell'altezza solare vera ([altitudeDegrees]):
   * - <= -12°: notte astronomica piena;
   * - -6°: ora blu (blu cobalto allo zenit, riflesso violaceo all'orizzonte, prime stelle);
   * - -1°: cintura di Venere / apice crepuscolo (rosa-corallo all'alba, ambra-indaco al tramonto);
   * - +5°: ora d'oro (azzurro profondo allo zenit, foschia dorata calda all'orizzonte);
   * - >= +16°: cielo diurno pieno.
   */
  fun atAltitude(
    altitudeDegrees: Double,
    kind: WeatherKind? = null,
    cloudCoverPercent: Double? = null,
    morning: Boolean = false,
  ): Sky {
    val safeAlt = if (altitudeDegrees.isFinite()) altitudeDegrees else 16.0
    val frame = sampleSolarFrame(safeAlt, morning)
    val phase = when {
      safeAlt < -6.0 -> DayPhase.NIGHT
      safeAlt < 4.0 -> if (morning) DayPhase.DAWN else DayPhase.DUSK
      else -> DayPhase.DAY
    }
    return buildSky(frame, phase, kind, cloudCoverPercent)
  }

  fun sky(phase: DayPhase, kind: WeatherKind?, cloudCoverPercent: Double?): Sky =
    buildSky(discreteFrame(phase), phase, kind, cloudCoverPercent)

  private fun buildSky(
    frame: SkyFrameColors,
    phase: DayPhase,
    kind: WeatherKind?,
    cloudCoverPercent: Double?,
  ): Sky {
    val gloom = gloomOf(kind, cloudCoverPercent)
    val whiteout = whiteoutOf(kind)

    // Un cielo coperto e' piu' chiaro verso l'orizzonte che allo zenit: la coltre e' illuminata
    // di taglio. La rampa base va gia' in quella direzione, e la cupezza la conserva.
    val stops = frame.stops.map { (at, color) ->
      val darkened = lerp(color, frame.gloomTone, gloom * 0.9f)
      at to lerp(darkened, frame.whiteTone, whiteout)
    }

    val clearness = 1f - gloom
    val maxStarAlpha = ((clearness - 0.45f) * 1.6f).coerceIn(0f, 0.7f)
    return Sky(
      stops = stops,
      gradient = listOf(stops[0].second, stops[2].second, stops[4].second),
      // Sopra ~55% di cupezza le stelle spariscono del tutto; sul crepuscolo compaiono con continuita'.
      starAlpha = maxStarAlpha * frame.starFactor,
      cloudColor = lerp(frame.litCloud, frame.litCloudGloomy, gloom),
      cloudShadow = lerp(frame.shadowCloud, frame.shadowCloudGloomy, gloom),
      hazeColor = lerp(frame.haze, frame.whiteTone, whiteout * 0.5f),
      gloom = gloom,
      whiteout = whiteout,
      phase = phase,
    )
  }

  private data class SkyFrameColors(
    val stops: List<Pair<Float, Color>>,
    val gloomTone: Color,
    val whiteTone: Color,
    val neutral: Color,
    val underside: Color,
    val litCloud: Color,
    val litCloudGloomy: Color,
    val shadowCloud: Color,
    val shadowCloudGloomy: Color,
    val haze: Color,
    val starFactor: Float,
  )

  private fun lerpFrame(a: SkyFrameColors, b: SkyFrameColors, t: Float): SkyFrameColors {
    val f = t.coerceIn(0f, 1f)
    return SkyFrameColors(
      stops = a.stops.indices.map { i -> a.stops[i].first to lerp(a.stops[i].second, b.stops[i].second, f) },
      gloomTone = lerp(a.gloomTone, b.gloomTone, f),
      whiteTone = lerp(a.whiteTone, b.whiteTone, f),
      neutral = lerp(a.neutral, b.neutral, f),
      underside = lerp(a.underside, b.underside, f),
      litCloud = lerp(a.litCloud, b.litCloud, f),
      litCloudGloomy = lerp(a.litCloudGloomy, b.litCloudGloomy, f),
      shadowCloud = lerp(a.shadowCloud, b.shadowCloud, f),
      shadowCloudGloomy = lerp(a.shadowCloudGloomy, b.shadowCloudGloomy, f),
      haze = lerp(a.haze, b.haze, f),
      starFactor = a.starFactor + (b.starFactor - a.starFactor) * f,
    )
  }

  private fun discreteFrame(phase: DayPhase): SkyFrameColors = SkyFrameColors(
    stops = baseStops(phase),
    gloomTone = when (phase) {
      DayPhase.DAY -> Color(0xFF4B5563)
      DayPhase.DAWN, DayPhase.DUSK -> Color(0xFF3B3F4C)
      DayPhase.NIGHT -> Color(0xFF0E1119)
    },
    whiteTone = when (phase) {
      DayPhase.DAY -> Color(0xFFC3CBD4)
      DayPhase.DAWN, DayPhase.DUSK -> Color(0xFF9A9AA6)
      DayPhase.NIGHT -> Color(0xFF2A2F3D)
    },
    neutral = when (phase) {
      DayPhase.DAY -> Color(0xFFBAC5D0)
      DayPhase.DAWN, DayPhase.DUSK -> Color(0xFF9C929B)
      DayPhase.NIGHT -> Color(0xFF202A3B)
    },
    underside = when (phase) {
      DayPhase.DAY -> Color(0xFF414D5D)
      DayPhase.DAWN, DayPhase.DUSK -> Color(0xFF494556)
      DayPhase.NIGHT -> Color(0xFF0C1220)
    },
    litCloud = litCloud(phase),
    litCloudGloomy = litCloudGloomy(phase),
    shadowCloud = shadowCloud(phase),
    shadowCloudGloomy = shadowCloudGloomy(phase),
    haze = haze(phase),
    starFactor = if (phase == DayPhase.NIGHT) 1f else 0f,
  )

  private val blueHourFrame = SkyFrameColors(
    stops = listOf(
      0f to Color(0xFF0A1230),
      0.3f to Color(0xFF1A2B5E),
      0.6f to Color(0xFF334C82),
      0.85f to Color(0xFF5A6894),
      1f to Color(0xFF8B7A90),
    ),
    gloomTone = Color(0xFF1E2434),
    whiteTone = Color(0xFF555E73),
    neutral = Color(0xFF4B566E),
    underside = Color(0xFF1C2334),
    litCloud = Color(0xFF7D8CAE),
    litCloudGloomy = Color(0xFF424B60),
    shadowCloud = Color(0xFF343F5B),
    shadowCloudGloomy = Color(0xFF1C2333),
    haze = Color(0xFF7A7A93),
    starFactor = 0.42f,
  )

  private val goldenHourFrame = SkyFrameColors(
    stops = listOf(
      0f to Color(0xFF1C4E9E),
      0.3f to Color(0xFF3B71BC),
      0.6f to Color(0xFF7FA0CC),
      0.85f to Color(0xFFDFB88E),
      1f to Color(0xFFF3D19E),
    ),
    gloomTone = Color(0xFF464B58),
    whiteTone = Color(0xFFB5B8C0),
    neutral = Color(0xFFB0B3BC),
    underside = Color(0xFF454958),
    litCloud = Color(0xFFFFEFE0),
    litCloudGloomy = Color(0xFF9698A4),
    shadowCloud = Color(0xFF8C869E),
    shadowCloudGloomy = Color(0xFF4C5060),
    haze = Color(0xFFE0CBB8),
    starFactor = 0f,
  )

  private fun sampleSolarFrame(altitudeDegrees: Double, morning: Boolean): SkyFrameColors {
    val night = discreteFrame(DayPhase.NIGHT)
    val twilight = discreteFrame(if (morning) DayPhase.DAWN else DayPhase.DUSK)
    val day = discreteFrame(DayPhase.DAY)
    return when {
      altitudeDegrees <= -12.0 -> night
      altitudeDegrees <= -6.0 -> lerpFrame(night, blueHourFrame, ((altitudeDegrees + 12.0) / 6.0).toFloat())
      altitudeDegrees <= -1.0 -> lerpFrame(blueHourFrame, twilight, ((altitudeDegrees + 6.0) / 5.0).toFloat())
      altitudeDegrees <= 5.0 -> lerpFrame(twilight, goldenHourFrame, ((altitudeDegrees + 1.0) / 6.0).toFloat())
      altitudeDegrees < 16.0 -> lerpFrame(goldenHourFrame, day, ((altitudeDegrees - 5.0) / 11.0).toFloat())
      else -> day
    }
  }

  /**
   * Le rampe base. Tarate sull'occhio, non su una formula: cielo, non poster.
   *
   * Le fermate sono a 0, 0,3, 0,6, 0,85 e 1: la foschia dell'orizzonte occupa l'ultimo quindici
   * per cento e non di piu', perche' la home ci appoggia sopra le tessere e un orizzonte
   * troppo alto finirebbe dietro il vetro.
   */
  private fun baseStops(phase: DayPhase): List<Pair<Float, Color>> = when (phase) {
    DayPhase.DAY -> listOf(
      0f to Color(0xFF1D5CBF),
      0.3f to Color(0xFF3B7DD4),
      0.6f to Color(0xFF6DA3E3),
      0.85f to Color(0xFFA6C8EE),
      1f to Color(0xFFCBDDF1),
    )
    DayPhase.DAWN -> listOf(
      0f to Color(0xFF262A5E),
      0.3f to Color(0xFF574A85),
      0.6f to Color(0xFFB0737F),
      0.85f to Color(0xFFE59560),
      1f to Color(0xFFF5C27C),
    )
    DayPhase.DUSK -> listOf(
      0f to Color(0xFF1C2151),
      0.3f to Color(0xFF4A3D73),
      0.6f to Color(0xFF945A6C),
      0.85f to Color(0xFFD56E40),
      1f to Color(0xFFEF9E58),
    )
    DayPhase.NIGHT -> listOf(
      0f to Color(0xFF04060E),
      0.3f to Color(0xFF090F22),
      0.6f to Color(0xFF101A35),
      0.85f to Color(0xFF1A2746),
      1f to Color(0xFF26354F),
    )
  }

  /**
   * Quanto la condizione incupisce il cielo. La copertura nuvolosa pesa fino a 0,65; i fenomeni
   * spingono oltre: un temporale e' buio anche quando il satellite dice 80%.
   */
  private fun gloomOf(kind: WeatherKind?, cloudCoverPercent: Double?): Float {
    val cover = ((cloudCoverPercent ?: defaultCover(kind)) / 100.0 * 0.65).toFloat()
    val kindFloor = when (kind) {
      WeatherKind.THUNDERSTORM -> 0.9f
      WeatherKind.HEAVY_RAIN -> 0.8f
      WeatherKind.RAIN, WeatherKind.SLEET -> 0.65f
      WeatherKind.DRIZZLE -> 0.55f
      WeatherKind.HEAVY_SNOW, WeatherKind.SNOW -> 0.4f
      WeatherKind.FOG -> 0.4f
      WeatherKind.CLOUDY -> 0.55f
      WeatherKind.PARTLY_CLOUDY -> 0.25f
      WeatherKind.MOSTLY_CLEAR -> 0.1f
      else -> 0f
    }
    return maxOf(cover, kindFloor).coerceIn(0f, 1f)
  }

  /** Neve e nebbia non anneriscono: sbiancano. */
  private fun whiteoutOf(kind: WeatherKind?): Float = when (kind) {
    WeatherKind.HEAVY_SNOW -> 0.55f
    WeatherKind.SNOW -> 0.4f
    WeatherKind.FOG -> 0.7f
    WeatherKind.SLEET -> 0.2f
    else -> 0f
  }

  fun defaultCover(kind: WeatherKind?): Double = when (kind) {
    WeatherKind.CLEAR -> 5.0
    WeatherKind.MOSTLY_CLEAR -> 20.0
    WeatherKind.PARTLY_CLOUDY -> 45.0
    WeatherKind.CLOUDY, WeatherKind.FOG -> 90.0
    null -> 30.0
    else -> 85.0
  }

  /**
   * La copertura piu' alta che il simbolo ammette, in percento: le soglie con cui Open-Meteo, la fonte principale, lo sceglie. Null:
   * nessun limite.
   */
  fun mostCover(kind: WeatherKind?): Double? = when (kind) {
    WeatherKind.CLEAR -> 20.0
    WeatherKind.MOSTLY_CLEAR -> 50.0
    WeatherKind.PARTLY_CLOUDY -> 80.0
    else -> null
  }

  private fun litCloud(phase: DayPhase): Color = when (phase) {
    DayPhase.DAY -> Color(0xFFFFFFFF)
    DayPhase.DAWN -> Color(0xFFFFDCC4)
    DayPhase.DUSK -> Color(0xFFF8CDB2)
    DayPhase.NIGHT -> Color(0xFF2C3450)
  }

  private fun litCloudGloomy(phase: DayPhase): Color = when (phase) {
    DayPhase.DAY -> Color(0xFF9CA7B5)
    DayPhase.DAWN, DayPhase.DUSK -> Color(0xFF8A8894)
    DayPhase.NIGHT -> Color(0xFF181D2C)
  }

  private fun shadowCloud(phase: DayPhase): Color = when (phase) {
    DayPhase.DAY -> Color(0xFF8DA0B8)
    DayPhase.DAWN -> Color(0xFF8C7690)
    DayPhase.DUSK -> Color(0xFF7A6684)
    DayPhase.NIGHT -> Color(0xFF12172A)
  }

  private fun shadowCloudGloomy(phase: DayPhase): Color = when (phase) {
    DayPhase.DAY -> Color(0xFF4F5A68)
    DayPhase.DAWN, DayPhase.DUSK -> Color(0xFF474A58)
    DayPhase.NIGHT -> Color(0xFF0A0D16)
  }

  private fun haze(phase: DayPhase): Color = when (phase) {
    DayPhase.DAY -> Color(0xFFD7DEE6)
    DayPhase.DAWN -> Color(0xFFD9C4BD)
    DayPhase.DUSK -> Color(0xFFCDB3B0)
    DayPhase.NIGHT -> Color(0xFF3A4256)
  }
}

/** Defensive rendering boundary; never promotes missing values into observations. */
internal fun SkyAtmosphere.boundedForPainting(): SkyAtmosphere {
  fun unit(v: Float) = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
  return copy(
    cloudDepth = unit(cloudDepth), cloudCoverage = unit(cloudCoverage),
    cloudDarkness = unit(cloudDarkness), diffuseLight = unit(diffuseLight), haze = unit(haze),
    windSpeedFactor = if (windSpeedFactor.isFinite()) windSpeedFactor.coerceIn(0.25f, 2f) else 1f,
    precipitationStrength = unit(precipitationStrength), storminess = unit(storminess),
  )
}
