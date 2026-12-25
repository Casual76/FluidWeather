package dev.pampa.fluidweather.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.antigravity.fluidengine.vault.FluidVault
import dev.antigravity.fluidengine.vault.MemoryVaultKeystore
import dev.antigravity.fluidengine.vault.VaultAccess
import dev.antigravity.fluidengine.vault.preferencesDataStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Un DataStore gia' fatto, senza file da mettere da parte. */
private class FixedSource(private val store: DataStore<Preferences>) : ProviderKeysSource {
  override fun open(): DataStore<Preferences> = store
  override val damaged: Flow<Boolean> = flowOf(false)
  override suspend fun acknowledgeDamage() = Unit
  override suspend fun forgetDamaged() = Unit
  override suspend fun reset() = Unit
}

class ProviderKeysStoreTest {

  @get:Rule val temp = TemporaryFolder()

  @Test
  fun `chiavi salvate in engine-vault restano cifrate su disco e leggibili dallo store`() = runBlocking {
    val dir = temp.newFolder("vault-basic")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val vault = FluidVault.create(
        dir = dir,
        keystore = MemoryVaultKeystore(),
        clock = { 0L },
        scope = scope,
      )
      val section = vault.section(ProviderKeysStore.VAULT_SECTION, VaultAccess.Device())
      val ds = section.preferencesDataStore(
        fileName = ProviderKeysStore.VAULT_FILE,
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
      )
      val store = ProviderKeysStore(FixedSource(ds))

      val secretOwm = "owm-super-secret-value-12345"
      val secretMs = "ms-another-secret-67890"
      store.set("openweathermap", secretOwm)
      store.set("meteosource", secretMs)

      assertEquals(mapOf("openweathermap" to secretOwm, "meteosource" to secretMs), store.current())

      // Nessun file nella cartella della cassaforte deve contenere i segreti in chiaro.
      val allFiles = dir.walkTopDown().filter { it.isFile }.toList()
      assertTrue("attesi file cifrati su disco", allFiles.isNotEmpty())
      allFiles.forEach { file ->
        val raw = file.readBytes().decodeToString()
        assertFalse("segreto OWM in chiaro in ${file.name}", secretOwm in raw)
        assertFalse("segreto Meteosource in chiaro in ${file.name}", secretMs in raw)
      }

      // Cancellazione chiave.
      store.set("openweathermap", "   ")
      assertEquals(mapOf("meteosource" to secretMs), store.current())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `migra automaticamente le chiavi legacy in chiaro nella cassaforte ed elimina il file vecchio`() = runBlocking {
    val legacyDir = temp.newFolder("legacy")
    val legacyFile = File(legacyDir, ProviderKeysStore.LEGACY_FILE_NAME)
    val vaultDir = temp.newFolder("vault-migrated")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val legacyDs = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = { legacyFile },
      )
      val legacySecret = "legacy-plain-owm-key-999"
      legacyDs.edit { prefs ->
        prefs[stringPreferencesKey("${ProviderKeysStore.PREFIX}openweathermap")] = legacySecret
        prefs[stringPreferencesKey("${ProviderKeysStore.PREFIX}empty")] = "   "
        prefs[stringPreferencesKey("unrelated")] = "ignored"
      }
      assertTrue("il file legacy deve esistere prima della migrazione", legacyFile.exists())

      val vault = FluidVault.create(
        dir = vaultDir,
        keystore = MemoryVaultKeystore(),
        clock = { 0L },
        scope = scope,
      )
      val section = vault.section(ProviderKeysStore.VAULT_SECTION, VaultAccess.Device())
      val migratedDs = section.preferencesDataStore(
        fileName = ProviderKeysStore.VAULT_FILE,
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        migrations = listOf(LegacyProviderKeysMigration(legacyFile) { legacyDs }),
        scope = scope,
      )
      val store = ProviderKeysStore(FixedSource(migratedDs))

      assertEquals(mapOf("openweathermap" to legacySecret), store.current())
      assertFalse("il file legacy in chiaro deve essere rimosso dopo la migrazione", legacyFile.exists())
      vaultDir.walkTopDown().filter { it.isFile }.forEach { file ->
        assertFalse("segreto migrato trovato in chiaro in ${file.name}", legacySecret in file.readBytes().decodeToString())
      }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `errore di lettura legacy non cancella il file e consente il recupero al tentativo successivo`() = runBlocking {
    val legacyDir = temp.newFolder("legacy-retry")
    val legacyFile = File(legacyDir, ProviderKeysStore.LEGACY_FILE_NAME)
    val vaultDir = temp.newFolder("vault-retry")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val realLegacyDs = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = { legacyFile },
      )
      val legacySecret = "owm-retry-secret-777"
      realLegacyDs.edit { prefs ->
        prefs[stringPreferencesKey("${ProviderKeysStore.PREFIX}openweathermap")] = legacySecret
      }
      var failRead = true
      val flakyLegacyDs = object : DataStore<Preferences> {
        override val data: Flow<Preferences> = flow {
          if (failRead) throw IOException("simulated transient I/O error")
          realLegacyDs.data.collect { emit(it) }
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
          realLegacyDs.updateData(transform)
      }

      val vault = FluidVault.create(
        dir = vaultDir,
        keystore = MemoryVaultKeystore(),
        clock = { 0L },
        scope = scope,
      )
      val section = vault.section(ProviderKeysStore.VAULT_SECTION, VaultAccess.Device())
      val ds = section.preferencesDataStore(
        fileName = ProviderKeysStore.VAULT_FILE,
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        migrations = listOf(LegacyProviderKeysMigration(legacyFile) { flakyLegacyDs }),
        scope = scope,
      )
      val store = ProviderKeysStore(FixedSource(ds))
      val newSecret = "ms-saved-while-open-888"
      val firstEmpty = CompletableDeferred<Map<String, String>>()
      val recoveredBoth = CompletableDeferred<Map<String, String>>()

      // Un unico collector vivo (come ProvidersScreen.collectAsState): dopo IOException riceve
      // mappa vuota ma resta vivo e, appena un salvataggio riesce, riceve entrambe le chiavi.
      val collector = launch {
        store.keys.collect { map ->
          if (!firstEmpty.isCompleted) {
            firstEmpty.complete(map)
          } else if (map.size == 2 && !recoveredBoth.isCompleted) {
            recoveredBoth.complete(map)
          }
        }
      }
      try {
        assertEquals(emptyMap<String, String>(), withTimeout(5_000L) { firstEmpty.await() })
        assertTrue("il file legacy deve restare intatto dopo errore di lettura", legacyFile.exists())

        failRead = false
        store.set("meteosource", newSecret)

        assertEquals(
          mapOf("openweathermap" to legacySecret, "meteosource" to newSecret),
          withTimeout(5_000L) { recoveredBoth.await() },
        )
        assertFalse("dopo la migrazione riuscita il file legacy va eliminato", legacyFile.exists())
      } finally {
        collector.cancel()
      }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `cleanUp rimuove anche file tmp orfani e segnala errore se non riesce a cancellare`() = runBlocking {
    val dir = temp.newFolder("legacy-tmp")
    val legacyFile = File(dir, ProviderKeysStore.LEGACY_FILE_NAME)
    val tmpFile = File(dir, "${ProviderKeysStore.LEGACY_FILE_NAME}.tmp")
    tmpFile.writeText("partial-plaintext-secret")

    val orphanMigration = LegacyProviderKeysMigration(legacyFile) {
      error("legacyStore non deve essere aperto quando esiste solo .tmp")
    }
    assertTrue("shouldMigrate deve rilevare il .tmp orfano", orphanMigration.shouldMigrate(emptyPreferences()))
    assertEquals(emptyPreferences(), orphanMigration.migrate(emptyPreferences()))
    orphanMigration.cleanUp()
    assertFalse("il .tmp orfano deve essere eliminato", tmpFile.exists())

    // Simula un file non eliminabile (directory non vuota allo stesso path): cleanUp deve fallire.
    val unremovableDir = File(dir, "unremovable")
    unremovableDir.mkdirs()
    File(unremovableDir, "child").writeText("lock")
    val failingMigration = LegacyProviderKeysMigration(unremovableDir) {
      object : DataStore<Preferences> {
        override val data: Flow<Preferences> = flow { emit(emptyPreferences()) }
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
      }
    }
    try {
      failingMigration.cleanUp()
      fail("cleanUp deve lanciare IOException se il file legacy resta su disco")
    } catch (_: IOException) {
      // atteso
    }
  }
}
