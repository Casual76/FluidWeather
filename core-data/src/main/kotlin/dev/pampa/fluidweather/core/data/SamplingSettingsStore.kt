package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.SamplingMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Il DataStore dell'app, separato da quello dell'engine (`fluid_engine`) per lo stesso motivo per
 * cui quello e' separato da noi: ognuno puo' migrare o azzerare il proprio file senza toccare
 * l'altro.
 */
internal val Context.fluidWeatherStore: DataStore<Preferences> by preferencesDataStore(
  name = "fluidweather",
  // Corrotto = si riparte da vuoto. Senza, ogni lettura E ogni scrittura falliscono per
  // sempre, in silenzio (i chiamanti hanno tutti un runCatching), e l'unico rimedio resta
  // cancellare i dati dell'app.
  corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

data class SamplingSettings(
  /** BILANCIATA finche' l'onboarding (fase 15) non fa scegliere esplicitamente. */
  val mode: SamplingMode = SamplingMode.BILANCIATA,
  /** Il toggle: monitoraggio continuo mentre l'app e' aperta. */
  val continuousWhileOpen: Boolean = false,
)

class SamplingSettingsStore(private val context: Context) {

  val settings: Flow<SamplingSettings> = context.fluidWeatherStore.data.map(::decodeSettings)

  suspend fun current(): SamplingSettings = settings.first()

  suspend fun setMode(mode: SamplingMode) {
    context.fluidWeatherStore.edit { it[Keys.Mode] = mode.name }
  }

  suspend fun setContinuousWhileOpen(enabled: Boolean) {
    context.fluidWeatherStore.edit { it[Keys.ContinuousWhileOpen] = enabled }
  }

  /** Scrive entrambe le preferenze di campionamento in una sola transazione (ripristino backup). */
  suspend fun replace(settings: SamplingSettings) {
    context.fluidWeatherStore.edit {
      it[Keys.Mode] = settings.mode.name
      it[Keys.ContinuousWhileOpen] = settings.continuousWhileOpen
    }
  }

  /** Rollback CAS atomico per-campo in una sola transazione `DataStore.edit`. */
  suspend fun rollback(expected: SamplingSettings, previous: SamplingSettings) {
    context.fluidWeatherStore.edit { prefs ->
      val current = decodeSettings(prefs)
      if (current.mode == expected.mode) prefs[Keys.Mode] = previous.mode.name
      if (current.continuousWhileOpen == expected.continuousWhileOpen) {
        prefs[Keys.ContinuousWhileOpen] = previous.continuousWhileOpen
      }
    }
  }

  private fun decodeSettings(preferences: Preferences): SamplingSettings = SamplingSettings(
    mode = preferences[Keys.Mode]?.let { name ->
      runCatching { SamplingMode.valueOf(name) }.getOrNull()
    } ?: SamplingSettings().mode,
    continuousWhileOpen = preferences[Keys.ContinuousWhileOpen] ?: false,
  )

  private object Keys {
    val Mode = stringPreferencesKey("sampling_mode")
    val ContinuousWhileOpen = booleanPreferencesKey("continuous_while_open")
  }
}

/**
 * L'override della fusione: "usa solo questo dove e' supportato". Null = cascata normale.
 * Vive accanto alle altre impostazioni dell'app; la UI arriva con Benchmark e Impostazioni.
 */
class FusionSettingsStore(private val context: Context) {

  val onlyProviderId: Flow<String?> = context.fluidWeatherStore.data.map { preferences ->
    preferences[OnlyProvider]?.takeIf { it.isNotBlank() }
  }

  suspend fun currentOnlyProviderId(): String? = onlyProviderId.first()

  suspend fun setOnlyProvider(providerId: String?) {
    context.fluidWeatherStore.edit { preferences ->
      if (providerId.isNullOrBlank()) preferences -= OnlyProvider else preferences[OnlyProvider] = providerId
    }
  }

  /** Rollback CAS atomico dell'override fusione in una sola transazione `DataStore.edit`. */
  suspend fun rollbackOnlyProvider(expected: String?, previous: String?) {
    val normalizedExpected = expected?.takeIf { it.isNotBlank() }
    context.fluidWeatherStore.edit { preferences ->
      val current = preferences[OnlyProvider]?.takeIf { it.isNotBlank() }
      if (current == normalizedExpected) {
        if (previous.isNullOrBlank()) preferences -= OnlyProvider else preferences[OnlyProvider] = previous
      }
    }
  }

  private companion object {
    val OnlyProvider = stringPreferencesKey("fusion_only_provider")
  }
}

data class LatestActivity(
  val kind: ActivityKind,
  val confidence: Int,
  val observedAtMillis: Long,
)

/**
 * L'ultima attivita' riconosciuta, scritta dal receiver e letta da chiunque stia per registrare
 * un campione. Vive su DataStore e non in memoria perche' worker e allarmi girano anche a
 * processo appena nato.
 */
class LatestActivityStore(private val context: Context) {

  val latest: Flow<LatestActivity?> = context.fluidWeatherStore.data.map { preferences ->
    val name = preferences[Keys.Kind] ?: return@map null
    val kind = runCatching { ActivityKind.valueOf(name) }.getOrNull() ?: return@map null
    LatestActivity(
      kind = kind,
      confidence = preferences[Keys.Confidence] ?: 0,
      observedAtMillis = preferences[Keys.ObservedAt] ?: 0L,
    )
  }

  suspend fun current(): LatestActivity? = latest.first()

  /**
   * Scrive l'attivita'. Con [inTransit] (auto o bici, decisa da chi riconosce) segna anche
   * *quando* ci si e' mossi: l'ultima attivita' da sola dice cosa si sta facendo adesso, ma "sono
   * in coda al semaforo" non cancella che un quarto d'ora fa si correva in autostrada, ed e'
   * quell'istante che dice se l'ultimo fix GPS e' ancora "qui".
   */
  suspend fun store(activity: LatestActivity, inTransit: Boolean = false) {
    context.fluidWeatherStore.edit { preferences ->
      preferences[Keys.Kind] = activity.kind.name
      preferences[Keys.Confidence] = activity.confidence
      preferences[Keys.ObservedAt] = activity.observedAtMillis
      if (inTransit) preferences[Keys.InTransitAt] = activity.observedAtMillis
    }
  }

  /** L'ultima volta che si e' stati in auto o in bici; null se non si e' mai saputo. */
  suspend fun lastInTransitMillis(): Long? =
    context.fluidWeatherStore.data.map { it[Keys.InTransitAt] }.first()

  /** Cancella l'ultima attivita' riconosciuta e l'orario di transito (wipe dati/account). */
  suspend fun clear() {
    context.fluidWeatherStore.edit { preferences ->
      preferences -= Keys.Kind
      preferences -= Keys.Confidence
      preferences -= Keys.ObservedAt
      preferences -= Keys.InTransitAt
    }
  }

  private object Keys {
    val Kind = stringPreferencesKey("latest_activity_kind")
    val Confidence = intPreferencesKey("latest_activity_confidence")
    val ObservedAt = longPreferencesKey("latest_activity_observed_at")
    val InTransitAt = longPreferencesKey("latest_activity_in_transit_at")
  }
}
