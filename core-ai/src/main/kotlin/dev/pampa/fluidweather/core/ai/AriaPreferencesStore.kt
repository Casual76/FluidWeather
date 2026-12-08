package dev.pampa.fluidweather.core.ai

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** Preferenze locali minime per «Chiedi ad Aria» (nessuna chiave API ne' scelta modello). */
data class AriaPreferences(
  val includePageByDefault: Boolean = true,
)

class AriaPreferencesStore internal constructor(
  private val dataStore: DataStore<Preferences>,
) {
  constructor(context: Context) : this(
    PreferenceDataStoreFactory.create {
      context.applicationContext.preferencesDataStoreFile("aria_preferences")
    },
  )

  val preferences: Flow<AriaPreferences> = dataStore.data
    .catch { cause ->
      if (cause is IOException) emit(emptyPreferences()) else throw cause
    }
    .map { prefs ->
      AriaPreferences(includePageByDefault = prefs[KEY_INCLUDE_PAGE] ?: true)
    }

  suspend fun setIncludePageByDefault(include: Boolean) {
    dataStore.edit { it[KEY_INCLUDE_PAGE] = include }
  }

  /** Rollback CAS atomico della preferenza pagina in una sola transazione `DataStore.edit`. */
  suspend fun rollbackIncludePageByDefault(expected: Boolean, previous: Boolean) {
    dataStore.edit { prefs ->
      val current = prefs[KEY_INCLUDE_PAGE] ?: true
      if (current == expected) prefs[KEY_INCLUDE_PAGE] = previous
    }
  }

  private companion object {
    val KEY_INCLUDE_PAGE = booleanPreferencesKey("include_page_by_default")
  }
}
