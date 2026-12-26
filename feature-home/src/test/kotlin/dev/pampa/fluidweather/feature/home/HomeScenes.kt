package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.nowcast.cleaning.AltitudeSource
import dev.pampa.fluidweather.nowcast.cleaning.CleanPoint
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.nowcast.cleaning.FilteredPoint
import dev.pampa.fluidweather.nowcast.tide.TidalSummary
import dev.pampa.fluidweather.nowcast.tide.TideSource
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.Factor
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking

/** Una Home piena di dati lunghi, ferma alle 14:20 di martedi' 22 dicembre 2026. */
internal object HomeScenes {
  val zone: ZoneId = ZoneId.of("Europe/Rome")
  val now: Long = LocalDateTime.of(2026, 12, 22, 14, 20).atZone(zone).toInstant().toEpochMilli()
  private const val HOUR = 3_600_000L
  private val midnight = now - now.mod(24 * HOUR) - HOUR

  private val kinds = listOf(
    WeatherKind.THUNDERSTORM, WeatherKind.PARTLY_CLOUDY, WeatherKind.HEAVY_SNOW, WeatherKind.CLOUDY, WeatherKind.HEAVY_RAIN,
    WeatherKind.MOSTLY_CLEAR, WeatherKind.FOG, WeatherKind.SLEET, WeatherKind.CLEAR,
  )

  /** Dieci giorni: gelo e pioggia forte, coi numeri a due e tre cifre. */
  val hours: List<FusedHour> = (-24 until 240).map { h ->
    val day = Math.floorDiv(h, 24)
    val hour = Math.floorMod(h, 24)
    val wet = day % 2 == 0 && hour in 15..20
    fun value(v: Double, spread: Double = 0.0) = FusedValue(v, listOf(
      Contribution("open-meteo", 0.4, v - spread), Contribution("met-norway", 0.3, v), Contribution("openweathermap", 0.3, v + spread),
    ))
    FusedHour(
      midnight + h * HOUR,
      mapOf(
        FusionVariables.TEMPERATURE to value(-6.0 + day + 9 * sin((hour - 8) * PI / 12), 1.4),
        FusionVariables.PRECIP_PROBABILITY to value(if (wet) 100.0 else if (hour in 10..14) 35.0 else 4.0),
        FusionVariables.PRECIPITATION to value(if (wet) 12.4 else 0.0, if (wet) 2.0 else 0.0),
        FusionVariables.WIND_SPEED to value(if (wet) 112.0 else 14.0),
        FusionVariables.WIND_GUST to value(if (wet) 138.0 else 31.0),
        FusionVariables.HUMIDITY to value(if (wet) 100.0 else 87.0),
        FusionVariables.DEW_POINT to value(-11.0),
        FusionVariables.VISIBILITY to value(24_000.0 - 400 * hour),
        FusionVariables.UV_INDEX to value(if (hour in 9..15) 2.0 else 0.0),
        FusionVariables.PRESSURE_MSL to value(1024.0 + 5 * sin(h * PI / 30)),
        FusionVariables.CLOUD_COVER to value(60.0),
      ),
      if (wet) WeatherKind.THUNDERSTORM else kinds[Math.floorMod(day * 3 + hour / 6, kinds.size)],
      windDirectionDeg = 202.5,
    )
  }

  private val place = Place(id = 7, name = "Castellammare di Stabia", region = "Campania", latitude = 40.7, longitude = 14.48, zoneId = zone.id)
  private val model = WeatherEvidence("open-meteo", WeatherEvidenceType.MODEL, precipitationState = PrecipitationState.DRY,
    sourceTimestampMillis = now - 40 * 60_000L, downloadedAtMillis = now - 9 * 60_000L)

  private fun routine(name: String, from: Int, to: Int, state: PrecipitationState): RoutineWindowAssessment {
    val interval = WeatherInterval(midnight + from * HOUR, midnight + to * HOUR)
    return RoutineWindowAssessment(
      RoutineOccurrence(
        RoutineWindow(name, name, DayOfWeek.entries.toSet(), LocalTime.of(from, 0), LocalTime.of(to, 0)), interval,
        ResolvedWeatherZone(zone, WeatherZoneSource.PLACE),
      ),
      now, state, coveredMillis = (to - from) * HOUR, rainAmountMm = 3.0, maxProbabilityPercent = 100.0,
      minTemperatureC = -12.0, maxTemperatureC = -8.0, evidence = listOf(model),
    )
  }

  private val brief = WeatherBrief(
    LocalPrecipitationAssessment(PrecipitationState.DRY, now, place = place, evidence = listOf(model), limits = setOf(WeatherEvidenceLimit.MODEL_ONLY)),
    CurrentWeatherSummary(WeatherKind.PARTLY_CLOUDY, -8.0, listOf(model)),
    routines = listOf(
      routine("Passeggiata col cane al parco", 17, 19, PrecipitationState.WET),
      routine("Rientro dal lavoro", 18, 20, PrecipitationState.UNCERTAIN),
    ),
    timeline = (0..3).map {
      PrecipitationPeriod(WeatherInterval(now + it * 900_000L, now + (it + 1) * 900_000L), PrecipitationState.DRY, 0.0, 3.0, listOf(model),
        PrecipitationPeriodRole.FORECAST)
    },
  )

  fun alert(color: String, type: String, from: Double, to: Double, area: String = "Friuli Venezia Giulia") = OfficialAlert(
    id = "$color-$type", source = OfficialAlertSource.METEOALARM, event = "$color $type Warning", severity = "Moderate",
    headline = "$color $type Warning issued for Italy - $area", description = null, instruction = null, areaDescription = area,
    sender = "Protezione Civile", onsetMillis = now + (from * HOUR).toLong(), expiresMillis = now + (to * HOUR).toLong(),
    link = "https://meteoalarm.org", sentMillis = now - 3 * HOUR,
  )

  private fun window(label: String, p: Double) =
    WindowVerdict(label, p, p - 0.18, p + 0.17, listOf(Factor("caduta-con-aria-umida", 1.4), Factor("convezione-pomeridiana", -0.6)))

  /** Dodici ore di barometro: 1002 hPa letti dal sensore, 1013,2 al livello del mare; senza quota l'avvertenza e' la piu' lunga. */
  fun cleaning(altitudeKnown: Boolean): CleaningResult {
    val filtered = (0..48).map { FilteredPoint(now - (48 - it) * HOUR / 4, 1014.6 - it * 1.4 / 48, -0.1, 0.15, 0.05) }
    return CleaningResult(
      cleaned = filtered.map {
        CleanPoint(it.timestampMillis, it.levelHpa - 11.2, it.levelHpa, 0.05, altitudeMeters = 90.0.takeIf { altitudeKnown }, latitude = 40.7,
          longitude = 14.48, altitudeSource = if (altitudeKnown) AltitudeSource.MEASURED else AltitudeSource.UNKNOWN)
      },
      filtered = filtered, rejected = emptyList(), discardedBursts = emptyList(), tide = TidalSummary(TideSource.NONE, 0.0, 0.0, 0.0),
    )
  }

  val state: HomeUiState = HomeUiState(
    loading = false,
    locationName = "Castellammare di Stabia",
    latitude = 40.7,
    longitude = 14.48,
    temperatureC = -8.0,
    kind = WeatherKind.PARTLY_CLOUDY,
    cloudCover = 60.0,
    verdict = NowcastVerdict(listOf(window("0-1h", 0.72), window("1-3h", 0.64), window("3-6h", 0.31)), AlertLevel.ALLERTA),
    providersResponding = 5,
    fusedHours = hours,
    latestRawPressureHpa = 1002.0,
    cleaning = cleaning(altitudeKnown = false),
    sunTimesToday = SunTimes.around(now, 40.7, 14.48),
    dayLengthTodayMillis = 9 * HOUR + 12 * 60_000L,
    dayLengthYesterdayMillis = 9 * HOUR + 14 * 60_000L,
    dataAtMillis = now - 9 * 60_000L,
    weatherBrief = brief,
    snapshotZoneId = zone.id,
    airQuality = AirQualityNow(
      observedAtMillis = now,
      europeanAqi = 118, band = AqiBand.EXTREMELY_POOR, dominantPollutant = "PM2.5", dominantValue = 82.4,
      pollen = PollenLevels(alder = 120.0, birch = 34.0, grass = 0.0, olive = 8.0, ragweed = 60.0),
      pollutants = listOf(
        Pollutant("PM2.5", 82.4, 118.0), Pollutant("PM10", 124.1, 88.0), Pollutant("NO2", 61.8, 42.0), Pollutant("Ozono", 140.2, 63.0), Pollutant("SO2", 4.1, 3.0),
      ),
      forecast = (0 until 96).map { AqiPoint(now - now.mod(HOUR) + it * HOUR, 60 + (55 * sin(it / 9.0)).toInt()) },
    ),
    officialAlerts = listOf(alert("Yellow", "Wind", 19.0, 27.0), alert("Orange", "Thunderstorm", -1.0, 4.0)),
  ).atTime(now)

  /** Quattro momenti: due si vedono subito, gli altri con «Mostra tutti». */
  val manyMoments = state.copy(weatherBrief = brief.copy(routines = brief.routines + listOf(
    routine("Allenamento al campo sportivo", 19, 21, PrecipitationState.DRY), routine("Spesa", 9, 10, PrecipitationState.UNAVAILABLE),
  )))

  /** Il Laboratorio tutto acceso, coi conti veri sulle ore di [state]. */
  internal val lab = HomeLabModel().also { model ->
    runBlocking {
      model.update(
        LabInputs(HomeLabPage.entries.toSet(), state.fusedHours, null, state.latitude, state.longitude, zone.id, null, state.dataAtMillis),
        now, LabSources(rainVerificationsSince = { emptyList() }, rainNorm = { _, _, _, _ -> null }), zone,
      )
    }
  }

  /** Le pagine e il cielo toccano le dipendenze solo dopo un tocco o a Home viva: qui non serve costruirle. */
  val deps = Class.forName("sun.misc.Unsafe").run {
    val unsafe = getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    getMethod("allocateInstance", Class::class.java).invoke(unsafe, HomeDependencies::class.java) as HomeDependencies
  }
}
