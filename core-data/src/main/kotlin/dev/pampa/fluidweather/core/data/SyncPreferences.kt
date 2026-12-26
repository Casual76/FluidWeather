package dev.pampa.fluidweather.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import java.io.IOException
import kotlinx.coroutines.flow.first

// Il backup puo' leggere il file ricreato. Prima del confronto col cloud lo si riempie
// dalla copia sincronizzata di questo account, anche dopo un riavvio.
val recoveredFromCorruption = booleanPreferencesKey("recovered_from_corruption")
val syncCorruptionHandler = ReplaceFileCorruptionHandler<Preferences> {
  preferencesOf(recoveredFromCorruption to true)
}

suspend fun DataStore<Preferences>.recoverFileIfNeeded(fill: (MutablePreferences) -> Unit) {
  if (!readForSync { it[recoveredFromCorruption] == true }) return
  edit { prefs ->
    if (prefs.remove(recoveredFromCorruption) == true) fill(prefs)
  }
}

// Durante il recupero restano le scelte fatte dopo il guasto.
internal class SettingsWriter(private val prefs: MutablePreferences, private val onlyMissing: Boolean = false) {
  operator fun <T> set(key: Preferences.Key<T>, value: T?) {
    if (onlyMissing && key in prefs) return
    if (value == null) prefs.remove(key) else prefs[key] = value
  }
}

class UnreadablePreferenceException(message: String, cause: Throwable? = null) : IOException(message, cause)

suspend fun <T> DataStore<Preferences>.readForSync(decode: (Preferences) -> T): T {
  val prefs = data.first()
  return try {
    decode(prefs)
  } catch (error: ClassCastException) {
    throw UnreadablePreferenceException("Tipo di preferenza non valido", error)
  }
}

// Una preferenza assente ha un valore di serie. Una presente ma sconosciuta no.
internal fun <T> Preferences.checkSaved(key: Preferences.Key<T>, decoded: T?) {
  if (this[key]?.let { it != decoded } == true) throw UnreadablePreferenceException("Preferenza non riconosciuta")
}
