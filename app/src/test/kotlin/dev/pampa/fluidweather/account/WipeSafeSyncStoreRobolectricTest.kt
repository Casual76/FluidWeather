package dev.pampa.fluidweather.account

import android.app.Application
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.sync.SqliteSyncStore
import dev.antigravity.fluidengine.sync.SyncChange
import dev.antigravity.fluidengine.sync.SyncDocument
import dev.antigravity.fluidengine.sync.SyncHlc
import dev.antigravity.fluidengine.sync.SyncJournalEntry
import dev.antigravity.fluidengine.sync.SyncStore
import dev.antigravity.fluidengine.sync.SyncStoreTransaction
import dev.antigravity.fluidengine.sync.SyncStoredRecord
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Prove Robolectric sul vero `SqliteSyncStore` in `noBackupFilesDir`:
 * - persistenza ownership PRIMA della prima transazione (sidecar + tag interno SQLite);
 * - fail-closed su DB orfano senza sidecar o con sidecar corrotto (`adoptLocalOnInitialSync = false`);
 * - blocco apertura SQLite durante recovery/finestra provvisoria (`canOpenStore = false`);
 * - eliminazione stretta di DB/WAL/SHM/meta su [WipeSafeSyncStore.wipeStrict] e invalidazione handle pre-wipe.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WipeSafeSyncStoreRobolectricTest {

  @Test
  fun sqliteSyncStorePersistsOwnershipAndWipesStrictlyWithZeroLeftovers() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val canOpen = AtomicBoolean(true)
    val store = WipeSafeSyncStore.forApp(context, canOpenStore = { canOpen.get() })
    val prepared = store.prepareForAccount("acc-1")
    assertTrue(prepared.metadata.adoptLocalOnInitialSync)
    assertTrue(store.metaFile.exists())
    assertTrue(store.dbFile.exists())

    val gen1 = prepared.generation
    val handle1 = store.handleFor(gen1, "acc-1")

    // Scrive un record e una voce nel journal sul vero SQLite WAL.
    handle1.transaction {
      putRecord(
        FluidWeatherSyncSpaces.PLACES.value,
        SyncStoredRecord(
          recordId = "p_1",
          local = SyncDocument.Empty,
          base = null,
          baseVersion = 0L,
          dirty = true,
        ),
      )
      appendJournal(
        FluidWeatherSyncSpaces.PLACES.value,
        SyncJournalEntry(1L, "p_1", SyncHlc(1000L, 0, "dev1"), SyncChange.Delete),
      )
    }
    assertTrue(
      store.writeMetadata(
        gen1,
        "acc-1",
        prepared.metadata.copy(initialSyncedSpaces = setOf(FluidWeatherSyncSpaces.PLACES.value)),
      ),
    )

    // Finestra recovery / provvisoria: canOpen == false impedisce qualsiasi transazione SQLite.
    canOpen.set(false)
    assertTrue(runCatching { handle1.transaction { spaces() } }.exceptionOrNull() is SyncStoreInvalidatedException)
    canOpen.set(true)

    // Wipe stretto: DB, WAL, SHM, journal e metadati devono sparire completamente.
    val gen2 = store.wipeStrict()
    assertTrue(gen2 > gen1)
    assertFalse(store.dbFile.exists())
    assertFalse(File(store.dbFile.parentFile, "${store.dbFile.name}-wal").exists())
    assertFalse(File(store.dbFile.parentFile, "${store.dbFile.name}-shm").exists())
    assertFalse(File(store.dbFile.parentFile, "${store.dbFile.name}-journal").exists())
    assertFalse(store.metaFile.exists())

    // Handle pre-wipe rifiuta qualsiasi accesso e NON ricrea il DB su disco.
    val err = runCatching { handle1.transaction { spaces() } }.exceptionOrNull()
    assertTrue(err is SyncStoreInvalidatedException)
    assertFalse(store.dbFile.exists())
    assertFalse(store.writeMetadata(gen1, "acc-1", SyncBridgeMetadata(accountId = "acc-1")))
    assertFalse(store.metaFile.exists())
  }

  @Test
  fun orphanDatabaseOrCorruptSidecarFailsClosedAndResetsWithAdoptLocalFalse() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val store = WipeSafeSyncStore.forApp(context)
    store.wipeStrict()

    // 1. Simula un DB SQLite orfano lasciato da A (senza sidecar fluid-sync-meta.json).
    SqliteSyncStore(context, WipeSafeSyncStore.DEFAULT_DB_NAME).use { raw ->
      raw.transaction {
        putRecord(
          FluidWeatherSyncSpaces.PLACES.value,
          SyncStoredRecord("p_orphan", SyncDocument.Empty, null, 0L, dirty = true),
        )
      }
    }
    assertTrue(store.dbFile.exists())
    assertFalse(store.metaFile.exists())

    // B apre lo store: deve fallire chiuso, azzerare il DB orfano e imporre adoptLocalOnInitialSync = false!
    val prepB = store.prepareForAccount("acc-B")
    assertFalse(prepB.metadata.adoptLocalOnInitialSync)
    assertEquals("acc-B", prepB.metadata.accountId)
    val spacesAfterOrphanReset = store.handleFor(prepB.generation, "acc-B").transaction { spaces() }
    assertTrue("DB orfano deve essere stato svuotato", spacesAfterOrphanReset.isEmpty())

    // 2. Sidecar corrotto: deve ugualmente azzerare il DB e fallire chiuso con adoptLocalOnInitialSync = false!
    store.handleFor(prepB.generation, "acc-B").transaction {
      putRecord(
        FluidWeatherSyncSpaces.PLACES.value,
        SyncStoredRecord("p_corrupt_case", SyncDocument.Empty, null, 0L, dirty = true),
      )
    }
    store.metaFile.writeText("{corrupt-json", Charsets.UTF_8)

    val prepC = store.prepareForAccount("acc-C")
    assertFalse(prepC.metadata.adoptLocalOnInitialSync)
    assertTrue(prepC.metadata.pendingLocalClearForSwitch)
    assertEquals("acc-C", prepC.metadata.accountId)
    val spacesAfterCorruptReset = store.handleFor(prepC.generation, "acc-C").transaction { spaces() }
    assertTrue("DB con sidecar corrotto deve essere stato svuotato", spacesAfterCorruptReset.isEmpty())

    // 3. DB preesistente privo di tag __fw_owner contenente SOLO metadati engine (es. clock/cursor,
    //    zero righe in records/journal) con sidecar valido: deve fallire chiuso e resettare il DB!
    assertTrue(
      store.writeMetadata(
        prepC.generation,
        "acc-C",
        prepC.metadata.copy(highWaterPlaceId = 100_000_000_042L, pendingLocalClearForSwitch = false),
      ),
    )
    // Sostituisce il file SQLite con un DB non taggato contenente solo `meta("", "clock")`.
    val store2 = WipeSafeSyncStore.forApp(context)
    File(store.dbFile.parentFile, store.dbFile.name).delete()
    File(store.dbFile.parentFile, "${store.dbFile.name}-wal").delete()
    File(store.dbFile.parentFile, "${store.dbFile.name}-shm").delete()
    SqliteSyncStore(context, WipeSafeSyncStore.DEFAULT_DB_NAME).use { raw ->
      raw.transaction {
        putMeta("", "clock", byteArrayOf(1, 2, 3))
      }
    }
    val prepMetaOnly = store2.prepareForAccount("acc-C")
    assertFalse("DB preesistente senza owner deve forzare adoptLocal = false", prepMetaOnly.metadata.adoptLocalOnInitialSync)
    assertTrue("DB preesistente senza owner deve imporre pendingLocalClearForSwitch", prepMetaOnly.metadata.pendingLocalClearForSwitch)
    // E il contatore monotono highWaterPlaceId sopravvive intatto attraverso il reset fail-closed!
    assertEquals(100_000_000_042L, prepMetaOnly.metadata.highWaterPlaceId)
    val clockAfterReset = store2.handleFor(prepMetaOnly.generation, "acc-C").transaction { meta("", "clock") }
    assertTrue("I metadati residui del DB non taggato devono essere stati azzerati", clockAfterReset == null)
    store2.wipeStrict()
  }

  @Test
  fun transientSqliteErrorDuringOwnershipCheckThrowsIoWithoutDestructiveReset() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val tmpDir = File(context.noBackupFilesDir, "transient-sqlite-test-${System.nanoTime()}").apply { mkdirs() }
    try {
      var failWith: RuntimeException? = null
      val backing = SqliteSyncStore(context, "transient_test_${System.nanoTime()}.db")
      val store = WipeSafeSyncStore(
        stateDir = tmpDir,
        dbFileName = "transient_owner.db",
        storeFactory = {
          object : SyncStore {
            override fun <T> transaction(block: SyncStoreTransaction.() -> T): T {
              failWith?.let { throw it }
              return backing.transaction(block)
            }
          }
        },
      )
      val initial = store.prepareForAccount("acc-1")
      assertTrue(initial.metadata.adoptLocalOnInitialSync)
      assertFalse(initial.metadata.pendingLocalClearForSwitch)
      store.handleFor(initial.generation, "acc-1").transaction {
        putRecord(
          FluidWeatherSyncSpaces.PLACES.value,
          SyncStoredRecord("p_keep", SyncDocument.Empty, null, 1L, dirty = false),
        )
      }

      // 1. Errore SQLite transitorio (`SQLiteDatabaseLockedException`): deve propagare IOException
      //    SENZA resettare il DB, SENZA impostare `pendingLocalClearForSwitch = true` e SENZA
      //    perdere `p_keep`!
      failWith = SQLiteDatabaseLockedException("database is locked")
      val err = runCatching { store.prepareForAccount("acc-1") }.exceptionOrNull()
      assertTrue("Errore SQLite transitorio deve propagare IOException, ottenuto $err", err is IOException)
      assertFalse(store.hasPendingStorageRecovery())

      // Alla ripresa normale il record e' ancora intatto e non c'e' stato alcun reset!
      failWith = null
      val recovered = store.prepareForAccount("acc-1")
      assertFalse(recovered.metadata.pendingLocalClearForSwitch)
      assertTrue(recovered.metadata.adoptLocalOnInitialSync)
      val stillThere = store.handleFor(recovered.generation, "acc-1").transaction {
        record(FluidWeatherSyncSpaces.PLACES.value, "p_keep") != null
      }
      assertTrue("Un errore SQLite transitorio non deve mai distruggere i dati", stillThere)

      // 2. Corruzione reale (`SQLiteDatabaseCorruptException`): solo questa innesca reset + pending clear!
      failWith = SQLiteDatabaseCorruptException("database disk image is malformed")
      val storeCorrupt = WipeSafeSyncStore(
        stateDir = tmpDir,
        dbFileName = "transient_owner.db",
        storeFactory = {
          val curFail = failWith
          if (curFail != null) {
            failWith = null
            object : SyncStore {
              override fun <T> transaction(block: SyncStoreTransaction.() -> T): T = throw curFail
            }
          } else {
            SqliteSyncStore(context, "transient_fresh_${System.nanoTime()}.db")
          }
        },
      )
      val afterCorrupt = storeCorrupt.prepareForAccount("acc-1")
      assertTrue("Corruzione reale deve impostare pendingLocalClearForSwitch", afterCorrupt.metadata.pendingLocalClearForSwitch)
      assertFalse("Corruzione reale deve forzare adoptLocal = false", afterCorrupt.metadata.adoptLocalOnInitialSync)
      backing.close()
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun transientSqliteErrorBeforeInitialOwnerStampDoesNotTriggerDestructiveReset() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val tmpDir = File(context.noBackupFilesDir, "virgin-stamp-transient-${System.nanoTime()}").apply { mkdirs() }
    try {
      val dbName = "virgin_stamp_${System.nanoTime()}.db"
      val failFirstTx = AtomicBoolean(true)
      var openCount = 0
      val store = WipeSafeSyncStore(
        stateDir = tmpDir,
        dbFileName = dbName,
        storeFactory = {
          openCount++
          // Crea il vero file SQLite vergine su disco (schema creato, ma NESSUNA riga/meta scritta!).
          val realSqlite = SqliteSyncStore(context, dbName)
          // Copia il file nella `tmpDir` se Robolectric lo apre in `databases/` cosi' `dbFilesExistLocked()` e' true!
          File(tmpDir, dbName).writeBytes(byteArrayOf(1, 2, 3, 4))
          object : SyncStore, java.io.Closeable {
            override fun <T> transaction(block: SyncStoreTransaction.() -> T): T {
              if (failFirstTx.compareAndSet(true, false)) {
                throw SQLiteDatabaseLockedException("transient lock before initial __fw_owner stamp")
              }
              return realSqlite.transaction(block)
            }
            override fun close() = realSqlite.close()
          }
        },
      )

      // 1. Il primo `prepareForAccount` crea lo schema SQLite vergine ma fallisce in modo transitorio
      //    PRIMA di scrivere `__fw_owner`: il sidecar ha `dbOwnershipStamped = false` e propaga IOException!
      val err = runCatching { store.prepareForAccount("acc-1") }.exceptionOrNull()
      assertTrue("Errore transitorio prima del timbro iniziale deve propagare IOException, ottenuto $err", err is IOException)
      assertTrue("Il file DB vergine esiste su disco", store.dbFile.exists())
      assertFalse("Nessun pending clear distruttivo su errore transitorio", store.hasPendingStorageRecovery())

      // 2. Il tentativo successivo trova il DB vergine + `dbOwnershipStamped == false`:
      //    timbra `__fw_owner` e `dbOwnershipStamped = true` SENZA alcun reset distruttivo!
      val recovered = store.prepareForAccount("acc-1")
      assertTrue("Non deve resettare adoptLocalOnInitialSync su errore transitorio iniziale", recovered.metadata.adoptLocalOnInitialSync)
      assertFalse("Non deve impostare pendingLocalClearForSwitch", recovered.metadata.pendingLocalClearForSwitch)
      assertTrue("dbOwnershipStamped deve diventare true dopo il primo timbro riuscito", recovered.metadata.dbOwnershipStamped)
      store.wipeStrict()
    } finally {
      tmpDir.deleteRecursively()
    }
  }
}
