package dev.pampa.fluidweather.feature.appwidget

import android.content.ComponentName
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.glance.LocalSize
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.widget.FluidWidgetEntry
import dev.antigravity.fluidengine.widget.FluidWidgetPreview
import dev.antigravity.fluidengine.widget.FluidWidgetShowcase
import dev.antigravity.fluidengine.widget.FluidWidgetSize
import dev.pampa.fluidweather.core.data.AppearanceSettingsStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.LocalUnits
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.core.weather.CachedWeatherBriefSource
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Dipendenze della vetrina widget in-app (`FluidWidgetShowcase`, D-06). */
class WidgetShowcaseDependencies(
  val engineSettings: Flow<EngineSettings>,
  val appearanceStore: AppearanceSettingsStore,
  val weatherAccent: StateFlow<AccentPreset?>,
  val snapshotStore: WeatherSnapshotStore,
  val savedLocations: SavedLocationsRepository,
  val nowcastHistory: NowcastHistoryStore,
  val cachedWeatherBriefs: CachedWeatherBriefSource,
  val widgetGps: suspend () -> GeoPoint?,
  val mainActivity: ComponentName,
  /**
   * Ondata 2c-3 · Il runtime dei widget (radar e barometro in cache) per le anteprime della famiglia Widget 4.0; null =
   * le anteprime nuove usano i dati di esempio.
   */
  val familyRuntime: AppWidgetRuntime? = null,
)

/** Modelli dimostrativi coerenti quando l'app non ha ancora un'istantanea meteo in cache. */
internal object WidgetShowcaseSample {

  fun models(
    cityName: String,
    nowMillis: Long,
    zone: ZoneId,
  ): Map<AppWidgetTier, AppWidgetModel> {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val phase = SkyScene.phaseOf(45.46, 9.19, nowMillis, zone)
    val baseHour = ((nowMillis / 3_600_000L) + 1L) * 3_600_000L
    val sampleHours = listOf(
      21.0 to WeatherKind.PARTLY_CLOUDY,
      22.0 to WeatherKind.CLEAR,
      23.0 to WeatherKind.CLEAR,
      22.0 to WeatherKind.PARTLY_CLOUDY,
      20.0 to WeatherKind.CLOUDY,
      18.0 to WeatherKind.PARTLY_CLOUDY,
    ).mapIndexed { idx, (temp, kind) ->
      val at = baseHour + idx * 3_600_000L
      AppWidgetHour(
        timestampMillis = at,
        temperatureC = temp,
        iconRes = kind.appWidgetIconRes(night = !Celestial.sunUp(at, 45.46, 9.19, zone)),
      )
    }
    val sampleDays = listOf(
      Triple(13.0, 23.0, WeatherKind.CLEAR),
      Triple(14.0, 24.0, WeatherKind.PARTLY_CLOUDY),
      Triple(12.0, 19.0, WeatherKind.RAIN),
      Triple(11.0, 20.0, WeatherKind.PARTLY_CLOUDY),
      Triple(13.0, 22.0, WeatherKind.CLEAR),
    ).mapIndexed { idx, (minC, maxC, kind) ->
      AppWidgetDay(
        date = today.plusDays(idx.toLong() + 1L),
        minC = minC,
        maxC = maxC,
        iconRes = kind.appWidgetIconRes(),
      )
    }
    return AppWidgetTier.entries.associateWith { tier ->
      AppWidgetModel(
        placeName = cityName,
        temperatureC = 21.0,
        kind = WeatherKind.PARTLY_CLOUDY,
        cloudCover = 38.0,
        iconRes = WeatherKind.PARTLY_CLOUDY.appWidgetIconRes(night = !Celestial.sunUp(nowMillis, 45.46, 9.19, zone)),
        latitude = 45.46,
        longitude = 9.19,
        dayPhase = phase,
        dataAtMillis = nowMillis - 5 * 60_000L,
        freshness = DataFreshness.FRESH,
        verdictLevel = null,
        verdictProbabilityPercent = null,
        verdictWindow = null,
        headline = BriefRainHeadline.DRY,
        brief = null,
        assessedAtMillis = nowMillis,
        zone = zone,
        zoneFallback = false,
        verdictAtMillis = null,
        minC = if (tier == AppWidgetTier.LARGE) null else 14.0,
        maxC = if (tier == AppWidgetTier.LARGE) null else 24.0,
        rainProbabilityPercent = if (tier == AppWidgetTier.LARGE) null else 10,
        hours = if (tier == AppWidgetTier.LARGE) sampleHours else emptyList(),
        todayMinC = 14.0,
        todayMaxC = 24.0,
        days = if (tier == AppWidgetTier.LARGE) sampleDays else emptyList(),
      )
    }
  }
}

/**
 * Coda condivisa per la persistenza dello stile del widget: sopravvive alle ricreazioni della
 * schermata senza accavallare scritture vecchie e nuove su DataStore (latest-wins sotto Mutex).
 */
private object WidgetStyleSaver {
  private val mutex = Mutex()
  private val desired = AtomicReference<WidgetStyle?>(null)

  suspend fun submit(style: WidgetStyle, persist: suspend (WidgetStyle) -> Unit): Boolean {
    desired.set(style)
    return withContext(NonCancellable) {
      mutex.withLock {
        var lastFailed = false
        while (true) {
          val next = desired.getAndSet(null) ?: break
          lastFailed = try {
            persist(next)
            false
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            true
          }
        }
        lastFailed
      }
    }
  }

  fun hasPending(): Boolean = desired.get() != null
}

private data class ShowcaseSnapshotData(
  val models: Map<AppWidgetTier, AppWidgetModel>,
  val nowMillis: Long,
  val zone: ZoneId,
)

/**
 * Vetrina in-app dei widget Home (D-06):
 * - selettore stile (`FluidChoiceRow`: «Cielo dipinto» default vs «Tema app») con stato immediato
 *   e salvataggi serializzati in `NonCancellable`;
 * - `FluidWidgetShowcase` con anteprima Glance reale per taglie Piccolo / Medio / Grande allineata
 *   ai bucket responsive del launcher, sfondo `WeatherScene` dal vivo e tasto «Aggiungi alla Home».
 */
@Composable
fun WidgetShowcaseScreen(
  deps: WidgetShowcaseDependencies,
  onBack: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val units: UnitPreferences = LocalUnits.current
  val engineSettings by deps.engineSettings.collectAsState(initial = EngineSettings())
  val appearance by deps.appearanceStore.settings.collectAsState(initial = AppearanceSettings())
  val weatherAccent by deps.weatherAccent.collectAsState()
  val snapshotChanges by deps.snapshotStore.changes.collectAsState(initial = emptyMap())
  val briefToken by deps.cachedWeatherBriefs.cachedInputUpdates.collectAsState()
  val savedPlaces by deps.savedLocations.places.collectAsState(initial = emptyList())
  val fallbackCity = stringResource(R.string.appwidget_preview_city)
  val appName = stringResource(R.string.appwidget_label)
  val description = stringResource(R.string.appwidget_description)
  val language = fluidLanguage()

  // Stato ottimistico legato alla sola composizione viva (non `rememberSaveable`) + coda condivisa
  // latest-wins sotto Mutex cosi' nemmeno una ricreazione durante un salvataggio in corso puo'
  // riapplicare uno stile vecchio sopra la scelta piu' recente.
  var pendingStyle by remember { mutableStateOf<WidgetStyle?>(null) }
  var saveFailed by remember { mutableStateOf(false) }
  val activeStyle = pendingStyle ?: appearance.widgetStyle
  LaunchedEffect(appearance.widgetStyle) {
    if (pendingStyle == appearance.widgetStyle) {
      pendingStyle = null
      saveFailed = false
    }
  }

  fun selectStyle(style: WidgetStyle) {
    // Legge lo stato vivo (`pendingStyle`), non `activeStyle` catturato alla composizione precedente,
    // cosi' tocchi rapidi A -> B -> A prima della ricomposizione non perdono l'ultimo tocco.
    val current = pendingStyle ?: appearance.widgetStyle
    if (current == style) return
    saveFailed = false
    pendingStyle = style
    scope.launch {
      val failed = WidgetStyleSaver.submit(style) { deps.appearanceStore.setWidgetStyle(it) }
      if (!WidgetStyleSaver.hasPending()) {
        if (failed) {
          pendingStyle = null
          saveFailed = true
        } else if (pendingStyle == appearance.widgetStyle) {
          pendingStyle = null
        }
      }
    }
  }

  // Osserva revisioni di istantanee, brief e localita' salvate cosi' la vetrina non mostra dati vecchi.
  val showcaseData by produceState<ShowcaseSnapshotData?>(
    initialValue = null,
    deps,
    fallbackCity,
    snapshotChanges,
    briefToken,
    savedPlaces,
  ) {
    value = withContext(Dispatchers.IO) {
      loadShowcaseData(deps, fallbackCity)
    }
  }

  // Ondata 2c-3 · I modelli della famiglia, letti dalla stessa cache dei widget veri (mai la rete), o d'esempio.
  val familyRead by produceState<Pair<WidgetFamilyModels, Boolean>?>(
    initialValue = null,
    deps,
    fallbackCity,
    snapshotChanges,
    briefToken,
    savedPlaces,
  ) {
    value = withContext(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      val runtime = deps.familyRuntime
      val inputs = runtime?.let { widgetLocalRead { readWidgetFamilyInputs(it, now) } }
      if (inputs?.snapshot != null) WidgetFamily.models(inputs).first to inputs.zoneFallback
      else WidgetFamilyShowcaseSample.models(fallbackCity, now) to false
    }
  }

  val resolvedData = remember(showcaseData, fallbackCity) {
    showcaseData ?: ShowcaseSnapshotData(
      models = WidgetShowcaseSample.models(fallbackCity, System.currentTimeMillis(), ZoneId.systemDefault()),
      nowMillis = System.currentTimeMillis(),
      zone = ZoneId.systemDefault(),
    )
  }

  // Le bitmap del cielo restano in cache fra un cambio di stile e l'altro: nessun lampeggio
  // sull'immagine statica nel passaggio APP_THEME -> SKY.
  val skySurfaces by produceState<Map<AppWidgetTier, WeatherWidgetSurface>?>(
    initialValue = null,
    resolvedData,
  ) {
    value = withContext(Dispatchers.Default) {
      val moon = runCatching {
        ImageBitmap.imageResource(context.resources, dev.pampa.fluidweather.core.ui.R.drawable.moon_nearside)
      }.getOrNull()
      resolvedData.models.mapValues { (tier, model) ->
        WeatherWidgetSurface.PaintedSky(
          SkyScene.of(
            tier = tier,
            kind = model.skyKind,
            cloudCoverPercent = model.cloudCover,
            latitude = model.latitude,
            longitude = model.longitude,
            nowMillis = resolvedData.nowMillis,
            moon = moon,
            atmosphere = model.atmosphere,
            zone = resolvedData.zone,
          ),
        )
      }
    }
  }

  val themedSurfaces: Map<AppWidgetTier, WeatherWidgetSurface> = remember(
    context,
    engineSettings,
    weatherAccent,
    resolvedData,
  ) {
    val sample = resolvedData.models.getValue(AppWidgetTier.LARGE)
    val effectiveAccent = weatherAccent
      ?: if (!sample.isEmpty) WeatherAccent.presetFor(sample.skyKind, sample.dayPhase) else null
    val themed = appThemeWidgetSurface(context, engineSettings, effectiveAccent)
    AppWidgetTier.entries.associateWith { themed }
  }

  val activeSurfaces: Map<AppWidgetTier, WeatherWidgetSurface>? = when (activeStyle) {
    WidgetStyle.APP_THEME -> themedSurfaces
    WidgetStyle.SKY -> skySurfaces
  }

  val previewTarget = remember(deps.mainActivity) {
    Intent(Intent.ACTION_VIEW)
      .setComponent(deps.mainActivity)
      .setData(AppDeepLink.uri(AppDestination.Home()))
  }

  val sampleLarge = resolvedData.models.getValue(AppWidgetTier.LARGE)
  val backdropSky = remember(sampleLarge) {
    SkyState(
      atmosphere = sampleLarge.atmosphere,
      phase = sampleLarge.dayPhase,
      kind = sampleLarge.skyKind,
      cloudCoverPercent = sampleLarge.cloudCover,
      latitude = sampleLarge.latitude,
      longitude = sampleLarge.longitude,
    )
  }

  // Conserva l'ultima anteprima Glance valida finche' la nuova non e' pronta, evitando lampeggi.
  var lastGlancePreview by remember { mutableStateOf<FluidWidgetPreview.Glance?>(null) }
  val builtGlancePreview = remember(activeSurfaces, resolvedData, units, previewTarget) {
    val readySurfaces = activeSurfaces ?: return@remember null
    FluidWidgetPreview.Glance {
      // Usa lo stesso bucket di `SizeMode.Responsive` che il launcher seleziona per questa taglia.
      val bucket = AppWidgetSizes.responsiveBucketFor(LocalSize.current)
      val tier = tierFor(bucket)
      val model = resolvedData.models.getValue(tier)
      val surface = readySurfaces.getValue(tier)
      WeatherWidgetContent(
        model = model,
        units = UnitFormatter(androidx.glance.LocalContext.current.resources, units),
        nowMillis = resolvedData.nowMillis,
        target = previewTarget,
        surface = surface,
        layoutSize = bucket,
      )
    }
  }
  if (builtGlancePreview != null && builtGlancePreview !== lastGlancePreview) {
    lastGlancePreview = builtGlancePreview
  }
  val preview: FluidWidgetPreview = builtGlancePreview
    ?: lastGlancePreview
    ?: FluidWidgetPreview.Image(dev.pampa.fluidweather.feature.appwidget.R.drawable.appwidget_preview_image)

  val entry = remember(context.packageName, appName, description, preview, language) {
    FluidWidgetEntry(
      provider = ComponentName(context, FluidWeatherAppWidgetReceiver::class.java),
      title = appName,
      description = description,
      preview = preview,
      sizes = FluidWidgetSize.all(language),
    )
  }

  // Ondata 2c-3 · La famiglia Widget 4.0 nella vetrina: lo stesso contenuto Glance dei widget veri, sulle stesse
  // superfici (lo stile scelto sopra vale per tutti), alla taglia che il launcher sceglierebbe.
  val familyTitles = WidgetFamilyTitles(
    rain = stringResource(R.string.widget_rain_label),
    rainDescription = stringResource(R.string.widget_rain_description),
    barometer = stringResource(R.string.widget_baro_label),
    barometerDescription = stringResource(R.string.widget_baro_description),
    now = stringResource(R.string.widget_now_label),
    nowDescription = stringResource(R.string.widget_now_description),
    rainAnswer = stringResource(R.string.widget_rain_answer_label),
    rainAnswerDescription = stringResource(R.string.widget_rain_answer_description),
    mini = stringResource(R.string.widget_size_mini),
    strip = stringResource(R.string.widget_size_strip),
  )
  // Il cielo dipinto della famiglia ha il suo velo in piu' (deepenFamilySky): bitmap sue, in sottofondo.
  val familySkySurfaces by produceState<Map<AppWidgetTier, WeatherWidgetSurface>?>(initialValue = null, resolvedData) {
    value = withContext(Dispatchers.Default) {
      widgetFamilySurfaces(
        context = context,
        style = WidgetStyle.SKY,
        engineSettings = EngineSettings(),
        accent = null,
        sky = resolvedData.models.getValue(AppWidgetTier.LARGE),
        tiers = AppWidgetTier.entries.toSet(),
        nowMillis = resolvedData.nowMillis,
        zone = resolvedData.zone,
      )
    }
  }
  val familySurfaces = if (activeStyle == WidgetStyle.APP_THEME) themedSurfaces else familySkySurfaces
  val familyEntries = remember(familyRead, familySurfaces, units, previewTarget, familyTitles, language, resolvedData.zone) {
    val (models, zoneFallback) = familyRead ?: return@remember emptyList()
    val surfaces = familySurfaces ?: return@remember emptyList()
    val bundle = WidgetFamilyBundle(
      models = models,
      surfaces = surfaces,
      units = units,
      nowMillis = System.currentTimeMillis(),
      zone = resolvedData.zone,
      placeId = null,
      home = previewTarget,
      zoneFallback = zoneFallback,
    )
    widgetFamilyEntries(context, bundle, familyTitles, FluidWidgetSize.all(language))
  }

  FluidScreen(
    title = stringResource(R.string.settings_widget_title),
    onBack = onBack,
  ) {
    item(key = "style_header") {
      FluidSectionHeader(title = stringResource(R.string.widget_showcase_style_header))
    }
    item(key = "style_picker") {
      FluidListGroup {
        Column(Modifier.selectableGroup()) {
          FluidChoiceRow(
            title = stringResource(R.string.widget_showcase_style_sky),
            subtitle = stringResource(R.string.widget_showcase_style_sky_desc),
            selected = activeStyle == WidgetStyle.SKY,
            onSelect = { selectStyle(WidgetStyle.SKY) },
          )
          FluidListDivider()
          FluidChoiceRow(
            title = stringResource(R.string.widget_showcase_style_theme),
            subtitle = stringResource(R.string.widget_showcase_style_theme_desc),
            selected = activeStyle == WidgetStyle.APP_THEME,
            onSelect = { selectStyle(WidgetStyle.APP_THEME) },
          )
        }
      }
      if (saveFailed) {
        Text(
          text = stringResource(R.string.widget_showcase_save_error),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
          modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        )
      }
    }
    item(key = "preview_header") {
      FluidSectionHeader(title = stringResource(R.string.widget_showcase_preview_header))
    }
    item(key = "showcase") {
      FluidWidgetShowcase(
        entries = listOf(entry) + familyEntries,
        appName = appName,
        home = {
          WeatherScene(
            state = backdropSky,
            quality = SceneQuality.REDUCED,
            modifier = Modifier.fillMaxSize(),
            running = true,
            zone = resolvedData.zone,
          )
        },
      )
    }
  }
}

private suspend fun loadShowcaseData(
  deps: WidgetShowcaseDependencies,
  fallbackCity: String,
): ShowcaseSnapshotData {
  val now = System.currentTimeMillis()
  val fallback = resolveWidgetPlace(deps.snapshotStore, deps.savedLocations, deps.widgetGps)
  val read = widgetLocalRead {
    readAppWidgetBrief(deps.cachedWeatherBriefs) {
      resolveWidgetPlace(deps.snapshotStore, deps.savedLocations, deps.widgetGps)
    }
  }
  val readToken = deps.cachedWeatherBriefs.cachedInputUpdates.value
  val place = read?.first ?: fallback?.takeIf {
    resolveWidgetPlace(deps.snapshotStore, deps.savedLocations, deps.widgetGps) == it
  }
  val brief = read?.second
  val verdict = widgetLocalRead { deps.nowcastHistory.since(0L).lastOrNull() }
    ?.takeIf { place?.place?.isGps == true && it.variant == NowcastVerdictRecord.VARIANT_INDEPENDENT }
  val stable = place != null &&
    resolveWidgetPlace(deps.snapshotStore, deps.savedLocations, deps.widgetGps) == place &&
    readToken == deps.cachedWeatherBriefs.cachedInputUpdates.value

  val snapshot = place?.snapshot.takeIf { stable }
  if (snapshot == null) {
    val zone = ZoneId.systemDefault()
    return ShowcaseSnapshotData(
      models = WidgetShowcaseSample.models(fallbackCity, now, zone),
      nowMillis = now,
      zone = zone,
    )
  }
  val zone = WeatherZones.resolve(
    place?.place?.zoneId,
    snapshot.zoneId ?: snapshot.context?.zoneId,
    ZoneId.systemDefault(),
  )
  val models = AppWidgetTier.entries.associateWith { tier ->
    AppWidgetModelBuilder.of(
      snapshot = snapshot,
      placeName = place?.place?.name?.takeIf { it.isNotBlank() },
      verdict = verdict,
      nowMillis = now,
      tier = tier,
      zone = zone.zoneId,
      brief = brief.takeIf { stable },
      zoneFallback = zone.source == WeatherZoneSource.DEVICE_FALLBACK,
    )
  }
  return if (models.getValue(AppWidgetTier.LARGE).isEmpty) {
    ShowcaseSnapshotData(
      models = WidgetShowcaseSample.models(fallbackCity, now, zone.zoneId),
      nowMillis = now,
      zone = zone.zoneId,
    )
  } else {
    ShowcaseSnapshotData(models = models, nowMillis = now, zone = zone.zoneId)
  }
}
