package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.backup.BackupFile
import dev.antigravity.fluidengine.account.backup.BackupPackage
import dev.antigravity.fluidengine.sync.MemorySyncRelay
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.pampa.fluidweather.account.FluidWeatherSyncServiceTest.TestDevice
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RoutineWindow
import java.io.File
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * E-386 · Lo stesso posto salvato su due telefoni sono due righe, e nessuna si cancella da sola: se ne mostra una, e «Togli»
 * le toglie tutte. Se due righe differiscono in qualcosa che si legge, si vedono tutte e due. Lo stesso per i Momenti.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncCopiesTest {
  private val root: File = Files.createTempDirectory("fw-copie").toFile()
  private var now = 1_788_000_000_000L
  private val keys = AppKeyResult.Ok(1, mapOf(1 to ByteArray(32) { it.toByte() }))
  private val relay = MemorySyncRelay(now = { now })
  private val a = phone("a")
  private val b = phone("b")

  @After fun clean() { root.deleteRecursively() }

  private fun phone(name: String) = TestDevice(
    name, root, relay, AccountState.SignedIn(AccountProfile("acc-1", "acc-1@pampa.test", "acc-1", recovery = true)), keys, { now },
  )

  private suspend fun sync(vararg phones: TestDevice) = phones.forEach {
    now += 5_000L
    assertTrue(it.service.runSync() is SyncRunOutcome.Synced)
  }

  /** Le righe vive sul cloud: quante ne ha davvero l'account, viste o no. */
  private fun alive(space: SyncSpaceId) = relay.rows(space).count { !it.deleted }
  private fun TestDevice.names() = gateway.places.map { it.name }
  private fun roma(id: Long, region: String? = "Lazio") = Place(id, "Roma", region, 41.9028, 12.4964)
  private fun gym(name: String = "Palestra", from: Int = 18) =
    RoutineWindow("gym", name, setOf(DayOfWeek.MONDAY), LocalTime.of(from, 0), LocalTime.of(from + 1, 0))

  /** Tutti e due gia' nell'account; poi ognuno, senza rete, salva Roma. */
  private suspend fun bothHaveRoma() {
    sync(a, b)
    a.gateway.places.add(roma(10L))
    b.gateway.places.add(roma(20L))
    sync(a, b, a, b, a)
  }

  @Test fun loStessoPostoSuDueTelefoniRestaInDueRigheESiVedeUnaVolta() = runTest {
    bothHaveRoma()
    assertEquals("sul cloud non si e' cancellato niente", 2, alive(FluidWeatherSyncSpaces.PLACES))
    // Ognuno continua a vedere la sua, con l'id a cui sono agganciati widget e selezione.
    assertEquals(listOf(10L), a.gateway.places.map { it.id })
    assertEquals(listOf(20L), b.gateway.places.map { it.id })
    val third = phone("c")
    sync(third)
    assertEquals(listOf("Roma"), third.names())
  }

  @Test fun togliereQuellaCheSiVedeLeToglieTutte() = runTest {
    bothHaveRoma()
    a.gateway.places.add(Place(11L, "Milano", "Lombardia", 45.4642, 9.19))
    sync(a, b)
    a.gateway.places.removeAll { it.name == "Roma" }
    sync(a, b, a)
    assertEquals(listOf("Milano"), a.names())
    assertEquals(listOf("Milano"), b.names())
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
  }

  /** Chi toglie, toglie quello che ha visto: la copia che un altro telefono ha aggiunto senza che lui lo sapesse resta. */
  @Test fun laCopiaCheNonHaMaiVistoResta() = runTest {
    sync(b)
    a.gateway.places.add(roma(10L))
    sync(a)
    b.gateway.places.add(roma(20L)) // Fuori rete, mentre A toglie la sua.
    a.gateway.places.clear()
    sync(b, a, b, a)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(listOf("Roma"), a.names())
    assertEquals(listOf(20L), b.gateway.places.map { it.id })
  }

  @Test fun rinominareORiordinareValePerTutteLeCopie() = runTest {
    bothHaveRoma()
    a.gateway.places.addAll(listOf(Place(11L, "Milano", "Lombardia", 45.4642, 9.19), Place(12L, "Torino", "Piemonte", 45.0703, 7.6869)))
    sync(a, b)
    a.gateway.places = a.gateway.places.map { if (it.id == 10L) it.copy(name = "Roma centro") else it }.reversed().toMutableList()
    sync(a, b, a, b)
    assertEquals(listOf("Torino", "Milano", "Roma centro"), a.names())
    assertEquals(listOf("Torino", "Milano", "Roma centro"), b.names())
    assertEquals(4, alive(FluidWeatherSyncSpaces.PLACES))
    // Nessuno dei due riscrive l'altro a ogni giro.
    val settled = relay.rows(FluidWeatherSyncSpaces.PLACES)
    sync(a, b, a, b)
    assertEquals(settled.map { it.version }, relay.rows(FluidWeatherSyncSpaces.PLACES).map { it.version })
  }

  @Test fun seCambiaQualcosaCheSiLeggeSiVedonoTutteEDue() = runTest {
    a.gateway.places.add(roma(10L))
    b.gateway.places.add(roma(20L, region = "Texas"))
    sync(a, b, a, b)
    for (phone in listOf(a, b)) assertEquals(setOf("Lazio", "Texas"), phone.gateway.places.map { it.region }.toSet())
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
  }

  @Test fun loStessoMomentoRestaInDueRigheETogliereLeToglieTutte() = runTest {
    sync(a, b)
    a.gateway.routines.add(gym())
    b.gateway.routines.add(gym())
    sync(a, b, a, b)
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(listOf(gym()), a.gateway.routines)
    assertEquals(listOf(gym()), b.gateway.routines)
    b.gateway.routines[0] = gym(from = 19)
    sync(b, a, b, a)
    assertEquals(listOf(gym(from = 19)), a.gateway.routines)
    a.gateway.routines.clear()
    sync(a, b, a)
    assertEquals(emptyList<RoutineWindow>(), b.gateway.routines)
    assertEquals(0, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  /** Fatti a mano su due telefoni hanno sempre id diversi, che non si vedono: sono copie come le altre, e ognuno tiene il suo. */
  @Test fun dueMomentiUgualiFattiAManoSiVedonoUnaVoltaSola() = runTest {
    sync(a, b)
    a.gateway.routines.add(gym().copy(id = "di-a"))
    b.gateway.routines.add(gym().copy(id = "di-b"))
    sync(a, b, a, b)
    assertEquals(2, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(listOf("di-a"), a.gateway.routines.map { it.id })
    assertEquals(listOf("di-b"), b.gateway.routines.map { it.id })
    b.gateway.routines[0] = b.gateway.routines[0].copy(name = "Piscina")
    sync(b, a, b)
    assertEquals(listOf(gym("Piscina").copy(id = "di-a")), a.gateway.routines)
    assertEquals(listOf(gym("Piscina").copy(id = "di-b")), b.gateway.routines)
    val settled = relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.version }
    sync(a, b, a, b)
    assertEquals(settled, relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.version })
    a.gateway.routines.clear()
    sync(a, b)
    assertEquals(0, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(emptyList<RoutineWindow>(), b.gateway.routines)
  }

  /** Lo stesso Momento ripreso su tre telefoni e cambiato nello stesso modo su due: se ne vedono due, non tre. */
  @Test fun treTelefoniConLoStessoIdArrivanoAgliStessiMomenti() = runTest {
    val c = phone("c")
    a.gateway.routines.add(gym())
    b.gateway.routines.add(gym(name = "Piscina", from = 7))
    sync(a, b, a, b, a, b)
    c.gateway.routines.add(gym(name = "Piscina", from = 7))
    sync(c, a, b, c, a, b, c)
    assertEquals(3, alive(FluidWeatherSyncSpaces.ROUTINES))
    for (phone in listOf(a, b, c)) assertEquals(setOf("Palestra", "Piscina"), phone.gateway.routines.map { it.name }.toSet())
    for (phone in listOf(a, b, c)) assertEquals(2, phone.gateway.routines.size)
  }

  private fun row(id: String, name: String = "Palestra", sortOrder: Int = 0) =
    SyncedRoutineSnapshot(id, name, daysMask = 1, startNanoOfDay = 0L, endNanoOfDay = 60_000_000_000L, sortOrder = sortOrder)

  @Test fun gliIdSeparatiSonoGliStessiInQualunqueOrdineArrivinoLeRighe() {
    val rows = listOf("r1" to row("gym"), "r2" to row("gym", "Piscina"), "r3" to row("gym", "Piscina"), "r4" to row("corsa"))
    // Anche le copie di quello che cambia id lo cambiano, o al giro dopo sarebbero di nuovo in due con lo stesso.
    val expected = mapOf("r2" to "r2", "r3" to "r2")
    for (order in listOf(rows, rows.reversed(), rows.shuffled())) assertEquals(expected, FluidWeatherSyncService.routineIdsApart(order))
    assertEquals(mapOf("r1" to "r1"), FluidWeatherSyncService.routineIdsApart(rows, locked = setOf("r3")))
  }

  @Test fun chiHaGiaLIdDellaSuaRigaLoTieneEUnIdOccupatoNonSiPrende() {
    assertEquals(mapOf("r0" to "r0"), FluidWeatherSyncService.routineIdsApart(listOf("r0" to row("r9", "Corsa"), "r9" to row("r9"))))
    assertEquals(
      mapOf("r9" to "r9_2"),
      FluidWeatherSyncService.routineIdsApart(listOf("r0" to row("r9", "Corsa"), "r9" to row("r9")), locked = setOf("r0")),
    )
  }

  @Test fun diUnGruppoSiVedeQuelloCheCEraGiaESeCEranoInDueRestanoInDue() {
    val rows = listOf("r1" to row("a"), "r2" to row("b", "Piscina"), "r3" to row("c"), "r4" to row("d"))
    fun shown(vararg mapped: String) = FluidWeatherSyncService.groupCopies(rows, mapped.toSet(), FluidWeatherSyncService.Companion::looksTheSame)
      .map { it.recordId to it.copies.map { copy -> copy.first } }
    assertEquals(listOf("r1" to listOf("r3", "r4"), "r2" to emptyList()), shown())
    // Al suo posto, non a quello di una copia.
    assertEquals(listOf("r2" to emptyList(), "r3" to listOf("r1", "r4")), shown("r3"))
    // Le copie nascoste stanno con la prima.
    assertEquals(listOf("r1" to listOf("r3"), "r2" to emptyList(), "r4" to emptyList()), shown("r4", "r1"))
  }

  @Test fun lOrdineSiRiscriveSoloSeQualcunoLHaCambiato() {
    fun of(vararg rows: Pair<String, Int?>) = FluidWeatherSyncService.sortOrdersOf(rows.toList())
    assertEquals(listOf(1, 4, 4) to false, of("a" to 1, "b" to 4, "c" to 4))
    assertEquals(listOf(1, 5, 6) to false, of("a" to 1, "b" to 5, "nuova" to null))
    assertEquals(listOf(0, 1, 2) to true, of("a" to 1, "c" to 3, "b" to 2))
    assertEquals(listOf(0, 1) to true, of("b" to 4, "a" to 4))
    // Una nuova prima di un'altra e' uno spostamento, qualunque id le sia toccato e anche se il numero ci starebbe.
    assertEquals(listOf(0, 1, 2) to true, of("a" to 1, "ab" to null, "b" to 2))
    assertEquals(listOf(0, 1, 2) to true, of("a" to 1, "nuova" to null, "b" to 3))
    assertEquals(listOf(0, 1) to true, of("a" to null, "b" to 0))
  }

  /** Un pacchetto manomesso o di un altro formato: l'identificativo che non ne ha la forma, o ripetuto, si salta. */
  @Test fun gliIdentificativiStraniORipetutiDelBackupSiSaltano() {
    val real = runBlocking {
      a.gateway.places.addAll((1L..4L).map { roma(it).copy(name = "Posto $it") })
      source(a).buildPackage(now)
    }
    val file = real.files.single { it.name == "places.json" }.bytes.toString(Charsets.UTF_8)
    assertTrue(file, "\"withSyncIds\":true" in file)
    val ids = listOf("p_uno", "p_uno", "../p tre", "p_quattro").iterator()
    val changed = Regex("\"id\":(\\d+)").replace(file) { "${it.value},\"syncId\":\"${ids.next()}\"" }
    val pkg = BackupPackage(real.app, real.appVersion, real.schema, real.createdAt, listOf(BackupFile("places.json", changed.toByteArray())))
    assertEquals(mapOf(1L to "p_uno", 4L to "p_quattro"), source(a).prepareRestore(pkg).placeIds?.places)
  }

  @Test fun uscireERientrareNonAggiungeRighe() = runTest {
    a.gateway.places.addAll(listOf(roma(10L), Place(11L, "Milano", "Lombardia", 45.4642, 9.19)))
    a.gateway.routines.add(gym())
    sync(a)
    val account = a.accountState
    repeat(10) {
      a.accountState = AccountState.SignedOut
      a.service.runSync()
      a.accountState = account
      sync(a)
    }
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(listOf(10L, 11L), a.gateway.places.map { it.id })
  }

  /** Un telefono nuovo, o la stessa app reinstallata, che riprende [backup] prima di sincronizzarsi. */
  private suspend fun restored(name: String, backup: BackupPackage): TestDevice = phone(name).also { restore(it, backup) }

  private suspend fun restore(phone: TestDevice, backup: BackupPackage) {
    val source = source(phone)
    val prepared = source.prepareRestore(backup)
    assertTrue(phone.service.ensureOwnerBoundForBackupRestore("acc-1"))
    source.applyPreparedRestore(prepared)
    phone.service.rememberRestored("acc-1", prepared)
  }

  private fun source(phone: TestDevice) =
    FluidWeatherBackupSource(phone.gateway, appVersion = "prova", syncIds = { phone.service.syncIds() })

  /** Il backup porta gli identificativi: le righe riprese sono quelle che l'account conosce gia'. */
  @Test fun riprendereDieciVolteLoStessoBackupNonAggiungeRighe() = runTest {
    bothHaveRoma()
    a.gateway.routines.add(gym())
    sync(a)
    val backup = source(a).buildPackage(now)
    repeat(10) { turn ->
      val again = restored("a$turn", backup)
      sync(again)
      assertEquals(listOf("Roma"), again.names())
      assertEquals(listOf(gym()), again.gateway.routines)
    }
    // Anche sul telefono da cui e' nato, che ricorda gia' tutto.
    repeat(3) { restore(a, backup); sync(a) }
    sync(b)
    assertEquals(2, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
    assertEquals(listOf(20L), b.gateway.places.map { it.id })
  }

  /** Tolta dopo il backup: riprenderlo la riporta, e riprenderlo ancora non ne aggiunge altre. */
  @Test fun riprendereQuelloCheEraStatoToltoLoRiportaUnaVoltaSola() = runTest {
    a.gateway.places.add(roma(10L))
    a.gateway.routines.add(gym())
    sync(a)
    val backup = source(a).buildPackage(now)
    a.gateway.places.clear()
    a.gateway.routines.clear()
    sync(a, b)
    assertEquals(0, alive(FluidWeatherSyncSpaces.PLACES))
    repeat(5) { sync(restored("a$it", backup)) }
    sync(b)
    assertEquals(listOf("Roma"), b.names())
    assertEquals(listOf(gym()), b.gateway.routines)
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  /** Su un altro telefono lo stesso id locale puo' essere un altro posto: la sua riga non diventa quella del backup. */
  @Test fun ilBackupDiUnAltroTelefonoTrovaLaSuaRigaENonNeRiscriveUnAltra() = runTest {
    a.gateway.places.add(roma(1L))
    sync(a)
    val backup = source(a).buildPackage(now)
    b.gateway.places.add(Place(1L, "Milano", "Lombardia", 45.4642, 9.19))
    sync(b, a)
    restore(b, backup)
    sync(b, a)
    assertEquals(listOf("Roma"), b.names())
    assertEquals(source(a).prepareRestore(backup).placeIds!!.places.values.toList(), b.service.syncIds().places.values.toList())
    assertEquals(listOf(1L), a.gateway.places.map { it.id })
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
  }

  /** Un backup della 2.2.1 non ha identificativi: si riprende lo stesso, e nel dubbio c'e' una copia in piu', non una in meno. */
  @Test fun ilBackupSenzaIdentificativiSiRiprendeESiVedeUnaVoltaSola() = runTest {
    a.gateway.places.add(roma(10L))
    sync(a)
    val old = FluidWeatherBackupSource(a.gateway, appVersion = "2.2.1").buildPackage(now).let { pkg ->
      BackupPackage(pkg.app, pkg.appVersion, pkg.schema, pkg.createdAt, pkg.files.map { file ->
        BackupFile(file.name, file.bytes.toString(Charsets.UTF_8).replace("\"withSyncIds\":true,", "").toByteArray())
      })
    }
    assertNull(source(a).prepareRestore(old).placeIds)
    val again = restored("vecchio", old)
    sync(again, a)
    assertEquals(listOf("Roma"), again.names())
    assertEquals(listOf(10L), a.gateway.places.map { it.id })
  }

  /** Entri nell'account con la tua Roma mentre l'altro telefono toglie la sua, uguale: la tua resta. */
  @Test fun alPrimoIncontroLaTuaRestaAncheSeLAltroToglieLaSua() = runTest {
    a.gateway.places.add(roma(10L))
    a.gateway.routines.add(gym())
    sync(a)
    b.gateway.places.add(roma(20L))
    b.gateway.routines.add(gym())
    a.gateway.places.clear()
    a.gateway.routines.clear()
    sync(b, a, b, a)
    assertEquals(listOf(20L), b.gateway.places.map { it.id })
    assertEquals(listOf(gym()), b.gateway.routines)
    assertEquals(listOf("Roma"), a.names())
    assertEquals(1, alive(FluidWeatherSyncSpaces.PLACES))
    assertEquals(1, alive(FluidWeatherSyncSpaces.ROUTINES))
  }

  /** Lo stesso Momento ripreso da un backup su due telefoni, e cambiato su uno: nessuno dei due copre l'altro. */
  @Test fun dueMomentiDiversiConLoStessoIdSiVedonoTuttiEDue() = runTest {
    a.gateway.routines.add(gym())
    b.gateway.routines.add(gym(name = "Piscina", from = 7))
    sync(a, b, a, b, a, b)
    for (phone in listOf(a, b)) {
      assertEquals(setOf("Palestra", "Piscina"), phone.gateway.routines.map { it.name }.toSet())
      assertEquals(2, phone.gateway.routines.map { it.id }.toSet().size)
    }
    assertEquals(a.gateway.routines.toSet(), b.gateway.routines.toSet())
    val settled = relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.version }
    sync(a, b, a, b)
    assertEquals(settled, relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.version })
    // E togliendone uno resta l'altro.
    a.gateway.routines.removeAll { it.name == "Palestra" }
    sync(a, b)
    assertEquals(listOf("Piscina"), b.gateway.routines.map { it.name })
  }
}
