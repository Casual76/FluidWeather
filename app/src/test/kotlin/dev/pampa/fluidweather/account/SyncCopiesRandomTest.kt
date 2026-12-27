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
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * E-386 · Storie a caso su due, tre o quattro telefoni dello stesso account: aggiungere, togliere, rinominare, riordinare, toccare
 * mentre si scarica, inviare senza rete, riprendere un backup, un telefono nuovo. Accanto gira un modello che non sa niente del
 * codice: tiene il conto di chi ha visto e tolto ogni riga, e pretende che nessuna sparisca o torni da sola, che alla fine tutti
 * vedano lo stesso, nello stesso ordine dopo uno spostamento, e che due giri in piu' non riscrivano niente.
 *
 * Vede subito i telefoni che si riscrivono a vicenda; per una riga persa in un istante preciso servono migliaia di storie, e le
 * prove di [SyncCopiesMishapTest]. Dopo una modifica della sincronizzazione vale la pena di un giro lungo, con un seme nuovo:
 * `FLUIDWEATHER_STORIE=3000 FLUIDWEATHER_SEME=<numero>`, e `--rerun` o Gradle ridarebbe l'esito di prima. Una caduta stampa la
 * storia: prima di correggere il codice va ridotta e capita, perche' a volte sbaglia il modello.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncCopiesRandomTest {

  private data class PlaceSpec(
    val name: String,
    val region: String?,
    val lat: Double,
    val lon: Double,
  ) {
    fun short(): String = "$name(${region ?: "-"}@${"%.4f".format(lat)})"
  }

  private data class RoutineSpec(
    val name: String,
    val days: Set<DayOfWeek>,
    val start: LocalTime,
    val end: LocalTime,
  ) {
    fun short(): String = "$name(${days.first().name.take(3)} ${start.hour}-${end.hour})"
  }

  private fun Place.toSpec() = PlaceSpec(name.trim(), region?.trim()?.takeIf { it.isNotEmpty() }, latitude, longitude)
  private fun RoutineWindow.toSpec() = RoutineSpec(name.trim(), daysOfWeek, start, end)

  private fun samePlace(a: PlaceSpec, b: PlaceSpec): Boolean =
    a.name.equals(b.name, ignoreCase = true) &&
      a.region.orEmpty().equals(b.region.orEmpty(), ignoreCase = true) &&
      abs(a.lat - b.lat) < 1e-3 &&
      abs(a.lon - b.lon) < 1e-3

  private fun sameRoutine(a: RoutineSpec, b: RoutineSpec): Boolean = a == b

  private fun mergePlaceFieldByField(
    cloud: Set<PlaceSpec>,
    base: Set<PlaceSpec>,
    edited: Set<PlaceSpec>,
    forcedDirtyFields: Set<String>,
  ): Set<PlaceSpec> {
    val out = LinkedHashSet<PlaceSpec>()
    val bases = base.ifEmpty { cloud }
    for (c in cloud) {
      for (a in edited) {
        val nameTouched = "name" in forcedDirtyFields || bases.any { it.name != a.name }
        val regionTouched = "region" in forcedDirtyFields || bases.any { it.region != a.region }
        val names = if (nameTouched) setOf(c.name, a.name) else setOf(c.name)
        val regions = if (regionTouched) setOf(c.region, a.region) else setOf(c.region)
        for (n in names) for (reg in regions) {
          out += PlaceSpec(n, reg, c.lat, c.lon)
        }
      }
    }
    return out
  }

  private fun mergeRoutineFieldByField(
    cloud: Set<RoutineSpec>,
    base: Set<RoutineSpec>,
    edited: Set<RoutineSpec>,
    forcedDirtyFields: Set<String>,
  ): Set<RoutineSpec> {
    val out = LinkedHashSet<RoutineSpec>()
    val bases = base.ifEmpty { cloud }
    for (c in cloud) {
      for (a in edited) {
        val nameTouched = "name" in forcedDirtyFields || bases.any { it.name != a.name }
        val windowTouched = "window" in forcedDirtyFields || bases.any { it.start != a.start || it.end != a.end }
        val names = if (nameTouched) setOf(c.name, a.name) else setOf(c.name)
        val windows = if (windowTouched) setOf((c.start to c.end), (a.start to a.end)) else setOf(c.start to c.end)
        for (n in names) for ((s, e) in windows) {
          out += RoutineSpec(n, c.days, s, e)
        }
      }
    }
    return out
  }

  /**
   * Riga logica indipendente dal codice: separa stato pubblicato sul cloud ([cloudValues], [cloudEditEpoch]),
   * stato base dell'ultimo sync di ciascun telefono ([baseByPhone], [syncedEpochByPhone]) e modifiche/cancellazioni
   * pendenti per telefono, cosi' da modellare con precisione la fusione CRDT campo per campo e i gemelli.
   */
  private class ModelRow<T>(
    val uid: Int,
    initialValue: T,
    val ownerPhone: Int,
    var alive: Boolean = true,
    var deletedOnCloud: Boolean = false,
    var maybeDeleted: Boolean = false,
    var uploaded: Boolean = false,
    var cloudEditEpoch: Int = 0,
    val knownBy: MutableSet<Int> = mutableSetOf(ownerPhone),
    val cloudValues: MutableSet<T> = mutableSetOf(initialValue),
    val seenByPhone: MutableMap<Int, MutableSet<T>> = mutableMapOf(ownerPhone to mutableSetOf(initialValue)),
    val baseByPhone: MutableMap<Int, Set<T>> = mutableMapOf(ownerPhone to setOf(initialValue)),
    val syncedEpochByPhone: MutableMap<Int, Int> = mutableMapOf(),
    /** phoneIndex -> uncertain (true se su quel telefono restavano gemelli dello stesso gruppo). */
    val pendingEditPhones: MutableMap<Int, Boolean> = mutableMapOf(),
    val dirtyFieldsOnFailedPush: MutableMap<Int, MutableSet<String>> = mutableMapOf(),
    val pendingDeletePhones: MutableSet<Int> = mutableSetOf(),
  ) {
    fun allFinalValues(): Set<T> =
      if (pendingEditPhones.isEmpty()) cloudValues
      else (cloudValues + pendingEditPhones.keys.flatMap { seenByPhone[it].orEmpty() })
  }

  private class ModelBackup(
    val id: Int,
    val pkg: BackupPackage,
    val withSyncIds: Boolean,
    val places: List<PlaceSpec>,
    val routines: List<RoutineSpec>,
    val placeKnownUids: Set<Int>,
    val routineKnownUids: Set<Int>,
  )

  private class FaultyRelay(private val base: MemorySyncRelay) : SyncRelay {
    var failPushSpace: SyncSpaceId? = null
    var failPushReason: SyncFailure? = null
    var afterPullSpace: SyncSpaceId? = null
    var afterPullAction: (() -> Unit)? = null

    val pulledClean = mutableSetOf<SyncSpaceId>()
    val pushedFailed = mutableSetOf<SyncSpaceId>()

    fun resetRound() {
      pulledClean.clear()
      pushedFailed.clear()
    }

    override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
      val res = base.pull(space, since, limit)
      pulledClean += space
      if (space == afterPullSpace) {
        afterPullSpace = null
        val act = afterPullAction
        afterPullAction = null
        act?.invoke()
      }
      return res
    }

    override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
      if (space == failPushSpace && failPushReason != null) {
        val reason = failPushReason!!
        failPushSpace = null
        failPushReason = null
        pushedFailed += space
        throw SyncRelayException(reason)
      }
      return base.push(space, batch)
    }
  }

  private class PendingRestore<T>(
    val items: MutableList<T>,
    val withSyncIds: Boolean,
    val backupUids: Set<Int>,
  )

  private class SimPhone(
    val index: Int,
    val name: String,
    val line: FaultyRelay,
    val device: TestDevice,
  ) {
    var pendingRestoredPlaces: PendingRestore<PlaceSpec>? = null
    var pendingRestoredRoutines: PendingRestore<RoutineSpec>? = null
    val recentlyRemovedRoutineIds = HashSet<String>()
    val recentlyRemovedPlaceIds = HashSet<Long>()
  }

  private val placePool = listOf(
    PlaceSpec("Roma", "Lazio", 41.9028, 12.4964),   // centro catena
    PlaceSpec("Roma", "Lazio", 41.9020, 12.4964),   // catena sinistra (<1e-3 dal centro, >1e-3 da destra)
    PlaceSpec("Roma", "Lazio", 41.9036, 12.4964),   // catena destra
    PlaceSpec("Roma", "Lazio", 41.9044, 12.4964),   // 4o anello catena
    PlaceSpec("Roma", "Lazio", 41.9100, 12.4964),   // stessa citta' oltre 1e-3
    PlaceSpec("Roma", "Texas", 41.9028, 12.4964),   // regione diversa
    PlaceSpec("Roma", null, 41.9028, 12.4964),      // regione assente
    PlaceSpec("Milano", "Lombardia", 45.4642, 9.1900),
    PlaceSpec("Torino", "Piemonte", 45.0703, 7.6869),
  )

  private val placeRenameTargets = listOf(
    "Roma" to "Lazio",
    "Casa" to "Lazio",
    "Lavoro" to "Lazio",
    "Roma" to "Texas",
    "Roma" to null,
    "Milano" to "Lombardia",
  )

  private val routinePool = listOf(
    RoutineSpec("Palestra", setOf(DayOfWeek.MONDAY), LocalTime.of(18, 0), LocalTime.of(19, 0)),
    RoutineSpec("Piscina", setOf(DayOfWeek.MONDAY), LocalTime.of(7, 0), LocalTime.of(8, 0)),
    RoutineSpec("Corsa", setOf(DayOfWeek.TUESDAY), LocalTime.of(7, 0), LocalTime.of(8, 0)),
    RoutineSpec("Palestra", setOf(DayOfWeek.MONDAY), LocalTime.of(19, 0), LocalTime.of(20, 0)),
  )

  private val routineRenameTargets = listOf(
    Triple("Palestra", 18, 19),
    Triple("Piscina", 7, 8),
    Triple("Corsa", 7, 8),
    Triple("Nuoto", 19, 20),
  )

  private val sharedPlaceIds = listOf(10L, 11L, 12L, 20L, PampaPlacesMapper.deterministicPlaceId("casa-roma"))
  private val sharedRoutineIds = listOf("gym", "swim", "run")

  private fun <T> connectedKnownRowsForPhone(
    seed: T,
    phoneIndex: Int,
    rows: List<ModelRow<T>>,
    extraNodes: List<T>,
    same: (T, T) -> Boolean,
  ): Set<ModelRow<T>> {
    val visitedValues = mutableListOf(seed)
    val visitedRows = LinkedHashSet<ModelRow<T>>()
    var i = 0
    while (i < visitedValues.size) {
      val cur = visitedValues[i++]
      for (r in rows) {
        if (!r.alive || phoneIndex !in r.knownBy || r in visitedRows) continue
        val phoneVals = r.seenByPhone[phoneIndex] ?: continue
        if (phoneVals.any { same(cur, it) }) {
          visitedRows += r
          visitedValues.addAll(phoneVals)
        }
      }
      for (e in extraNodes) {
        if (same(cur, e) && visitedValues.none { it == e }) {
          visitedValues += e
        }
      }
    }
    return visitedRows
  }

  private fun <T> valuesReachable(
    seed: T,
    allSpecs: List<T>,
    same: (T, T) -> Boolean,
  ): List<T> {
    val visited = mutableListOf(seed)
    var i = 0
    while (i < visited.size) {
      val cur = visited[i++]
      for (s in allSpecs) {
        if (same(cur, s) && visited.none { it == s }) visited += s
      }
    }
    return visited
  }

  /** Assegna a ogni elemento visibile l'id della componente connessa sotto [same] (come [groupCopies]). */
  private fun <T> componentIds(allItems: List<T>, same: (T, T) -> Boolean): (T) -> Int {
    val comps = ArrayList<MutableList<T>>()
    for (item in allItems) {
      val touching = comps.filter { comp -> comp.any { same(it, item) } }
      val comp = touching.firstOrNull() ?: ArrayList<T>().also(comps::add)
      for (other in touching.drop(1)) {
        comp += other
        comps.removeAll { it === other }
      }
      comp += item
    }
    return { target -> comps.indexOfFirst { comp -> comp.any { same(it, target) } } }
  }

  private fun <T> consecutiveDedup(list: List<T>): List<T> = buildList {
    for (x in list) if (isEmpty() || last() != x) add(x)
  }

  private fun <T> isSubsequence(needle: List<T>, haystack: List<T>): Boolean {
    var i = 0
    for (h in haystack) {
      if (i < needle.size && needle[i] == h) i++
    }
    return i == needle.size
  }

  private fun BackupPackage.stripSyncIds(): BackupPackage = BackupPackage(
    app = app,
    appVersion = "2.2.1",
    schema = schema,
    createdAt = createdAt,
    files = files.map { file ->
      val text = file.bytes.toString(Charsets.UTF_8)
        .replace("\"withSyncIds\":true,", "")
        .replace(Regex(",\"syncId\":\"[^\"]+\""), "")
      BackupFile(file.name, text.toByteArray())
    },
  )

  private fun createStoryDir(storyIndex: Int): File {
    val shm = File("/dev/shm").takeIf { it.isDirectory && it.canWrite() }
    return if (shm != null) {
      Files.createTempDirectory(shm.toPath(), "fw-rand-$storyIndex-").toFile()
    } else {
      Files.createTempDirectory("fw-rand-$storyIndex-").toFile()
    }
  }

  private data class StoryFailure(val kind: String, val detail: String)

  private data class MidPullPlaceEdit(
    val phoneIndex: Int,
    val targetRows: Set<ModelRow<PlaceSpec>>,
    val oldSpec: PlaceSpec,
    val newName: String,
    val newRegion: String?,
    val uncertain: Boolean,
    val remainingSpecs: List<PlaceSpec>,
  )

  private data class MidPullRoutineEdit(
    val phoneIndex: Int,
    val targetRows: Set<ModelRow<RoutineSpec>>,
    val oldSpec: RoutineSpec,
    val newName: String,
    val fromH: Int,
    val toH: Int,
    val uncertain: Boolean,
    val remainingSpecs: List<RoutineSpec>,
  )

  private suspend fun runOneStory(seed: Long, storyIndex: Int, extendedGestures: Boolean): List<StoryFailure> {
    val rng = Random(seed)
    val postRng = Random(seed xor 0x5A5A_3C3C_1234_5678L)
    val root = createStoryDir(storyIndex)
    val keys = AppKeyResult.Ok(1, mapOf(1 to ByteArray(32) { (it + 7).toByte() }))
    var now = 1_788_000_000_000L
    val relay = MemorySyncRelay(now = { now })
    val account = AccountState.SignedIn(AccountProfile("acc-1", "acc-1@pampa.test", "acc-1", recovery = true))
    val trace = ArrayList<String>()
    val found = ArrayList<StoryFailure>()

    val phones = ArrayList<SimPhone>()
    var nextPhoneId = 0
    var nextFreshPlaceId = 100L
    var nextFreshRoutineId = 1
    var nextUid = 1
    var nextBackupId = 1

    val placeRows = ArrayList<ModelRow<PlaceSpec>>()
    val routineRows = ArrayList<ModelRow<RoutineSpec>>()
    val backups = ArrayList<ModelBackup>()
    val midPullCreatedUids = HashSet<Int>()
    val midPullPlaceEdits = ArrayList<MidPullPlaceEdit>()
    val midPullRoutineEdits = ArrayList<MidPullRoutineEdit>()

    fun spawnPhone(): SimPhone {
      val idx = nextPhoneId++
      val name = "p$idx"
      val line = FaultyRelay(relay)
      val dev = TestDevice(name, root, line, account, keys, { now }, gateway = InMemoryGateway())
      return SimPhone(idx, name, line, dev).also { phones += it }
    }

    fun source(p: SimPhone) =
      FluidWeatherBackupSource(p.device.gateway, appVersion = "prova", syncIds = { p.device.service.syncIds() })

    fun addFailure(kind: String, reason: String) {
      if (found.none { it.kind == kind }) {
        found += StoryFailure(kind, formatFailure(seed, storyIndex, "[$kind] $reason", trace, phones, relay, placeRows, routineRows))
      }
    }

    fun checkDistinctIds(context: String) {
      for (p in phones) {
        val rIds = p.device.gateway.routines.map { it.id }
        if (rIds.distinct().size != rIds.size) {
          addFailure("INV-D-ROUTINE", "${p.name} ha id Momento duplicati dopo $context: $rIds")
        }
        val pIds = p.device.gateway.places.map { it.id }
        if (pIds.distinct().size != pIds.size) {
          addFailure("INV-D-PLACE", "${p.name} ha id localita' duplicati dopo $context: $pIds")
        }
      }
    }

    fun <T> permuteList(list: MutableList<T>, r: Random): Boolean {
      if (list.size < 2) return false
      val before = list.toList()
      when (r.nextInt(4)) {
        0 -> list.reverse()
        1 -> {
          val last = list.removeAt(list.lastIndex)
          list.add(0, last)
        }
        2 -> {
          val first = list.removeAt(0)
          list.add(first)
        }
        else -> {
          val i = r.nextInt(list.size)
          var j = r.nextInt(list.size - 1)
          if (j >= i) j++
          val tmp = list[i]
          list[i] = list[j]
          list[j] = tmp
        }
      }
      return list != before
    }

    fun applyAddPlace(p: SimPhone, midPull: Boolean, insertPositionMode: Int = 2) {
      val spec = placePool[rng.nextInt(placePool.size)]
      val usedIds = p.device.gateway.places.mapTo(HashSet()) { it.id } + p.recentlyRemovedPlaceIds
      val localId = if (rng.nextInt(100) < 70) {
        sharedPlaceIds.filter { it !in usedIds }.randomOrNull(rng) ?: (nextFreshPlaceId++)
      } else {
        nextFreshPlaceId++
      }
      val list = p.device.gateway.places
      val pos = when {
        !extendedGestures || list.isEmpty() || insertPositionMode == 2 -> list.size
        insertPositionMode == 0 -> 0
        else -> if (list.size == 1) 0 else 1 + rng.nextInt(list.size - 1)
      }
      val posTag = when {
        pos == list.size -> ""
        pos == 0 -> " @TOP"
        else -> " @MID($pos)"
      }
      list.add(pos, Place(localId, spec.name, spec.region, spec.lat, spec.lon))
      val row = ModelRow(uid = nextUid++, initialValue = spec, ownerPhone = p.index)
      placeRows += row
      if (midPull) midPullCreatedUids += row.uid
      p.pendingRestoredPlaces?.items?.add(spec)
      trace += "${if (midPull) "  MID-PULL " else ""}ADD_PLACE${posTag} ${p.name} id=$localId ${spec.short()} (uid=${row.uid})"
    }

    fun applyRemovePlace(p: SimPhone, midPull: Boolean) {
      val list = p.device.gateway.places
      if (list.isEmpty()) return
      val idx = rng.nextInt(list.size)
      val beforeSpecs = list.map { it.toSpec() }
      val removed = list.removeAt(idx)
      p.recentlyRemovedPlaceIds += removed.id
      val removedSpec = removed.toSpec()
      val remainingSpecs = list.map { it.toSpec() }

      val knownInComp = connectedKnownRowsForPhone(removedSpec, p.index, placeRows, beforeSpecs, ::samePlace)
      val allKnownVals = placeRows.filter { it.alive && p.index in it.knownBy }.flatMap { it.seenByPhone[p.index].orEmpty() }
      val reachableFromRemoved = valuesReachable(removedSpec, beforeSpecs + allKnownVals, ::samePlace)
      val remainingSameGroup = remainingSpecs.filter { rem -> reachableFromRemoved.any { samePlace(it, rem) } }

      if (remainingSameGroup.isEmpty()) {
        for (r in knownInComp) {
          val stillMatchesOtherShown = remainingSpecs.any { rem -> r.seenByPhone[p.index].orEmpty().any { samePlace(it, rem) } }
          if (stillMatchesOtherShown) {
            r.maybeDeleted = true
          } else {
            r.alive = false
            if (r.uploaded) r.pendingDeletePhones += p.index else r.deletedOnCloud = true
          }
        }
      } else {
        for (r in knownInComp) r.maybeDeleted = true
      }
      p.pendingRestoredPlaces?.items?.let { pend ->
        val i = pend.indexOfFirst { samePlace(it, removedSpec) }
        if (i >= 0) pend.removeAt(i)
      }
      trace += "${if (midPull) "  MID-PULL " else ""}REM_PLACE ${p.name} id=${removed.id} ${removedSpec.short()} (remainingTwins=${remainingSameGroup.size})"
    }

    fun recordPlaceEditInModel(
      phoneIndex: Int,
      targetRows: Set<ModelRow<PlaceSpec>>,
      oldSpec: PlaceSpec,
      newName: String,
      newRegion: String?,
      uncertain: Boolean,
      remainingSpecs: List<PlaceSpec>,
      fromMidPull: Boolean = false,
    ) {
      for (r in targetRows) {
        if (!r.alive) continue
        val prevPhoneVals = r.seenByPhone[phoneIndex] ?: r.cloudValues
        // Se questa riga aveva gia' piu' candidati (da una precedente modifica su gemelli) e un altro candidato e' ancora
        // mostrato su schermo in remainingSpecs, non sovrascriverlo: questa modifica potrebbe riguardare solo l'altro gemello!
        val keepsOtherShown = prevPhoneVals.any { v ->
          !samePlace(v, oldSpec) && remainingSpecs.any { rem -> samePlace(v, rem) }
        }
        val rowUncertain = uncertain || keepsOtherShown
        val baseVals = if (fromMidPull) setOf(oldSpec) else prevPhoneVals
        val transformed = baseVals.map { v -> v.copy(name = newName, region = newRegion) }
        if (fromMidPull) {
          // Il merge CAS mid-pull confronta contro il valore locale prima del pull (`oldSpec`), non contro il valore appena scaricato.
          r.baseByPhone[phoneIndex] = setOf(oldSpec)
        }
        if (rowUncertain) {
          r.seenByPhone.getOrPut(phoneIndex) { mutableSetOf() }.addAll(transformed)
        } else {
          r.seenByPhone[phoneIndex] = transformed.toMutableSet()
        }
        r.pendingEditPhones[phoneIndex] = (r.pendingEditPhones[phoneIndex] == true) || rowUncertain
        if (!r.uploaded) {
          if (rowUncertain) r.cloudValues.addAll(transformed) else {
            r.cloudValues.clear()
            r.cloudValues.addAll(transformed)
          }
        }
      }
    }

    fun applyRenamePlace(p: SimPhone, midPull: Boolean, preferTwin: Boolean = false): Boolean {
      val list = p.device.gateway.places
      if (list.isEmpty()) return false
      val beforeSpecs = list.map { it.toSpec() }
      val idx = if (preferTwin) {
        val twinIndices = beforeSpecs.indices.filter { i ->
          beforeSpecs.indices.any { j -> j != i && samePlace(beforeSpecs[i], beforeSpecs[j]) }
        }
        twinIndices.randomOrNull(rng) ?: rng.nextInt(list.size)
      } else {
        rng.nextInt(list.size)
      }
      val old = list[idx]
      val oldSpec = old.toSpec()
      val (newName, newRegion) = placeRenameTargets[rng.nextInt(placeRenameTargets.size)]
      val updated = old.copy(name = newName, region = newRegion)
      val newSpec = updated.toSpec()
      if (newSpec == oldSpec) return false
      list[idx] = updated
      val remainingSpecs = beforeSpecs.filterIndexed { i, _ -> i != idx }
      val allKnownVals = placeRows.filter { it.alive && p.index in it.knownBy }.flatMap { it.seenByPhone[p.index].orEmpty() }
      val reachable = valuesReachable(oldSpec, beforeSpecs + allKnownVals, ::samePlace)
      val remainingTwins = remainingSpecs.filter { rem -> reachable.any { samePlace(it, rem) } }
      val uncertain = remainingTwins.isNotEmpty()
      val targetRows = connectedKnownRowsForPhone(oldSpec, p.index, placeRows, beforeSpecs, ::samePlace)

      if (midPull) {
        midPullPlaceEdits += MidPullPlaceEdit(p.index, targetRows, oldSpec, newName, newRegion, uncertain, remainingSpecs)
      } else {
        recordPlaceEditInModel(p.index, targetRows, oldSpec, newName, newRegion, uncertain, remainingSpecs)
      }
      p.pendingRestoredPlaces?.items?.let { pend ->
        val i = pend.indexOfFirst { samePlace(it, oldSpec) }
        if (i >= 0) pend[i] = pend[i].copy(name = newName, region = newRegion)
      }
      trace += "${if (midPull) "  MID-PULL " else ""}EDIT_PLACE ${p.name} id=${old.id} ${oldSpec.short()} -> ${newSpec.short()}"
      return true
    }

    fun applyReorderPlaces(p: SimPhone, midPull: Boolean) {
      val list = p.device.gateway.places
      if (list.size < 2) return
      if (extendedGestures) {
        permuteList(list, rng)
      } else {
        list.reverse()
      }
      trace += "${if (midPull) "  MID-PULL " else ""}REORDER_PLACES ${p.name} -> ${list.map { it.name }}"
    }

    fun applyRenameAndReorderPlaces(p: SimPhone, midPull: Boolean) {
      val list = p.device.gateway.places
      if (list.size < 2) {
        applyRenamePlace(p, midPull, preferTwin = true)
        return
      }
      applyRenamePlace(p, midPull, preferTwin = true)
      permuteList(list, rng)
      trace += "${if (midPull) "  MID-PULL " else ""}RENAME_AND_REORDER_PLACES ${p.name} -> ${list.map { it.name }}"
    }

    fun applyAddRoutine(p: SimPhone, midPull: Boolean, insertPositionMode: Int = 2) {
      val spec = routinePool[rng.nextInt(routinePool.size)]
      val usedIds = p.device.gateway.routines.mapTo(HashSet()) { it.id } + p.recentlyRemovedRoutineIds
      val localId = if (rng.nextInt(100) < 65) {
        sharedRoutineIds.filter { it !in usedIds }.randomOrNull(rng) ?: "r-${p.name}-${nextFreshRoutineId++}"
      } else {
        "r-${p.name}-${nextFreshRoutineId++}"
      }
      val list = p.device.gateway.routines
      val pos = when {
        !extendedGestures || list.isEmpty() || insertPositionMode == 2 -> list.size
        insertPositionMode == 0 -> 0
        else -> if (list.size == 1) 0 else 1 + rng.nextInt(list.size - 1)
      }
      val posTag = when {
        pos == list.size -> ""
        pos == 0 -> " @TOP"
        else -> " @MID($pos)"
      }
      list.add(pos, RoutineWindow(localId, spec.name, spec.days, spec.start, spec.end))
      val row = ModelRow(uid = nextUid++, initialValue = spec, ownerPhone = p.index)
      routineRows += row
      if (midPull) midPullCreatedUids += row.uid
      p.pendingRestoredRoutines?.items?.add(spec)
      trace += "${if (midPull) "  MID-PULL " else ""}ADD_ROUTINE${posTag} ${p.name} id=$localId ${spec.short()} (uid=${row.uid})"
    }

    fun applyRemoveRoutine(p: SimPhone, midPull: Boolean) {
      val list = p.device.gateway.routines
      if (list.isEmpty()) return
      val idx = rng.nextInt(list.size)
      val beforeSpecs = list.map { it.toSpec() }
      val removed = list.removeAt(idx)
      p.recentlyRemovedRoutineIds += removed.id
      val removedSpec = removed.toSpec()
      val remainingSpecs = list.map { it.toSpec() }

      val knownInComp = connectedKnownRowsForPhone(removedSpec, p.index, routineRows, beforeSpecs, ::sameRoutine)
      val remainingTwins = remainingSpecs.filter { sameRoutine(it, removedSpec) }

      if (remainingTwins.isEmpty()) {
        for (r in knownInComp) {
          val stillMatchesOtherShown = remainingSpecs.any { rem -> r.seenByPhone[p.index].orEmpty().any { sameRoutine(it, rem) } }
          if (stillMatchesOtherShown) {
            r.maybeDeleted = true
          } else {
            r.alive = false
            if (r.uploaded) r.pendingDeletePhones += p.index else r.deletedOnCloud = true
          }
        }
      } else {
        for (r in knownInComp) r.maybeDeleted = true
      }
      p.pendingRestoredRoutines?.items?.let { pend ->
        val i = pend.indexOfFirst { sameRoutine(it, removedSpec) }
        if (i >= 0) pend.removeAt(i)
      }
      trace += "${if (midPull) "  MID-PULL " else ""}REM_ROUTINE ${p.name} id=${removed.id} ${removedSpec.short()} (remainingTwins=${remainingTwins.size})"
    }

    fun recordRoutineEditInModel(
      phoneIndex: Int,
      targetRows: Set<ModelRow<RoutineSpec>>,
      oldSpec: RoutineSpec,
      newName: String,
      fromH: Int,
      toH: Int,
      uncertain: Boolean,
      remainingSpecs: List<RoutineSpec>,
      fromMidPull: Boolean = false,
    ) {
      for (r in targetRows) {
        if (!r.alive) continue
        val prevPhoneVals = r.seenByPhone[phoneIndex] ?: r.cloudValues
        val keepsOtherShown = prevPhoneVals.any { v ->
          !sameRoutine(v, oldSpec) && remainingSpecs.any { rem -> sameRoutine(v, rem) }
        }
        val rowUncertain = uncertain || keepsOtherShown
        val baseVals = if (fromMidPull) setOf(oldSpec) else prevPhoneVals
        val transformed = baseVals.map { v -> v.copy(name = newName, start = LocalTime.of(fromH, 0), end = LocalTime.of(toH, 0)) }
        if (fromMidPull) {
          r.baseByPhone[phoneIndex] = setOf(oldSpec)
        }
        if (rowUncertain) {
          r.seenByPhone.getOrPut(phoneIndex) { mutableSetOf() }.addAll(transformed)
        } else {
          r.seenByPhone[phoneIndex] = transformed.toMutableSet()
        }
        r.pendingEditPhones[phoneIndex] = (r.pendingEditPhones[phoneIndex] == true) || rowUncertain
        if (!r.uploaded) {
          if (rowUncertain) r.cloudValues.addAll(transformed) else {
            r.cloudValues.clear()
            r.cloudValues.addAll(transformed)
          }
        }
      }
    }

    fun applyRenameRoutine(p: SimPhone, midPull: Boolean, preferTwin: Boolean = false): Boolean {
      val list = p.device.gateway.routines
      if (list.isEmpty()) return false
      val beforeSpecs = list.map { it.toSpec() }
      val idx = if (preferTwin) {
        val twinIndices = beforeSpecs.indices.filter { i ->
          beforeSpecs.indices.any { j -> j != i && sameRoutine(beforeSpecs[i], beforeSpecs[j]) }
        }
        twinIndices.randomOrNull(rng) ?: rng.nextInt(list.size)
      } else {
        rng.nextInt(list.size)
      }
      val old = list[idx]
      val oldSpec = old.toSpec()
      val (newName, fromH, toH) = routineRenameTargets[rng.nextInt(routineRenameTargets.size)]
      val updated = old.copy(name = newName, start = LocalTime.of(fromH, 0), end = LocalTime.of(toH, 0))
      val newSpec = updated.toSpec()
      if (newSpec == oldSpec) return false
      list[idx] = updated
      val remainingSpecs = beforeSpecs.filterIndexed { i, _ -> i != idx }
      val remainingTwins = remainingSpecs.filter { sameRoutine(it, oldSpec) }
      val uncertain = remainingTwins.isNotEmpty()
      val targetRows = connectedKnownRowsForPhone(oldSpec, p.index, routineRows, beforeSpecs, ::sameRoutine)

      if (midPull) {
        midPullRoutineEdits += MidPullRoutineEdit(p.index, targetRows, oldSpec, newName, fromH, toH, uncertain, remainingSpecs)
      } else {
        recordRoutineEditInModel(p.index, targetRows, oldSpec, newName, fromH, toH, uncertain, remainingSpecs)
      }
      p.pendingRestoredRoutines?.items?.let { pend ->
        val i = pend.indexOfFirst { sameRoutine(it, oldSpec) }
        if (i >= 0) pend[i] = pend[i].copy(name = newName, start = LocalTime.of(fromH, 0), end = LocalTime.of(toH, 0))
      }
      trace += "${if (midPull) "  MID-PULL " else ""}EDIT_ROUTINE ${p.name} id=${old.id} ${oldSpec.short()} -> ${newSpec.short()}"
      return true
    }

    fun applyReorderRoutines(p: SimPhone, midPull: Boolean) {
      val list = p.device.gateway.routines
      if (list.size < 2) return
      if (extendedGestures) {
        permuteList(list, rng)
      } else {
        list.reverse()
      }
      trace += "${if (midPull) "  MID-PULL " else ""}REORDER_ROUTINES ${p.name} -> ${list.map { it.name }}"
    }

    fun applyRenameAndReorderRoutines(p: SimPhone, midPull: Boolean) {
      val list = p.device.gateway.routines
      if (list.size < 2) {
        applyRenameRoutine(p, midPull, preferTwin = true)
        return
      }
      applyRenameRoutine(p, midPull, preferTwin = true)
      permuteList(list, rng)
      trace += "${if (midPull) "  MID-PULL " else ""}RENAME_AND_REORDER_ROUTINES ${p.name} -> ${list.map { it.name }}"
    }

    fun <T> onSpaceSynced(
      p: SimPhone,
      rows: MutableList<ModelRow<T>>,
      pendingRestore: PendingRestore<T>?,
      hadMidPullGesture: Boolean,
      same: (T, T) -> Boolean,
      mergeFields: (cloud: Set<T>, base: Set<T>, edited: Set<T>, forcedDirty: Set<String>) -> Set<T>,
    ) {
      // 1. Pubblica sul cloud le aggiunte, modifiche e cancellazioni locali che p aveva PRIMA del pull.
      for (r in rows) {
        if (r.uid in midPullCreatedUids) continue
        if (!r.uploaded && r.ownerPhone == p.index && r.alive) {
          r.uploaded = true
          r.cloudValues.clear()
          r.cloudValues.addAll(r.seenByPhone[p.index].orEmpty())
          r.cloudEditEpoch++
          r.syncedEpochByPhone[p.index] = r.cloudEditEpoch
          r.baseByPhone[p.index] = r.cloudValues.toSet()
          r.pendingEditPhones.remove(p.index)
          r.dirtyFieldsOnFailedPush.remove(p.index)
        } else if (r.uploaded && p.index in r.pendingEditPhones && !hadMidPullGesture) {
          val uncertain = r.pendingEditPhones.getValue(p.index)
          val edited = r.seenByPhone[p.index].orEmpty()
          val base = r.baseByPhone[p.index].orEmpty()
          val forced = r.dirtyFieldsOnFailedPush.remove(p.index).orEmpty()
          val cloudChangedSinceP = r.cloudEditEpoch > (r.syncedEpochByPhone[p.index] ?: 0)
          if (!uncertain && !cloudChangedSinceP) {
            r.cloudValues.clear()
            r.cloudValues.addAll(edited)
          } else if (!uncertain && cloudChangedSinceP) {
            val merged = mergeFields(r.cloudValues, base, edited, forced)
            r.cloudValues.clear()
            r.cloudValues.addAll(merged)
          } else if (uncertain && !cloudChangedSinceP) {
            r.cloudValues.addAll(edited)
          } else {
            val merged = mergeFields(r.cloudValues, base, edited, forced)
            r.cloudValues.addAll(merged)
          }
          r.cloudEditEpoch++
          r.syncedEpochByPhone[p.index] = r.cloudEditEpoch
          r.baseByPhone[p.index] = r.cloudValues.toSet()
          r.pendingEditPhones.remove(p.index)
        }
        if (p.index in r.pendingDeletePhones && !hadMidPullGesture) {
          // Una lapide CRDT consegnata al relay vince sempre sulle riscritture dello stesso record.
          r.alive = false
          r.deletedOnCloud = true
          r.pendingDeletePhones -= p.index
        }
      }
      // 2. Gestisce un ripristino backup pendente su p.
      if (pendingRestore != null) {
        val claimedUids = HashSet<Int>()
        for (spec in pendingRestore.items) {
          val reused = if (pendingRestore.withSyncIds) {
            // Prima: riga dello stesso backup ancora viva sul cloud (anche se nel frattempo rinominata:
            // il backup porta lo stesso syncId e ne sovrascrive i campi!).
            rows.firstOrNull { r ->
              r.uploaded && !r.deletedOnCloud && !r.maybeDeleted && r.uid !in claimedUids &&
                r.uid in pendingRestore.backupUids &&
                r.cloudValues.any { same(it, spec) }
            } ?: rows.firstOrNull { r ->
              r.uploaded && !r.deletedOnCloud && !r.maybeDeleted && r.uid !in claimedUids &&
                r.uid in pendingRestore.backupUids
            } ?: rows.firstOrNull { r ->
              r.uploaded && !r.deletedOnCloud && !r.maybeDeleted && r.uid !in claimedUids &&
                r.alive && r.cloudValues.any { same(it, spec) }
            }
          } else {
            null
          }
          if (reused != null) {
            claimedUids += reused.uid
            reused.alive = true
            reused.maybeDeleted = false
            reused.pendingDeletePhones -= p.index
            reused.knownBy += p.index
            if (reused.uid in pendingRestore.backupUids && reused.pendingEditPhones.isEmpty()) {
              // rememberRestored dimentica last*: la cattura riscrive tutti i campi col contenuto del backup.
              reused.cloudValues.clear()
              reused.cloudValues.add(spec)
            } else {
              reused.cloudValues.add(spec)
            }
            reused.cloudEditEpoch++
            reused.syncedEpochByPhone[p.index] = reused.cloudEditEpoch
            reused.seenByPhone[p.index] = reused.cloudValues.toMutableSet()
            reused.baseByPhone[p.index] = reused.cloudValues.toSet()
          } else {
            rows += ModelRow(
              uid = nextUid++,
              initialValue = spec,
              ownerPhone = p.index,
              alive = true,
              uploaded = true,
              cloudEditEpoch = 1,
            ).also {
              it.syncedEpochByPhone[p.index] = 1
            }
          }
        }
      }
      // 3. p conosce ora tutto cio' che e' vivo sul relay.
      for (r in rows) {
        if (r.uploaded && !r.deletedOnCloud && r.alive) {
          r.knownBy += p.index
          if (p.index !in r.pendingEditPhones) {
            r.seenByPhone[p.index] = r.cloudValues.toMutableSet()
            r.baseByPhone[p.index] = r.cloudValues.toSet()
            r.syncedEpochByPhone[p.index] = r.cloudEditEpoch
          }
        }
      }
    }

    suspend fun syncPhone(
      p: SimPhone,
      failSpace: SyncSpaceId? = null,
      failReason: SyncFailure? = null,
      midPullSpace: SyncSpaceId? = null,
      midPullOp: (() -> Unit)? = null,
      label: String = "SYNC ${p.name}",
    ): SyncRunOutcome {
      now += 10_000L
      midPullCreatedUids.clear()
      p.line.resetRound()
      p.line.failPushSpace = failSpace
      p.line.failPushReason = failReason
      p.line.afterPullSpace = midPullSpace
      p.line.afterPullAction = midPullOp
      trace += label
      val outcome = p.device.service.runSync()
      val placesOk = outcome is SyncRunOutcome.Synced || (
        FluidWeatherSyncSpaces.PLACES in p.line.pulledClean &&
          FluidWeatherSyncSpaces.PLACES !in p.line.pushedFailed &&
          (failSpace != FluidWeatherSyncSpaces.PLACES || outcome !is SyncRunOutcome.RetryableLater)
        )
      val routinesOk = outcome is SyncRunOutcome.Synced || (
        FluidWeatherSyncSpaces.ROUTINES in p.line.pulledClean &&
          FluidWeatherSyncSpaces.ROUTINES !in p.line.pushedFailed &&
          (failSpace != FluidWeatherSyncSpaces.ROUTINES || outcome !is SyncRunOutcome.RetryableLater)
        )
      if (placesOk) {
        onSpaceSynced(p, placeRows, p.pendingRestoredPlaces, midPullSpace == FluidWeatherSyncSpaces.PLACES, ::samePlace, ::mergePlaceFieldByField)
        for (e in midPullPlaceEdits) if (e.phoneIndex == p.index) {
          val postPullCopies = placeRows.filter { r ->
            r.alive && r.uploaded && !r.deletedOnCloud &&
              (r.cloudValues.any { samePlace(it, e.oldSpec) } || r.seenByPhone[p.index]?.any { samePlace(it, e.oldSpec) } == true)
          }
          recordPlaceEditInModel(e.phoneIndex, e.targetRows + postPullCopies, e.oldSpec, e.newName, e.newRegion, e.uncertain, e.remainingSpecs, fromMidPull = true)
        }
        midPullPlaceEdits.clear()
        p.pendingRestoredPlaces = null
        if (midPullSpace != FluidWeatherSyncSpaces.PLACES) p.recentlyRemovedPlaceIds.clear()
      } else {
        for (r in placeRows) {
          if (p.index in r.pendingEditPhones) {
            val base = r.baseByPhone[p.index].orEmpty()
            val cur = r.seenByPhone[p.index].orEmpty()
            val dirty = r.dirtyFieldsOnFailedPush.getOrPut(p.index) { mutableSetOf() }
            if (cur.any { a -> base.any { b -> a.name != b.name } }) dirty += "name"
            if (cur.any { a -> base.any { b -> a.region != b.region } }) dirty += "region"
          }
        }
      }
      if (routinesOk) {
        onSpaceSynced(p, routineRows, p.pendingRestoredRoutines, midPullSpace == FluidWeatherSyncSpaces.ROUTINES, ::sameRoutine, ::mergeRoutineFieldByField)
        for (e in midPullRoutineEdits) if (e.phoneIndex == p.index) {
          val postPullCopies = routineRows.filter { r ->
            r.alive && r.uploaded && !r.deletedOnCloud &&
              (r.cloudValues.any { sameRoutine(it, e.oldSpec) } || r.seenByPhone[p.index]?.any { sameRoutine(it, e.oldSpec) } == true)
          }
          recordRoutineEditInModel(e.phoneIndex, e.targetRows + postPullCopies, e.oldSpec, e.newName, e.fromH, e.toH, e.uncertain, e.remainingSpecs, fromMidPull = true)
        }
        midPullRoutineEdits.clear()
        p.pendingRestoredRoutines = null
        if (midPullSpace != FluidWeatherSyncSpaces.ROUTINES) p.recentlyRemovedRoutineIds.clear()
      } else {
        for (r in routineRows) {
          if (p.index in r.pendingEditPhones) {
            val base = r.baseByPhone[p.index].orEmpty()
            val cur = r.seenByPhone[p.index].orEmpty()
            val dirty = r.dirtyFieldsOnFailedPush.getOrPut(p.index) { mutableSetOf() }
            if (cur.any { a -> base.any { b -> a.name != b.name } }) dirty += "name"
            if (cur.any { a -> base.any { b -> a.start != b.start || a.end != b.end } }) dirty += "window"
          }
        }
      }
      midPullCreatedUids.clear()
      return outcome
    }

    suspend fun takeBackup(p: SimPhone, withSyncIds: Boolean) {
      val rawPkg = source(p).buildPackage(now)
      val pkg = if (withSyncIds) rawPkg else rawPkg.stripSyncIds()
      val b = ModelBackup(
        id = nextBackupId++,
        pkg = pkg,
        withSyncIds = withSyncIds,
        places = p.device.gateway.places.map { it.toSpec() },
        routines = p.device.gateway.routines.map { it.toSpec() },
        // Solo le righe gia' consegnate/conosciute su p hanno davvero un syncId nel backup.
        placeKnownUids = placeRows.filter { it.alive && it.uploaded && !it.deletedOnCloud && p.index in it.knownBy }.mapTo(HashSet()) { it.uid },
        routineKnownUids = routineRows.filter { it.alive && it.uploaded && !it.deletedOnCloud && p.index in it.knownBy }.mapTo(HashSet()) { it.uid },
      )
      backups += b
      trace += "BACKUP#${b.id} from=${p.name} withIds=$withSyncIds places=${b.places.map { it.short() }} routines=${b.routines.map { it.short() }}"
    }

    suspend fun restoreBackup(p: SimPhone, b: ModelBackup) {
      val src = source(p)
      val prepared = src.prepareRestore(b.pkg)
      if (!p.device.service.ensureOwnerBoundForBackupRestore("acc-1")) {
        throw AssertionError("ensureOwnerBoundForBackupRestore fallito su ${p.name}")
      }
      src.applyPreparedRestore(prepared)
      p.device.service.rememberRestored("acc-1", prepared)
      p.recentlyRemovedPlaceIds.clear()
      p.recentlyRemovedRoutineIds.clear()

      for (r in placeRows) {
        if (r.alive && p.index in r.knownBy) {
          val keptByBackup = b.withSyncIds && r.uid in b.placeKnownUids
          if (!keptByBackup) {
            r.alive = false
            if (r.uploaded) r.pendingDeletePhones += p.index else r.deletedOnCloud = true
          }
        }
      }
      for (r in routineRows) {
        if (r.alive && p.index in r.knownBy) {
          val keptByBackup = b.withSyncIds && r.uid in b.routineKnownUids
          if (!keptByBackup) {
            r.alive = false
            if (r.uploaded) r.pendingDeletePhones += p.index else r.deletedOnCloud = true
          }
        }
      }
      p.pendingRestoredPlaces = PendingRestore(b.places.toMutableList(), b.withSyncIds, b.placeKnownUids)
      p.pendingRestoredRoutines = PendingRestore(b.routines.toMutableList(), b.withSyncIds, b.routineKnownUids)
      trace += "RESTORE ${p.name} <- BACKUP#${b.id} (withIds=${b.withSyncIds})"
    }

    suspend fun settleAllClean(prefix: String) {
      now += 60_000L
      var round = 0
      while (round < 3 || (round < 5 && phones.any { it.device.service.consumePendingFollowup() })) {
        for (p in phones) {
          val out = syncPhone(p, label = "$prefix#$round ${p.name}")
          if (out !is SyncRunOutcome.Synced) {
            addFailure("SETTLE", "${p.name} non e' Synced ($prefix): $out")
          }
          checkDistinctIds("$prefix#$round ${p.name}")
        }
        round++
      }
    }

    try {
      val initialPhoneCount = 2 + rng.nextInt(2)
      repeat(initialPhoneCount) { spawnPhone() }
      if (rng.nextBoolean()) {
        for (p in phones) syncPhone(p, label = "INIT_SYNC ${p.name}")
      }

      val steps = 8 + rng.nextInt(10)
      for (step in 0 until steps) {
        val p = phones[rng.nextInt(phones.size)]
        val roll = rng.nextInt(100)
        if (!extendedGestures) {
          when {
            roll < 14 -> applyAddPlace(p, midPull = false)
            roll < 22 -> applyRemovePlace(p, midPull = false)
            roll < 29 -> applyRenamePlace(p, midPull = false)
            roll < 33 -> applyReorderPlaces(p, midPull = false)
            roll < 45 -> applyAddRoutine(p, midPull = false)
            roll < 53 -> applyRemoveRoutine(p, midPull = false)
            roll < 60 -> applyRenameRoutine(p, midPull = false)
            roll < 64 -> applyReorderRoutines(p, midPull = false)
            roll < 77 -> syncPhone(p)
            roll < 82 -> {
              val space = if (rng.nextBoolean()) FluidWeatherSyncSpaces.PLACES else FluidWeatherSyncSpaces.ROUTINES
              val fail = if (rng.nextBoolean()) SyncFailure.Offline else SyncFailure.RetryLater(5_000L)
              syncPhone(p, failSpace = space, failReason = fail, label = "SYNC_FAIL ${p.name} ${space.value} $fail")
            }
            roll < 88 -> {
              val space = if (rng.nextBoolean()) FluidWeatherSyncSpaces.PLACES else FluidWeatherSyncSpaces.ROUTINES
              val op: () -> Unit = if (space == FluidWeatherSyncSpaces.PLACES) {
                when (rng.nextInt(4)) {
                  0 -> { { applyRemovePlace(p, midPull = true) } }
                  1 -> { { applyRenamePlace(p, midPull = true) } }
                  2 -> { { applyAddPlace(p, midPull = true) } }
                  else -> { { applyReorderPlaces(p, midPull = true) } }
                }
              } else {
                when (rng.nextInt(4)) {
                  0 -> { { applyRemoveRoutine(p, midPull = true) } }
                  1 -> { { applyRenameRoutine(p, midPull = true) } }
                  2 -> { { applyAddRoutine(p, midPull = true) } }
                  else -> { { applyReorderRoutines(p, midPull = true) } }
                }
              }
              syncPhone(p, midPullSpace = space, midPullOp = op, label = "SYNC_MIDPULL ${p.name} ${space.value}")
            }
            roll < 91 && phones.size < 4 -> {
              val fresh = spawnPhone()
              trace += "NEW_PHONE ${fresh.name}"
            }
            roll < 95 -> {
              val withIds = rng.nextInt(100) < 65
              takeBackup(p, withIds)
            }
            backups.isNotEmpty() -> {
              val b = backups[rng.nextInt(backups.size)]
              restoreBackup(p, b)
            }
            else -> syncPhone(p)
          }
        } else {
          // Distribuzione estesa con righe nuove in cima/mezzo e rinomina+riordino nello stesso momento.
          when {
            roll < 13 -> applyAddPlace(p, midPull = false, insertPositionMode = rng.nextInt(3))
            roll < 20 -> applyRemovePlace(p, midPull = false)
            roll < 25 -> applyRenamePlace(p, midPull = false)
            roll < 29 -> applyReorderPlaces(p, midPull = false)
            roll < 34 -> applyRenameAndReorderPlaces(p, midPull = false)
            roll < 46 -> applyAddRoutine(p, midPull = false, insertPositionMode = rng.nextInt(3))
            roll < 53 -> applyRemoveRoutine(p, midPull = false)
            roll < 58 -> applyRenameRoutine(p, midPull = false)
            roll < 62 -> applyReorderRoutines(p, midPull = false)
            roll < 67 -> applyRenameAndReorderRoutines(p, midPull = false)
            roll < 78 -> syncPhone(p)
            roll < 83 -> {
              val space = if (rng.nextBoolean()) FluidWeatherSyncSpaces.PLACES else FluidWeatherSyncSpaces.ROUTINES
              val fail = if (rng.nextBoolean()) SyncFailure.Offline else SyncFailure.RetryLater(5_000L)
              syncPhone(p, failSpace = space, failReason = fail, label = "SYNC_FAIL ${p.name} ${space.value} $fail")
            }
            roll < 89 -> {
              val space = if (rng.nextBoolean()) FluidWeatherSyncSpaces.PLACES else FluidWeatherSyncSpaces.ROUTINES
              val op: () -> Unit = if (space == FluidWeatherSyncSpaces.PLACES) {
                when (rng.nextInt(5)) {
                  0 -> { { applyRemovePlace(p, midPull = true) } }
                  1 -> { { applyRenamePlace(p, midPull = true) } }
                  2 -> { { applyAddPlace(p, midPull = true, insertPositionMode = rng.nextInt(3)) } }
                  3 -> { { applyReorderPlaces(p, midPull = true) } }
                  else -> { { applyRenameAndReorderPlaces(p, midPull = true) } }
                }
              } else {
                when (rng.nextInt(5)) {
                  0 -> { { applyRemoveRoutine(p, midPull = true) } }
                  1 -> { { applyRenameRoutine(p, midPull = true) } }
                  2 -> { { applyAddRoutine(p, midPull = true, insertPositionMode = rng.nextInt(3)) } }
                  3 -> { { applyReorderRoutines(p, midPull = true) } }
                  else -> { { applyRenameAndReorderRoutines(p, midPull = true) } }
                }
              }
              syncPhone(p, midPullSpace = space, midPullOp = op, label = "SYNC_MIDPULL ${p.name} ${space.value}")
            }
            roll < 92 && phones.size < 4 -> {
              val fresh = spawnPhone()
              trace += "NEW_PHONE ${fresh.name}"
            }
            roll < 96 -> {
              val withIds = rng.nextInt(100) < 65
              takeBackup(p, withIds)
            }
            backups.isNotEmpty() -> {
              val b = backups[rng.nextInt(backups.size)]
              restoreBackup(p, b)
            }
            else -> syncPhone(p)
          }
        }
        checkDistinctIds("step=$step")
      }

      // Fase finale: tutti sincronizzano piu' volte senza guai.
      settleAllClean("SETTLE")

      // --- Controllo (c): convergenza nomi/leggibile + 2 giri extra senza nuove scritture sul cloud ---
      val refPlacesNames = phones.first().device.gateway.places.map { it.name }.toSet()
      val refPlacesReadable = phones.first().device.gateway.places.map { it.name to it.region }.toSet()
      val refRoutineNames = phones.first().device.gateway.routines.map { it.name }.toSet()
      val refRoutineSpecs = phones.first().device.gateway.routines.map { it.toSpec() }.toSet()
      for (p in phones.drop(1)) {
        val pNames = p.device.gateway.places.map { it.name }.toSet()
        val pReadable = p.device.gateway.places.map { it.name to it.region }.toSet()
        if (pNames != refPlacesNames || pReadable != refPlacesReadable) {
          addFailure("INV-C-PLACES", "${p.name} mostra $pReadable ma ${phones.first().name} mostra $refPlacesReadable")
        }
        val rNames = p.device.gateway.routines.map { it.name }.toSet()
        val rSpecs = p.device.gateway.routines.map { it.toSpec() }.toSet()
        if (rNames != refRoutineNames || rSpecs != refRoutineSpecs) {
          addFailure("INV-C-ROUTINES", "${p.name} mostra $rSpecs ma ${phones.first().name} mostra $refRoutineSpecs")
        }
      }

      val placesVersionsBefore = relay.rows(FluidWeatherSyncSpaces.PLACES).map { it.recordId to it.version }
      val routinesVersionsBefore = relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.recordId to it.version }
      repeat(2) { extra ->
        for (p in phones) {
          val out = syncPhone(p, label = "QUIET#$extra ${p.name}")
          if (out !is SyncRunOutcome.Synced) {
            addFailure("INV-C-QUIET", "${p.name} outcome=$out")
          }
        }
      }
      val placesVersionsAfter = relay.rows(FluidWeatherSyncSpaces.PLACES).map { it.recordId to it.version }
      val routinesVersionsAfter = relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.recordId to it.version }
      if (placesVersionsBefore != placesVersionsAfter) {
        addFailure("INV-C-REWRITE-PLACES", "Versioni PLACES cambiate nei 2 giri a regime: prima=$placesVersionsBefore dopo=$placesVersionsAfter")
      }
      if (routinesVersionsBefore != routinesVersionsAfter) {
        addFailure("INV-C-REWRITE-ROUTINES", "Versioni ROUTINES cambiate nei 2 giri a regime: prima=$routinesVersionsBefore dopo=$routinesVersionsAfter")
      }

      // --- Controllo (a): nessun posto/Momento leggibile vivo e' sparito ---
      val finalPlaces = phones.first().device.gateway.places.map { it.toSpec() }
      val finalRoutines = phones.first().device.gateway.routines.map { it.toSpec() }
      val allAlivePlaceVals = placeRows.filter { it.alive }.flatMap { it.allFinalValues() }
      for (r in placeRows) {
        if (!r.alive || r.maybeDeleted) continue
        val foundPlace = r.allFinalValues().any { v ->
          val reach = valuesReachable(v, allAlivePlaceVals + finalPlaces, ::samePlace)
          finalPlaces.any { fp -> reach.any { samePlace(it, fp) } }
        }
        if (!foundPlace) {
          addFailure("INV-A-PLACE", "Riga viva uid=${r.uid} (${r.allFinalValues().map { it.short() }}, knownBy=${r.knownBy}) e' SPARITA! Schermo=${finalPlaces.map { it.short() }}")
        }
      }
      for (r in routineRows) {
        if (!r.alive || r.maybeDeleted) continue
        val foundRoutine = r.allFinalValues().any { v -> finalRoutines.any { fr -> sameRoutine(v, fr) } }
        if (!foundRoutine) {
          addFailure("INV-A-ROUTINE", "Momento vivo uid=${r.uid} (${r.allFinalValues().map { it.short() }}, knownBy=${r.knownBy}) e' SPARITO! Schermo=${finalRoutines.map { it.short() }}")
        }
      }

      // --- Controllo (b): quello che qualcuno ha tolto non torna, a meno che resti una riga viva che lo giustifica ---
      for (fp in finalPlaces) {
        val justified = placeRows.any { r ->
          r.alive && r.allFinalValues().any { v ->
            val reach = valuesReachable(v, allAlivePlaceVals + finalPlaces, ::samePlace)
            reach.any { samePlace(it, fp) }
          }
        }
        if (!justified) {
          addFailure("INV-B-PLACE", "Posto tolto e' TORNATO sullo schermo: ${fp.short()}")
        }
      }
      for (fr in finalRoutines) {
        val justified = routineRows.any { r -> r.alive && r.allFinalValues().any { sameRoutine(it, fr) } }
        if (!justified) {
          addFailure("INV-B-ROUTINE", "Momento tolto e' TORNATO sullo schermo: ${fr.short()}")
        }
      }

      // --- Controllo (f): stesso ordine a schermo dopo un riordino (o nuova in cima/mezzo o rinomina+riordino) con copie nascoste ---
      val alivePlacesCount = relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted }
      val hasHiddenPlaceCopies = phones.any { alivePlacesCount > it.device.gateway.places.size }
      if (hasHiddenPlaceCopies) {
        val actor = phones[postRng.nextInt(phones.size)]
        val list = actor.device.gateway.places
        val mode = postRng.nextInt(3)
        var didOrderGesture = false
        when {
          mode == 0 && list.size >= 2 -> {
            didOrderGesture = permuteList(list, postRng)
            if (didOrderGesture) trace += "POST_REORDER_PLACES ${actor.name} -> ${list.map { it.name }}"
          }
          mode == 1 && list.isNotEmpty() -> {
            val pos = if (list.size == 1) 0 else postRng.nextInt(list.size) // sempre prima di almeno una esistente (cima o mezzo)
            val freshPlace = Place(nextFreshPlaceId++, "Pisa", "Toscana", 43.7228, 10.4017)
            list.add(pos, freshPlace)
            didOrderGesture = true
            trace += "POST_ADD_PLACE_POS($pos) ${actor.name} -> ${list.map { it.name }}"
          }
          list.size >= 2 -> {
            val specs = list.map { it.toSpec() }
            val twinIdx = specs.indices.firstOrNull { i -> specs.indices.any { j -> j != i && samePlace(specs[i], specs[j]) } } ?: 0
            list[twinIdx] = list[twinIdx].copy(name = "Bologna", region = "Emilia")
            didOrderGesture = permuteList(list, postRng)
            trace += "POST_RENAME_REORDER_PLACES ${actor.name} idx=$twinIdx -> ${list.map { it.name }}"
          }
        }
        if (didOrderGesture) {
          // Sincronizza prima actor (pubblica lo spostamento), poi gli altri, poi di nuovo tutti.
          syncPhone(actor, label = "POST_SYNC_ACTOR ${actor.name}")
          settleAllClean("POST_SETTLE_P")
          val allPlaceSpecs = phones.flatMap { it.device.gateway.places.map { pl -> pl.toSpec() } }
          val compOf = componentIds(allPlaceSpecs, ::samePlace)
          val actorComps = actor.device.gateway.places.map { compOf(it.toSpec()) }
          val actorHasTwins = actorComps.distinct().size < actorComps.size
          for (p in phones) {
            if (p === actor) continue
            val pComps = p.device.gateway.places.map { compOf(it.toSpec()) }
            val ok = if (!actorHasTwins) {
              consecutiveDedup(pComps) == actorComps
            } else {
              pComps.toSet() == actorComps.toSet() && isSubsequence(pComps.distinct(), actorComps)
            }
            if (!ok) {
              addFailure(
                "INV-ORDER-PLACES",
                "Ordine localita' diverso dopo spostamento su ${actor.name} (copie nascoste): " +
                  "${actor.name}=${actor.device.gateway.places.map { it.toSpec().short() }} ($actorComps), " +
                  "${p.name}=${p.device.gateway.places.map { it.toSpec().short() }} ($pComps)",
              )
            }
          }
          val vBefore = relay.rows(FluidWeatherSyncSpaces.PLACES).map { it.recordId to it.version }
          repeat(2) { extra -> for (p in phones) syncPhone(p, label = "POST_QUIET_P#$extra ${p.name}") }
          val vAfter = relay.rows(FluidWeatherSyncSpaces.PLACES).map { it.recordId to it.version }
          if (vBefore != vAfter) {
            addFailure("INV-ORDER-REWRITE-PLACES", "Riscritture PLACES dopo spostamento con copie nascoste: $vBefore -> $vAfter")
          }
        }
      }

      val aliveRoutinesCount = relay.rows(FluidWeatherSyncSpaces.ROUTINES).count { !it.deleted }
      val hasHiddenRoutineCopies = phones.any { aliveRoutinesCount > it.device.gateway.routines.size }
      if (hasHiddenRoutineCopies) {
        val actor = phones[postRng.nextInt(phones.size)]
        val list = actor.device.gateway.routines
        val mode = postRng.nextInt(3)
        var didOrderGesture = false
        when {
          mode == 0 && list.size >= 2 -> {
            didOrderGesture = permuteList(list, postRng)
            if (didOrderGesture) trace += "POST_REORDER_ROUTINES ${actor.name} -> ${list.map { it.name }}"
          }
          mode == 1 && list.isNotEmpty() -> {
            val pos = if (list.size == 1) 0 else postRng.nextInt(list.size)
            val freshRoutine = RoutineWindow(
              "r-post-${nextFreshRoutineId++}",
              "Yoga",
              setOf(DayOfWeek.WEDNESDAY),
              LocalTime.of(9, 0),
              LocalTime.of(10, 0),
            )
            list.add(pos, freshRoutine)
            didOrderGesture = true
            trace += "POST_ADD_ROUTINE_POS($pos) ${actor.name} -> ${list.map { it.name }}"
          }
          list.size >= 2 -> {
            val specs = list.map { it.toSpec() }
            val twinIdx = specs.indices.firstOrNull { i -> specs.indices.any { j -> j != i && sameRoutine(specs[i], specs[j]) } } ?: 0
            list[twinIdx] = list[twinIdx].copy(name = "Yoga", start = LocalTime.of(11, 0), end = LocalTime.of(12, 0))
            didOrderGesture = permuteList(list, postRng)
            trace += "POST_RENAME_REORDER_ROUTINES ${actor.name} idx=$twinIdx -> ${list.map { it.name }}"
          }
        }
        if (didOrderGesture) {
          syncPhone(actor, label = "POST_SYNC_ACTOR_R ${actor.name}")
          settleAllClean("POST_SETTLE_R")
          val allRoutineSpecs = phones.flatMap { it.device.gateway.routines.map { rt -> rt.toSpec() } }
          val compOf = componentIds(allRoutineSpecs, ::sameRoutine)
          val actorComps = actor.device.gateway.routines.map { compOf(it.toSpec()) }
          val actorHasTwins = actorComps.distinct().size < actorComps.size
          for (p in phones) {
            if (p === actor) continue
            val pComps = p.device.gateway.routines.map { compOf(it.toSpec()) }
            val ok = if (!actorHasTwins) {
              consecutiveDedup(pComps) == actorComps
            } else {
              pComps.toSet() == actorComps.toSet() && isSubsequence(pComps.distinct(), actorComps)
            }
            if (!ok) {
              addFailure(
                "INV-ORDER-ROUTINES",
                "Ordine Momenti diverso dopo spostamento su ${actor.name} (copie nascoste): " +
                  "${actor.name}=${actor.device.gateway.routines.map { it.toSpec().short() }} ($actorComps), " +
                  "${p.name}=${p.device.gateway.routines.map { it.toSpec().short() }} ($pComps)",
              )
            }
          }
          val vBefore = relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.recordId to it.version }
          repeat(2) { extra -> for (p in phones) syncPhone(p, label = "POST_QUIET_R#$extra ${p.name}") }
          val vAfter = relay.rows(FluidWeatherSyncSpaces.ROUTINES).map { it.recordId to it.version }
          if (vBefore != vAfter) {
            addFailure("INV-ORDER-REWRITE-ROUTINES", "Riscritture ROUTINES dopo spostamento con copie nascoste: $vBefore -> $vAfter")
          }
        }
      }

      // --- Controllo (e): ripristini ripetuti dello stesso backup con syncId non aumentano le righe vive ---
      if (storyIndex % 4 == 0 && (phones.first().device.gateway.places.isNotEmpty() || phones.first().device.gateway.routines.isNotEmpty())) {
        val snapPhone = phones.first()
        val freshBackup = source(snapPhone).buildPackage(now)
        val deleteFirst = storyIndex % 8 == 0
        if (deleteFirst) {
          snapPhone.device.gateway.places.clear()
          snapPhone.device.gateway.routines.clear()
          for (p in phones) {
            now += 5_000L
            p.device.service.runSync()
          }
          val firstTarget = spawnPhone()
          val prep0 = source(firstTarget).prepareRestore(freshBackup)
          firstTarget.device.service.ensureOwnerBoundForBackupRestore("acc-1")
          source(firstTarget).applyPreparedRestore(prep0)
          firstTarget.device.service.rememberRestored("acc-1", prep0)
          for (p in phones) {
            now += 5_000L
            p.device.service.runSync()
          }
        }
        val alivePlaces0 = relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted }
        val aliveRoutines0 = relay.rows(FluidWeatherSyncSpaces.ROUTINES).count { !it.deleted }
        repeat(3) { rIdx ->
          val target = if (rIdx == 0) snapPhone else spawnPhone()
          val prep = source(target).prepareRestore(freshBackup)
          target.device.service.ensureOwnerBoundForBackupRestore("acc-1")
          source(target).applyPreparedRestore(prep)
          target.device.service.rememberRestored("acc-1", prep)
          now += 5_000L
          target.device.service.runSync()
        }
        for (p in phones) {
          now += 5_000L
          p.device.service.runSync()
        }
        val alivePlaces1 = relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted }
        val aliveRoutines1 = relay.rows(FluidWeatherSyncSpaces.ROUTINES).count { !it.deleted }
        if (alivePlaces1 > alivePlaces0 || aliveRoutines1 > aliveRoutines0) {
          addFailure(
            if (deleteFirst) "INV-E-AFTER-DELETE" else "INV-E-LIVE",
            "Ripristini ripetuti (deleteFirst=$deleteFirst) hanno fatto crescere le righe vive: PLACES $alivePlaces0->$alivePlaces1, ROUTINES $aliveRoutines0->$aliveRoutines1",
          )
        }
      }

      return found
    } finally {
      root.deleteRecursively()
    }
  }

  private fun formatFailure(
    seed: Long,
    storyIndex: Int,
    reason: String,
    trace: List<String>,
    phones: List<SimPhone>,
    relay: MemorySyncRelay,
    placeRows: List<ModelRow<PlaceSpec>>,
    routineRows: List<ModelRow<RoutineSpec>>,
  ): String = buildString {
    appendLine("=== CADUTA story=$storyIndex seed=$seed ===")
    appendLine("Motivo: $reason")
    appendLine("Storia (${trace.size} eventi):")
    trace.forEachIndexed { idx, line -> appendLine("  %2d. %s".format(idx, line)) }
    appendLine("Stato finale telefoni:")
    for (p in phones) {
      val meta = p.device.syncStore.peekMetadata()
      appendLine("  ${p.name} places=${p.device.gateway.places.map { "${it.id}:${it.toSpec().short()}" }} map=${meta?.placeIdToRecordId}")
      appendLine("  ${p.name} routines=${p.device.gateway.routines.map { "${it.id}:${it.toSpec().short()}" }} map=${meta?.routineIdToRecordId}")
      appendLine("  ${p.name} lastPlaces=${meta?.lastPlaces?.mapValues { (_, v) -> "${v.name}@${v.sortOrder}" }}")
      appendLine("  ${p.name} lastRoutines=${meta?.lastRoutines?.mapValues { (_, v) -> "${v.id}:${v.name}@${v.sortOrder}" }}")
    }
    val aliveP = relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted }
    val deadP = relay.rows(FluidWeatherSyncSpaces.PLACES).count { it.deleted }
    val aliveR = relay.rows(FluidWeatherSyncSpaces.ROUTINES).count { !it.deleted }
    val deadR = relay.rows(FluidWeatherSyncSpaces.ROUTINES).count { it.deleted }
    appendLine("Relay: PLACES alive=$aliveP dead=$deadP | ROUTINES alive=$aliveR dead=$deadR")
    appendLine("Modello places: " + placeRows.joinToString { "u${it.uid}(${if (it.alive) "V" else "X"}${if (it.maybeDeleted) "?" else ""},k=${it.knownBy},${it.allFinalValues().map { v -> v.short() }})" })
    appendLine("Modello routines: " + routineRows.joinToString { "u${it.uid}(${if (it.alive) "V" else "X"}${if (it.maybeDeleted) "?" else ""},k=${it.knownBy},${it.allFinalValues().map { v -> v.short() }})" })
  }

  private suspend fun runBatch(
    label: String,
    masterSeeds: List<Long>,
    storiesPerSeed: Int,
    extendedGestures: Boolean,
  ) {
    val totalStories = masterSeeds.size * storiesPerSeed
    val startMs = System.currentTimeMillis()
    val countsByKind = LinkedHashMap<String, Int>()
    val samplesByKind = LinkedHashMap<String, MutableList<String>>()
    val completedBySeed = LinkedHashMap<Long, Int>()
    var completedStories = 0

    for (masterSeed in masterSeeds) {
      val seedRng = Random(masterSeed)
      var doneForSeed = 0
      for (localIdx in 0 until storiesPerSeed) {
        val storyIndex = completedStories
        val storySeed = seedRng.nextLong()
        val errs = runOneStory(storySeed, storyIndex, extendedGestures)
        completedStories++
        doneForSeed++
        for (err in errs) {
          countsByKind[err.kind] = (countsByKind[err.kind] ?: 0) + 1
          val list = samplesByKind.getOrPut(err.kind) { ArrayList() }
          if (list.size < 4) list += err.detail
        }
      }
      completedBySeed[masterSeed] = doneForSeed
    }

    val elapsedMs = System.currentTimeMillis() - startMs
    val summary = "[SyncCopiesRandomTest:$label] masterSeeds=$masterSeeds extended=$extendedGestures completedBySeed=$completedBySeed stories=$completedStories/$totalStories elapsed=${elapsedMs}ms counts=$countsByKind"
    println(summary)
    if (countsByKind.isNotEmpty()) {
      fail(
        buildString {
          appendLine(summary)
          for ((kind, samples) in samplesByKind) {
            appendLine("\n########## KIND=$kind (totale=${countsByKind[kind]}) ##########")
            for (s in samples) appendLine(s)
          }
        },
      )
    }
  }

  @Test fun nessunaRigaSpariscePerContoSuo() = runTest(timeout = 900.seconds) {
    runBatch(
      label = "storie",
      masterSeeds = listOf(System.getenv("FLUIDWEATHER_SEME")?.toLongOrNull() ?: 2026_5301L),
      storiesPerSeed = System.getenv("FLUIDWEATHER_STORIE")?.toIntOrNull() ?: 250,
      extendedGestures = true,
    )
  }
}
