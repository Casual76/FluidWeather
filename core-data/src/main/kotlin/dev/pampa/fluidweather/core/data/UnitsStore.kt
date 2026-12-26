package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitOverrides
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WindUnit
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

private val Context.unitsStore: DataStore<Preferences> by preferencesDataStore(
  name = "units",
  corruptionHandler = syncCorruptionHandler,
)

/** Esito di un merge CAS atomico per-campo dentro una singola transazione `DataStore.edit`. */
data class SyncMergeOutcome<T>(
  val applied: Boolean,
  val hadConcurrentEdit: Boolean,
  val preApply: T,
  val written: T,
)

/**
 * Le unita' scelte dall'utente, una famiglia per volta; assente = dal paese del telefono.
 * Si salva il nome dell'enum: un valore sconosciuto (rinominato in un refactor) torna a null,
 * cioe' al default, senza migrazioni.
 */
class UnitsStore(
  private val context: Context,
  provisionalGate: StateFlow<Boolean>? = null,
) {

  private val country = MutableStateFlow(Locale.getDefault().country)

  private val rawOverrides: Flow<UnitOverrides> = context.unitsStore.data.map(::decodeOverrides)

  val overrides: Flow<UnitOverrides> = rawOverrides.gatedByProvisional(provisionalGate)

  /** Le unita' effettive: le scelte sopra il paese del locale corrente (aggiornato anche al cambio configurazione). */
  val preferences: Flow<UnitPreferences> = combine(overrides, country) { chosen, code ->
    chosen.resolve(code)
  }

  /** Chiamata da `Application.onConfigurationChanged` quando l'utente cambia paese o lingua di sistema. */
  fun refreshCountry(code: String = Locale.getDefault().country) {
    country.value = code
  }

  suspend fun currentOverrides(): UnitOverrides = rawOverrides.first()

  suspend fun currentOverridesForSync(): UnitOverrides = context.unitsStore.readForSync { prefs ->
    decodeOverrides(prefs).also { value ->
      prefs.checkSaved(Keys.Temperature, value.temperature?.name)
      prefs.checkSaved(Keys.Wind, value.wind?.name)
      prefs.checkSaved(Keys.Pressure, value.pressure?.name)
      prefs.checkSaved(Keys.Precipitation, value.precipitation?.name)
      prefs.checkSaved(Keys.Distance, value.distance?.name)
    }
  }

  suspend fun current(): UnitPreferences = currentOverrides().resolve(country.value)

  /**
   * Le unita' come stato sempre pronto, per chi non puo' sospendere.
   *
   * Serve ai testi delle notifiche: li' c'era un `runBlocking { current() }`, e quella lambda la
   * chiama anche il thread principale (la prova del ciclo dalle impostazioni), dove una lettura
   * bloccante del DataStore e' un ANR che aspetta il momento giusto. Il valore iniziale e' quello
   * del paese del locale: esattamente cio' che si otterrebbe senza scelte salvate.
   */
  fun preferencesIn(scope: CoroutineScope): StateFlow<UnitPreferences> = preferences.stateIn(
    scope,
    SharingStarted.Eagerly,
    UnitOverrides().resolve(Locale.getDefault().country),
  )

  suspend fun setTemperature(unit: TemperatureUnit?) = set(Keys.Temperature, unit?.name)

  suspend fun setWind(unit: WindUnit?) = set(Keys.Wind, unit?.name)

  suspend fun setPressure(unit: PressureUnit?) = set(Keys.Pressure, unit?.name)

  suspend fun setPrecipitation(unit: PrecipitationUnit?) = set(Keys.Precipitation, unit?.name)

  suspend fun setDistance(unit: DistanceUnit?) = set(Keys.Distance, unit?.name)

  /** Ripristina in una sola transazione tutte le famiglie al default del paese del dispositivo. */
  suspend fun resetAll() {
    replaceOverrides(UnitOverrides())
  }

  /** Applica tutti gli override delle unita' in una sola transazione (ripristino backup). */
  suspend fun replaceOverrides(overrides: UnitOverrides) {
    context.unitsStore.edit {
      it.remove(recoveredFromCorruption)
      write(SettingsWriter(it), overrides)
    }
  }

  suspend fun recoverIfNeeded(overrides: UnitOverrides?) {
    context.unitsStore.recoverFileIfNeeded { prefs ->
      if (overrides == null) return@recoverFileIfNeeded
      val writer = SettingsWriter(prefs, onlyMissing = true)
      write(writer, overrides)
    }
  }

  private fun write(writer: SettingsWriter, overrides: UnitOverrides) {
    writer[Keys.Temperature] = overrides.temperature?.name
    writer[Keys.Wind] = overrides.wind?.name
    writer[Keys.Pressure] = overrides.pressure?.name
    writer[Keys.Precipitation] = overrides.precipitation?.name
    writer[Keys.Distance] = overrides.distance?.name
  }

  /**
   * Rollback CAS atomico per-campo in una sola transazione `DataStore.edit`: ripristina ogni
   * famiglia da [previous] solo se e' ancora uguale a [expected] (preservando le modifiche utente
   * intervenute nel mezzo).
   */
  suspend fun rollbackOverrides(expected: UnitOverrides, previous: UnitOverrides) {
    context.unitsStore.edit { prefs ->
      val current = decodeOverrides(prefs)
      fun rollbackField(key: Preferences.Key<String>, cur: Enum<*>?, exp: Enum<*>?, prev: Enum<*>?) {
        if (cur == exp) {
          if (prev == null) prefs -= key else prefs[key] = prev.name
        }
      }
      rollbackField(Keys.Temperature, current.temperature, expected.temperature, previous.temperature)
      rollbackField(Keys.Wind, current.wind, expected.wind, previous.wind)
      rollbackField(Keys.Pressure, current.pressure, expected.pressure, previous.pressure)
      rollbackField(Keys.Precipitation, current.precipitation, expected.precipitation, previous.precipitation)
      rollbackField(Keys.Distance, current.distance, expected.distance, previous.distance)
    }
  }

  /**
   * Merge CAS atomico per-campo per la sincronizzazione multi-dispositivo in una singola
   * transazione `DataStore.edit`: ogni famiglia modificata dall'utente durante l'I/O di rete
   * (`live != captured`) resta intatta e non viene mai sovrascritta.
   */
  suspend fun mergeSynced(
    captured: UnitOverrides,
    remote: UnitOverrides,
    baseline: UnitOverrides?,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (UnitOverrides, UnitOverrides) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<UnitOverrides> {
    var outcome: SyncMergeOutcome<UnitOverrides>? = null
    context.unitsStore.edit { prefs ->
      val live = decodeOverrides(prefs)
      val hasBaseline = baseline != null
      var hadConcurrent = false
      fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T): T {
        if (liveVal != capVal) {
          hadConcurrent = true
          return liveVal
        }
        return if (replaceForeignLocal || !hasBaseline || remVal != baseVal) remVal else liveVal
      }
      val merged = UnitOverrides(
        temperature = pick(live.temperature, captured.temperature, remote.temperature, baseline?.temperature),
        wind = pick(live.wind, captured.wind, remote.wind, baseline?.wind),
        pressure = pick(live.pressure, captured.pressure, remote.pressure, baseline?.pressure),
        precipitation = pick(live.precipitation, captured.precipitation, remote.precipitation, baseline?.precipitation),
        distance = pick(live.distance, captured.distance, remote.distance, baseline?.distance),
      )
      val changed = merged != live
      if (changed) {
        beforeCommit(live, merged)
        fun write(key: Preferences.Key<String>, value: String?) {
          if (value == null) prefs -= key else prefs[key] = value
        }
        write(Keys.Temperature, merged.temperature?.name)
        write(Keys.Wind, merged.wind?.name)
        write(Keys.Pressure, merged.pressure?.name)
        write(Keys.Precipitation, merged.precipitation?.name)
        write(Keys.Distance, merged.distance?.name)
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

  private fun decodeOverrides(preferences: Preferences): UnitOverrides = UnitOverrides(
    temperature = preferences[Keys.Temperature]?.let { name -> TemperatureUnit.entries.firstOrNull { it.name == name } },
    wind = preferences[Keys.Wind]?.let { name -> WindUnit.entries.firstOrNull { it.name == name } },
    pressure = preferences[Keys.Pressure]?.let { name -> PressureUnit.entries.firstOrNull { it.name == name } },
    precipitation = preferences[Keys.Precipitation]?.let { name -> PrecipitationUnit.entries.firstOrNull { it.name == name } },
    distance = preferences[Keys.Distance]?.let { name -> DistanceUnit.entries.firstOrNull { it.name == name } },
  )

  private suspend fun set(key: Preferences.Key<String>, value: String?) {
    context.unitsStore.edit { if (value == null) it -= key else it[key] = value }
  }

  private object Keys {
    val Temperature = stringPreferencesKey("temperature")
    val Wind = stringPreferencesKey("wind")
    val Pressure = stringPreferencesKey("pressure")
    val Precipitation = stringPreferencesKey("precipitation")
    val Distance = stringPreferencesKey("distance")
  }
}
