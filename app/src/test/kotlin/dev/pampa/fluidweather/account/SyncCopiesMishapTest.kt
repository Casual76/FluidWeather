package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.backup.BackupFile
import dev.antigravity.fluidengine.account.backup.BackupPackage
import dev.antigravity.fluidengine.sync.MemorySyncRelay
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushResult
import dev.antigravity.fluidengine.sync.SyncRelay
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.pampa.fluidweather.account.FluidWeatherSyncServiceTest.InMemoryGateway
import dev.pampa.fluidweather.account.FluidWeatherSyncServiceTest.TestDevice
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RoutineWindow
import java.io.File
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * E-386 · Le copie quando qualcosa va storto a meta' giro: la rete che cade, la persona che tocca mentre si scarica, un file
 * rovinato, una riga che non si puo' ancora leggere. Nessuna riga sparisce dall'account senza che qualcuno l'abbia tolta.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncCopiesMishapTest {
  private val root: File = Files.createTempDirectory("fw-copie-guai").toFile()
  private var now = 1_788_000_000_000L
  private val oldKey = AppKeyResult.Ok(1, mapOf(1 to ByteArray(32) { 1 }))
  private val newKey = AppKeyResult.Ok(2, mapOf(1 to ByteArray(32) { 1 }, 2 to ByteArray(32) { 2 }))
  private val relay = MemorySyncRelay(now = { now })

  @After fun clean() { root.deleteRecursively() }

  /** Il cloud visto da un telefono, con un imprevisto alla volta sullo spazio [space]. */
  private inner class Line(private val space: SyncSpaceId) : SyncRelay {
    /** Una volta sola, appena scaricato. */
    var afterPull: (() -> Unit)? = null
    /** Il prossimo invio cade cosi'. */
    var failPush: SyncFailure? = null
    /** Le righe degli altri non arrivano ancora. */
    var blind = false

    override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
      if (space != this.space) return relay.pull(space, since, limit)
      if (blind) return SyncPullResult.Rows(emptyList(), since, hasMore = false)
      return relay.pull(space, since, limit).also { afterPull?.let { action -> afterPull = null; action() } }
    }

    override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
      failPush?.takeIf { space == this.space }?.let { failPush = null; throw SyncRelayException(it) }
      return relay.push(space, batch)
    }
  }

  /** Il cloud che al primo giro risponde fino a [stops], e li' chiede di aspettare: quello prima e' scaricato, ma non si manda niente. */
  private fun busyOnce(stops: SyncSpaceId) = object : SyncRelay by relay {
    var once = true
    override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
      if (space == stops && once) { once = false; throw SyncRelayException(SyncFailure.RetryLater(30_000L)) }
      return relay.pull(space, since, limit)
    }
  }

  private fun phone(name: String, line: SyncRelay = relay, gateway: InMemoryGateway = InMemoryGateway(), account: String = "acc-1") = TestDevice(
    name, root, line, AccountState.SignedIn(AccountProfile(account, "$account@pampa.test", account, recovery = true)), oldKey, { now },
    gateway = gateway,
  )

  private fun source(phone: TestDevice) =
    FluidWeatherBackupSource(phone.gateway, appVersion = "prova", syncIds = { phone.service.syncIds() })

  private suspend fun restore(phone: TestDevice, backup: BackupPackage, account: String = "acc-1") {
    val prepared = source(phone).prepareRestore(backup)
    assertTrue(phone.service.ensureOwnerBoundForBackupRestore(account))
    source(phone).applyPreparedRestore(prepared)
    phone.service.rememberRestored(account, prepared)
  }

  /** Lo stesso backup come lo avrebbe scritto la 2.2.1: senza identificativi. */
  private fun BackupPackage.from221() = BackupPackage(app, "2.2.1", schema, createdAt, files.map { file ->
    val text = file.bytes.toString(Charsets.UTF_8).replace("\"withSyncIds\":true,", "").replace(Regex(",\"syncId\":\"[^\"]+\""), "")
    BackupFile(file.name, text.toByteArray())
  })

  private suspend fun sync(vararg phones: TestDevice) = phones.forEach {
    now += 5_000L
    assertTrue(it.service.runSync() is SyncRunOutcome.Synced)
  }

  /** Le righe scritte con una chiave che qui manca si mettono da parte solo dopo qualche giro. */
  private suspend fun syncWithUnreadable(phone: TestDevice) = repeat(3) { now += 5_000L; phone.service.runSync() }

  private fun alive(space: SyncSpaceId) = relay.rows(space).count { !it.deleted }
  private fun TestDevice.names() = gateway.places.map { it.name }
  private fun TestDevice.routineNames() = gateway.routines.map { it.name }.toSet()
  private fun roma(id: Long, region: String? = "Lazio", lat: Double = 41.9028) = Place(id, "Roma", region, lat, 12.4964)
  private fun milano(id: Long) = Place(id, "Milano", "Lombardia", 45.4642, 9.19)
  private fun torino(id: Long) = Place(id, "Torino", "Piemonte", 45.0703, 7.6869)
  private fun gym(name: String = "Palestra", from: Int = 18, id: String = "gym") =
    RoutineWindow(id, name, setOf(DayOfWeek.MONDAY), LocalTime.of(from, 0), LocalTime.of(from + 1, 0))

  // --- La riga che si vede e' stata tolta altrove, e il giro si ferma prima di dirlo al telefono ---

  @Test fun seLInvioCadeDopoCheLAltraEStataToltaLaCopiaResta() = runTest {
    val line = Line(FluidWeatherSyncSpaces.PLACES)
    val (a, b, c) = Triple(phone("a"), phone("b"), phone("c", line))
    sync(a, b, c)
    a.gateway.places.add(roma(10L))
    sync(a, c)
    b.gateway.places.add(roma(20L))
    sync(b, c) // C mostra la riga di A e conosce quella di B; A non l'ha mai vista.
    a.gateway.places.clear()
    sync(a)
    c.gateway.places.add(milano(30L))
    line.failPush = SyncFailure.Offline
    now += 5_000L
    assertEquals(SyncRunOutcome.RetryableOffline, c.service.runSync())
    sync(c, b, a)
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(setOf("Roma", "Milano"), b.names().toSet())
    assertEquals(setOf("Roma", "Milano"), c.names().toSet())
  }

  @Test fun seIlCloudChiedeDiAspettareLaCopiaDelMomentoResta() = runTest {
    val line = Line(FluidWeatherSyncSpaces.ROUTINES)
    val (a, b, c) = Triple(phone("a"), phone("b"), phone("c", line))
    sync(a, b, c)
    a.gateway.routines.add(gym())
    sync(a, c)
    b.gateway.routines.add(gym())
    sync(b, c)
    a.gateway.routines.clear()
    sync(a)
    c.gateway.routines.add(gym("Passeggiata", from = 8, id = "walk"))
    line.failPush = SyncFailure.RetryLater(30_000L)
    now += 5_000L
    assertTrue(c.service.runSync() is SyncRunOutcome.RetryableLater)
    now += 60_000L
    sync(c, b, a)
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(setOf("Palestra", "Passeggiata"), b.routineNames())
  }

  // --- Uguali a catena: la prima e la terza distano troppo, quella in mezzo no ---

  @Test fun treRomaACatenaSonoUnaSolaPerTuttiENessunaSiCancella() = runTest {
    val (a, b, c) = Triple(phone("a"), phone("b"), phone("c"))
    sync(a, b, c)
    b.gateway.places.add(roma(20L, lat = 41.9028))
    a.gateway.places.addAll(listOf(milano(11L), roma(10L, lat = 41.9020)))
    c.gateway.places.addAll(listOf(torino(31L), roma(30L, lat = 41.9036)))
    sync(a, b, c, a, b, c, a, b, c)
    assertEquals(5, alive(FluidWeatherSyncSpaces.PLACES))
    for (phone in listOf(a, b, c)) assertEquals(1, phone.names().count { it == "Roma" })
    // Cambiare nome vale per tutte e tre, togliere anche.
    a.gateway.places = a.gateway.places.map { if (it.id == 10L) it.copy(name = "Casa") else it }.toMutableList()
    sync(a, b, c)
    for (phone in listOf(a, b, c)) assertEquals(setOf("Casa", "Milano", "Torino"), phone.names().toSet())
    c.gateway.places.removeAll { it.name == "Casa" }
    sync(c, a, b)
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(setOf("Milano", "Torino"), b.names().toSet())
  }

  // --- La persona toglie o cambia mentre il telefono scarica ---

  @Test fun togliereMentreArrivaUnaCopiaMaiVistaLaLasciaDovE() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val a = phone("a", places)
    val b = phone("b")
    sync(a, b)
    a.gateway.places.add(roma(10L))
    sync(a)
    b.gateway.places.add(roma(20L))
    sync(b)
    places.afterPull = { a.gateway.places.clear() }
    sync(a, a, b)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(listOf(20L), b.gateway.places.map { it.id })
    assertEquals(listOf("Roma"), a.names())
  }

  @Test fun togliereMentreArrivaUnMomentoUgualeMaiVistoLoLasciaDovE() = runTest {
    val routines = Line(FluidWeatherSyncSpaces.ROUTINES)
    val a = phone("a", routines)
    val b = phone("b")
    sync(a, b)
    a.gateway.routines.add(gym())
    sync(a)
    b.gateway.routines.add(gym())
    sync(b)
    routines.afterPull = { a.gateway.routines.clear() }
    sync(a, a, b)
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(listOf(gym()), b.gateway.routines)
  }

  /** La copia nuova prende il posto, e l'id, di quella appena tolta altrove: chi toglie adesso non l'ha mai vista. */
  @Test fun togliereMentreLaCopiaNuovaPrendeIlPostoDellaVecchiaLaLasciaDovE() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val (a, b, c) = Triple(phone("a"), phone("b"), phone("c", places))
    sync(a, b, c)
    a.gateway.places.add(roma(10L))
    sync(a, c)
    a.gateway.places.clear()
    sync(a)
    b.gateway.places.add(roma(20L))
    sync(b)
    places.afterPull = { c.gateway.places.clear() }
    sync(c, c, b)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(listOf("Roma"), b.names())
  }

  /** Tolta mentre il giro la sta ancora mandando: era di qui, e se ne va davvero. */
  @Test fun togliereQuellaAppenaAggiuntaMentreParteLaToglie() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val a = phone("a", places)
    sync(a)
    a.gateway.places.add(roma(10L))
    places.afterPull = { a.gateway.places.clear() }
    sync(a, a, a)
    assertEquals(0, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(emptyList<String>(), a.names())
  }

  /**
   * Due Momenti diversi con lo stesso id: uno dei due telefoni deve cambiare id al suo. Se proprio allora la persona lo tocca con
   * [touch], il gesto vale per il suo e non per quello dell'altro. Torna il nome del Momento dell'altro, e i due telefoni.
   */
  private suspend fun touchWhileIdsPartWays(touch: (MutableList<RoutineWindow>) -> Unit): Triple<String, TestDevice, TestDevice> {
    val space = FluidWeatherSyncSpaces.ROUTINES
    val (lineA, lineB) = Line(space) to Line(space)
    val a = phone("a", lineA)
    val b = phone("b", lineB)
    sync(a, b)
    a.gateway.routines.add(gym())
    sync(a)
    val rowOfA = relay.rows(space).single().recordId
    lineB.blind = true
    b.gateway.routines.add(gym("Piscina", from = 7))
    sync(b)
    lineB.blind = false
    val rowOfB = relay.rows(space).map { it.recordId }.single { it != rowOfA }
    val (mover, line) = if (rowOfA < rowOfB) b to lineB else a to lineA
    val other = if (mover === b) a else b
    line.afterPull = { touch(mover.gateway.routines) }
    sync(mover, mover, other, mover)
    return Triple(if (mover === b) "Palestra" else "Piscina", mover, other)
  }

  @Test fun togliereIlProprioMomentoMentreCambiaIdNonToglieLAltro() = runTest {
    val (kept, mover, other) = touchWhileIdsPartWays { it.clear() }
    assertEquals(setOf(kept), mover.routineNames())
    assertEquals(setOf(kept), other.routineNames())
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  @Test fun cambiareIlProprioMomentoMentreCambiaIdNonCopreLAltro() = runTest {
    val (kept, mover, other) = touchWhileIdsPartWays { it[0] = it[0].copy(name = "Corsa") }
    assertEquals(setOf(kept, "Corsa"), mover.routineNames())
    assertEquals(setOf(kept, "Corsa"), other.routineNames())
  }

  // --- Il file dei Momenti si rovina ---

  /** Un telefono a cui, quando [damaged] e' vero, si rovina il file dei Momenti: rinasce da quello che ricorda il giro prima. */
  private class DamagedGateway : InMemoryGateway() {
    var damaged = false
    override suspend fun recoverRecreatedFiles(
      preferences: FluidWeatherBackupSource.DecodedPreferences?,
      mergeRoutines: (List<RoutineWindow>) -> List<RoutineWindow>,
    ) {
      if (!damaged) return
      damaged = false
      routines = mergeRoutines(emptyList()).toMutableList()
    }
  }

  @Test fun ilFileRovinatoAppenaSeparatiGliIdNonFaPerdereUnMomento() = runTest {
    val file = DamagedGateway()
    val a = phone("a")
    val b = phone("b", gateway = file)
    a.gateway.routines.add(gym())
    b.gateway.routines.add(gym("Piscina", from = 7))
    sync(a, b) // Qui i due id sono gia' diversi, nel cloud non ancora.
    file.damaged = true
    sync(b, a)
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
    for (phone in listOf(a, b)) assertEquals(setOf("Palestra", "Piscina"), phone.routineNames())
  }

  @Test fun ilFileRovinatoNonMostraLeCopieNascoste() = runTest {
    val file = DamagedGateway()
    val a = phone("a")
    val b = phone("b", gateway = file)
    a.gateway.routines.add(gym(id = "di-a"))
    b.gateway.routines.add(gym(id = "di-b"))
    sync(a, b, a, b)
    file.damaged = true
    b.service.recoverRecreatedFilesAtStartup()
    assertEquals(listOf(gym(id = "di-b")), file.routines)
    sync(b, a)
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  // --- Id gia' presi ---

  /** Un Momento che ha gia' preso l'id dalla sua riga, e un terzo telefono che riporta lo stesso id con altro dentro. */
  @Test fun unTerzoMomentoConLIdGiaSeparatoNonNascondeNessuno() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.routines.add(gym())
    b.gateway.routines.add(gym("Piscina", from = 7))
    sync(a, b, a, b, a, b)
    val c = phone("c")
    c.gateway.routines.add(gym("Corsa", from = 6, id = a.gateway.routines.single { it.id != "gym" }.id))
    sync(c, a, b, c, a, b)
    for (phone in listOf(a, b, c)) assertEquals(setOf("Palestra", "Piscina", "Corsa"), phone.routineNames())
    assertEquals(a.gateway.routines.toSet(), b.gateway.routines.toSet())
    assertEquals(a.gateway.routines.toSet(), c.gateway.routines.toSet())
  }

  // --- Righe che questo telefono non puo' ancora leggere ---

  @Test fun unMomentoDiversoSiVedeAccantoAQuelloCheNonSiPuoLeggere() = runTest {
    val (a, b, c) = Triple(phone("a"), phone("b"), phone("c"))
    sync(a, b, c)
    a.gateway.routines.add(gym())
    sync(a, b)
    a.appKeys = newKey
    a.gateway.routines[0] = gym(from = 19)
    sync(a)
    c.gateway.routines.add(gym("Piscina", from = 7))
    syncWithUnreadable(c)
    syncWithUnreadable(b)
    assertEquals(setOf("Palestra", "Piscina"), b.routineNames())
  }

  @Test fun togliereQuelloCheNonSiPuoLeggereToglieLaCopiaCheSiPuo() = runTest {
    val (a, b, c) = Triple(phone("a"), phone("b"), phone("c"))
    sync(a, b, c)
    b.gateway.places.add(roma(20L))
    b.gateway.routines.add(gym())
    sync(b, c)
    a.gateway.places.add(roma(10L))
    a.gateway.routines.add(gym())
    sync(a)
    c.appKeys = newKey
    c.gateway.places[0] = c.gateway.places[0].copy(name = "Casa")
    c.gateway.routines[0] = gym(from = 19)
    sync(c)
    syncWithUnreadable(b)
    assertEquals(listOf(20L), b.gateway.places.map { it.id })
    assertEquals(listOf(gym()), b.gateway.routines)
    b.gateway.places.clear()
    b.gateway.routines.clear()
    sync(b)
    assertEquals(emptyList<String>(), b.names())
    assertEquals(emptyList<RoutineWindow>(), b.gateway.routines)
  }

  // --- Id locali e localita' scelta ---

  @Test fun unaRomaConLaRegioneNonPrendeLIdDelLuogoComune() = runTest {
    val (a, b) = phone("a") to phone("b")
    val common = PampaPlacesMapper.deterministicPlaceId("casa-roma")
    a.gateway.places.add(roma(common, region = null))
    sync(a, b)
    b.gateway.places = mutableListOf(roma(3169070L))
    sync(b, a)
    assertEquals(listOf("Lazio"), a.gateway.places.map { it.region })
    assertNotEquals(common, a.gateway.places.single().id)
  }

  /** Due righe che questo telefono mostrava gia' restano due: scelta, widget e quello che si sta toccando non cambiano da soli. */
  @Test fun seDueDiventanoUgualiRestanoTutteEDue() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.addAll(listOf(roma(10L), roma(11L, region = "Italia"), milano(12L)))
    sync(a, b)
    b.gateway.places = b.gateway.places.map { if (it.name == "Roma") it.copy(region = "Lazio") else it }.toMutableList()
    sync(b, a, b, a)
    assertEquals(listOf(10L, 11L, 12L), a.gateway.places.map { it.id })
    assertEquals(listOf("Roma", "Roma", "Milano"), b.names())
    // Se ne toglie una: se ne va lei sola, e anche dagli altri telefoni.
    a.gateway.places.removeAll { it.id == 11L }
    sync(a, b)
    assertEquals(listOf("Roma", "Milano"), b.names())
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
  }

  @Test fun dueUgualiETogliereUnaMentreSiScaricaLasciaLAltra() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val a = phone("a", places)
    val b = phone("b")
    a.gateway.places.addAll(listOf(roma(10L), roma(11L, region = "Italia")))
    sync(a, b)
    b.gateway.places = b.gateway.places.map { it.copy(region = "Lazio") }.toMutableList()
    sync(b)
    places.afterPull = { a.gateway.places.removeAll { it.id == 10L } }
    sync(a, a, b)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(listOf(11L), a.gateway.places.map { it.id })
    assertEquals(listOf("Roma"), b.names())
  }

  /** Arriva quella in mezzo, che le fa tutte uguali: chi toglie la prima toglie la prima. */
  @Test fun togliereUnCapoDellaCatenaMentreArrivaIlMezzoLasciaLAltroCapo() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val a = phone("a", places)
    val b = phone("b")
    a.gateway.places.addAll(listOf(roma(10L, lat = 41.9020), roma(11L, lat = 41.9036)))
    sync(a, b)
    b.gateway.places.add(roma(20L, lat = 41.9028))
    sync(b)
    places.afterPull = { a.gateway.places.removeAll { it.id == 10L } }
    sync(a, a, b)
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(listOf(11L), a.gateway.places.map { it.id })
  }

  /** Due Momenti uguali sullo stesso telefono, e un gesto su uno mentre si scarica. */
  private suspend fun touchOneOfTwin(touch: (MutableList<RoutineWindow>) -> Unit): TestDevice {
    val routines = Line(FluidWeatherSyncSpaces.ROUTINES)
    val a = phone("a", routines)
    sync(a)
    a.gateway.routines.addAll(listOf(gym(id = "m1"), gym(id = "m2")))
    routines.afterPull = { touch(a.gateway.routines) }
    sync(a, a)
    return a
  }

  @Test fun diDueMomentiUgualiSeNeVaSoloQuelloTolto() = runTest {
    val a = touchOneOfTwin { list -> list.removeAll { it.id == "m1" } }
    assertEquals(listOf("m2"), a.gateway.routines.map { it.id })
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  @Test fun diDueMomentiUgualiSiCambiaProprioQuelloCambiato() = runTest {
    val a = touchOneOfTwin { it[1] = it[1].copy(name = "Corsa") }
    assertEquals(listOf("Palestra", "Corsa"), a.gateway.routines.map { it.name })
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  // --- Un Momento tolto altrove, e la sua copia con un altro id che ne prende il posto mentre la persona lo tocca ---

  private suspend fun touchWhileTheCopyTakesOver(touch: (MutableList<RoutineWindow>) -> Unit): Pair<TestDevice, TestDevice> {
    val routines = Line(FluidWeatherSyncSpaces.ROUTINES)
    val (a, b, c) = Triple(phone("a", routines), phone("b"), phone("c"))
    sync(a, b, c)
    a.gateway.routines.add(gym(id = "di-a"))
    sync(a, c)
    b.gateway.routines.add(gym(id = "di-b"))
    sync(b, a) // A mostra il suo e conosce quello di B; C ha visto solo quello di A.
    c.gateway.routines.clear()
    sync(c)
    routines.afterPull = { touch(a.gateway.routines) }
    sync(a, a, b)
    return a to b
  }

  @Test fun togliereMentreLaCopiaPrendeIlPostoLaToglie() = runTest {
    val (a, b) = touchWhileTheCopyTakesOver { it.clear() }
    assertEquals(emptyList<RoutineWindow>(), a.gateway.routines + b.gateway.routines)
    assertEquals(0, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  @Test fun cambiareMentreLaCopiaPrendeIlPostoNonPerdeLaModifica() = runTest {
    val (a, b) = touchWhileTheCopyTakesOver { it[0] = it[0].copy(name = "Nuoto") }
    for (phone in listOf(a, b)) assertEquals(setOf("Nuoto"), phone.routineNames())
  }

  // --- Un ripristino su un telefono che si sincronizzava gia' ---

  /** Lo stesso id locale qui e' un altro posto, che intanto un altro telefono ha tolto: la riga non e' quella. */
  @Test fun ilBackupDella221NonPrendeLeRigheDiQuelloCheCEraQui() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.add(roma(10L))
    a.gateway.routines.add(gym())
    sync(a)
    val old = source(a).buildPackage(now).from221()
    a.gateway.routines.clear()
    sync(a)
    b.gateway.places.add(milano(10L))
    b.gateway.routines.add(gym("Corsa", from = 7))
    sync(b, a)
    val rowOfMilano = b.service.syncIds().places.getValue(10L)
    a.gateway.places.removeAll { it.name == "Milano" }
    a.gateway.routines.clear()
    sync(a)
    restore(b, old)
    sync(b, a, b)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
    for (phone in listOf(a, b)) {
      assertEquals(listOf("Roma"), phone.names())
      assertEquals(setOf("Palestra"), phone.routineNames())
    }
    assertNotEquals(rowOfMilano, b.service.syncIds().places.values.single())
  }

  @Test fun quelloCheSiRiprendeRestaAncheSeUnAltroLHaToltoESiSaDopo() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.addAll(listOf(roma(10L), milano(11L)))
    a.gateway.routines.add(gym())
    sync(a, b)
    val backup = source(a).buildPackage(now)
    b.gateway.places.removeAll { it.name == "Roma" }
    b.gateway.routines.clear()
    sync(b)
    restore(a, backup)
    sync(a, b, a)
    for (phone in listOf(a, b)) {
      assertEquals(setOf("Roma", "Milano"), phone.names().toSet())
      assertEquals(setOf("Palestra"), phone.routineNames())
    }
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  @Test fun quelloCheSiRiprendeRestaAncheDopoUnGiroInterrotto() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val a = phone("a", places)
    val b = phone("b")
    a.gateway.places.addAll(listOf(roma(10L), milano(11L)))
    sync(a, b)
    val backup = source(a).buildPackage(now)
    b.gateway.places.removeAll { it.name == "Roma" }
    sync(b)
    a.gateway.places.add(torino(12L))
    places.failPush = SyncFailure.Offline
    now += 5_000L
    assertEquals(SyncRunOutcome.RetryableOffline, a.service.runSync())
    restore(a, backup)
    sync(a, b, a)
    for (phone in listOf(a, b)) assertEquals(setOf("Roma", "Milano"), phone.names().toSet())
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
  }

  /** Ripreso un backup e tolto subito qualcosa, prima di ogni giro: resta tolto, su questo telefono e sugli altri. */
  @Test fun togliereSubitoDopoUnRipristinoVale() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.addAll(listOf(roma(10L), milano(11L)))
    a.gateway.routines.addAll(listOf(gym(), gym("Piscina", from = 7, id = "nuoto")))
    sync(a, b)
    val backup = source(a).buildPackage(now)
    // Sullo stesso telefono; poi su uno nuovo, che del cloud non sa ancora niente e toglie proprio quelle rimaste.
    for ((phone, keptPlace, keptRoutine) in listOf(Triple(a, "Milano", "Piscina"), Triple(phone("nuovo"), "Roma", "Palestra"))) {
      restore(phone, backup)
      phone.gateway.places.removeAll { it.name != keptPlace }
      phone.gateway.routines.removeAll { it.name != keptRoutine }
      sync(phone, b, phone)
      for (each in listOf(phone, b)) {
        assertEquals(listOf(keptPlace), each.names())
        assertEquals(setOf(keptRoutine), each.routineNames())
      }
      assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
      assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
    }
  }

  /** Come sopra, ma dell'altro telefono c'era una copia: chi la riprende l'ha dimenticata, quindi torna fuori. Tolta di nuovo, basta. */
  @Test fun laCopiaDimenticataDaUnRipristinoTornaUnaVoltaENonSiPerde() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.addAll(listOf(roma(10L), milano(11L)))
    b.gateway.places.add(roma(20L))
    sync(a, b, a)
    restore(a, source(a).buildPackage(now))
    a.gateway.places.removeAll { it.name == "Roma" }
    sync(a, b)
    assertEquals(setOf("Milano", "Roma"), a.names().toSet())
    assertTrue(b.gateway.places.any { it.id == 20L })
    a.gateway.places.removeAll { it.name == "Roma" }
    sync(a, b, a)
    for (phone in listOf(a, b)) assertEquals(listOf("Milano"), phone.names())
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
  }

  /** Su un telefono nuovo il primo giro si ferma dopo aver scaricato: la copia di un altro, che qui nessuno ha visto, non si tocca. */
  @Test fun dopoUnGiroInterrottoNonSiToglieLaCopiaMaiVista() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.addAll(listOf(roma(10L), milano(11L)))
    sync(a)
    val backup = source(a).buildPackage(now)
    b.gateway.places.add(roma(20L))
    sync(b)
    val phone = phone("nuovo", busyOnce(FluidWeatherSyncSpaces.ROUTINES))
    restore(phone, backup)
    phone.gateway.places.removeAll { it.name == "Roma" }
    now += 5_000L
    assertTrue(phone.service.runSync() is SyncRunOutcome.RetryableLater)
    now += 60_000L
    sync(phone, b)
    assertTrue("la Roma di B e' ancora la sua", b.gateway.places.any { it.id == 20L })
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
  }

  /** Su un telefono nuovo si riprende un backup e si toglie tutto; al primo giro il cloud risponde solo a meta'. */
  @Test fun togliereTuttoDopoUnRipristinoValeAncheSeIlPrimoGiroSiFermaAMeta() = runTest {
    for ((stops, turn) in listOf(FluidWeatherSyncSpaces.ROUTINES to 1, FluidWeatherSyncSpaces.PREFERENCES to 2)) {
      val (a, b) = phone("a$turn") to phone("b$turn")
      a.gateway.places.add(roma(10L))
      a.gateway.routines.add(gym())
      sync(a, b)
      val phone = phone("nuovo$turn", busyOnce(stops))
      restore(phone, source(a).buildPackage(now))
      phone.gateway.places.clear()
      phone.gateway.routines.clear()
      now += 5_000L
      assertTrue(phone.service.runSync() is SyncRunOutcome.RetryableLater)
      now += 60_000L
      sync(phone, b, phone)
      assertEquals(emptyList<String>(), phone.names() + b.names())
      assertEquals(emptySet<String>(), phone.routineNames() + b.routineNames())
      assertEquals(0, alive(FluidWeatherSyncSpaces.PLACES) + alive(FluidWeatherSyncSpaces.ROUTINES))
    }
  }

  /** Il file dei Momenti si e' rovinato, la persona li riprende dal backup e ne toglie uno: vale. */
  @Test fun togliereDopoAverRipresoUnFileRovinatoVale() = runTest {
    val file = DamagedGateway()
    val a = phone("a", gateway = file)
    val b = phone("b")
    a.gateway.routines.addAll(listOf(gym(), gym("Piscina", from = 7, id = "nuoto")))
    sync(a, b)
    val backup = source(a).buildPackage(now)
    restore(a, backup)
    file.damaged = true
    a.service.recoverRecreatedFilesAtStartup()
    restore(a, backup)
    a.gateway.routines.removeAll { it.name == "Palestra" }
    sync(a, b, a)
    for (phone in listOf(a, b)) assertEquals(setOf("Piscina"), phone.routineNames())
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  /** Ripreso un backup, il file dei Momenti si rovina prima di ogni giro: non e' la persona ad averli tolti. */
  @Test fun ilFileRovinatoSubitoDopoUnRipristinoNonCancellaIMomenti() = runTest {
    val file = DamagedGateway()
    val a = phone("a", gateway = file)
    val b = phone("b")
    a.gateway.routines.addAll(listOf(gym(), gym("Piscina", from = 7, id = "nuoto")))
    sync(a, b)
    restore(a, source(a).buildPackage(now))
    file.damaged = true
    a.service.recoverRecreatedFilesAtStartup()
    sync(a, b, a)
    for (phone in listOf(a, b)) assertEquals(setOf("Palestra", "Piscina"), phone.routineNames())
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  /** Quello che c'era qui e non e' nel backup se ne va, con le sue copie: riprendere un backup e' tornare com'era. */
  @Test fun riprendereUnBackupToglieQuelloCheNonCE() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.add(milano(11L))
    sync(a, b)
    val backup = source(a).buildPackage(now)
    a.gateway.places.add(roma(10L))
    b.gateway.places.add(roma(20L))
    sync(a, b, a)
    restore(a, backup)
    sync(a, b, a)
    for (phone in listOf(a, b)) assertEquals(listOf("Milano"), phone.names())
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
  }

  /** Gli identificativi di un altro account qui non dicono niente: non si prende la riga di nessuno. */
  @Test fun ilBackupDiUnAltroAccountFaLeSueRighe() = runTest {
    val stranger = phone("altro")
    stranger.gateway.places.add(roma(10L))
    sync(stranger)
    val backup = source(stranger).buildPackage(now)
    val cloud = MemorySyncRelay(now = { now })
    val (a, b) = phone("a", cloud, account = "acc-2") to phone("b", cloud, account = "acc-2")
    a.gateway.places.add(roma(20L))
    sync(a)
    restore(b, backup, "acc-2")
    a.gateway.places.clear()
    sync(b, a, b, a)
    assertEquals(1, cloud.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted })
    for (phone in listOf(a, b)) assertEquals(listOf("Roma"), phone.names())
  }

  /** Riprese da un backup, le righe che non si possono ancora leggere contano come le altre. */
  @Test fun dopoUnRipristinoUnaRigaCheNonSiPuoLeggereNonNascondeENonRaddoppia() = runTest {
    val (a, c) = phone("a") to phone("c")
    a.gateway.places.add(roma(10L))
    a.gateway.routines.add(gym())
    sync(a)
    val backup = source(a).buildPackage(now)
    a.appKeys = newKey
    a.gateway.places[0] = roma(10L).copy(name = "Roma centro")
    a.gateway.routines[0] = gym(from = 19)
    sync(a)
    c.gateway.places.add(roma(20L))
    c.gateway.routines.add(gym("Piscina", from = 7))
    syncWithUnreadable(c)
    val b = phone("b")
    restore(b, backup)
    syncWithUnreadable(b)
    assertEquals(listOf("Roma"), b.names())
    assertEquals(setOf("Palestra", "Piscina"), b.routineNames())
  }

  @Test fun ilFileRovinatoNonRiportaUnMomentoAppenaTolto() = runTest {
    val routines = Line(FluidWeatherSyncSpaces.ROUTINES)
    val file = DamagedGateway()
    val a = phone("a", routines, file)
    val b = phone("b")
    sync(a, b)
    a.gateway.routines.add(gym(id = "di-a"))
    b.gateway.routines.add(gym(id = "di-b"))
    sync(a, b, a, b)
    routines.afterPull = { a.gateway.routines.clear() }
    sync(a)
    file.damaged = true
    a.service.recoverRecreatedFilesAtStartup()
    sync(a, b)
    assertEquals(emptyList<RoutineWindow>(), a.gateway.routines + b.gateway.routines)
    assertEquals(0, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  // --- L'ordine ---

  /** Uno ne mostra due uguali, l'altro una: ognuno tiene le sue, e nessuno riscrive l'ordine dell'altro. */
  @Test fun chiNeMostraDueEChiUnaNonSiRiscrivonoLOrdine() = runTest {
    val (a, b) = phone("a") to phone("b")
    sync(a, b)
    a.gateway.places.addAll(listOf(roma(10L), roma(11L), milano(12L)))
    a.gateway.routines.addAll(listOf(gym(id = "m1"), gym(id = "m2"), gym("Piscina", from = 7, id = "nuoto")))
    sync(a, b, a, b)
    fun versions() = listOf(FluidWeatherSyncSpaces.PLACES, FluidWeatherSyncSpaces.ROUTINES).flatMap { space -> relay.rows(space).map { it.version } }
    val settled = versions()
    sync(a, b, a, b)
    assertEquals(settled, versions())
    assertEquals(listOf("Roma", "Milano"), b.names())
    assertEquals(listOf("Roma", "Roma", "Milano"), a.names())
  }

  /** Tolta la prima, i numeri nel cloud hanno un buco: spostarne due vale lo stesso su tutti, copie nascoste comprese. */
  @Test fun riordinareDopoAverneToltaUnaValePerTutti() = runTest {
    val (a, b, c) = Triple(phone("a"), phone("b"), phone("c"))
    val pisa = Place(13L, "Pisa", "Toscana", 43.7228, 10.4017)
    a.gateway.places.addAll(listOf(torino(10L), milano(11L), roma(12L), pisa))
    sync(a, b)
    c.gateway.places.add(roma(30L))
    sync(c, a, b)
    a.gateway.places.removeAll { it.name == "Torino" }
    sync(a, b, c)
    val settled = relay.rows(FluidWeatherSyncSpaces.PLACES).map { it.version }
    sync(a, b, c, a)
    assertEquals(settled, relay.rows(FluidWeatherSyncSpaces.PLACES).map { it.version })
    b.gateway.places = listOf("Milano", "Pisa", "Roma").map { name -> b.gateway.places.single { it.name == name } }.toMutableList()
    sync(b, a, c, b)
    for (phone in listOf(a, b, c)) assertEquals(listOf("Milano", "Pisa", "Roma"), phone.names())
  }

  /** Una nuova messa in mezzo, dove i numeri hanno gia' un buco: gli altri la vedono li', anche chi di Roma mostra la copia. */
  @Test fun unaNuovaMessaInMezzoStaInMezzoPerTutti() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.addAll(listOf(torino(10L), milano(11L), roma(12L)))
    sync(a)
    b.gateway.places.add(roma(20L))
    sync(b, a)
    a.gateway.places.removeAll { it.name == "Milano" }
    sync(a, b)
    a.gateway.places.add(1, milano(13L))
    sync(a, b, a)
    for (phone in listOf(a, b)) assertEquals(listOf("Torino", "Milano", "Roma"), phone.names())
  }

  // --- Due uguali che si vedono qui, piu' una copia nascosta che si vede altrove ---

  /** A ne mostra due, C una terza uguale che A tiene nascosta. */
  private suspend fun twoHereOneElsewhere(line: Line, turn: String = ""): Pair<TestDevice, TestDevice> {
    val (a, c) = phone("a$turn", line) to phone("c$turn")
    sync(a, c)
    a.gateway.places.addAll(listOf(roma(10L), milano(11L), roma(12L)))
    a.gateway.routines.addAll(listOf(gym(id = "m1"), gym(id = "m2")))
    c.gateway.places.add(roma(30L))
    c.gateway.routines.add(gym(id = "di-c"))
    sync(a, c, a)
    return a to c
  }

  /** Cambiata una delle due, l'invio cade, e la persona ci ripensa: di quel cambio non resta niente, nemmeno sulla copia. */
  @Test fun ripensarciDopoUnInvioCadutoNonLasciaTracce() = runTest {
    for (space in listOf(FluidWeatherSyncSpaces.PLACES, FluidWeatherSyncSpaces.ROUTINES)) {
      val line = Line(space)
      val (a, c) = twoHereOneElsewhere(line, turn = space.value.substringAfter('_'))
      a.gateway.places[0] = a.gateway.places[0].copy(name = "Casa")
      a.gateway.routines[0] = a.gateway.routines[0].copy(name = "Corsa")
      line.failPush = SyncFailure.Offline
      now += 5_000L
      assertEquals(SyncRunOutcome.RetryableOffline, a.service.runSync())
      a.gateway.places[0] = a.gateway.places[0].copy(name = "Roma")
      a.gateway.routines[0] = a.gateway.routines[0].copy(name = "Palestra")
      sync(a, c, a)
      for (phone in listOf(a, c)) {
        assertEquals(setOf("Roma", "Milano"), phone.names().toSet())
        assertEquals(setOf("Palestra"), phone.routineNames())
      }
      sync(a, c)
      a.gateway.places.clear()
      a.gateway.routines.clear()
      sync(a, c)
      assertEquals(0, alive(FluidWeatherSyncSpaces.PLACES))
      assertEquals(0, alive(FluidWeatherSyncSpaces.ROUTINES))
    }
  }

  /** Si rinomina una delle due e intanto si cambia l'ordine: la copia resta tutta con quella rimasta uguale. */
  @Test fun rinominareUnaDelleDueERiordinareNonMescolaLaCopia() = runTest {
    val (a, c) = twoHereOneElsewhere(Line(FluidWeatherSyncSpaces.PLACES))
    val (first, milano, second) = a.gateway.places
    a.gateway.places = mutableListOf(milano, first.copy(name = "Casa"), second)
    sync(a, c, a)
    for (phone in listOf(a, c)) assertEquals(listOf("Milano", "Casa", "Roma"), phone.names())
    assertTrue("C vede ancora la sua", c.gateway.places.any { it.id == 30L && it.name == "Roma" })
  }

  /** Tolta una delle due mentre si scarica, e poi ripreso un backup che ha solo l'altra: quella tolta resta tolta. */
  @Test fun riprendereUnaDelleDueNonRiportaQuellaAppenaTolta() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val a = phone("a")
    val b = phone("b", places)
    a.gateway.places.add(roma(10L))
    sync(a, b)
    a.gateway.places[0] = a.gateway.places[0].copy(name = "Lavoro")
    val backup = source(a).buildPackage(now)
    a.gateway.places[0] = a.gateway.places[0].copy(name = "Roma")
    b.gateway.places.add(roma(20L))
    sync(b)
    places.afterPull = { b.gateway.places.removeAll { it.id == 20L } }
    sync(b)
    restore(b, backup)
    sync(b, a, b)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    for (phone in listOf(a, b)) assertEquals(listOf("Lavoro"), phone.names())
  }

  /** Un Momento aggiunto mentre ne arriva un altro con lo stesso id: sono due, e chi toglie il suo toglie il suo. */
  @Test fun aggiungereUnMomentoMentreNeArrivaUnoConLoStessoIdNonLoCopre() = runTest {
    for ((name, from) in listOf("Nuoto" to 19, "Palestra" to 18)) {
      val cloud = MemorySyncRelay(now = { now })
      val b = phone("b$from", cloud)
      sync(b)
      b.gateway.routines.add(gym(name, from))
      sync(b)
      // Mentre lo scarica, la persona ne aggiunge uno suo.
      val racing = object : SyncRelay by cloud {
        var once = true
        override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = cloud.pull(space, since, limit).also {
          if (space == FluidWeatherSyncSpaces.ROUTINES && once) { once = false; phone.gateway.routines.add(gym()) }
        }
        lateinit var phone: TestDevice
      }
      val a = phone("a$from", racing).also { racing.phone = it }
      sync(a, a)
      assertEquals(2, cloud.rows(FluidWeatherSyncSpaces.ROUTINES).count { !it.deleted })
      b.gateway.routines.removeAll { it.name == name }
      sync(b, a, b)
      assertEquals(1, cloud.rows(FluidWeatherSyncSpaces.ROUTINES).count { !it.deleted })
      assertEquals(setOf("Palestra"), a.routineNames())
    }
  }

  /** Tolta mentre si scaricava, e ripresa prima che il cloud lo sappia: la riga e' quella di prima. */
  @Test fun riprendereQuelloAppenaToltoTieneLaSuaRiga() = runTest {
    val places = Line(FluidWeatherSyncSpaces.PLACES)
    val a = phone("a", places)
    val b = phone("b")
    a.gateway.places.add(roma(10L))
    sync(a, b)
    val row = a.service.syncIds().places.getValue(10L)
    val backup = source(a).buildPackage(now)
    places.afterPull = { a.gateway.places.clear() }
    sync(a)
    restore(a, backup)
    sync(a, b, a)
    assertEquals(listOf("Roma"), b.names())
    assertEquals(row, b.service.syncIds().places.values.single())
  }

  /** Di due uguali che si vedevano qui, nel backup ce n'e' una: l'altra se ne va. */
  @Test fun riprendereUnaDiDueUgualiToglieLAltra() = runTest {
    val (a, b) = phone("a") to phone("b")
    a.gateway.places.add(roma(10L))
    sync(a, b)
    val backup = source(a).buildPackage(now)
    b.gateway.places.add(roma(20L))
    sync(b)
    assertEquals(2, b.gateway.places.size)
    restore(b, backup)
    sync(b, a, b)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    for (phone in listOf(a, b)) assertEquals(listOf("Roma"), phone.names())
  }

  /** Tre a catena, tolte e riprese due volte: ognuna ritrova la sua, e non una vicina. */
  @Test fun riprendereDueVolteUnaCatenaToltaNonAggiungeRighe() = runTest {
    repeat(12) { turn ->
      val cloud = MemorySyncRelay(now = { now })
      val a = phone("a$turn", cloud)
      a.gateway.places.addAll(listOf(roma(10L, lat = 41.9028), roma(11L, lat = 41.9036), roma(12L, lat = 41.9044)))
      sync(a)
      val backup = source(a).buildPackage(now)
      a.gateway.places.clear()
      sync(a)
      for (name in listOf("b", "c")) {
        val again = phone("$name$turn", cloud)
        restore(again, backup)
        sync(again)
        assertEquals(3, cloud.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted })
      }
    }
  }

  /** Se il primo giro di uno spazio si ripete, le copie nascoste non sembrano tolte. */
  @Test fun rifareIlPrimoGiroNonCancellaLeCopie() = runTest {
    val (a, b) = phone("a") to phone("b")
    sync(a, b)
    for ((phone, id) in listOf(a to 10L, b to 20L)) {
      phone.gateway.places.add(roma(id))
      phone.gateway.routines.add(gym(id = "di-$id"))
    }
    sync(a, b, a, b)
    a.syncStore.updateMetadata(a.syncStore.currentGeneration(), "acc-1") { it.copy(initialSyncedSpaces = emptySet()) }
    sync(a, b)
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(listOf(20L), b.gateway.places.map { it.id })
  }
}
