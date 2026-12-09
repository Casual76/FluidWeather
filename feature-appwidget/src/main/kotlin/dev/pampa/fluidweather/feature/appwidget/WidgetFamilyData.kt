package dev.pampa.fluidweather.feature.appwidget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.strings.WidgetSharedRainFormatter
import java.time.ZoneId
import kotlinx.coroutines.flow.first

/**
 * Ondata 2c-3 · Tutto quello che la famiglia Widget 4.0 legge, **solo dalla cache**: l'istantanea del ciclo, il brief in
 * cache, la lettura del radar gia' fatta (`WeatherBriefService.cachedRadarSample`), l'ultimo verdetto dello storico e il
 * segnale del barometro di qui. Nessuna rete: e' la stessa promessa del widget di oggi.
 */
internal data class WidgetFamilyInputs(
  val placeName: String?,
  val placeId: Long?,
  val snapshot: WeatherSnapshot?,
  val brief: WeatherBrief?,
  val radar: RadarReading?,
  val verdictRecord: NowcastVerdictRecord?,
  val cleaning: CleaningResult?,
  /** Il barometro vale solo dove e' il telefono (la posizione GPS) e solo se il telefono ne ha uno. */
  val barometerApplies: Boolean,
  val zone: ZoneId,
  val zoneFallback: Boolean,
  val nowMillis: Long,
) {
  companion object {
    fun empty(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()) = WidgetFamilyInputs(
      placeName = null, placeId = null, snapshot = null, brief = null, radar = null, verdictRecord = null,
      cleaning = null, barometerApplies = false, zone = zone, zoneFallback = true, nowMillis = nowMillis,
    )
  }
}

/** Ondata 2c-3 · Dai dati in cache ai quattro modelli: puro, la stessa strada della Home per la pioggia. */
internal object WidgetFamily {

  fun models(inputs: WidgetFamilyInputs): Pair<WidgetFamilyModels, AppWidgetModel> {
    val now = inputs.nowMillis
    val snapshot = inputs.snapshot
    val hours = snapshot?.fused?.hours.orEmpty()
    val local = inputs.barometerApplies
    val timeline = NextHoursTimelineModel.build(
      nowMillis = now,
      fusedHours = hours,
      dataAtMillis = snapshot?.fetchedAtMillis,
      radar = inputs.radar,
      verdict = if (local) WidgetVerdicts.of(inputs.verdictRecord, now) else null,
      barometerHistoryHours = if (local) inputs.cleaning?.historyHours ?: 0.0 else 0.0,
    )
    // La stessa porta della Home: la timeline si mostra solo se il brief non la contraddice nella prima ora.
    val shown = NextHoursRainPolicy.shown(NextHoursRainPolicy.forecast(inputs.brief, now), timeline)
    val headline = WidgetSharedRainFormatter.headline(inputs.brief, now)
    val hint = RainForecastHint.of(inputs.brief, now)
    // L'eta' della pioggia e' quella dell'ingresso piu' recente che la timeline ha davvero potuto usare.
    val rainAt = listOfNotNull(
      snapshot?.fetchedAtMillis,
      inputs.radar?.takeIf { it.isUsableAt(now) }?.frameTimeMillis,
    ).maxOrNull()
    val main = AppWidgetModelBuilder.of(
      snapshot = snapshot,
      placeName = inputs.placeName,
      verdict = null,
      nowMillis = now,
      tier = AppWidgetTier.SMALL,
      zone = inputs.zone,
      brief = inputs.brief,
      zoneFallback = inputs.zoneFallback,
    )
    val models = WidgetFamilyModels(
      placeName = inputs.placeName,
      rain = RainBarSpan.entries.associateWith { span -> RainWidgetModels.of(shown, span, hint, headline, rainAt, now) },
      compactRain = RainWidgetModels.compact(shown, hint, headline, rainAt, now),
      compactNow = CompactNowModels.of(main, now),
      barometer = BarometerWidgetModels.of(local, inputs.cleaning, hours, snapshot?.fetchedAtMillis, now),
    )
    return models to main
  }
}

/**
 * Legge gli ingressi dalla cache, con la stessa prova di stabilita' del widget di oggi: il posto, l'istantanea e il
 * brief devono essere ancora quelli alla fine della lettura, se no si disegna come se non ci fosse niente.
 */
internal suspend fun readWidgetFamilyInputs(runtime: AppWidgetRuntime, nowMillis: Long): WidgetFamilyInputs {
  if (!runtime.ensureStorageRecovered()) return WidgetFamilyInputs.empty(nowMillis)
  val fallback = resolveWidgetPlace(runtime.snapshotStore, runtime.savedLocations)
  val read = widgetLocalRead {
    readAppWidgetBrief(runtime.cachedWeatherBriefs) { resolveWidgetPlace(runtime.snapshotStore, runtime.savedLocations) }
  }
  val readToken = runtime.cachedWeatherBriefs.cachedInputUpdates.value
  val place = read?.first ?: fallback?.takeIf { resolveWidgetPlace(runtime.snapshotStore, runtime.savedLocations) == it }
  val stable = place != null &&
    resolveWidgetPlace(runtime.snapshotStore, runtime.savedLocations) == place &&
    readToken == runtime.cachedWeatherBriefs.cachedInputUpdates.value
  if (place == null || !stable) return WidgetFamilyInputs.empty(nowMillis)
  val snapshot = place.snapshot
  val point = place.point
  val local = place.place.isGps && runtime.barometerAvailable
  val radar = point?.let { widgetLocalRead { runtime.cachedRadarReading(it) } }
  val cleaning = if (local) widgetLocalRead { runtime.barometerCleaning(nowMillis - 24 * 3_600_000L) } else null
  val record = if (local) {
    widgetLocalRead { runtime.nowcastHistory.since(nowMillis - WidgetVerdicts.MAX_AGE_MILLIS).lastOrNull() }
  } else {
    null
  }
  val zone = WeatherZones.resolve(
    place.place.zoneId,
    snapshot?.zoneId ?: snapshot?.context?.zoneId,
    ZoneId.systemDefault(),
  )
  return WidgetFamilyInputs(
    placeName = place.place.name.takeIf { it.isNotBlank() },
    placeId = place.place.id,
    snapshot = snapshot,
    brief = read?.second,
    radar = radar,
    verdictRecord = record,
    cleaning = cleaning,
    barometerApplies = local,
    zone = zone.zoneId,
    zoneFallback = zone.source == WeatherZoneSource.DEVICE_FALLBACK,
    nowMillis = nowMillis,
  )
}

/** Ondata 2c-3 · Cio' che una sessione Glance della famiglia disegna: modelli, superfici, unita', bersaglio. */
internal data class WidgetFamilyBundle(
  val models: WidgetFamilyModels,
  val surfaces: Map<AppWidgetTier, WeatherWidgetSurface>,
  val units: UnitPreferences,
  val nowMillis: Long,
  val zone: ZoneId,
  val placeId: Long?,
  val home: Intent,
  /** Il posto non ha un fuso suo: gli orari sono nel fuso del telefono, e il widget lo dice come la Home. */
  val zoneFallback: Boolean = false,
) {
  /** Il tocco che apre una pagina della Home (o la Home), sul posto che il widget mostra. */
  fun target(widget: HomeWidget?): Intent = Intent(home).setData(
    AppDeepLink.uri(if (widget == null) AppDestination.Home(placeId) else AppDestination.Widget(widget, placeId)),
  )
}

internal fun widgetHomeIntent(runtime: AppWidgetRuntime, placeId: Long?): Intent = Intent(Intent.ACTION_VIEW)
  .setComponent(runtime.mainActivity)
  .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
  .setData(AppDeepLink.uri(AppDestination.Home(placeId)))

/**
 * Il velo in piu' del cielo dipinto della famiglia. I widget nuovi scrivono testi piccoli fino al bordo inferiore (l'asse
 * degli orari, l'eta'), dove il velo di [SkyScene] e' piu' chiaro: sopra un orizzonte bianco il bianco al 85% scendeva a
 * 2,9:1. Con un 30% di nero in piu' il bianco resta sopra 6:1, il secondario sopra 4,5:1 e le barre asciutte sopra 3:1
 * anche sopra un cielo tutto bianco (`WidgetFamilyPreviewAndThemeTest`). Il widget di oggi non cambia.
 */
internal const val FAMILY_SKY_DEEPEN: Float = 0.30f

/** Il cielo dipinto della famiglia: lo stesso fotogramma della Home, col velo in piu' ([FAMILY_SKY_DEEPEN]). */
internal fun deepenFamilySky(bitmap: android.graphics.Bitmap): android.graphics.Bitmap {
  val target = if (bitmap.isMutable) bitmap else bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
  android.graphics.Canvas(target).drawColor(android.graphics.Color.argb((FAMILY_SKY_DEEPEN * 255).toInt(), 0, 0, 0))
  return target
}

/**
 * Le superfici dei due stili esistenti per le taglie [tiers]: il cielo dipinto della Home (una bitmap per proporzione,
 * col velo in piu' della famiglia) o la tavolozza dell'app. Le stesse funzioni del widget di oggi.
 */
internal fun widgetFamilySurfaces(
  context: Context,
  style: WidgetStyle,
  engineSettings: EngineSettings,
  accent: dev.antigravity.fluidengine.ui.theme.AccentPreset?,
  sky: AppWidgetModel,
  tiers: Set<AppWidgetTier>,
  nowMillis: Long,
  zone: ZoneId,
): Map<AppWidgetTier, WeatherWidgetSurface> = if (style == WidgetStyle.APP_THEME) {
  val weatherAccent = accent ?: if (!sky.isEmpty) WeatherAccent.presetFor(sky.skyKind, sky.dayPhase) else null
  val themed = appThemeWidgetSurface(context, engineSettings, weatherAccent)
  tiers.associateWith { themed }
} else {
  val moon = runCatching {
    ImageBitmap.imageResource(context.resources, dev.pampa.fluidweather.core.ui.R.drawable.moon_nearside)
  }.getOrNull()
  tiers.associateWith { tier ->
    WeatherWidgetSurface.PaintedSky(
      deepenFamilySky(
        SkyScene.of(
          tier = tier,
          kind = sky.skyKind,
          cloudCoverPercent = sky.cloudCover,
          latitude = sky.latitude,
          longitude = sky.longitude,
          nowMillis = nowMillis,
          moon = moon,
          atmosphere = sky.atmosphere,
          zone = zone,
        ),
      ),
    )
  }
}

/** Il bundle completo: legge, decide, dipinge, e registra la chiave disegnata sul bus (come il widget di oggi). */
internal suspend fun buildWidgetFamilyBundle(
  context: Context,
  runtime: AppWidgetRuntime,
  widgetId: String,
  tiers: Set<AppWidgetTier>,
): WidgetFamilyBundle {
  val now = System.currentTimeMillis()
  val inputs = readWidgetFamilyInputs(runtime, now)
  val (models, sky) = WidgetFamily.models(inputs)
  val units = runtime.unitPreferences.value
  val appearance = widgetLocalRead { runtime.appearanceSettings.first() } ?: AppearanceSettings()
  val engineSettings = widgetLocalRead { runtime.engineSettings.first() } ?: EngineSettings()
  val accent = runtime.weatherAccent.value
  val surfaces = widgetFamilySurfaces(context, appearance.widgetStyle, engineSettings, accent, sky, tiers, now, inputs.zone)
  AppWidgetRefreshBus.recordRendered(
    widgetId = widgetId,
    key = AppWidgetRenderKey.of(appearance.widgetStyle, engineSettings, accent, units),
  )
  return WidgetFamilyBundle(
    models = models,
    surfaces = surfaces,
    units = units,
    nowMillis = now,
    zone = inputs.zone,
    placeId = inputs.placeId,
    home = widgetHomeIntent(runtime, inputs.placeId),
    zoneFallback = inputs.zoneFallback && inputs.snapshot != null,
  )
}

/** Il ripiego quando la lettura non riesce: vuoto e dichiarato, sul cielo di serie. */
internal fun emptyWidgetFamilyBundle(context: Context, runtime: AppWidgetRuntime, tiers: Set<AppWidgetTier>): WidgetFamilyBundle {
  val now = System.currentTimeMillis()
  val inputs = WidgetFamilyInputs.empty(now)
  val (models, sky) = WidgetFamily.models(inputs)
  val surfaces = widgetFamilySurfaces(context, WidgetStyle.SKY, EngineSettings(), null, sky, tiers, now, inputs.zone)
  return WidgetFamilyBundle(models, surfaces, runtime.unitPreferences.value, now, inputs.zone, null, widgetHomeIntent(runtime, null))
}
