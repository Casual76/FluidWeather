package dev.pampa.fluidweather.feature.appwidget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.strings.UnitFormatter
import kotlin.math.ceil
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Taglie responsive condivise fra launcher (`SizeMode.Responsive`) e vetrina in-app. */
internal object AppWidgetSizes {
  val Small = DpSize(110.dp, 110.dp)
  val Square = DpSize(180.dp, 180.dp)
  val Medium = DpSize(250.dp, 110.dp)
  val Large = DpSize(250.dp, 200.dp)
  val Expanded = DpSize(250.dp, 340.dp)
  val PhoneWide = DpSize(320.dp, 170.dp)
  val Wide = DpSize(350.dp, 180.dp)
  val WideExpanded = DpSize(350.dp, 350.dp)

  val ResponsiveSet: Set<DpSize> = setOf(Small, Square, Medium, Large, Expanded, PhoneWide, Wide, WideExpanded)

  /**
   * Replica la selezione `RemoteViews` di AOSP e Glance 1.1.1 per `SizeMode.Responsive`:
   * accetta ogni taglia dichiarata con `ceil(actual.width) + 1 > w && ceil(actual.height) + 1 > h`,
   * scegliendo fra queste la distanza euclidea minima (`hypot(actual.width - w, actual.height - h)`),
   * con fallback alla piu' piccola se nessuna entra.
   */
  fun responsiveBucketFor(actual: DpSize): DpSize {
    val maxW = ceil(actual.width.value) + 1f
    val maxH = ceil(actual.height.value) + 1f
    val fitting = ResponsiveSet.filter { it.width.value < maxW && it.height.value < maxH }
    return fitting.minWithOrNull(
      compareBy<DpSize> { candidate ->
        hypot(
          (actual.width.value - candidate.width.value).toDouble(),
          (actual.height.value - candidate.height.value).toDouble(),
        )
      }.thenByDescending { it.width.value * it.height.value },
    ) ?: ResponsiveSet.minBy { it.width.value * it.height.value }
  }
}

/**
 * Il posto del widget e' quello del ciclo in background: «qui» finche' la posizione vale ancora ([widgetGps]),
 * poi la prima localita' salvata, che e' quella che il ciclo sta aggiornando, col suo nome. Senza localita'
 * salvate, o se la sua non e' mai stata scaricata, resta l'ultimo meteo di qui, con la sua eta': meglio di un
 * nome senza meteo.
 */
internal suspend fun resolveWidgetPlace(
  snapshotStore: WeatherSnapshotStore,
  savedLocations: SavedLocationsRepository,
  widgetGps: suspend () -> GeoPoint?,
): AppWidgetPlace? {
  val here = widgetLocalRead { snapshotStore.read(WeatherSnapshot.GPS_KEY) }
    ?.takeIf { widgetSnapshotMatches(Place.gps(), it) }?.let { snapshot ->
      AppWidgetPlace(
        Place.gps().copy(
          latitude = snapshot.latitude,
          longitude = snapshot.longitude,
          zoneId = snapshot.zoneId ?: snapshot.context?.zoneId,
        ),
        snapshot,
      )
    }
  val point = widgetLocalRead { widgetGps() }
  if (point != null) {
    if (here?.snapshot?.matchesWidgetGps(point) == true) return here
    // Anche senza rete il radar puo' ancora dire qualcosa sul punto nuovo.
    return AppWidgetPlace(Place.gps().copy(latitude = point.latitude, longitude = point.longitude), null)
  }
  val saved = widgetLocalRead { savedLocations.places.first().firstOrNull { !it.isGps } } ?: return here
  val snapshot = widgetLocalRead { snapshotStore.read(WeatherSnapshot.keyFor(saved.id)) }
    ?.takeIf { widgetSnapshotMatches(saved, it) }
  return if (snapshot == null && here != null) here else AppWidgetPlace(saved, snapshot)
}

fun WeatherSnapshot.matchesWidgetGps(point: GeoPoint): Boolean =
  distanceKmTo(point.latitude, point.longitude) <= WeatherSnapshotRefresher.MAX_DISTANCE_KM

internal suspend fun resolveWidgetPlace(runtime: AppWidgetRuntime): AppWidgetPlace? =
  resolveWidgetPlace(runtime.snapshotStore, runtime.savedLocations, runtime::widgetGps)

private data class WidgetRenderBundle(
  val models: Map<AppWidgetTier, AppWidgetModel>,
  val surfaces: Map<AppWidgetTier, WeatherWidgetSurface>,
  val units: UnitPreferences,
  val nowMillis: Long,
  val target: Intent,
)

internal suspend fun <T> buildRetryingWipe(
  maxAttempts: Int = 3,
  build: suspend () -> T,
): T? {
  repeat(maxAttempts) {
    try {
      return build()
    } catch (cancelled: CancellationException) {
      // Una CancellationException lanciata da DataWipeGuard/WeatherWipeEpoch non deve uccidere la
      // coroutine del collettore: propaga solo se questa coroutine stessa e' stata cancellata.
      currentCoroutineContext().ensureActive()
    }
  }
  return null
}

internal suspend fun <T> collectWidgetRevisions(
  revisions: Flow<Long>,
  startRevision: Long,
  build: suspend () -> T,
  onBundle: (T) -> Unit,
) {
  var lastSeen = startRevision
  revisions.collect { rev ->
    if (rev != lastSeen) {
      lastSeen = rev
      val next = buildRetryingWipe(build = build)
      if (next != null) onBundle(next)
    }
  }
}

/**
 * Il widget sulla schermata Home di Android.
 *
 * Non va in rete e non chiede il GPS: disegna quello che il ciclo ha gia' scritto su disco.
 * Di serie disegna la **scena dipinta della home** ([WidgetStyle.SKY]); in alternativa segue
 * la tavolozza dell'app ([WidgetStyle.APP_THEME]).
 *
 * Lo stato di rendering vive in un `StateFlow` osservato dentro `provideContent`, cosi' una
 * sessione Glance 1.1.1 ancora attiva si ridisegna subito quando cambiano stile, tema, accento,
 * unita', configurazione o dati senza aspettare la scadenza della sessione.
 */
class FluidWeatherAppWidget : GlanceAppWidget() {

  override val sizeMode = SizeMode.Responsive(AppWidgetSizes.ResponsiveSet)

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val runtime = context.appWidgetRuntime()
    val startRevision = AppWidgetRefreshBus.revision.value
    val initial = buildRetryingWipe { buildBundle(context, runtime, id.toString()) }
      ?: emptyFallbackBundle(context, runtime)
    val state = MutableStateFlow(initial)

    coroutineScope {
      val updater = launch(Dispatchers.Default) {
        collectWidgetRevisions(
          revisions = AppWidgetRefreshBus.revision,
          startRevision = startRevision,
          build = { buildBundle(context, runtime, id.toString()) },
          onBundle = { state.value = it },
        )
      }
      try {
        provideContent {
          val bundle by state.collectAsState()
          val tier = tierFor(LocalSize.current)
          val model = bundle.models.getValue(tier)
          val surface = bundle.surfaces.getValue(tier)
          WeatherWidgetContent(
            model = model,
            units = UnitFormatter(LocalContext.current.resources, bundle.units),
            nowMillis = bundle.nowMillis,
            target = bundle.target,
            surface = surface,
          )
        }
      } finally {
        updater.cancel()
      }
    }
  }

  private suspend fun buildBundle(
    context: Context,
    runtime: AppWidgetRuntime,
    widgetId: String,
  ): WidgetRenderBundle {
    if (!runtime.ensureStorageRecovered()) return emptyFallbackBundle(context, runtime)
    val fallback = resolveWidgetPlace(runtime)
    val read = widgetLocalRead {
      readAppWidgetBrief(runtime.cachedWeatherBriefs) {
        resolveWidgetPlace(runtime)
      }
    }
    val readToken = runtime.cachedWeatherBriefs.cachedInputUpdates.value
    val place = read?.first ?: fallback?.takeIf {
      resolveWidgetPlace(runtime) == it
    }
    val brief = read?.second
    val verdict = widgetLocalRead { runtime.nowcastHistory.since(0L).lastOrNull() }
      ?.takeIf { place?.place?.isGps == true && it.variant == NowcastVerdictRecord.VARIANT_INDEPENDENT }
    val units = runtime.unitPreferences.value
    val appearance = widgetLocalRead { runtime.appearanceSettings.first() } ?: AppearanceSettings()
    val engineSettings = widgetLocalRead { runtime.engineSettings.first() } ?: EngineSettings()
    val currentAccent = runtime.weatherAccent.value

    val target = Intent(Intent.ACTION_VIEW)
      .setComponent(runtime.mainActivity)
      .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    val stable = place != null &&
      resolveWidgetPlace(runtime) == place &&
      readToken == runtime.cachedWeatherBriefs.cachedInputUpdates.value
    val targetPlaceId = place?.place?.id.takeIf { stable }
    target.setData(AppDeepLink.uri(AppDestination.Home(targetPlaceId)))

    val now = System.currentTimeMillis()
    val snapshot = place?.snapshot.takeIf { stable }
    val sharedBrief = brief.takeIf { stable }
    val zone = WeatherZones.resolve(
      place?.place?.zoneId,
      snapshot?.zoneId ?: snapshot?.context?.zoneId,
      java.time.ZoneId.systemDefault(),
    )

    val models = AppWidgetTier.entries.associateWith { tier ->
      AppWidgetModelBuilder.of(
        snapshot = snapshot,
        placeName = place?.place?.name?.takeIf { stable && it.isNotBlank() },
        verdict = verdict.takeIf { stable },
        nowMillis = now,
        tier = tier,
        zone = zone.zoneId,
        brief = sharedBrief,
        zoneFallback = zone.source == WeatherZoneSource.DEVICE_FALLBACK,
      )
    }

    val surfaces: Map<AppWidgetTier, WeatherWidgetSurface> = if (appearance.widgetStyle == WidgetStyle.APP_THEME) {
      val sample = models.getValue(AppWidgetTier.LARGE)
      val weatherAccent = currentAccent
        ?: if (!sample.isEmpty) WeatherAccent.presetFor(sample.skyKind, sample.dayPhase) else null
      val themed = appThemeWidgetSurface(context, engineSettings, weatherAccent)
      AppWidgetTier.entries.associateWith { themed }
    } else {
      val moon = runCatching {
        ImageBitmap.imageResource(context.resources, dev.pampa.fluidweather.core.ui.R.drawable.moon_nearside)
      }.getOrNull()
      models.mapValues { (tier, model) ->
        WeatherWidgetSurface.PaintedSky(
          SkyScene.of(
            tier = tier,
            kind = model.skyKind,
            cloudCoverPercent = model.cloudCover,
            latitude = model.latitude,
            longitude = model.longitude,
            nowMillis = now,
            moon = moon,
            atmosphere = model.atmosphere,
            zone = zone.zoneId,
          ),
        )
      }
    }

    AppWidgetRefreshBus.recordRendered(
      widgetId = widgetId,
      key = AppWidgetRenderKey.of(appearance.widgetStyle, engineSettings, currentAccent, units),
    )

    return WidgetRenderBundle(
      models = models,
      surfaces = surfaces,
      units = units,
      nowMillis = now,
      target = target,
    )
  }

  private fun emptyFallbackBundle(context: Context, runtime: AppWidgetRuntime): WidgetRenderBundle {
    val now = System.currentTimeMillis()
    val zone = java.time.ZoneId.systemDefault()
    val units = runtime.unitPreferences.value
    val target = Intent(Intent.ACTION_VIEW)
      .setComponent(runtime.mainActivity)
      .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
      .setData(AppDeepLink.uri(AppDestination.Home(null)))
    val models = AppWidgetTier.entries.associateWith { tier ->
      AppWidgetModelBuilder.of(
        snapshot = null,
        placeName = null,
        verdict = null,
        nowMillis = now,
        tier = tier,
        zone = zone,
        brief = null,
        zoneFallback = true,
      )
    }
    val surfaces: Map<AppWidgetTier, WeatherWidgetSurface> = models.mapValues { (tier, model) ->
      WeatherWidgetSurface.PaintedSky(
        SkyScene.of(
          tier = tier,
          kind = model.skyKind,
          cloudCoverPercent = model.cloudCover,
          latitude = model.latitude,
          longitude = model.longitude,
          nowMillis = now,
          moon = null,
          atmosphere = model.atmosphere,
          zone = zone,
        ),
      )
    }
    return WidgetRenderBundle(models, surfaces, units, now, target)
  }
}

/** Il ricevitore che il sistema istanzia: l'unico pezzo dichiarato nel manifest. */
class FluidWeatherAppWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = FluidWeatherAppWidget()
}
