package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.antigravity.fluidengine.vault.FluidVault
import dev.antigravity.fluidengine.vault.VaultAccess
import dev.antigravity.fluidengine.vault.preferencesDataStore as vaultPreferencesDataStore
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update

/**
 * Vecchio DataStore in chiaro usato fino a FluidWeather 2.1.3. Conservato unicamente per la
 * migrazione automatica una tantum verso `engine-vault` (cifrato AES-256-GCM + Keystore/StrongBox)
 * e svuotato/eliminato subito dopo.
 */
private val Context.legacyProviderKeysStore: DataStore<Preferences> by preferencesDataStore(
  name = "provider_keys",
  corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * Le chiavi API dell'utente (BYO-key per OpenWeatherMap / Meteosource).
 *
 * Dalla migrazione a Fluid Engine 4.0 (Fase 0) le chiavi vivono dentro `engine-vault`
 * (`noBackupFilesDir/fluid-vault`, AES-256-GCM + Keystore/StrongBox): nessun segreto in chiaro
 * su disco, nessun segreto nei backup di sistema. Eventuali chiavi salvate prima dell'aggiornamento
 * nel vecchio DataStore `provider_keys` vengono migrate una tantum e rimosse dal file in chiaro.
 */
class ProviderKeysStore internal constructor(
  private val store: DataStore<Preferences>,
) {

  constructor(context: Context) : this(openVaultStore(context))

  private val reloadTrigger = MutableStateFlow(0L)
  private val hadReadFailure = AtomicBoolean(false)

  /** providerId -> chiave. Solo le chiavi presenti e non vuote. */
  @OptIn(ExperimentalCoroutinesApi::class)
  val keys: Flow<Map<String, String>> = reloadTrigger
    .flatMapLatest {
      store.data
        .onEach { hadReadFailure.set(false) }
        // Un errore I/O durante lettura o migrazione legacy non deve far crashare ne'
        // terminare i collector UI (RadarScreen, ProvidersScreen): emette mappa vuota e
        // resta pronto a riagganciare `store.data` al primo salvataggio riuscito.
        .catch { cause ->
          if (cause is IOException) {
            hadReadFailure.set(true)
            emit(emptyPreferences())
          } else {
            throw cause
          }
        }
    }
    .map { preferences ->
      preferences.asMap().entries
        .mapNotNull { (key, value) ->
          val id = key.name.removePrefix(PREFIX).takeIf { key.name.startsWith(PREFIX) }
          val secret = value as? String
          if (id != null && !secret.isNullOrBlank()) id to secret else null
        }
        .toMap()
    }

  suspend fun current(): Map<String, String> = keys.first()

  suspend fun set(providerId: String, key: String?) {
    store.edit { preferences ->
      val preferenceKey = stringPreferencesKey("$PREFIX$providerId")
      if (key.isNullOrBlank()) preferences -= preferenceKey else preferences[preferenceKey] = key
    }
    if (hadReadFailure.compareAndSet(true, false)) {
      reloadTrigger.update { it + 1L }
    }
  }

  /** Cancella tutte le chiavi API salvate nel vault (usato su uscita da remoto / wipe account). */
  suspend fun clear() {
    store.edit { it.clear() }
    if (hadReadFailure.compareAndSet(true, false)) {
      reloadTrigger.update { it + 1L }
    }
  }

  internal companion object {
    const val PREFIX = "key_"
    const val VAULT_SECTION = "provider_keys"
    const val VAULT_FILE = "keys"
    const val LEGACY_FILE_NAME = "provider_keys.preferences_pb"

    private fun openVaultStore(context: Context): DataStore<Preferences> {
      val appContext = context.applicationContext
      val section = FluidVault.get(appContext).section(VAULT_SECTION, VaultAccess.Device())
      return section.vaultPreferencesDataStore(
        fileName = VAULT_FILE,
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        migrations = listOf(
          LegacyProviderKeysMigration(
            legacyFile = File(appContext.filesDir, "datastore/$LEGACY_FILE_NAME"),
            legacyStore = { appContext.legacyProviderKeysStore },
          ),
        ),
      )
    }
  }
}

/**
 * Migra una tantum le chiavi `key_*` dal vecchio DataStore in chiaro allo store cifrato di
 * `engine-vault`, poi svuota e rimuove sia il file in chiaro sia eventuali `.tmp` residui.
 *
 * Gli errori di lettura in [migrate] vengono propagati cosi' DataStore annulla la migrazione
 * senza chiamare [cleanUp], preservando le chiavi legacy per il tentativo successivo. Analogamente
 * [cleanUp] fallisce se il file in chiaro o il `.tmp` restano su disco, cosi' DataStore ripete la
 * pulizia senza lasciare segreti in chiaro.
 */
internal class LegacyProviderKeysMigration(
  private val legacyFile: File,
  private val legacyStore: () -> DataStore<Preferences>,
) : DataMigration<Preferences> {

  private val legacyTempFile: File
    get() = File(legacyFile.parentFile, "${legacyFile.name}.tmp")

  override suspend fun shouldMigrate(currentData: Preferences): Boolean =
    legacyFile.exists() || legacyTempFile.exists()

  override suspend fun migrate(currentData: Preferences): Preferences {
    if (!legacyFile.exists()) return currentData
    val legacy = legacyStore().data.first()
    val mutable = currentData.toMutablePreferences()
    for ((key, value) in legacy.asMap()) {
      if (!key.name.startsWith(ProviderKeysStore.PREFIX)) continue
      val secret = value as? String ?: continue
      if (secret.isBlank()) continue
      val prefKey = stringPreferencesKey(key.name)
      // Una chiave gia' scritta nello store cifrato vince sul file legacy.
      if (mutable[prefKey].isNullOrBlank()) {
        mutable[prefKey] = secret
      }
    }
    return mutable.toPreferences()
  }

  override suspend fun cleanUp() {
    var clearFailure: Throwable? = null
    if (legacyFile.exists()) {
      try {
        legacyStore().edit { it.clear() }
      } catch (t: Throwable) {
        clearFailure = t
      }
    }
    val fileDeleted = !legacyFile.exists() || legacyFile.delete()
    val tempDeleted = !legacyTempFile.exists() || legacyTempFile.delete()
    if (!fileDeleted || !tempDeleted || legacyFile.exists() || legacyTempFile.exists()) {
      throw IOException(
        "Unable to delete legacy plaintext provider keys file(s): " +
          "fileExists=${legacyFile.exists()}, tempExists=${legacyTempFile.exists()}",
        clearFailure,
      )
    }
  }
}
