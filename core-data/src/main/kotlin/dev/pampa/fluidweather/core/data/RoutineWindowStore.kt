package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.RoutineWindow
import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.routinePreferences by preferencesDataStore(
  name = "routine_windows",
  corruptionHandler = syncCorruptionHandler,
)

/** Esito del merge CAS atomico dei Momenti dentro una singola transazione `DataStore.edit`. */
data class RoutinesSyncMergeResult(
  val applied: Boolean,
  val preApplySnapshot: List<RoutineWindow>,
  val written: List<RoutineWindow>,
  val needsFollowupSync: Boolean,
  val concurrentlyDeletedIds: Set<String> = emptySet(),
  val concurrentlyAddedIds: Set<String> = emptySet(),
)

/** Dedicated personal settings; archive-only deletion must not clear this store. */
class RoutineWindowStore internal constructor(
  private val store: DataStore<Preferences>,
  provisionalGate: StateFlow<Boolean>? = null,
) {
  constructor(
    context: Context,
    provisionalGate: StateFlow<Boolean>? = null,
  ) : this(context.applicationContext.routinePreferences, provisionalGate)

  private val rawWindows: Flow<List<RoutineWindow>> = store.data.map { RoutineWindowCodec.decode(it[KEY]) ?: emptyList() }
  val windows: Flow<List<RoutineWindow>> = rawWindows.gatedByProvisional(provisionalGate)
  suspend fun current(): List<RoutineWindow> = rawWindows.first()

  suspend fun currentForSync(): List<RoutineWindow> = store.readForSync(::decodeStrict)

  private fun decodeStrict(prefs: Preferences): List<RoutineWindow> = try {
    RoutineWindowCodec.decode(prefs[KEY]) ?: throw UnreadablePreferenceException("Momenti illeggibili")
  } catch (error: ClassCastException) {
    throw UnreadablePreferenceException("Tipo dei Momenti non valido", error)
  }

  suspend fun recoverIfNeeded(merge: (List<RoutineWindow>) -> List<RoutineWindow>) {
    store.recoverFileIfNeeded { prefs ->
      val current = decodeStrict(prefs)
      val restored = merge(current)
      if (restored != current) prefs[KEY] = RoutineWindowCodec.encode(restored)
    }
  }

  suspend fun upsert(window: RoutineWindow) = update { old ->
    if (old.any { it.id == window.id }) old.map { if (it.id == window.id) window else it }
    else old + window
  }
  suspend fun remove(id: String) = update { old -> old.filterNot { it.id == id } }
  suspend fun clear() {
    store.edit {
      it.remove(KEY)
      it.remove(recoveredFromCorruption)
    }
  }

  /** Sostituisce atomicamente tutti i Momenti (ripristino backup). */
  suspend fun replaceAll(windows: List<RoutineWindow>) {
    val encoded = RoutineWindowCodec.encode(windows)
    store.edit { preferences ->
      preferences.remove(recoveredFromCorruption)
      if (windows.isEmpty()) preferences.remove(KEY) else preferences[KEY] = encoded
    }
  }

  /**
   * Rollback atomico a 3 vie in una singola transazione `DataStore.edit`:
   * - conserva ogni Momento aggiunto o modificato concorrentemente (anche se l'ID era in [written]);
   * - non resuscita un Momento presente in [written] che l'utente ha esplicitamente rimosso dopo il commit;
   * - rimuove i Momenti intatti importati dal backup ([written]) e ripristina [snapshot] entro i limiti codec.
   */
  suspend fun rollbackRestored(snapshot: List<RoutineWindow>, written: List<RoutineWindow>) {
    val writtenById = written.associateBy { it.id }
    store.edit { preferences ->
      // Se non si legge non l'ha scritto il ripristino: non c'e' niente da disfare, e fermarsi terrebbe chiusa l'app.
      val current = RoutineWindowCodec.decode(preferences[KEY]) ?: return@edit
      val currentById = current.associateBy { it.id }
      val concurrentKept = current.filter { rule ->
        val fromBackup = writtenById[rule.id]
        fromBackup == null || fromBackup != rule
      }
      val merged = mergePreservingSnapshotOrder(
        snapshot = snapshot,
        writtenById = writtenById,
        currentById = currentById,
        concurrentKept = concurrentKept,
      )
      if (merged == current) return@edit
      if (merged.isEmpty()) {
        preferences.remove(KEY)
      } else {
        preferences[KEY] = RoutineWindowCodec.encode(merged)
      }
    }
  }

  /**
   * Merge CAS atomico a 3 vie per la sincronizzazione multi-dispositivo in una singola transazione
   * `DataStore.edit`:
   * - conserva aggiunte, modifiche (nome, giorni, orari), riordini e cancellazioni effettuati
   *   dall'utente durante l'I/O di rete;
   * - rispetta sia [maxRoutines] sia i limiti byte del codec dando sempre priorita' alle aggiunte
   *   e modifiche concorrenti dell'utente.
   */
  suspend fun mergeSynced(
    captured: List<RoutineWindow>,
    synced: List<RoutineWindow>,
    maxRoutines: Int,
    replaceForeignLocal: Boolean = false,
    renamedCapturedIds: Map<String, String> = emptyMap(),
    beforeCommit: (List<RoutineWindow>, List<RoutineWindow>) -> Unit = { _, _ -> },
  ): RoutinesSyncMergeResult {
    var result: RoutinesSyncMergeResult? = null
    store.edit { preferences ->
      val current = decodeStrict(preferences)
      val mergedOutcome = computeSyncedMerge(
        current = current,
        captured = captured,
        synced = synced,
        maxRoutines = maxRoutines,
        replaceForeignLocal = replaceForeignLocal,
        renamedCapturedIds = renamedCapturedIds,
      )
      if (mergedOutcome.applied) {
        beforeCommit(mergedOutcome.preApplySnapshot, mergedOutcome.written)
        if (mergedOutcome.written.isEmpty()) {
          preferences.remove(KEY)
        } else {
          preferences[KEY] = RoutineWindowCodec.encode(mergedOutcome.written)
        }
      }
      result = mergedOutcome
    }
    return result!!
  }

  private suspend fun update(transform: (List<RoutineWindow>) -> List<RoutineWindow>) {
    store.edit { preferences ->
      // Do not overwrite unreadable/future settings on an unrelated edit. Explicit clear recovers.
      val old = decodeStrict(preferences)
      preferences[KEY] = RoutineWindowCodec.encode(transform(old))
    }
  }
  companion object {
    private val KEY = stringPreferencesKey("rules")

    /** Verifica i limiti esatti del codec DataStore (1 MiB / 1024 regole / UTF-8) prima di scrivere. */
    fun validate(windows: List<RoutineWindow>) {
      RoutineWindowCodec.encode(windows)
    }

    /**
     * Unisce rollback a 3 vie preservando l'ordine originale di [snapshot] anche quando una voce
     * di snapshot e' stata modificata concorrentemente o si ripete un WAL non applicato (evita di
     * spostare in coda una voce che era in testa), accodando solo le vere aggiunte nuove.
     * In caso di superamento dei limiti codec, da' priorita' a tutte le voci in [concurrentKept].
     */
    fun mergePreservingSnapshotOrder(
      snapshot: List<RoutineWindow>,
      writtenById: Map<String, RoutineWindow>,
      currentById: Map<String, RoutineWindow>,
      concurrentKept: List<RoutineWindow>,
    ): List<RoutineWindow> {
      val snapshotIds = snapshot.map { it.id }.toHashSet()
      val concurrentById = concurrentKept.associateBy { it.id }
      val restoredInSnapshotOrder = snapshot.mapNotNull { snap ->
        when {
          snap.id in concurrentById -> concurrentById[snap.id]
          snap.id !in writtenById || snap.id in currentById -> snap
          else -> null
        }
      }
      val trulyNewConcurrent = concurrentKept.filter { it.id !in snapshotIds }
      val direct = restoredInSnapshotOrder + trulyNewConcurrent
      if (RoutineWindowCodec.fitsWithinLimits(direct)) return direct

      // Oltre i limiti codec: conserva prima tutte le voci concorrenti (modifiche + aggiunte nuove),
      // poi riempie il budget residuo con le voci snapshot intatte, mantenendo l'ordine originale di snapshot.
      val keptIds = HashSet<String>()
      var usedBytes = RoutineWindowCodec.HEADER_BYTES
      var usedCount = 0
      for (rule in concurrentKept) {
        val size = RoutineWindowCodec.ruleByteSize(rule) ?: continue
        if (usedCount + 1 <= RoutineWindowCodec.MAX_RULES && usedBytes + size <= RoutineWindowCodec.MAX_BYTES) {
          keptIds += rule.id
          usedBytes += size
          usedCount++
        }
      }
      for (rule in restoredInSnapshotOrder) {
        if (rule.id in keptIds) continue
        val size = RoutineWindowCodec.ruleByteSize(rule) ?: continue
        if (usedCount + 1 <= RoutineWindowCodec.MAX_RULES && usedBytes + size <= RoutineWindowCodec.MAX_BYTES) {
          keptIds += rule.id
          usedBytes += size
          usedCount++
        }
      }
      return restoredInSnapshotOrder.filter { it.id in keptIds } + trulyNewConcurrent.filter { it.id in keptIds }
    }

    /**
     * Unisce [snapshot] e [concurrent] in tempo O(N) rispettando sempre i limiti del codec: se
     * l'unione intera sfora `MAX_RULES` o `MAX_BYTES`, conserva integralmente [concurrent] (le
     * aggiunte piu' recenti) e aggiunge quante piu' voci possibili di [snapshot] entro il budget.
     */
    fun mergePreservingConcurrent(
      snapshot: List<RoutineWindow>,
      concurrent: List<RoutineWindow>,
    ): List<RoutineWindow> {
      val direct = snapshot + concurrent
      if (RoutineWindowCodec.fitsWithinLimits(direct)) return direct
      val keptConcurrent = mutableListOf<RoutineWindow>()
      var usedBytes = RoutineWindowCodec.HEADER_BYTES
      var usedCount = 0
      for (rule in concurrent) {
        val size = RoutineWindowCodec.ruleByteSize(rule) ?: continue
        if (usedCount + 1 <= RoutineWindowCodec.MAX_RULES && usedBytes + size <= RoutineWindowCodec.MAX_BYTES) {
          keptConcurrent += rule
          usedBytes += size
          usedCount++
        }
      }
      val keptSnapshot = mutableListOf<RoutineWindow>()
      for (rule in snapshot) {
        val size = RoutineWindowCodec.ruleByteSize(rule) ?: continue
        if (usedCount + 1 <= RoutineWindowCodec.MAX_RULES && usedBytes + size <= RoutineWindowCodec.MAX_BYTES) {
          keptSnapshot += rule
          usedBytes += size
          usedCount++
        }
      }
      return keptSnapshot + keptConcurrent
    }

    /** Calcola il merge CAS a 3 vie dei Momenti rispettando [maxRoutines] e limiti byte del codec. */
    fun computeSyncedMerge(
      current: List<RoutineWindow>,
      captured: List<RoutineWindow>,
      synced: List<RoutineWindow>,
      maxRoutines: Int,
      replaceForeignLocal: Boolean = false,
      renamedCapturedIds: Map<String, String> = emptyMap(),
    ): RoutinesSyncMergeResult {
      val effectiveLimit = maxRoutines.coerceAtMost(RoutineWindowCodec.MAX_RULES)
      val effectiveCaptured = if (renamedCapturedIds.isEmpty()) {
        captured
      } else {
        captured.map { r -> renamedCapturedIds[r.id]?.let { r.copy(id = it) } ?: r }
      }
      val effectiveCurrent = if (renamedCapturedIds.isEmpty()) {
        current
      } else {
        val capturedOldIds = captured.mapTo(HashSet()) { it.id }
        val existingIds = current.mapTo(HashSet()) { it.id }
        current.map { r ->
          val renamed = renamedCapturedIds[r.id]
          if (renamed != null && r.id in capturedOldIds && renamed !in existingIds) r.copy(id = renamed) else r
        }
      }
      val capturedById = effectiveCaptured.associateBy { it.id }
      val currentById = effectiveCurrent.associateBy { it.id }

      val concurrentlyAdded = effectiveCurrent.filter { it.id !in capturedById }
      val concurrentlyAddedById = concurrentlyAdded.associateBy { it.id }
      val concurrentlyDeletedIds = capturedById.keys - currentById.keys
      val concurrentlyEditedById = if (replaceForeignLocal) {
        emptyMap()
      } else {
        effectiveCurrent.mapNotNull { cur ->
          val cap = capturedById[cur.id] ?: return@mapNotNull null
          if (cur != cap) cur.id to cur else null
        }.toMap()
      }

      val survivingInCapturedOrder = effectiveCaptured.map { it.id }.filter { it in currentById }
      val survivingInCurrentOrder = effectiveCurrent.map { it.id }.filter { it in capturedById }
      val concurrentlyReordered = !replaceForeignLocal && survivingInCapturedOrder != survivingInCurrentOrder

      val needsFollowup = concurrentlyAdded.isNotEmpty() ||
        (!replaceForeignLocal && concurrentlyDeletedIds.isNotEmpty()) ||
        concurrentlyEditedById.isNotEmpty() ||
        concurrentlyReordered

      val syncedAdjusted = ArrayList<RoutineWindow>(synced.size)
      val seenIds = HashSet<String>()
      for (item in synced) {
        if (!replaceForeignLocal && item.id in concurrentlyDeletedIds) continue
        if (item.id in concurrentlyAddedById) continue
        if (!seenIds.add(item.id)) continue
        val editedLive = concurrentlyEditedById[item.id]
        val cap = capturedById[item.id]
        syncedAdjusted += if (editedLive != null && cap != null) {
          // Merge CAS per-campo (con finestra `start..end` trattata come unita' atomica):
          // una rinomina locale durante il pull preserva comunque il cambio orario del peer!
          val localWindowChanged = editedLive.start != cap.start || editedLive.end != cap.end
          RoutineWindow(
            id = item.id,
            name = if (editedLive.name != cap.name) editedLive.name else item.name,
            daysOfWeek = if (editedLive.daysOfWeek != cap.daysOfWeek) editedLive.daysOfWeek else item.daysOfWeek,
            start = if (localWindowChanged) editedLive.start else item.start,
            end = if (localWindowChanged) editedLive.end else item.end,
          )
        } else {
          item
        }
      }

      val orderedBase = if (concurrentlyReordered) {
        val currentRank = effectiveCurrent.withIndex().associate { (idx, r) -> r.id to idx }
        val inCurrent = syncedAdjusted.filter { it.id in currentRank }.sortedBy { currentRank.getValue(it.id) }
        val onlyRemote = syncedAdjusted.filter { it.id !in currentRank }
        inCurrent + onlyRemote
      } else {
        syncedAdjusted
      }

      val appended = buildList {
        addAll(orderedBase)
        for (added in concurrentlyAdded) {
          if (seenIds.add(added.id)) add(added)
        }
      }

      val capped = if (appended.size <= effectiveLimit && RoutineWindowCodec.fitsWithinLimits(appended)) {
        appended
      } else {
        val priorityIds = concurrentlyAdded.mapTo(HashSet()) { it.id } + concurrentlyEditedById.keys
        val keptIds = HashSet<String>()
        var usedBytes = RoutineWindowCodec.HEADER_BYTES
        var usedCount = 0
        for (rule in appended) {
          if (rule.id !in priorityIds) continue
          val size = RoutineWindowCodec.ruleByteSize(rule) ?: continue
          if (usedCount + 1 <= effectiveLimit && usedBytes + size <= RoutineWindowCodec.MAX_BYTES) {
            keptIds += rule.id
            usedBytes += size
            usedCount++
          }
        }
        for (rule in appended) {
          if (rule.id in keptIds) continue
          val size = RoutineWindowCodec.ruleByteSize(rule) ?: continue
          if (usedCount + 1 <= effectiveLimit && usedBytes + size <= RoutineWindowCodec.MAX_BYTES) {
            keptIds += rule.id
            usedBytes += size
            usedCount++
          }
        }
        appended.filter { it.id in keptIds }
      }

      val changed = capped != current
      return RoutinesSyncMergeResult(
        applied = changed,
        preApplySnapshot = current,
        written = if (changed) capped else current,
        needsFollowupSync = needsFollowup,
        concurrentlyDeletedIds = if (replaceForeignLocal) emptySet() else concurrentlyDeletedIds,
        concurrentlyAddedIds = concurrentlyAddedById.keys,
      )
    }
  }
}

/** Bounded, length-prefixed UTF-8, version 1; failure rejects the entire document. */
internal object RoutineWindowCodec {
  internal const val MAX_BYTES = 1_048_576
  internal const val MAX_RULES = 1024
  internal const val HEADER_BYTES = 8

  internal fun ruleByteSize(w: RoutineWindow): Int? {
    val idBytes = w.id.toByteArray(Charsets.UTF_8)
    val nameBytes = w.name.toByteArray(Charsets.UTF_8)
    if (idBytes.size > MAX_BYTES || nameBytes.size > MAX_BYTES) return null
    if (idBytes.toString(Charsets.UTF_8) != w.id || nameBytes.toString(Charsets.UTF_8) != w.name) return null
    return 4 + idBytes.size + 4 + nameBytes.size + 4 + 8 + 8
  }

  internal fun fitsWithinLimits(windows: List<RoutineWindow>): Boolean {
    if (windows.size > MAX_RULES) return false
    var total = HEADER_BYTES
    val ids = HashSet<String>(windows.size)
    for (w in windows) {
      if (!ids.add(w.id)) return false
      val size = ruleByteSize(w) ?: return false
      total += size
      if (total > MAX_BYTES) return false
    }
    return true
  }
  fun encode(windows: List<RoutineWindow>): String {
    require(windows.size <= MAX_RULES && windows.map { it.id }.distinct().size == windows.size)
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
      out.writeInt(1)
      out.writeInt(windows.size)
      windows.forEach { w ->
        for (s in listOf(w.id, w.name)) {
          val b = s.toByteArray(Charsets.UTF_8)
          require(b.size <= MAX_BYTES && b.toString(Charsets.UTF_8) == s)
          out.writeInt(b.size); out.write(b)
        }
        out.writeInt(w.daysOfWeek.fold(0) { mask, day -> mask or (1 shl (day.value - 1)) })
        out.writeLong(w.start.toNanoOfDay()); out.writeLong(w.end.toNanoOfDay())
      }
    }
    require(bytes.size() <= MAX_BYTES)
    return Base64.getEncoder().encodeToString(bytes.toByteArray())
  }
  fun decode(encoded: String?): List<RoutineWindow>? {
    if (encoded == null) return emptyList()
    if (encoded.length > MAX_BYTES * 2) return null
    return try {
      val bytes = Base64.getDecoder().decode(encoded)
      require(bytes.size <= MAX_BYTES)
      DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        require(input.readInt() == 1)
        val count = input.readInt(); require(count in 0..MAX_RULES)
        fun string(): String {
          val size = input.readInt(); require(size in 0..MAX_BYTES && size <= input.available())
          val b = ByteArray(size); input.readFully(b)
          return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
        }
        val result = List(count) {
          val id = string(); val name = string(); val mask = input.readInt()
          require(mask in 1..127)
          RoutineWindow(id, name, DayOfWeek.values().filter { mask and (1 shl (it.value - 1)) != 0 }.toSet(),
            LocalTime.ofNanoOfDay(input.readLong()), LocalTime.ofNanoOfDay(input.readLong()))
        }
        require(input.available() == 0 && result.map { it.id }.distinct().size == result.size)
        result
      }
    } catch (_: IllegalArgumentException) { null }
      catch (_: IOException) { null }
      catch (_: java.time.DateTimeException) { null }
  }
}
