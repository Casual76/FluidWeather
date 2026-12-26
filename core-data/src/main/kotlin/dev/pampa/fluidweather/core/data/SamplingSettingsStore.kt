package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.SamplingMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Il DataStore dell'app, separato da quello dell'engine (`fluid_engine`) per lo stesso motivo per
 * cui quello e' separato da noi: ognuno puo' migrare o azzerare il proprio file senza toccare
 * l'altro.
 */
internal val Context.fluidWeatherStore: DataStore<Preferences> by preferencesDataStore(
  name = "fluidweather",
  corruptionHandler = syncCorruptionHandler,
)

private val OnlyProvider = stringPreferencesKey("fusion_only_provider")

data class SamplingSettings(
  /** BILANCIATA finche' l'onboarding (fase 15) non fa scegliere esplicitamente. */
  val mode: SamplingMode = SamplingMode.BILANCIATA,
  /** Il toggle: monitoraggio continuo mentre l'app e' aperta. */
  val continuousWhileOpen: Boolean = false,
)

class SamplingSettingsStore(
  private val context: Context,
  provisionalGate: StateFlow<Boolean>? = null,
) {

  private val rawSettings: Flow<SamplingSettings> = context.fluidWeatherStore.data.map(::decodeSettings)

  val settings: Flow<SamplingSettings> = rawSettings.gatedByProvisional(provisionalGate)

  suspend fun current(): SamplingSettings = rawSettings.first()

  suspend fun currentForSync(): SamplingSettings = context.fluidWeatherStore.readForSync { prefs ->
    decodeSettings(prefs).also { value ->
      prefs.checkSaved(Keys.Mode, value.mode.name)
    }
  }

  suspend fun setMode(mode: SamplingMode) {
    context.fluidWeatherStore.edit { it[Keys.Mode] = mode.name }
  }

  suspend fun setContinuousWhileOpen(enabled: Boolean) {
    context.fluidWeatherStore.edit { it[Keys.ContinuousWhileOpen] = enabled }
  }

  /** Scrive entrambe le preferenze di campionamento in una sola transazione (ripristino backup). */
  suspend fun replace(settings: SamplingSettings) {
    context.fluidWeatherStore.edit {
      it.remove(recoveredFromCorruption)
      write(SettingsWriter(it), settings)
    }
  }

  suspend fun recoverIfNeeded(settings: SamplingSettings?, providerId: String?) {
    context.fluidWeatherStore.recoverFileIfNeeded { prefs ->
      if (settings == null) return@recoverFileIfNeeded
      val writer = SettingsWriter(prefs, onlyMissing = true)
      write(writer, settings)
      writer[OnlyProvider] = providerId
    }
  }

  private fun write(writer: SettingsWriter, settings: SamplingSettings) {
    writer[Keys.Mode] = settings.mode.name
    writer[Keys.ContinuousWhileOpen] = settings.continuousWhileOpen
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

  /** Merge CAS atomico per-campo in una sola transazione `DataStore.edit` per la sincronizzazione. */
  suspend fun mergeSynced(
    captured: SamplingSettings,
    remote: SamplingSettings,
    baseline: SamplingSettings?,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (SamplingSettings, SamplingSettings) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<SamplingSettings> {
    var outcome: SyncMergeOutcome<SamplingSettings>? = null
    context.fluidWeatherStore.edit { prefs ->
      val live = decodeSettings(prefs)
      var hadConcurrent = false
      fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T?): T {
        if (liveVal != capVal) {
          hadConcurrent = true
          return liveVal
        }
        return if (replaceForeignLocal || baseVal == null || remVal != baseVal) remVal else liveVal
      }
      val merged = SamplingSettings(
        mode = pick(live.mode, captured.mode, remote.mode, baseline?.mode),
        continuousWhileOpen = pick(
          live.continuousWhileOpen,
          captured.continuousWhileOpen,
          remote.continuousWhileOpen,
          baseline?.continuousWhileOpen,
        ),
      )
      val changed = merged != live
      if (changed) {
        beforeCommit(live, merged)
        prefs[Keys.Mode] = merged.mode.name
        prefs[Keys.ContinuousWhileOpen] = merged.continuousWhileOpen
      }
      outcome = SyncMergeOutcome(
        applied = changed,
        hadConcurrentEdit = hadConcurrent,
        preApply = live,
        written = merged,
      )
    }
    return outcome!!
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
class FusionSettingsStore internal constructor(
  private val dataStore: DataStore<Preferences>,
  provisionalGate: StateFlow<Boolean>? = null,
) {
  constructor(
    context: Context,
    provisionalGate: StateFlow<Boolean>? = null,
  ) : this(context.fluidWeatherStore, provisionalGate)

  private val rawOnlyProviderId: Flow<String?> = dataStore.data.map { preferences ->
    preferences[OnlyProvider]?.takeIf { it.isNotBlank() }
  }

  val onlyProviderId: Flow<String?> = rawOnlyProviderId.gatedByProvisional(provisionalGate)

  suspend fun currentOnlyProviderId(): String? = rawOnlyProviderId.first()

  suspend fun currentOnlyProviderIdForSync(): String? = dataStore.readForSync { it[OnlyProvider] }

  suspend fun setOnlyProvider(providerId: String?) {
    dataStore.edit { preferences ->
      if (providerId.isNullOrBlank()) preferences -= OnlyProvider else preferences[OnlyProvider] = providerId
    }
  }

  /** Rollback CAS atomico dell'override fusione in una sola transazione `DataStore.edit`. */
  suspend fun rollbackOnlyProvider(expected: String?, previous: String?) {
    val normalizedExpected = expected?.takeIf { it.isNotBlank() }
    dataStore.edit { preferences ->
      val current = preferences[OnlyProvider]?.takeIf { it.isNotBlank() }
      if (current == normalizedExpected) {
        if (previous.isNullOrBlank()) preferences -= OnlyProvider else preferences[OnlyProvider] = previous
      }
    }
  }

  /** Merge CAS atomico dell'override fusione in una sola transazione `DataStore.edit`. */
  suspend fun mergeSynced(
    captured: String?,
    remote: String?,
    hasBaseline: Boolean,
    baseline: String?,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (String?, String?) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<String?> {
    val normCap = captured?.takeIf { it.isNotBlank() }
    val normRem = remote?.takeIf { it.isNotBlank() }
    val normBase = baseline?.takeIf { it.isNotBlank() }
    var outcome: SyncMergeOutcome<String?>? = null
    dataStore.edit { preferences ->
      val live = preferences[OnlyProvider]?.takeIf { it.isNotBlank() }
      val hadConcurrent = live != normCap
      val merged = when {
        hadConcurrent -> live
        replaceForeignLocal || !hasBaseline || normRem != normBase -> normRem
        else -> live
      }
      val changed = merged != live
      if (changed) {
        beforeCommit(live, merged)
        if (merged == null) preferences -= OnlyProvider else preferences[OnlyProvider] = merged
      }
      outcome = SyncMergeOutcome(
        applied = changed,
        hadConcurrentEdit = hadConcurrent,
        preApply = live,
        written = merged,
      )
    }
    return outcome!!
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
 * processo appena nato. Cio' che ha una data oltre adesso non si legge: vedi [DataAge.CLOCK_SKEW_MILLIS].
 */
class LatestActivityStore(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {

  private fun Long.isPast() = this <= clock() + DataAge.CLOCK_SKEW_MILLIS

  val latest: Flow<LatestActivity?> = context.fluidWeatherStore.data.map { preferences ->
    val name = preferences[Keys.Kind] ?: return@map null
    val kind = runCatching { ActivityKind.valueOf(name) }.getOrNull() ?: return@map null
    LatestActivity(
      kind = kind,
      confidence = preferences[Keys.Confidence] ?: 0,
      observedAtMillis = preferences[Keys.ObservedAt] ?: 0L,
    ).takeIf { it.observedAtMillis.isPast() }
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
      if (activity.kind != ActivityKind.STILL) preferences[Keys.MovedAt] = activity.observedAtMillis
    }
  }

  /** Ci si e' mossi anche se i sensori non l'hanno visto: lo dice il barometro. */
  suspend fun storeMoved(atMillis: Long) {
    context.fluidWeatherStore.edit { it[Keys.MovedAt] = atMillis }
  }

  /** L'ultima volta che si e' stati in auto o in bici; null se non si e' mai saputo. */
  suspend fun lastInTransitMillis(): Long? =
    context.fluidWeatherStore.data.map { it[Keys.InTransitAt] }.first()?.takeIf { it.isPast() }

  /** L'ultima volta che il telefono non era fermo di sicuro; null se non e' mai successo. */
  suspend fun lastMovedMillis(): Long? = context.fluidWeatherStore.data.map { it[Keys.MovedAt] }.first()?.takeIf { it.isPast() }

  /** Cancella l'ultima attivita' riconosciuta e l'orario di transito (wipe dati/account). */
  suspend fun clear() {
    context.fluidWeatherStore.edit { preferences ->
      preferences -= Keys.Kind
      preferences -= Keys.Confidence
      preferences -= Keys.ObservedAt
      preferences -= Keys.InTransitAt
      preferences -= Keys.MovedAt
    }
  }

  private object Keys {
    val Kind = stringPreferencesKey("latest_activity_kind")
    val Confidence = intPreferencesKey("latest_activity_confidence")
    val ObservedAt = longPreferencesKey("latest_activity_observed_at")
    val InTransitAt = longPreferencesKey("latest_activity_in_transit_at")
    val MovedAt = longPreferencesKey("latest_activity_moved_at")
  }
}
