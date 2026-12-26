package dev.pampa.fluidweather.core.ai

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.pampa.fluidweather.core.data.readForSync
import dev.pampa.fluidweather.core.data.recoverFileIfNeeded
import dev.pampa.fluidweather.core.data.recoveredFromCorruption
import dev.pampa.fluidweather.core.data.syncCorruptionHandler
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull

/** Esito del merge CAS atomico della preferenza pagina Aria dentro una singola `DataStore.edit`. */
data class AriaPrefSyncMergeResult(
  val applied: Boolean,
  val hadConcurrentEdit: Boolean,
  val preApply: Boolean,
  val written: Boolean,
)

/** Preferenze locali minime per «Chiedi ad Aria» (nessuna chiave API ne' scelta modello). */
data class AriaPreferences(
  val includePageByDefault: Boolean = true,
)

class AriaPreferencesStore internal constructor(
  private val dataStore: DataStore<Preferences>,
  provisionalGate: StateFlow<Boolean>? = null,
) {
  constructor(
    context: Context,
    provisionalGate: StateFlow<Boolean>? = null,
  ) : this(
    PreferenceDataStoreFactory.create(corruptionHandler = syncCorruptionHandler) {
      context.applicationContext.preferencesDataStoreFile("aria_preferences")
    },
    provisionalGate,
  )

  private val rawPreferences: Flow<AriaPreferences> = dataStore.data
    .catch { cause ->
      if (cause is IOException) emit(emptyPreferences()) else throw cause
    }
    .map { prefs ->
      AriaPreferences(includePageByDefault = prefs[KEY_INCLUDE_PAGE] ?: true)
    }

  @OptIn(ExperimentalCoroutinesApi::class)
  val preferences: Flow<AriaPreferences> = if (provisionalGate == null) {
    rawPreferences
  } else {
    provisionalGate.flatMapLatest { provisional ->
      if (provisional) emptyFlow()
      else rawPreferences.mapNotNull { value -> if (provisionalGate.value) null else value }
    }
  }

  suspend fun current(): AriaPreferences = rawPreferences.first()

  suspend fun currentForSync(): AriaPreferences = dataStore.readForSync { prefs ->
    AriaPreferences(includePageByDefault = prefs[KEY_INCLUDE_PAGE] ?: true)
  }

  suspend fun recoverIfNeeded(include: Boolean?) {
    dataStore.recoverFileIfNeeded { prefs ->
      if (include != null && KEY_INCLUDE_PAGE !in prefs) prefs[KEY_INCLUDE_PAGE] = include
    }
  }

  suspend fun setIncludePageByDefault(include: Boolean) {
    dataStore.edit {
      it[KEY_INCLUDE_PAGE] = include
      it.remove(recoveredFromCorruption)
    }
  }

  /** Rollback CAS atomico della preferenza pagina in una sola transazione `DataStore.edit`. */
  suspend fun rollbackIncludePageByDefault(expected: Boolean, previous: Boolean) {
    dataStore.edit { prefs ->
      val current = prefs[KEY_INCLUDE_PAGE] ?: true
      if (current == expected) prefs[KEY_INCLUDE_PAGE] = previous
    }
  }

  /** Merge CAS atomico della preferenza pagina in una sola transazione `DataStore.edit`. */
  suspend fun mergeSyncedIncludePageByDefault(
    captured: Boolean,
    remote: Boolean,
    baseline: Boolean?,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (Boolean, Boolean) -> Unit = { _, _ -> },
  ): AriaPrefSyncMergeResult {
    var result: AriaPrefSyncMergeResult? = null
    dataStore.edit { prefs ->
      val live = prefs[KEY_INCLUDE_PAGE] ?: true
      val hadConcurrent = live != captured
      val merged = when {
        hadConcurrent -> live
        replaceForeignLocal || baseline == null || remote != baseline -> remote
        else -> live
      }
      val changed = merged != live
      if (changed) {
        beforeCommit(live, merged)
        prefs[KEY_INCLUDE_PAGE] = merged
      }
      result = AriaPrefSyncMergeResult(
        applied = changed,
        hadConcurrentEdit = hadConcurrent,
        preApply = live,
        written = merged,
      )
    }
    return result!!
  }

  private companion object {
    val KEY_INCLUDE_PAGE = booleanPreferencesKey("include_page_by_default")
  }
}
