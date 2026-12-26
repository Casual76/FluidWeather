package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.antigravity.fluidengine.vault.FluidVault
import dev.antigravity.fluidengine.vault.VaultAccess
import dev.antigravity.fluidengine.vault.VaultException
import dev.antigravity.fluidengine.vault.VaultSection
import dev.antigravity.fluidengine.vault.preferencesDataStore as vaultPreferencesDataStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Vecchio DataStore in chiaro usato fino a FluidWeather 2.1.3. Conservato unicamente per la
 * migrazione automatica una tantum verso `engine-vault` (cifrato AES-256-GCM + Keystore/StrongBox)
 * e svuotato/eliminato subito dopo.
 */
private val Context.legacyProviderKeysStore: DataStore<Preferences> by preferencesDataStore(
  name = "provider_keys",
)

/** Come stanno le chiavi salvate ([ProviderKeysStore.status]). */
enum class ProviderKeysStatus {
  /** Si leggono (o non ce n'e' nessuna). */
  Ready,

  /** Ci sono, ma adesso non si aprono: di solito il servizio delle chiavi di Android non risponde per un momento. */
  Unreadable,

  /** Si leggono, ma l'ultimo salvataggio non e' riuscito perche' la cassaforte non si apre. Quelle di prima restano. */
  Unwritable,

  /** Il file era rovinato di certo: le chiavi mancanti vanno inserite di nuovo. */
  Damaged,
}

/**
 * Le chiavi e come stanno, lette insieme: quando non si leggono [keys] e' vuota, e solo [status] dice che non vuol dire
 * «nessuna chiave». Non e' una `data class` di proposito: il suo testo non deve portare le chiavi in un registro.
 */
class ProviderKeysState internal constructor(val keys: Map<String, String>, val status: ProviderKeysStatus) {
  /** Null se non si leggono, mappa vuota se non ce ne sono. */
  val readableKeys: Map<String, String>? get() = keys.takeUnless { status == ProviderKeysStatus.Unreadable }
}

/**
 * Le chiavi API dell'utente (BYO-key per OpenWeatherMap / Meteosource).
 *
 * Dalla migrazione a Fluid Engine 4.0 (Fase 0) le chiavi vivono dentro `engine-vault`
 * (`noBackupFilesDir/fluid-vault`, AES-256-GCM + Keystore/StrongBox): nessun segreto in chiaro
 * su disco, nessun segreto nei backup di sistema. Eventuali chiavi salvate prima dell'aggiornamento
 * nel vecchio DataStore `provider_keys` vengono migrate una tantum e rimosse dal file in chiaro.
 *
 * **Un guasto non cancella le chiavi (2.2.1).** Se la cassaforte non si apre, qui si legge «nessuna chiave» e si
 * riprova da soli, ma sul disco non si scrive niente: vedi [isCertainlyDamaged] per l'unico caso in cui si riparte
 * da vuoto, e [ProviderKeysVault.setAside] per dove finisce il file.
 */
class ProviderKeysStore internal constructor(
  private val source: ProviderKeysSource,
  /**
   * Toglie le copie di una chiave fuori dalla cassaforte, prima che la chiave cambi o se ne vada. Se lancia la chiave
   * resta, e chi l'ha chiesto vede che non e' riuscito: chi toglie una chiave si aspetta che sparisca davvero.
   */
  private val forgetCopies: suspend () -> Unit = {},
) {

  constructor(context: Context, forgetCopies: suspend () -> Unit = {}) : this(openVault(context), forgetCopies)

  private class Reading(val keys: Map<String, String>, val readable: Boolean)

  @Volatile private var store: DataStore<Preferences> = source.open()
  private val wipeMutex = Mutex()
  private val reloadTrigger = MutableStateFlow(0L)
  private val hadReadFailure = AtomicBoolean(false)

  /** Cresce quando uno svuotamento comincia e quando finisce: dispari vuol dire in corso. Vedi [set]. */
  private val wipes = AtomicLong(0L)

  /** Vero se l'ultimo salvataggio non e' riuscito perche' la cassaforte non si apre. */
  private val writeRefused = MutableStateFlow(false)

  @OptIn(ExperimentalCoroutinesApi::class)
  private val readings: Flow<Reading> = reloadTrigger.flatMapLatest {
    store.data
      .map { Reading(it.savedKeys(), readable = true) }
      .onEach { hadReadFailure.set(false) }
      // Un errore di lettura o della migrazione non deve far crashare ne' terminare chi ascolta (RadarScreen,
      // ProvidersScreen): legge «nessuna chiave» e si riprova. Il primo tentativo e' subito e in silenzio: un guasto
      // di un istante non si vede nemmeno.
      .retryWhen { cause, attempt ->
        if (!cause.isVaultTrouble()) return@retryWhen false
        hadReadFailure.set(true)
        if (attempt > 0) emit(Reading(emptyMap(), readable = false))
        delay(retryDelayMillis(attempt))
        true
      }
  }

  /** providerId -> chiave. Solo le chiavi presenti e non vuote. */
  val keys: Flow<Map<String, String>> = readings.map { it.keys }

  /** Per chi mostra le chiavi alla persona. */
  val state: Flow<ProviderKeysState> =
    combine(readings, writeRefused, source.damaged) { reading, refused, damaged ->
      val status = when {
        !reading.readable -> ProviderKeysStatus.Unreadable
        refused -> ProviderKeysStatus.Unwritable
        damaged -> ProviderKeysStatus.Damaged
        else -> ProviderKeysStatus.Ready
      }
      ProviderKeysState(reading.keys, status)
    }

  val status: Flow<ProviderKeysStatus> = state.map { it.status }.distinctUntilChanged()

  /** Vero finche' la persona non sa che il file delle chiavi era rovinato. Non apre la cassaforte. */
  val damaged: Flow<Boolean> = source.damaged

  suspend fun current(): Map<String, String> = keys.first()

  suspend fun set(providerId: String, key: String?) {
    val before = wipes.get()
    forgetCopies()
    write { preferences ->
      // Un salvataggio partito prima di uno svuotamento, o durante, non deve rimettere la chiave dopo.
      if (before % 2 != 0L || wipes.get() != before) throw IOException("le chiavi sono state cancellate nel frattempo")
      val preferenceKey = stringPreferencesKey("$PREFIX$providerId")
      if (key.isNullOrBlank()) preferences -= preferenceKey else preferences[preferenceKey] = key
    }
  }

  /** Riprova adesso a leggere le chiavi, senza aspettare il prossimo tentativo. */
  fun retry() {
    writeRefused.value = false
    reloadTrigger.update { it + 1L }
  }

  /** La persona ha letto che il file era rovinato: non glielo si dice piu'. */
  suspend fun acknowledgeDamage() = source.acknowledgeDamage()

  /**
   * Butta le chiavi salvate e la chiave della cassaforte che non si apre piu', e riparte da vuoto. E' una scelta della
   * persona (o del wipe): mai da soli.
   */
  suspend fun startOver() = wiping { resetSource() }

  private suspend fun resetSource() = withContext(NonCancellable) {
    forgetCopies()
    try {
      source.reset()
    } finally {
      // Anche se la pulizia si ferma a meta', i vecchi DataStore sono gia' chiusi: serve comunque quello nuovo.
      store = source.open()
      retry()
    }
  }

  private suspend fun wiping(block: suspend () -> Unit) = wipeMutex.withLock {
    wipes.incrementAndGet()
    try {
      block()
    } finally {
      wipes.incrementAndGet()
    }
  }

  /** Cancella tutte le chiavi API salvate nel vault (usato su uscita da remoto / wipe account). */
  suspend fun clear() = wiping {
    try {
      write { it.clear() }
    } catch (error: Exception) {
      if (!error.isVaultTrouble()) throw error
      // Non si aprono, ma si devono cancellare lo stesso. Se intanto si sono riaperte la cassaforte non butta niente e lo dice
      // (engine 4.0.1): allora basta svuotarla. Il secondo giro svuota anche il vecchio file in chiaro, se la migrazione non
      // era mai riuscita.
      try {
        resetSource()
      } catch (_: VaultException.Unavailable) {
      }
      write { it.clear() }
    }
    source.forgetDamaged()
  }

  private suspend fun write(change: (MutablePreferences) -> Unit) {
    try {
      store.edit { change(it) }
    } catch (error: Exception) {
      // Un disco pieno non e' una cassaforte che non si apre: lo dice gia' il tasto che non salva.
      if (error.comesFromVault()) writeRefused.value = true
      throw error
    }
    writeRefused.value = false
    if (hadReadFailure.compareAndSet(true, false)) {
      reloadTrigger.update { it + 1L }
    }
  }

  private fun Preferences.savedKeys(): Map<String, String> = asMap().entries
    .mapNotNull { (key, value) ->
      val id = key.name.removePrefix(PREFIX).takeIf { key.name.startsWith(PREFIX) }
      val secret = value as? String
      if (id != null && !secret.isNullOrBlank()) id to secret else null
    }
    .toMap()

  internal companion object {
    const val PREFIX = "key_"
    const val VAULT_SECTION = "provider_keys"
    const val VAULT_FILE = "keys"
    const val LEGACY_FILE_NAME = "provider_keys.preferences_pb"

    /** Dove finiscono i file rovinati: fuori dalla cassaforte, che [VaultSection.reset] svuota, e fuori dal backup. */
    const val ASIDE_DIR = "provider_keys_da_parte"

    /** Quanto si aspetta prima di riprovare a leggere: subito, poi sempre piu' di rado. */
    fun retryDelayMillis(attempt: Long): Long = when (attempt) {
      0L -> 150L
      1L -> 2_000L
      2L -> 5_000L
      3L -> 15_000L
      else -> 60_000L
    }

    private fun openVault(context: Context): ProviderKeysVault {
      val appContext = context.applicationContext
      val legacyFile = File(appContext.filesDir, "datastore/$LEGACY_FILE_NAME")
      return ProviderKeysVault(
        section = FluidVault.get(appContext).section(VAULT_SECTION, VaultAccess.Device()),
        vaultDir = { File(appContext.noBackupFilesDir, "fluid-vault/${FluidVault.DefaultSection}") },
        asideDir = { File(appContext.noBackupFilesDir, ASIDE_DIR) },
        legacyFile = legacyFile,
        legacyStore = { appContext.legacyProviderKeysStore },
      )
    }
  }
}

/** Da dove vengono le chiavi: la cassaforte ([ProviderKeysVault]), o un DataStore qualsiasi nelle prove. */
internal interface ProviderKeysSource {
  /** Il DataStore di adesso. Dopo [reset] ne da' uno nuovo, vuoto. */
  fun open(): DataStore<Preferences>

  /** Vero se un file era rovinato e la persona non l'ha ancora saputo. */
  val damaged: Flow<Boolean>

  suspend fun acknowledgeDamage()

  /** Cancella i file messi da parte. */
  suspend fun forgetDamaged()

  suspend fun reset()
}

/**
 * Le chiavi nella cassaforte dell'engine. Il gestore dei guasti di DataStore, di serie, scrive subito il valore vuoto
 * sopra il file che non si legge: qui lo fa solo se il file e' rovinato di certo, e solo dopo averlo messo da parte.
 */
internal class ProviderKeysVault(
  private val section: VaultSection,
  private val vaultDir: () -> File,
  private val asideDir: () -> File,
  private val legacyFile: File,
  private val legacyStore: () -> DataStore<Preferences>,
  private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
  private val wall: () -> Long = System::currentTimeMillis,
) : ProviderKeysSource {

  private val noticeChanged = MutableStateFlow(0L)
  private val notice: File get() = File(asideDir(), NOTICE)

  override val damaged: Flow<Boolean> =
    noticeChanged.map { notice.exists() }.flowOn(Dispatchers.IO).distinctUntilChanged()

  override fun open(): DataStore<Preferences> = section.vaultPreferencesDataStore(
    fileName = ProviderKeysStore.VAULT_FILE,
    corruptionHandler = ReplaceFileCorruptionHandler { error ->
      // Rilanciare lascia il file com'e': la prossima lettura riprova.
      if (!error.isCertainlyDamaged(sectionOpened = section.isOpen)) throw error
      setAside()
      emptyPreferences()
    },
    migrations = listOf(LegacyProviderKeysMigration(legacyFile, onCorrupt = {
      // Il vecchio file e' in chiaro: si conserva solo l'avviso, mai una copia.
      createNotice()
      noticeChanged.update { it + 1L }
    }, legacyStore = legacyStore)),
    scope = scope,
  )

  private fun createNotice(): Boolean {
    val dir = asideDir()
    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("la cartella da parte non si crea")
    val created = notice.createNewFile()
    if (!notice.isFile) throw IOException("avviso delle chiavi non salvato")
    return created
  }

  /** Sposta il file rovinato fuori dalla cassaforte, ancora cifrato, e lascia scritto che la persona lo deve sapere. */
  private fun setAside() {
    val file = File(vaultDir(), "${section.name}/datastore/${ProviderKeysStore.VAULT_FILE}.preferences_pb.fv")
    if (!file.exists()) throw IOException("il file delle chiavi non e' dove dovrebbe: non si tocca niente")
    val created = createNotice()
    if (!file.renameTo(File(asideDir(), "$ASIDE_PREFIX${wall()}.fv"))) {
      if (created) notice.delete()
      throw IOException("il file delle chiavi non si sposta: resta dov'e'")
    }
    runCatching { asideFiles().sortedByDescending { it.name }.drop(KEPT).forEach { it.delete() } }
    noticeChanged.update { it + 1L }
  }

  override suspend fun acknowledgeDamage() = withContext(Dispatchers.IO) {
    notice.delete()
    noticeChanged.update { it + 1L }
  }

  override suspend fun forgetDamaged() = withContext(Dispatchers.IO) {
    (asideFiles() + notice).forEach(::deleteStrict)
    noticeChanged.update { it + 1L }
  }

  /**
   * Prima i file da parte, che non servono piu'; poi la cassaforte, che lancia se il disco non toglie i suoi file, o se la
   * chiave che non apriva adesso risponde. Per ultimo il vecchio file in chiaro, che puo' essere l'unico ad avere le chiavi.
   */
  override suspend fun reset() {
    forgetDamaged()
    section.reset()
    withContext(Dispatchers.IO) {
      deleteStrict(File(legacyFile.path + ".tmp"))
      deleteStrict(legacyFile)
    }
  }

  private fun deleteStrict(file: File) {
    Files.deleteIfExists(file.toPath())
  }

  private fun asideFiles(): List<File> = asideDir().listFilesStrict().filter { it.name.startsWith(ASIDE_PREFIX) }

  internal companion object {
    const val NOTICE = "da-dire"
    const val ASIDE_PREFIX = "keys-"

    /** Quanti file rovinati si tengono. */
    const val KEPT = 3
  }
}

/** Un guasto della cassaforte o del disco: si riprova. Tutto il resto e' un difetto, e sale. */
internal fun Throwable.isVaultTrouble(): Boolean = this is IOException || this is VaultException

/**
 * Vero se la colpa e' della cassaforte e non del disco. La causa si cerca anche dentro: dalla R39.5 un guasto passeggero
 * del servizio delle chiavi esce dal DataStore come [IOException].
 */
internal fun Throwable.comesFromVault(): Boolean =
  generateSequence(this) { it.cause }.take(8).any { it is VaultException || it is CorruptionException }

/**
 * Vero solo se il file e' rovinato di certo: l'intestazione non e' quella della cassaforte, o il contenuto non passa il
 * controllo della cifratura con la sezione aperta ([sectionOpened]): se la sezione non si e' aperta il guasto e' nella sua
 * scheda o nella sua chiave, e il file puo' essere buono. Una chiave che «non c'e'» ([VaultException.Invalidated]) non e'
 * un file rovinato: il servizio delle chiavi di Android risponde cosi' anche quando non sta bene lui. Nemmeno un
 * [VaultException.Corrupt] nato da un altro errore, che il Keystore usa anche per i suoi guasti. Nel dubbio non si scrive.
 */
internal fun CorruptionException.isCertainlyDamaged(sectionOpened: Boolean): Boolean = when (val why = cause) {
  null -> true
  is VaultException.Corrupt -> {
    // Passando da un filo all'altro le coroutine possono avvolgere l'errore in una sua copia: conta quello piu' dentro.
    val first = generateSequence(why) { it.cause as? VaultException.Corrupt }.last()
    sectionOpened && (first.cause == null || first.cause is AEADBadTagException)
  }
  else -> false
}

/**
 * Migra una tantum le chiavi `key_*` dal vecchio DataStore in chiaro allo store cifrato di
 * `engine-vault`, poi svuota e rimuove sia il file in chiaro sia eventuali `.tmp` residui.
 *
 * Gli errori di lettura passeggeri in [migrate] vengono propagati cosi' DataStore annulla la migrazione
 * senza chiamare [cleanUp], preservando le chiavi legacy per il tentativo successivo. Analogamente
 * [cleanUp] fallisce se il file in chiaro o il `.tmp` restano su disco, cosi' DataStore ripete la
 * pulizia senza lasciare segreti in chiaro.
 */
internal class LegacyProviderKeysMigration(
  private val legacyFile: File,
  private val onCorrupt: (CorruptionException) -> Unit = { throw it },
  private val legacyStore: () -> DataStore<Preferences>,
) : DataMigration<Preferences> {

  private val legacyTempFile: File
    get() = File(legacyFile.parentFile, "${legacyFile.name}.tmp")

  override suspend fun shouldMigrate(currentData: Preferences): Boolean =
    legacyFile.exists() || legacyTempFile.exists()

  override suspend fun migrate(currentData: Preferences): Preferences {
    if (!legacyFile.exists()) return currentData
    val legacy = try {
      legacyStore().data.first()
    } catch (error: CorruptionException) {
      onCorrupt(error)
      return currentData
    }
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
