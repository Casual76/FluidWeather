package dev.pampa.fluidweather.feature.appwidget

import android.content.Context
import androidx.glance.appwidget.updateAll
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WidgetStyle
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Chiave normalizzata degli input di aspetto/unita' del widget: in modalita' [WidgetStyle.SKY]
 * il tema e l'accento dell'app sono ignorati (nessun ridisegno inutile del cielo dipinto).
 */
internal data class AppWidgetRenderKey(
  val style: WidgetStyle,
  val themeSignature: List<Any?>?,
  val weatherAccentName: String?,
  val units: UnitPreferences,
) {
  companion object {
    fun of(
      style: WidgetStyle,
      settings: EngineSettings,
      weatherAccent: AccentPreset?,
      units: UnitPreferences,
    ): AppWidgetRenderKey = if (style == WidgetStyle.SKY) {
      AppWidgetRenderKey(
        style = style,
        themeSignature = null,
        weatherAccentName = null,
        units = units,
      )
    } else {
      AppWidgetRenderKey(
        style = style,
        themeSignature = listOf(
          settings.themeMode,
          settings.accentMode,
          settings.customAccentName,
          settings.dynamicColorEnabled,
          settings.amoledEnabled,
        ),
        weatherAccentName = weatherAccent?.name,
        units = units,
      )
    }
  }
}

/**
 * Canale reattivo di invalidazione per `FluidWeatherAppWidget`.
 *
 * In Glance 1.1.1, `updateAll()` su una sessione ancora aperta (~45 s) non riesegue `provideGlance`.
 * Incrementando [revision], la sessione attiva ricompone subito il nuovo stato condiviso, mentre
 * `updateAll()` risveglia i widget senza sessione aperta.
 */
object AppWidgetRefreshBus {
  private val lock = Any()
  private val counter = AtomicLong(0L)
  private val _revision = MutableStateFlow(0L)
  val revision: StateFlow<Long> = _revision.asStateFlow()

  private var lastObservedKey: AppWidgetRenderKey? = null
  private val lastMismatchRetryByWidget = HashMap<String, Pair<AppWidgetRenderKey, AppWidgetRenderKey>>()

  fun invalidate(): Long {
    val next = counter.incrementAndGet()
    _revision.value = next
    return next
  }

  /**
   * Registra l'ultima chiave emessa dai flussi osservati (`installAppWidgetUpdates`).
   * Restituisce `true`:
   * - sempre alla prima osservazione (`previous == null`), cosi' anche con piu' sessioni Glance
   *   attive nessuna sessione resta disallineata con uno stile precedente (l'emissione iniziale
   *   viene comunque conflata con quella di avvio di `snapshotUpdates`);
   * - in seguito solo quando la chiave normalizzata cambia davvero (`previous != key`).
   */
  internal fun onObserved(previous: AppWidgetRenderKey?, key: AppWidgetRenderKey): Boolean =
    synchronized(lock) {
      lastObservedKey = key
      lastMismatchRetryByWidget.clear()
      previous == null || previous != key
    }

  /**
   * Registra la chiave appena disegnata da una sessione [widgetId] in `buildBundle`.
   * Se nel frattempo i flussi avevano gia' osservato una chiave diversa, invalida subito una volta
   * sola per quella sessione cosi' si riallinea senza cicli infiniti.
   */
  internal fun recordRendered(widgetId: String, key: AppWidgetRenderKey): Boolean {
    val needsRefresh = synchronized(lock) {
      val observed = lastObservedKey
      if (observed != null && observed != key && lastMismatchRetryByWidget[widgetId] != (key to observed)) {
        lastMismatchRetryByWidget[widgetId] = key to observed
        true
      } else {
        if (observed == key) lastMismatchRetryByWidget.remove(widgetId)
        false
      }
    }
    if (needsRefresh) invalidate()
    return needsRefresh
  }

  /** Solo per i test unitari: azzera lo stato interno del bus. */
  internal fun resetForTesting() {
    synchronized(lock) {
      lastObservedKey = null
      lastMismatchRetryByWidget.clear()
    }
  }
}

/**
 * Notifica al widget un cambio di configurazione rilevante (lingua, notte/giorno su API 26-30,
 * scala del font) cosi' anche le sessioni attive si ridisegnano subito.
 */
fun notifyAppWidgetConfigurationChanged(context: Context, scope: CoroutineScope) {
  AppWidgetRefreshBus.invalidate()
  scope.launch {
    safeUpdateAllWidgets(context)
  }
}

private suspend fun safeUpdateAllWidgets(context: Context) {
  try {
    FluidWeatherAppWidget().updateAll(context)
  } catch (cancelled: CancellationException) {
    // Una cancellazione interna di wipe durante updateAll non deve uccidere l'osservatore globale.
    currentCoroutineContext().ensureActive()
  } catch (_: Exception) {
  }
}

/**
 * Cosa fa ridisegnare il widget: dati locali, stile/tema/accento (solo quando rilevanti) e unita'.
 *
 * Non usa `drop(1)` cieco: coordina l'ultima chiave osservata e l'ultima chiave renderizzata in
 * [AppWidgetRefreshBus] cosi' nessuna prima variazione viene mai scartata nemmeno in caso di corsa
 * col primo `buildBundle`.
 */
fun installAppWidgetUpdates(
  context: Context,
  scope: CoroutineScope,
  snapshotUpdates: Flow<Map<String, Long>>,
  engineSettings: Flow<EngineSettings>,
  unitPreferences: Flow<UnitPreferences>,
  cachedInputUpdates: Flow<*>? = null,
  widgetStyles: Flow<WidgetStyle> = flow { emit(WidgetStyle.SKY) },
  weatherAccent: Flow<AccentPreset?> = flow { emit(null) },
) {
  val renderKeyChanges: Flow<Unit> = flow {
    var lastObserved: AppWidgetRenderKey? = null
    combine(widgetStyles, engineSettings, weatherAccent, unitPreferences) { style, engine, accent, units ->
      AppWidgetRenderKey.of(style, engine, accent, units)
    }.collect { key ->
      val previous = lastObserved
      lastObserved = key
      if (AppWidgetRefreshBus.onObserved(previous, key)) emit(Unit)
    }
  }

  scope.launch {
    merge(
      // I dati: il ciclo ha appena scritto un'istantanea nuova.
      snapshotUpdates.map { },
      (cachedInputUpdates ?: emptyFlow<Any>()).map { },
      // Stile, tema/accento (filtrati in SKY) e unita' senza perdita della prima variazione.
      renderKeyChanges,
    )
      // Le sorgenti che possono muoversi insieme producono un solo ridisegno.
      .conflate()
      .collect {
        AppWidgetRefreshBus.invalidate()
        safeUpdateAllWidgets(context)
      }
  }
}
