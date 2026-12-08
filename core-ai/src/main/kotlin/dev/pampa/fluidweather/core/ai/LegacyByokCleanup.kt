package dev.pampa.fluidweather.core.ai

import android.content.Context
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pulizia idempotente dei residui dello stack BYOK rimosso nella migrazione PampAI-first (D-01):
 * - DataStore `ai_keys` (chiavi cifrate Groq / Gemini / OpenRouter);
 * - DataStore `ai` (vecchie preferenze provider/modelli);
 * - chiave AndroidKeyStore `fluidweather.ai`;
 * - directory `cacheDir/ai`.
 *
 * Viene eseguita una volta all'avvio di [AiAssistant] e nuovamente in `wipeAllData()`.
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

  internal fun run(
    filesDir: File,
    cacheDir: File,
    deleteKeystoreAlias: (String) -> Unit,
  ) {
    val datastoreDir = File(filesDir, "datastore")
    if (datastoreDir.isDirectory) {
      datastoreDir.listFiles()?.forEach { file ->
        if (LEGACY_DATASTORE_PREFIXES.any { prefix -> file.name == prefix || file.name.startsWith("$prefix.") }) {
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

  private fun deleteAndroidKeystoreAlias(alias: String) {
    val store = KeyStore.getInstance("AndroidKeyStore")
    store.load(null)
    if (store.containsAlias(alias)) {
      store.deleteEntry(alias)
    }
  }
}
