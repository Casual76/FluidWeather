package dev.pampa.fluidweather.core.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.antigravity.fluidengine.vault.FluidVault
import dev.antigravity.fluidengine.vault.MemoryVaultKeystore
import dev.antigravity.fluidengine.vault.VaultAccess
import dev.antigravity.fluidengine.vault.VaultCipherOp
import dev.antigravity.fluidengine.vault.VaultException
import dev.antigravity.fluidengine.vault.VaultInvalidation
import dev.antigravity.fluidengine.vault.VaultKeystore
import dev.antigravity.fluidengine.vault.VaultUnavailability
import java.io.File
import java.io.IOException
import javax.crypto.AEADBadTagException
import javax.crypto.IllegalBlockSizeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 2.2.1 · Le chiavi salvate quando la cassaforte non si apre: per un momento, per sempre, o perche' il file e' rovinato. */
class ProviderKeysTroubleTest {

  @get:Rule val temp = TemporaryFolder()

  /** Il servizio delle chiavi di Android che, finche' [trouble] non e' nullo, risponde con quell'errore. */
  private class MoodyKeystore(private val real: MemoryVaultKeystore = MemoryVaultKeystore()) : VaultKeystore by real {
    @Volatile var trouble: (() -> VaultException)? = null
    @Volatile var refusals = 0
    override fun aesDecrypt(alias: String, iv: ByteArray): VaultCipherOp {
      trouble?.let { refusals++; throw it() }
      return real.aesDecrypt(alias, iv)
    }
    fun wipe() = real.wipe()

    /** Finche' e' vero Android non cancella le chiavi sue. */
    @Volatile var keepsAliases = false
    override fun delete(alias: String) {
      if (keepsAliases) throw VaultException.Unavailable(VaultUnavailability.KeystoreError)
      real.delete(alias)
    }
  }

  /** Un telefono: la sua cartella e il suo Keystore restano, l'app si apre e si chiude ([open]). */
  private inner class Phone(name: String) {
    val root: File = temp.newFolder(name)
    val keystore = MoodyKeystore()
    val vaultDir = File(root, "vault").apply { mkdirs() }
    val asideDir = File(root, "da-parte")
    val file get() = File(vaultDir, "provider_keys/datastore/keys.preferences_pb.fv")

    /** La scheda della sezione: la chiave del file, chiusa dal Keystore. */
    val card get() = File(vaultDir, "provider_keys.key")

    /** Il vecchio file in chiaro della 2.1.3, da cui la cassaforte prende le chiavi. */
    val legacy = File(root, ProviderKeysStore.LEGACY_FILE_NAME)

    /** Il telefono di chi aggiorna dalla 2.1.3: le chiavi stanno solo li'. */
    fun writeLegacy(key: String) = runBlocking {
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
      PreferenceDataStoreFactory.create(scope = scope) { legacy }.edit { it[stringPreferencesKey("key_openweathermap")] = key }
      scope.coroutineContext[Job]!!.let { it.cancel(); it.join() }
    }
    val aside get() = asideDir.listFiles { f -> f.name.startsWith("keys-") }.orEmpty().toList()

    fun open(
      forgetCopies: suspend () -> Unit = {},
      around: (ProviderKeysSource) -> ProviderKeysSource = { it },
      block: suspend (ProviderKeysStore) -> Unit,
    ) = runBlocking {
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
      try {
        val vault = FluidVault.create(dir = vaultDir, keystore = keystore, clock = { 0L }, scope = scope)
        val section = vault.section(ProviderKeysStore.VAULT_SECTION, VaultAccess.Device())
        // Uno solo per file, come nell'app: due insieme sullo stesso file DataStore li rifiuta.
        val oldStore by lazy { PreferenceDataStoreFactory.create(scope = scope) { legacy } }
        withTimeout(20_000L) {
          val source = ProviderKeysVault(section, { vaultDir }, { asideDir }, legacy, { oldStore }, scope)
          block(ProviderKeysStore(around(source), forgetCopies))
        }
      } finally {
        scope.coroutineContext[Job]!!.let { it.cancel(); it.join() }
      }
    }
  }

  private val saved = mapOf("openweathermap" to "chiave-owm", "meteosource" to "chiave-ms")

  private suspend fun ProviderKeysStore.saveAll() = saved.forEach { (id, key) -> set(id, key) }

  /** Il segno «da dire» arriva un attimo dopo la lettura: si aspetta, col tempo di [Phone.open]. */
  private suspend fun ProviderKeysStore.awaits(expected: ProviderKeysStatus) = status.first { it == expected }

  /** Gli errori che il Keystore da' anche quando le chiavi ci sono ancora. */
  private val passing = mapOf(
    "chiave che sembra persa" to { VaultException.Invalidated(VaultInvalidation.KeyLost) },
    "servizio che non risponde" to { VaultException.Unavailable(VaultUnavailability.KeystoreError) },
    "guasto generico durante la cifratura" to {
      VaultException.Corrupt(cause = IllegalBlockSizeException().apply { initCause(RuntimeException("servizio giu'")) })
    },
  )

  /** Le coroutine possono dare l'errore dentro una sua copia: la risposta non cambia. */
  @Test
  fun `un errore avvolto dice quello che dice da solo`() {
    fun damaged(cause: Throwable?, sectionOpened: Boolean = true): Boolean {
      val answers = listOf(VaultException.Corrupt(cause = cause), VaultException.Corrupt(cause = VaultException.Corrupt(cause = cause)))
        .map { CorruptionException("non si legge", it).isCertainlyDamaged(sectionOpened) }
      return answers.distinct().single()
    }
    assertTrue("il contenuto non passa il controllo", damaged(AEADBadTagException()))
    assertTrue("il file e' troncato", damaged(null))
    assertFalse("e' un guasto del Keystore", damaged(IllegalBlockSizeException()))
    assertFalse("la sezione non si e' aperta", damaged(AEADBadTagException(), sectionOpened = false))
    assertFalse("la sezione non si e' aperta", damaged(null, sectionOpened = false))
  }

  @Test
  fun `un guasto passeggero del servizio delle chiavi non cancella niente`() {
    for ((name, error) in passing) {
      val phone = Phone("guasto-" + name.filter { it.isLetter() })
      phone.open { it.saveAll() }
      val before = phone.file.readBytes()

      phone.keystore.trouble = error
      phone.open { store ->
        assertEquals("$name: intanto si legge vuoto", emptyMap<String, String>(), store.current())
        assertEquals(name, ProviderKeysStatus.Unreadable, store.status.first())
        assertTrue("$name: si e' riprovato almeno una volta", phone.keystore.refusals >= 2)
        // Chi incolla una chiave proprio adesso deve sapere che non e' stata salvata.
        assertNotNull("$name: il salvataggio dice di no", runCatching { store.set("openweathermap", "altra") }.exceptionOrNull())
      }
      assertArrayEquals("$name: il file non e' stato toccato", before, phone.file.readBytes())
      assertTrue("$name: niente messo da parte", phone.aside.isEmpty())

      phone.keystore.trouble = null
      phone.open { store ->
        assertEquals("$name: passato il guasto le chiavi ci sono", saved, store.current())
        assertEquals(ProviderKeysStatus.Ready, store.status.first())
      }
    }
  }

  @Test
  fun `chi sta guardando la pagina rivede le chiavi da solo appena il guasto passa`() {
    val phone = Phone("ritorno")
    phone.open { it.saveAll() }
    phone.keystore.trouble = passing.values.first()
    phone.open { store ->
      assertEquals(ProviderKeysStatus.Unreadable, store.status.first())
      // Sta ascoltando, il servizio torna, e nessuno tocca niente.
      val seen = mutableListOf<Map<String, String>>()
      store.keys.first { keys ->
        seen += keys
        phone.keystore.trouble = null
        keys.isNotEmpty()
      }
      assertEquals(listOf(emptyMap(), saved), seen)
    }
  }

  @Test
  fun `un guasto di un istante non si vede nemmeno`() {
    val phone = Phone("istante")
    phone.open { it.saveAll() }
    phone.keystore.trouble = { phone.keystore.trouble = null; VaultException.Invalidated(VaultInvalidation.KeyLost) }
    phone.open { store -> assertEquals(saved, store.current()) }
  }

  @Test
  fun `il file rovinato di certo si mette da parte, la persona lo sa e puo' reinserire`() {
    val phone = Phone("rovinato")
    phone.open { it.saveAll() }
    // Un byte del contenuto cambiato: la cifratura se ne accorge.
    val broken = phone.file.readBytes().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
    phone.file.writeBytes(broken)

    phone.open { store ->
      assertEquals(emptyMap<String, String>(), store.current())
      store.awaits(ProviderKeysStatus.Damaged)
      assertArrayEquals("il file rovinato e' intero, da parte", broken, phone.aside.single().readBytes())
      store.set("openweathermap", "chiave-nuova")
      assertEquals(mapOf("openweathermap" to "chiave-nuova"), store.current())
    }
    // Lo si dice finche' la persona non risponde, anche riaprendo l'app; poi basta.
    phone.open { store ->
      store.awaits(ProviderKeysStatus.Damaged)
      store.acknowledgeDamage()
      assertEquals(ProviderKeysStatus.Ready, store.status.first())
    }
    phone.open { store ->
      assertEquals(ProviderKeysStatus.Ready, store.status.first())
      assertEquals(mapOf("openweathermap" to "chiave-nuova"), store.current())
    }
  }

  @Test
  fun damagedLegacyFileLeavesOnlyTheWarningAndKeepsExistingVaultKeys() {
    val phone = Phone("vecchio-rovinato")
    phone.open { it.saveAll() }
    phone.legacy.writeBytes(byteArrayOf(0x0a, 0x7f))
    val tmp = File(phone.legacy.path + ".tmp").apply { writeText("prova") }
    phone.open { store ->
      assertEquals(saved, store.current())
      assertEquals(ProviderKeysStatus.Damaged, store.status.first())
      assertFalse(phone.legacy.exists())
      assertFalse(tmp.exists())
      assertEquals(listOf(ProviderKeysVault.NOTICE), phone.asideDir.list().orEmpty().toList())
    }
    phone.open { store ->
      assertTrue(store.damaged.first())
      store.acknowledgeDamage()
      assertEquals(ProviderKeysStatus.Ready, store.status.first())
    }
  }

  @Test
  fun failureToSaveLegacyDamageWarningPreventsSilentDeletion() {
    val phone = Phone("avviso-bloccato")
    val broken = byteArrayOf(0x0a, 0x7f)
    phone.legacy.writeBytes(broken)
    phone.asideDir.writeText("occupato")
    phone.open { store ->
      assertEquals(ProviderKeysStatus.Unreadable, store.status.first())
      assertArrayEquals(broken, phone.legacy.readBytes())
    }
    assertTrue(phone.asideDir.delete())
    phone.open { store ->
      assertTrue(store.current().isEmpty())
      assertEquals(ProviderKeysStatus.Damaged, store.status.first())
      assertFalse(phone.legacy.exists())
    }
  }

  @Test
  fun `un file vuoto o di altro si mette da parte`() {
    for ((name, content) in mapOf("vuoto" to ByteArray(0), "altro" to "non sono una cassaforte".toByteArray())) {
      val phone = Phone("intestazione-$name")
      phone.open { it.saveAll() }
      phone.file.writeBytes(content)
      phone.open { store ->
        assertEquals(name, emptyMap<String, String>(), store.current())
        assertEquals(name, ProviderKeysStatus.Damaged, store.status.first())
      }
      assertArrayEquals(name, content, phone.aside.single().readBytes())
    }
  }

  @Test
  fun `con la chiave persa davvero si riparte solo quando lo dice la persona`() {
    val phone = Phone("persa")
    phone.open { it.saveAll() }
    phone.keystore.wipe()
    phone.open { store ->
      assertEquals(ProviderKeysStatus.Unreadable, store.status.first())
      assertNotNull(runCatching { store.set("openweathermap", "nuova") }.exceptionOrNull())
      assertTrue("il file resta finche' la persona non decide", phone.file.exists())

      store.startOver()
      assertEquals(ProviderKeysStatus.Ready, store.status.first())
      store.set("openweathermap", "nuova")
      assertEquals(mapOf("openweathermap" to "nuova"), store.current())
    }
    phone.open { store -> assertEquals(mapOf("openweathermap" to "nuova"), store.current()) }
  }

  /** Dalla R39.5 l'engine consegna il guasto passeggero come IOException, con la causa vera dentro. */
  @Test
  fun `un salvataggio non riuscito si dice, e la chiave di prima resta`() = runBlocking {
    val saved = preferencesOf(stringPreferencesKey("key_openweathermap") to "chiave-owm")
    var readable = true
    var writable = false
    fun notNow() = IOException("per ora non disponibile", VaultException.Unavailable(VaultUnavailability.KeystoreError))
    val store = ProviderKeysStore(object : ProviderKeysSource {
      override fun open() = object : DataStore<Preferences> {
        override val data = flow { if (readable) emit(saved) else throw notNow() }
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) =
          if (writable) transform(saved) else throw notNow()
      }
      override val damaged = flowOf(false)
      override suspend fun acknowledgeDamage() = Unit
      override suspend fun forgetDamaged() = Unit
      override suspend fun reset() = error("niente si butta da solo")
    })

    assertTrue(runCatching { store.set("openweathermap", "nuova") }.exceptionOrNull() is IOException)
    store.state.first().let {
      assertEquals(ProviderKeysStatus.Unwritable, it.status)
      assertEquals(1, it.readableKeys?.size)
      assertEquals(mapOf("openweathermap" to "chiave-owm"), it.keys)
    }
    writable = true
    store.set("openweathermap", "nuova")
    assertEquals(ProviderKeysStatus.Ready, store.status.first())

    // Quando non si leggono, l'elenco vuoto arriva sempre insieme a «non si leggono»: mai come «nessuna chiave».
    readable = false
    store.state.first().let {
      assertEquals(emptyMap<String, String>(), it.keys)
      assertEquals(ProviderKeysStatus.Unreadable, it.status)
      assertEquals(null, it.readableKeys)
    }
  }

  @Test
  fun `chi toglie una chiave toglie prima le sue copie, e se non riesce lo sa`() {
    val phone = Phone("copie")
    var copies = true
    var stuck = true
    val forgetCopies: suspend () -> Unit = { if (stuck) throw IOException("file bloccato") else copies = false }
    phone.open { it.saveAll() }
    phone.open(forgetCopies) { store ->
      assertTrue(runCatching { store.set("openweathermap", null) }.exceptionOrNull() is IOException)
      assertEquals("la chiave non se ne va lasciando la copia", saved, store.current())
      assertEquals("la cassaforte si apre: nessun avviso", ProviderKeysStatus.Ready, store.status.first())

      stuck = false
      store.set("openweathermap", null)
      assertFalse(copies)
      assertEquals(saved - "openweathermap", store.current())

      copies = true
      store.startOver()
      assertFalse("anche ripartendo da vuoto", copies)
    }
  }

  @Test
  fun `la scheda della cassaforte rovinata non fa buttare il file delle chiavi, che e' buono`() {
    val phone = Phone("scheda")
    phone.open { it.saveAll() }
    val good = phone.card.readBytes()
    phone.card.writeBytes(good.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() })
    phone.open { store -> assertEquals(ProviderKeysStatus.Unreadable, store.status.first()) }
    assertTrue("niente messo da parte", phone.aside.isEmpty())

    phone.card.writeBytes(good)
    phone.open { store -> assertEquals(saved, store.current()) }
  }

  @Test
  fun `ripartendo da vuoto le chiavi non tornano dal vecchio file in chiaro`() {
    val phone = Phone("vecchio-file")
    phone.open { it.saveAll() }
    phone.writeLegacy("vecchia")
    phone.keystore.trouble = passing.values.first()
    phone.open { store ->
      assertEquals(ProviderKeysStatus.Unreadable, store.status.first())
      store.startOver()
    }
    assertFalse(phone.legacy.exists())
    phone.keystore.trouble = null
    phone.open { store -> assertEquals(emptyMap<String, String>(), store.current()) }
  }

  @Test
  fun `se togliere tutto non riesce le chiavi ci sono ancora`() {
    val phone = Phone("bloccato")
    phone.open { it.saveAll() }
    assertTrue(File(phone.asideDir, "keys-bloccato/dentro").mkdirs())
    phone.open { store ->
      assertTrue(runCatching { store.startOver() }.exceptionOrNull() is IOException)
      assertEquals(saved, store.current())
    }
  }

  @Test
  fun `se togliere tutto non riesce ci sono ancora anche le chiavi che stanno solo nel vecchio file`() {
    val phone = Phone("bloccato-vecchio")
    phone.writeLegacy("vecchia")
    phone.keystore.trouble = passing.values.first()
    assertTrue(File(phone.asideDir, "keys-bloccato/dentro").mkdirs())
    phone.open { store -> assertTrue(runCatching { store.startOver() }.exceptionOrNull() is IOException) }
    phone.keystore.trouble = null
    phone.open { store -> assertEquals(mapOf("openweathermap" to "vecchia"), store.current()) }
  }

  @Test
  fun `se il disco non toglie i file della cassaforte il vecchio file resta`() {
    val phone = Phone("disco-rifiuta")
    // La cassaforte e' nata ma le chiavi non ci sono ancora entrate: stanno solo nel file della 2.1.3.
    phone.open { it.saveAll() }
    assertTrue(phone.file.delete())
    phone.writeLegacy("vecchia")
    phone.keystore.trouble = passing.values.first()
    val stuck = File(phone.vaultDir, "provider_keys/bloccata").apply { assertTrue(File(this, "dentro").mkdirs()) }
    assertTrue(stuck.setWritable(false))
    try {
      phone.open { store -> assertTrue(runCatching { store.startOver() }.isFailure) }
    } finally {
      stuck.setWritable(true)
    }
    phone.keystore.trouble = null
    phone.open { store -> assertEquals(mapOf("openweathermap" to "vecchia"), store.current()) }
  }

  @Test
  fun `se Android non cancella la sua chiave le chiavi salvate se ne vanno lo stesso`() {
    val phone = Phone("android-rifiuta")
    phone.open { it.saveAll() }
    phone.writeLegacy("vecchia")
    phone.keystore.trouble = passing.values.first()
    phone.keystore.keepsAliases = true
    phone.open { store -> store.startOver() }
    assertFalse(phone.legacy.exists())
    phone.keystore.trouble = null
    phone.keystore.keepsAliases = false
    phone.open { store -> assertEquals(emptyMap<String, String>(), store.current()) }
  }

  /** Il servizio delle chiavi torna a rispondere proprio quando si comincia a togliere tutto. */
  private fun comesBack(phone: Phone): (ProviderKeysSource) -> ProviderKeysSource = { source ->
    object : ProviderKeysSource by source {
      override suspend fun reset() {
        phone.keystore.trouble = null
        source.reset()
      }
    }
  }

  @Test
  fun `cancella tutti i dati toglie le chiavi anche se la cassaforte si riapre a meta'`() {
    for ((name, error) in passing) {
      val phone = Phone("torna ${passing.keys.indexOf(name)}")
      phone.open { it.saveAll() }
      phone.writeLegacy("vecchia")
      phone.keystore.trouble = error
      phone.open(around = comesBack(phone)) { store ->
        assertEquals(name, ProviderKeysStatus.Unreadable, store.status.first())
        store.clear()
        assertEquals(name, emptyMap<String, String>(), store.current())
      }
      assertFalse(name, phone.legacy.exists())
      // Dal disco, con una cassaforte nuova: dentro non e' rimasto niente.
      phone.open { store -> assertEquals(name, emptyMap<String, String>(), store.current()) }
    }
  }

  @Test
  fun `chi toglie tutte le chiavi mentre si riaprono le ritrova, e lo sa`() {
    val phone = Phone("ritrovate")
    phone.open { it.saveAll() }
    phone.keystore.trouble = passing.values.first()
    phone.open(around = comesBack(phone)) { store ->
      assertEquals(ProviderKeysStatus.Unreadable, store.status.first())
      assertTrue(runCatching { store.startOver() }.exceptionOrNull() is VaultException.Unavailable)
      store.awaits(ProviderKeysStatus.Ready)
      assertEquals(saved, store.current())
      store.startOver()
      assertEquals(emptyMap<String, String>(), store.current())
    }
  }

  @Test
  fun `un salvataggio partito mentre lo svuotamento finisce non rimette la chiave`() {
    val phone = Phone("in-coda")
    phone.open { it.saveAll() }
    val cleared = CompletableDeferred<Unit>()
    val go = CompletableDeferred<Unit>()
    val slowEnd = { real: ProviderKeysSource ->
      object : ProviderKeysSource by real {
        override suspend fun forgetDamaged() {
          cleared.complete(Unit)
          go.await()
          real.forgetDamaged()
        }
      }
    }
    phone.open(around = slowEnd) { store ->
      coroutineScope {
        val wiping = async { store.clear() }
        cleared.await()
        // Le chiavi sono gia' vuote, lo svuotamento non ha ancora finito.
        assertTrue(runCatching { store.set("openweathermap", "tardi") }.exceptionOrNull() is IOException)
        go.complete(Unit)
        wiping.await()
      }
      assertEquals(emptyMap<String, String>(), store.current())
      store.set("openweathermap", "nuova")
      assertEquals("dopo si salva di nuovo", mapOf("openweathermap" to "nuova"), store.current())
    }
  }

  @Test
  fun `nemmeno un salvataggio partito durante lo svuotamento rimette la chiave`() {
    val phone = Phone("durante")
    phone.open { it.saveAll() }
    val waiting = List(2) { CompletableDeferred<Unit>() }
    val go = List(2) { CompletableDeferred<Unit>() }
    var calls = 0
    phone.open({ (calls++).let { waiting[it].complete(Unit); go[it].await() } }) { store ->
      coroutineScope {
        val wiping = async { store.startOver() }
        waiting[0].await()
        val saving = async { runCatching { store.set("openweathermap", "tardi") } }
        waiting[1].await()
        go[0].complete(Unit)
        wiping.await()
        go[1].complete(Unit)
        assertTrue(saving.await().exceptionOrNull() is IOException)
      }
      assertEquals(emptyMap<String, String>(), store.current())
    }
  }

  @Test
  fun `una cartella che non si legge non vale gia' vuota`() {
    assertEquals(emptyList<File>(), File(temp.root, "mai-creata").listFilesStrict())
    val notADir = temp.newFile("non-e-una-cartella")
    assertTrue(runCatching { notADir.listFilesStrict() }.exceptionOrNull() is IOException)
  }

  @Test
  fun `un salvataggio partito prima dello svuotamento non rimette la chiave`() {
    val phone = Phone("a-cavallo")
    phone.open { it.saveAll() }
    val entered = CompletableDeferred<Unit>()
    val go = CompletableDeferred<Unit>()
    phone.open({ entered.complete(Unit); go.await() }) { store ->
      coroutineScope {
        val saving = async { runCatching { store.set("openweathermap", "tardi") } }
        entered.await()
        store.clear()
        go.complete(Unit)
        assertTrue(saving.await().exceptionOrNull() is IOException)
      }
      assertEquals(emptyMap<String, String>(), store.current())
    }
    phone.open { store -> assertEquals(emptyMap<String, String>(), store.current()) }
  }

  @Test
  fun `cancella tutti i dati toglie le chiavi anche se non si aprono, e i file da parte`() {
    val phone = Phone("wipe")
    phone.open { it.saveAll() }
    phone.file.writeBytes(ByteArray(0))
    phone.open { store ->
      store.awaits(ProviderKeysStatus.Damaged)
      store.saveAll()
    }
    phone.keystore.wipe()
    phone.open { store ->
      store.clear()
      assertEquals(emptyMap<String, String>(), store.current())
      assertEquals(ProviderKeysStatus.Ready, store.status.first())
    }
    assertTrue("nessun file da parte", phone.aside.isEmpty())
    phone.open { store -> assertEquals(emptyMap<String, String>(), store.current()) }
    assertFalse(File(phone.asideDir, ProviderKeysVault.NOTICE).exists())
  }
}
