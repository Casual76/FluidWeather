package dev.pampa.fluidweather.core.ai

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pulizia idempotente dei residui dello stack BYOK rimosso nella migrazione PampAI-first (D-01):
 * - DataStore `ai_keys` (chiavi cifrate Groq / Gemini / OpenRouter);
 * - DataStore `ai` (vecchie preferenze provider/modelli);
 * - chiave AndroidKeyStore `fluidweather.ai`;
 * - directory `cacheDir/ai`.
 *
 * Viene eseguita una volta all'avvio di [AiAssistant] (best-effort) e in modalita' stretta
 * ([runStrict]) su wipe da remoto, propagando [IOException] su residui non eliminabili.
 */
object LegacyByokCleanup {

  const val LEGACY_KEYSTORE_ALIAS = "fluidweather.ai"
  private val LEGACY_DATASTORE_PREFIXES = listOf("ai_keys.preferences_pb", "ai.preferences_pb")

  suspend fun run(context: Context) {
    val app = context.applicationContext
    withContext(Dispatchers.IO) {
      run(
        filesDir = app.filesDir,
        cacheDir = app.cacheDir,
        deleteKeystoreAlias = ::deleteAndroidKeystoreAlias,
      )
    }
  }

  /**
   * Variante stretta per il wipe da remoto (`PampaAccount.onWiped`): lancia [IOException] se un
   * file DataStore legacy, la cartella `cacheDir/ai` o la chiave nel Keystore non possono essere
   * eliminati, cosi' R2 ripete il wipe invece di considerarlo riuscito.
   */
  suspend fun runStrict(context: Context) {
    val app = context.applicationContext
    withContext(Dispatchers.IO) {
      runStrict(
        filesDir = app.filesDir,
        cacheDir = app.cacheDir,
        deleteKeystoreAlias = ::deleteAndroidKeystoreAliasStrict,
      )
    }
  }

  internal fun run(
    filesDir: File,
    cacheDir: File,
    deleteKeystoreAlias: (String) -> Unit,
  ) {
    val datastoreDir = File(filesDir, "datastore")
    if (datastoreDir.isDirectory) {
      datastoreDir.listFiles()?.forEach { file ->
        if (isLegacyDatastoreFile(file.name)) {
          runCatching { file.delete() }
        }
      }
    }
    val legacyCache = File(cacheDir, "ai")
    if (legacyCache.exists()) {
      runCatching { legacyCache.deleteRecursively() }
    }
    runCatching { deleteKeystoreAlias(LEGACY_KEYSTORE_ALIAS) }
  }

  internal fun runStrict(
    filesDir: File,
    cacheDir: File,
    deleteKeystoreAlias: (String) -> Unit,
  ) {
    val datastoreDir = File(filesDir, "datastore")
    if (datastoreDir.isDirectory) {
      val entries = datastoreDir.listFiles()
        ?: throw IOException("Impossibile ispezionare la cartella datastore durante il wipe")
      entries.forEach { file ->
        if (isLegacyDatastoreFile(file.name) && (!file.delete() || file.exists())) {
          throw IOException("Impossibile eliminare il file legacy ${file.name}")
        }
      }
    }
    val legacyCache = File(cacheDir, "ai")
    if (legacyCache.exists() && (!legacyCache.deleteRecursively() || legacyCache.exists())) {
      throw IOException("Impossibile eliminare la cache legacy AI")
    }
    deleteKeystoreAlias(LEGACY_KEYSTORE_ALIAS)
  }

  private fun isLegacyDatastoreFile(name: String): Boolean =
    LEGACY_DATASTORE_PREFIXES.any { prefix -> name == prefix || name.startsWith("$prefix.") }

  private fun deleteAndroidKeystoreAlias(alias: String) {
    val store = KeyStore.getInstance("AndroidKeyStore")
    store.load(null)
    if (store.containsAlias(alias)) {
      store.deleteEntry(alias)
    }
  }

  private fun deleteAndroidKeystoreAliasStrict(alias: String) {
    val store = try {
      KeyStore.getInstance("AndroidKeyStore")
    } catch (missing: KeyStoreException) {
      // Su JVM / Robolectric il provider AndroidKeyStore non esiste: nessun alias puo' esistere.
      if (missing.cause is NoSuchAlgorithmException ||
        missing.message?.contains("not found", ignoreCase = true) == true
      ) {
        return
      }
      throw IOException("AndroidKeyStore non disponibile durante il wipe", missing)
    }
    try {
      store.load(null)
      if (store.containsAlias(alias)) {
        store.deleteEntry(alias)
      }
    } catch (failure: Exception) {
      throw IOException("Impossibile eliminare la chiave legacy $alias", failure)
    }
  }
}
