package dev.pampa.fluidweather.feature.appwidget

import android.content.ComponentName
import android.content.Context
import androidx.compose.ui.unit.dp
import androidx.glance.LocalSize
import dev.antigravity.fluidengine.widget.FluidWidgetEntry
import dev.antigravity.fluidengine.widget.FluidWidgetPreview
import dev.antigravity.fluidengine.widget.FluidWidgetSize
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights

/** Ondata 2c-3 · Le parole della famiglia nella vetrina, lette una volta dalle risorse. */
internal data class WidgetFamilyTitles(
  val rain: String,
  val rainDescription: String,
  val barometer: String,
  val barometerDescription: String,
  val now: String,
  val nowDescription: String,
  val rainAnswer: String,
  val rainAnswerDescription: String,
  /** «Mini · 1×1». */
  val mini: String,
  /** «Striscia · 2×1». */
  val strip: String,
)

/**
 * Le taglie della vetrina per i widget piccoli: le stesse proporzioni delle taglie di iPhone dell'engine (la 2×2 e'
 * 158 dp, quindi una cella e' 73 dp con lo spazio fra le celle).
 */
internal object WidgetFamilyShowcaseSizes {
  fun mini(label: String) = FluidWidgetSize(label, 73.dp, 73.dp, 1, 1)
  fun strip(label: String) = FluidWidgetSize(label, 158.dp, 73.dp, 2, 1)
}

/**
 * Le quattro voci nuove della vetrina. L'anteprima e' il contenuto Glance vero ([RainNextHourContent] e gli altri) alla
 * taglia che il launcher sceglierebbe ([WidgetFamilySizes.bucketFor]); la taglia di serie e' la prima dell'elenco, come
 * `targetCell` nel loro `appwidget-provider`.
 */
internal fun widgetFamilyEntries(
  context: Context,
  bundle: WidgetFamilyBundle,
  titles: WidgetFamilyTitles,
  iphoneSizes: List<FluidWidgetSize>,
): List<FluidWidgetEntry> {
  val small = iphoneSizes[0]
  val medium = iphoneSizes[1]
  return listOf(
    FluidWidgetEntry(
      provider = ComponentName(context, RainNextHourAppWidgetReceiver::class.java),
      title = titles.rain,
      description = titles.rainDescription,
      preview = FluidWidgetPreview.Glance {
        RainNextHourContent(bundle, WidgetFamilySizes.bucketFor(LocalSize.current, WidgetFamilySizes.Rain))
      },
      sizes = listOf(medium, small),
    ),
    FluidWidgetEntry(
      provider = ComponentName(context, BarometerAppWidgetReceiver::class.java),
      title = titles.barometer,
      description = titles.barometerDescription,
      preview = FluidWidgetPreview.Glance {
        BarometerContent(bundle, WidgetFamilySizes.bucketFor(LocalSize.current, WidgetFamilySizes.Barometer))
      },
      sizes = listOf(small, medium),
    ),
    FluidWidgetEntry(
      provider = ComponentName(context, CompactNowAppWidgetReceiver::class.java),
      title = titles.now,
      description = titles.nowDescription,
      preview = FluidWidgetPreview.Glance {
        CompactNowContent(bundle, WidgetFamilySizes.bucketFor(LocalSize.current, WidgetFamilySizes.Now))
      },
      sizes = listOf(WidgetFamilyShowcaseSizes.mini(titles.mini), WidgetFamilyShowcaseSizes.strip(titles.strip)),
    ),
    FluidWidgetEntry(
      provider = ComponentName(context, CompactRainAppWidgetReceiver::class.java),
      title = titles.rainAnswer,
      description = titles.rainAnswerDescription,
      preview = FluidWidgetPreview.Glance {
        CompactRainContent(bundle, WidgetFamilySizes.bucketFor(LocalSize.current, WidgetFamilySizes.RainAnswer))
      },
      sizes = listOf(WidgetFamilyShowcaseSizes.strip(titles.strip), WidgetFamilyShowcaseSizes.mini(titles.mini)),
    ),
  )
}

/**
 * I modelli d'esempio della vetrina quando l'app non ha ancora un'istantanea: asciutto per mezz'ora, poi la pioggia che
 * sale; la pressione che cala di 1,8 hPa in tre ore. Passano dalle stesse funzioni dei widget veri.
 */
internal object WidgetFamilyShowcaseSample {

  fun models(cityName: String, nowMillis: Long): WidgetFamilyModels {
    val minute = (nowMillis / 60_000L) * 60_000L
    val steps = (0..NextHoursTimelineModel.HORIZON_MINUTES step NextHoursTimelineModel.STEP_MINUTES).map { lead ->
      val probability = when {
        lead < 35 -> 8.0 + lead * 0.2
        lead < 60 -> 35.0 + (lead - 35) * 2.0
        lead < 95 -> 82.0
        else -> 60.0 - (lead - 95)
      }
      ShortRangeRainStep(
        timestampMillis = minute + lead * 60_000L,
        leadMinutes = lead,
        probabilityPercent = probability,
        rateMmPerHour = if (probability >= 50.0) 1.4 else null,
        rateBandMmPerHour = null,
        weights = ShortRangeSourceWeights(radar = 0.5, barometer = 0.0, nwp = 0.5),
        evidence = setOf(WeatherEvidenceType.RADAR_ESTIMATE, WeatherEvidenceType.MODEL),
      )
    }
    val timeline = NextHoursTimelineModel.of(steps)
    val dataAt = nowMillis - 5 * 60_000L
    return WidgetFamilyModels(
      placeName = cityName,
      rain = RainBarSpan.entries.associateWith { RainWidgetModels.of(timeline, it, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, dataAt, nowMillis) },
      compactRain = RainWidgetModels.compact(timeline, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, dataAt, nowMillis),
      compactNow = CompactNowModel(
        temperatureC = 21.0,
        iconRes = WeatherKind.PARTLY_CLOUDY.appWidgetIconRes(DayPhase.DAY),
        kind = WeatherKind.PARTLY_CLOUDY,
        forecastAtMillis = null,
        ageMinutes = 5,
        stale = false,
      ),
      barometer = BarometerWidgetModel(
        source = PressureSource.SENSOR,
        pressureHpa = 1016.4,
        delta3hHpa = -1.8,
        direction = PressureDirection.FALLING,
        tendency = PressureTendency.CHANGE,
        observedAtMillis = dataAt,
        ageMinutes = 5,
        stale = false,
      ),
    )
  }
}
