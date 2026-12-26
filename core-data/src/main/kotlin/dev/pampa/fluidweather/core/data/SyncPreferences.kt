package dev.pampa.fluidweather.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import java.io.IOException
import kotlinx.coroutines.flow.first

// DataStore riparte dai valori di serie per la UI. Anche dopo un riavvio, non mandarli
// agli altri dispositivi finche' le impostazioni non vengono riscritte per intero.
internal val recoveredFromCorruption = booleanPreferencesKey("recovered_from_corruption")
internal val syncCorruptionHandler = ReplaceFileCorruptionHandler<Preferences> {
  preferencesOf(recoveredFromCorruption to true)
}

internal suspend fun <T> DataStore<Preferences>.readForSync(decode: (Preferences) -> T): T {
  val prefs = data.first()
  return try {
    if (prefs[recoveredFromCorruption] == true) throw IOException("File delle preferenze illeggibile")
    decode(prefs)
  } catch (error: ClassCastException) {
    throw IOException("Tipo di preferenza non valido", error)
  }
}

// Una preferenza assente ha un valore di serie. Una presente ma sconosciuta no.
internal fun <T> Preferences.checkSaved(key: Preferences.Key<T>, decoded: T?) {
  if (this[key]?.let { it != decoded } == true) throw IOException("Preferenza non riconosciuta")
}
