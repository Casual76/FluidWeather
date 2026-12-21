package dev.pampa.fluidweather.feature.appwidget

import android.content.ComponentName
import android.content.Context
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Quel poco del grafo che serve a disegnare un widget.
 *
 * Stessa forma di `SensorRuntime` e `CycleRuntime`: il sistema istanzia il ricevitore da solo,
 * senza passare da un'Activity, e l'unico modo per arrivare al grafo e' chiedere all'Application.
 * Un'interfaccia stretta invece di `AppGraph` intero perche' cosi' il modulo non dipende da `:app`
 * — e perche' l'elenco qui sotto e' anche la dichiarazione di cosa il widget ha diritto di sapere.
 *
 * Non c'e' niente per andare in rete, e non e' una dimenticanza: il widget disegna quello che il
 * ciclo ha gia' scritto su disco.
 */
interface AppWidgetRuntime {
  val cachedWeatherBriefs: dev.pampa.fluidweather.core.weather.CachedWeatherBriefSource
  val snapshotStore: WeatherSnapshotStore
  val savedLocations: SavedLocationsRepository
  val nowcastHistory: NowcastHistoryStore

  /** Se l'ultima posizione vale ancora «qui»: la stessa risposta che si da' il ciclo in background. */
  suspend fun gpsIsCurrent(): Boolean

  /**
   * Le unita' come stato gia' pronto: il disegno di un widget non puo' sospendere, e un
   * `runBlocking` su una lettura DataStore sarebbe la stessa trappola gia' vista nei testi
   * delle notifiche.
   */
  val unitPreferences: StateFlow<UnitPreferences>

  /** Tema, accento e AMOLED dell'app: usati per la modalita' «Tema app» (`engineWidgetPalette`). */
  val engineSettings: Flow<EngineSettings>

  /** Scelta dello stile del widget (`SKY` di serie oppure `APP_THEME`). */
  val appearanceSettings: Flow<AppearanceSettings>

  /** Accento meteo corrente dell'app (o null prima che la home abbia caricato il cielo). */
  val weatherAccent: StateFlow<AccentPreset?>

  /** Dove porta il tocco. Lo dice `:app`, cosi' questo modulo non lo conosce. */
  val mainActivity: ComponentName

  /** Risolve eventuali WAL provvisori o wipe interrotti prima che il widget legga le localita'. */
  suspend fun ensureStorageRecovered(): Boolean = true

  /**
   * Ondata 2c-3 · La lettura del radar gia' fatta per [point], dal disco o dalla memoria
   * (`WeatherBriefService.cachedRadarSample`). **Mai la rete**: e' la stessa lettura che la Home usa per «Prossime 2 ore».
   * Null se non c'e'.
   */
  suspend fun cachedRadarReading(point: GeoPoint): RadarReading? = null

  /** Ondata 2c-3 · Il telefono ha un barometro: senza, la pressione dei widget viene dai provider. */
  val barometerAvailable: Boolean get() = false

  /**
   * Ondata 2c-3 · Il segnale del barometro di qui gia' pulito dal [sinceMillis] in poi: i campioni su disco e la pipeline
   * pura della Home (`NowcastUseCase.clean`), nessun sensore acceso e nessuna rete. Null senza storia.
   */
  suspend fun barometerCleaning(sinceMillis: Long): CleaningResult? = null
}

fun Context.appWidgetRuntime(): AppWidgetRuntime = applicationContext as AppWidgetRuntime
