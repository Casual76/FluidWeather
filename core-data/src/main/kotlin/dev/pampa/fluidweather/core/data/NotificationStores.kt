package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.OfficialLineageMark
import dev.pampa.fluidweather.core.model.OnsetNotice
import dev.pampa.fluidweather.core.model.OnsetWord
import dev.pampa.fluidweather.core.model.RainMemory
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.WeatherKind
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.notificationStore: DataStore<Preferences> by preferencesDataStore(
  name = "notifications",
  corruptionHandler = syncCorruptionHandler,
)

/** Quando e' stato attivato o spostato il riepilogo su questo telefono. Le versioni prima non lo scrivevano. */
data class SummaryChoice(val settings: NotificationSettings, val sinceMillis: Long?)

/** Le scelte sui canali; i default sono quelli di [NotificationChannelKind]. */
class NotificationSettingsStore(
  private val context: Context,
  provisionalGate: StateFlow<Boolean>? = null,
  private val clock: () -> Long = System::currentTimeMillis,
) {

  private val rawSettings: Flow<NotificationSettings> = context.notificationStore.data.map(::decodeSettings)

  val settings: Flow<NotificationSettings> = rawSettings.gatedByProvisional(provisionalGate)

  suspend fun current(): NotificationSettings = rawSettings.first()

  suspend fun summaryChoice(): SummaryChoice {
    val prefs = context.notificationStore.data.first()
    return SummaryChoice(decodeSettings(prefs), prefs[Keys.SummarySince])
  }

  private suspend fun editSummaryChoice(change: (MutablePreferences) -> Unit) {
    context.notificationStore.edit { prefs ->
      // Un valore vecchio che non si legge non deve impedire di riscriverlo: ci passano il ripristino e lo svuotamento.
      val before = runCatching { decodeSettings(prefs) }.getOrNull()
      change(prefs)
      val after = runCatching { decodeSettings(prefs) }.getOrNull() ?: return@edit
      if (!after.dailySummary) prefs.remove(Keys.SummarySince)
      else if (before == null || !before.dailySummary || before.summaryHour != after.summaryHour || before.summaryMinute != after.summaryMinute) {
        prefs[Keys.SummarySince] = clock()
      }
    }
  }

  suspend fun currentForSync(): NotificationSettings = context.notificationStore.readForSync { prefs ->
    decodeSettings(prefs).also { value ->
      prefs.checkSaved(Keys.SummaryHour, value.summaryHour.coerceIn(0, 23))
      prefs.checkSaved(Keys.SummaryMinute, value.summaryMinute.coerceIn(0, 59))
      prefs.checkSaved(Keys.QuietStartHour, value.quietStartHour)
      prefs.checkSaved(Keys.QuietEndHour, value.quietEndHour)
      prefs.checkSaved(Keys.DailyOrdinaryBudget, value.dailyOrdinaryBudget)
    }
  }

  suspend fun setEnabled(kind: NotificationChannelKind, enabled: Boolean) {
    editSummaryChoice { it[Keys.of(kind)] = enabled }
  }

  suspend fun setSummaryTime(hour: Int, minute: Int) {
    editSummaryChoice {
      it[Keys.SummaryHour] = hour.coerceIn(0, 23)
      it[Keys.SummaryMinute] = minute.coerceIn(0, 59)
    }
  }

  suspend fun setQuietHours(enabled: Boolean, startHour: Int, endHour: Int) {
    context.notificationStore.edit {
      it[Keys.QuietHoursEnabled] = enabled
      it[Keys.QuietStartHour] = startHour.coerceIn(0, 23)
      it[Keys.QuietEndHour] = endHour.coerceIn(0, 23)
    }
  }

  suspend fun setDailyOrdinaryBudget(budget: Int) {
    context.notificationStore.edit {
      it[Keys.DailyOrdinaryBudget] = budget.coerceIn(0, 10)
    }
  }

  suspend fun setRoutineMoments(enabled: Boolean) {
    context.notificationStore.edit { it[Keys.RoutineMoments] = enabled }
  }

  /** Feedback loop utente ("Utile" -> -1, "Troppo frequente" -> +1 dentro 0..3). */
  suspend fun adjustTooFrequentBias(delta: Int) {
    context.notificationStore.edit { prefs ->
      val current = prefs[Keys.TooFrequentBias] ?: 0
      prefs[Keys.TooFrequentBias] = (current + delta).coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS)
    }
  }

  /** Scrive tutte le preferenze dei canali in una sola transazione (ripristino backup). */
  suspend fun replace(settings: NotificationSettings) {
    editSummaryChoice {
      it.remove(recoveredFromCorruption)
      write(SettingsWriter(it), settings)
      it[Keys.TooFrequentBias] = settings.tooFrequentBias.coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS)
    }
  }

  suspend fun recoverIfNeeded(settings: NotificationSettings?) {
    context.notificationStore.recoverFileIfNeeded { prefs ->
      if (settings == null) return@recoverFileIfNeeded
      val writer = SettingsWriter(prefs, onlyMissing = true)
      write(writer, settings)
    }
  }

  private fun write(writer: SettingsWriter, settings: NotificationSettings) {
    writer[Keys.NowcastAlert] = settings.nowcastAlert
    writer[Keys.Precipitation] = settings.precipitation
    writer[Keys.OfficialAlerts] = settings.officialAlerts
    writer[Keys.DailySummary] = settings.dailySummary
    writer[Keys.SummaryHour] = settings.summaryHour.coerceIn(0, 23)
    writer[Keys.SummaryMinute] = settings.summaryMinute.coerceIn(0, 59)
    writer[Keys.QuietHoursEnabled] = settings.quietHoursEnabled
    writer[Keys.QuietStartHour] = settings.quietStartHour.coerceIn(0, 23)
    writer[Keys.QuietEndHour] = settings.quietEndHour.coerceIn(0, 23)
    writer[Keys.DailyOrdinaryBudget] = settings.dailyOrdinaryBudget.coerceIn(0, 10)
    writer[Keys.RoutineMoments] = settings.routineMoments
  }

  /** Rollback CAS atomico per-campo in una sola transazione `DataStore.edit`. */
  suspend fun rollback(expected: NotificationSettings, previous: NotificationSettings) {
    val expHour = expected.summaryHour.coerceIn(0, 23)
    val expMin = expected.summaryMinute.coerceIn(0, 59)
    val expQStart = expected.quietStartHour.coerceIn(0, 23)
    val expQEnd = expected.quietEndHour.coerceIn(0, 23)
    val expBudget = expected.dailyOrdinaryBudget.coerceIn(0, 10)
    val expBias = expected.tooFrequentBias.coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS)
    editSummaryChoice { prefs ->
      val current = decodeSettings(prefs)
      if (current.nowcastAlert == expected.nowcastAlert) prefs[Keys.NowcastAlert] = previous.nowcastAlert
      if (current.precipitation == expected.precipitation) prefs[Keys.Precipitation] = previous.precipitation
      if (current.officialAlerts == expected.officialAlerts) prefs[Keys.OfficialAlerts] = previous.officialAlerts
      if (current.dailySummary == expected.dailySummary) prefs[Keys.DailySummary] = previous.dailySummary
      if (current.summaryHour == expHour && current.summaryMinute == expMin) {
        prefs[Keys.SummaryHour] = previous.summaryHour.coerceIn(0, 23)
        prefs[Keys.SummaryMinute] = previous.summaryMinute.coerceIn(0, 59)
      }
      if (current.quietHoursEnabled == expected.quietHoursEnabled) {
        prefs[Keys.QuietHoursEnabled] = previous.quietHoursEnabled
      }
      if (current.quietStartHour == expQStart && current.quietEndHour == expQEnd) {
        prefs[Keys.QuietStartHour] = previous.quietStartHour.coerceIn(0, 23)
        prefs[Keys.QuietEndHour] = previous.quietEndHour.coerceIn(0, 23)
      }
      if (current.dailyOrdinaryBudget == expBudget) {
        prefs[Keys.DailyOrdinaryBudget] = previous.dailyOrdinaryBudget.coerceIn(0, 10)
      }
      if (current.routineMoments == expected.routineMoments) {
        prefs[Keys.RoutineMoments] = previous.routineMoments
      }
      if (current.tooFrequentBias == expBias) {
        prefs[Keys.TooFrequentBias] = previous.tooFrequentBias.coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS)
      }
    }
  }

  /** Merge CAS atomico per-campo in una sola transazione `DataStore.edit` per la sincronizzazione. */
  suspend fun mergeSynced(
    captured: NotificationSettings,
    remote: NotificationSettings,
    baseline: NotificationSettings?,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (NotificationSettings, NotificationSettings) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<NotificationSettings> {
    var outcome: SyncMergeOutcome<NotificationSettings>? = null
    editSummaryChoice { prefs ->
      val live = decodeSettings(prefs)
      var hadConcurrent = false
      fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T?): T {
        if (liveVal != capVal) {
          hadConcurrent = true
          return liveVal
        }
        return if (replaceForeignLocal || baseVal == null || remVal != baseVal) remVal else liveVal
      }
      val merged = NotificationSettings(
        nowcastAlert = pick(live.nowcastAlert, captured.nowcastAlert, remote.nowcastAlert, baseline?.nowcastAlert),
        precipitation = pick(live.precipitation, captured.precipitation, remote.precipitation, baseline?.precipitation),
        officialAlerts = pick(live.officialAlerts, captured.officialAlerts, remote.officialAlerts, baseline?.officialAlerts),
        dailySummary = pick(live.dailySummary, captured.dailySummary, remote.dailySummary, baseline?.dailySummary),
        summaryHour = pick(
          live.summaryHour.coerceIn(0, 23),
          captured.summaryHour.coerceIn(0, 23),
          remote.summaryHour.coerceIn(0, 23),
          baseline?.summaryHour?.coerceIn(0, 23),
        ),
        summaryMinute = pick(
          live.summaryMinute.coerceIn(0, 59),
          captured.summaryMinute.coerceIn(0, 59),
          remote.summaryMinute.coerceIn(0, 59),
          baseline?.summaryMinute?.coerceIn(0, 59),
        ),
        quietHoursEnabled = pick(live.quietHoursEnabled, captured.quietHoursEnabled, remote.quietHoursEnabled, baseline?.quietHoursEnabled),
        quietStartHour = pick(
          live.quietStartHour.coerceIn(0, 23),
          captured.quietStartHour.coerceIn(0, 23),
          remote.quietStartHour.coerceIn(0, 23),
          baseline?.quietStartHour?.coerceIn(0, 23),
        ),
        quietEndHour = pick(
          live.quietEndHour.coerceIn(0, 23),
          captured.quietEndHour.coerceIn(0, 23),
          remote.quietEndHour.coerceIn(0, 23),
          baseline?.quietEndHour?.coerceIn(0, 23),
        ),
        dailyOrdinaryBudget = pick(
          live.dailyOrdinaryBudget.coerceIn(0, 10),
          captured.dailyOrdinaryBudget.coerceIn(0, 10),
          remote.dailyOrdinaryBudget.coerceIn(0, 10),
          baseline?.dailyOrdinaryBudget?.coerceIn(0, 10),
        ),
        routineMoments = pick(live.routineMoments, captured.routineMoments, remote.routineMoments, baseline?.routineMoments),
        // L'adattamento ai tasti «Utile»/«Troppo frequente» e' di questo dispositivo: il sync non lo porta.
        tooFrequentBias = live.tooFrequentBias,
      )
      val changed = merged != live
      if (changed) {
        beforeCommit(live, merged)
        prefs[Keys.NowcastAlert] = merged.nowcastAlert
        prefs[Keys.Precipitation] = merged.precipitation
        prefs[Keys.OfficialAlerts] = merged.officialAlerts
        prefs[Keys.DailySummary] = merged.dailySummary
        prefs[Keys.SummaryHour] = merged.summaryHour
        prefs[Keys.SummaryMinute] = merged.summaryMinute
        prefs[Keys.QuietHoursEnabled] = merged.quietHoursEnabled
        prefs[Keys.QuietStartHour] = merged.quietStartHour
        prefs[Keys.QuietEndHour] = merged.quietEndHour
        prefs[Keys.DailyOrdinaryBudget] = merged.dailyOrdinaryBudget
        prefs[Keys.RoutineMoments] = merged.routineMoments
        prefs[Keys.TooFrequentBias] = merged.tooFrequentBias
      }
      outcome = SyncMergeOutcome(
        applied = changed,
        hadConcurrentEdit = hadConcurrent,
        preApply = live,
        written = merged,
      )
    }
    return outcome!!
  }

  private fun decodeSettings(preferences: Preferences): NotificationSettings = NotificationSettings(
    nowcastAlert = preferences[Keys.NowcastAlert] ?: NotificationChannelKind.NOWCAST_ALERT.defaultEnabled,
    precipitation = preferences[Keys.Precipitation] ?: NotificationChannelKind.PRECIPITATION.defaultEnabled,
    officialAlerts = preferences[Keys.OfficialAlerts] ?: NotificationChannelKind.OFFICIAL_ALERTS.defaultEnabled,
    dailySummary = preferences[Keys.DailySummary] ?: NotificationChannelKind.DAILY_SUMMARY.defaultEnabled,
    summaryHour = preferences[Keys.SummaryHour] ?: 7,
    summaryMinute = preferences[Keys.SummaryMinute] ?: 30,
    quietHoursEnabled = preferences[Keys.QuietHoursEnabled] ?: false,
    quietStartHour = (preferences[Keys.QuietStartHour] ?: 22).coerceIn(0, 23),
    quietEndHour = (preferences[Keys.QuietEndHour] ?: 7).coerceIn(0, 23),
    dailyOrdinaryBudget = (preferences[Keys.DailyOrdinaryBudget] ?: NotificationSettings.DEFAULT_DAILY_ORDINARY_BUDGET).coerceIn(0, 10),
    routineMoments = preferences[Keys.RoutineMoments] ?: true,
    tooFrequentBias = (preferences[Keys.TooFrequentBias] ?: 0).coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS),
  )

  private object Keys {
    val NowcastAlert = booleanPreferencesKey("channel_nowcast_alert")
    val Precipitation = booleanPreferencesKey("channel_precipitation")
    val OfficialAlerts = booleanPreferencesKey("channel_official_alerts")
    val DailySummary = booleanPreferencesKey("channel_daily_summary")
    val SummarySince = longPreferencesKey("summary_since")
    val SummaryHour = intPreferencesKey("summary_hour")
    val SummaryMinute = intPreferencesKey("summary_minute")
    val QuietHoursEnabled = booleanPreferencesKey("quiet_hours_enabled")
    val QuietStartHour = intPreferencesKey("quiet_start_hour")
    val QuietEndHour = intPreferencesKey("quiet_end_hour")
    val DailyOrdinaryBudget = intPreferencesKey("daily_ordinary_budget")
    val RoutineMoments = booleanPreferencesKey("routine_moments")
    val TooFrequentBias = intPreferencesKey("too_frequent_bias")

    fun of(kind: NotificationChannelKind) = when (kind) {
      NotificationChannelKind.NOWCAST_ALERT -> NowcastAlert
      NotificationChannelKind.PRECIPITATION -> Precipitation
      NotificationChannelKind.OFFICIAL_ALERTS -> OfficialAlerts
      NotificationChannelKind.DAILY_SUMMARY -> DailySummary
    }
  }
}

/**
 * Il registro di cio' che e' gia' stato detto. [update] e' atomico: il ciclo legge, decide e
 * scrive dentro una sola transazione, cosi' due passate ravvicinate non si pestano i piedi.
 */
class NotificationLedgerStore(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {

  val ledger: Flow<NotificationLedger> = context.notificationStore.data.map { it.toLedger().asOf(clock(), ZoneId.systemDefault()) }

  suspend fun current(): NotificationLedger = ledger.first()

  suspend fun update(transform: (NotificationLedger) -> NotificationLedger) {
    context.notificationStore.edit { preferences ->
      preferences.write(transform(preferences.toLedger()))
    }
  }

  /** Il codec del registro sulle preferenze: separato dallo store per provarlo senza `Context`. */
  internal companion object Codec {
    internal fun Preferences.toLedger(): NotificationLedger {
      // Una riga per famiglia: `chiave<TAB>gravita'<TAB>scadenza[<TAB>id ereditato[<TAB>fine del livello<TAB>impronta<TAB>area
      // [<TAB>controllo a vuoto<TAB>tolta]]]`,
      // con `-` per cio' che manca. Le righe rovinate si saltano.
      val lineages = this[Keys.OfficialLineages]
        ?.split('\n')
        ?.mapNotNull { line ->
          val parts = line.split('\t')
          if (parts.size !in setOf(3, 4, 6, 7, 9) || parts[0].isBlank()) return@mapNotNull null
          val rank = parts[1].toIntOrNull() ?: return@mapNotNull null
          val until = parts[2].toLongOrNull() ?: return@mapNotNull null
          val inherited = parts.getOrNull(3)?.takeIf { it != "-" }?.let { it.toIntOrNull() ?: return@mapNotNull null }
          parts[0] to OfficialLineageMark(
            rank, until, inherited, parts.getOrNull(4)?.toLongOrNull(), parts.getOrNull(5)?.toIntOrNull(), parts.getOrNull(6)?.takeIf { it != "-" },
            parts.getOrNull(7)?.toLongOrNull(), parts.getOrNull(8)?.toBooleanStrictOrNull(),
          )
        }?.toMap() ?: emptyMap()
      val rain = this[Keys.RainElsewhere]?.split('\n')?.mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size !in 7..11 || parts[0].isBlank()) return@mapNotNull null
        parts[0] to RainMemory(
          parts[1].toLongOrNull(), parts[2].toLongOrNull(), parts[3] == "true", parts[4].toLongOrNull(), parts[5].toLongOrNull(),
          parts[6].toLongOrNull(), parts.getOrNull(7)?.toLongOrNull(), parts.getOrNull(8) == "true",
          parts.getOrNull(9).toKind(), parts.getOrNull(10).toOnset(),
        )
      }?.toMap() ?: emptyMap()
      return NotificationLedger(
        nowcastAlertAtMillis = this[Keys.NowcastAt],
        nowcastAlertProbability = this[Keys.NowcastProbability],
        nowcastAlertActive = this[Keys.NowcastActive] ?: false,
        nowcastShownUntilMillis = this[Keys.NowcastShownUntil],
        nowcastShownWindow = this[Keys.NowcastShownWindow],
        precipitationOnsetMillis = this[Keys.PrecipOnset],
        precipitationEndMillis = this[Keys.PrecipEnd],
        rainOpenAtMillis = this[Keys.RainOpenAt],
        rainEndSaid = this[Keys.RainEndSaid] ?: false,
        rainKind = this[Keys.RainKind].toKind(),
        rainOnset = this[Keys.RainOnset].toOnset(),
        officialAlertIds = this[Keys.OfficialIds]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList(),
        summaryEpochDay = this[Keys.SummaryDay],
        summaryBlockedAtMillis = this[Keys.SummaryBlockedAt],
        lastCycleAtMillis = this[Keys.CycleAt],
        lastCycleNote = this[Keys.CycleNote],
        lastCyclePlaceKey = this[Keys.CyclePlaceKey],
        archivesPrunedAtMillis = this[Keys.ArchivesPrunedAt],
        officialLineages = lineages,
        officialAlertsUnverified = this[Keys.OfficialUnverified] ?: false,
        ordinarySentEpochDay = this[Keys.OrdinarySentDay],
        ordinarySentCount = this[Keys.OrdinarySentCount] ?: 0,
        rainEpisodeActive = this[Keys.RainEpisodeActive] ?: false,
        rainEpisodeClearSinceMillis = this[Keys.RainEpisodeClearSince],
        rainEpisodeEtaMillis = this[Keys.RainEpisodeEta],
        rainPlaceKey = this[Keys.RainPlaceKey],
        rainTrayPlaceKey = this[Keys.RainTrayPlaceKey],
        rainSeenAtMillis = this[Keys.RainSeenAt],
        rainElsewhere = rain,
        routineNotifiedKeys = this[Keys.RoutineKeys]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList(),
        snoozedUntilMillis = this[Keys.SnoozedUntil],
        lastSummaryMaxTempC = this[Keys.LastSummaryMaxTemp],
        lastSummaryMaxTempDay = this[Keys.LastSummaryMaxTempDay],
        lastSummaryPlaceKey = this[Keys.LastSummaryPlaceKey],
      )
    }

    private fun String?.toKind(): WeatherKind? = WeatherKind.entries.firstOrNull { it.name == this }

    private fun OnsetNotice.encoded(): String = "$word:$atMillis:${shown ?: "-"}"

    private fun String?.toOnset(): OnsetNotice? {
      val parts = this?.split(':')?.takeIf { it.size == 3 } ?: return null
      return OnsetNotice(OnsetWord.entries.firstOrNull { it.name == parts[0] } ?: return null, parts[1].toLongOrNull() ?: return null, parts[2].toIntOrNull())
    }

    internal fun MutablePreferences.write(ledger: NotificationLedger) {
      fun <T> set(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else this[key] = value
      }
      set(Keys.NowcastAt, ledger.nowcastAlertAtMillis)
      set(Keys.NowcastProbability, ledger.nowcastAlertProbability)
      this[Keys.NowcastActive] = ledger.nowcastAlertActive
      set(Keys.NowcastShownUntil, ledger.nowcastShownUntilMillis)
      set(Keys.NowcastShownWindow, ledger.nowcastShownWindow)
      set(Keys.PrecipOnset, ledger.precipitationOnsetMillis)
      set(Keys.PrecipEnd, ledger.precipitationEndMillis)
      set(Keys.RainOpenAt, ledger.rainOpenAtMillis)
      this[Keys.RainEndSaid] = ledger.rainEndSaid
      set(Keys.RainKind, ledger.rainKind?.name)
      set(Keys.RainOnset, ledger.rainOnset?.encoded())
      val cappedIds = ledger.officialAlertIds.takeLast(NotificationLedger.MAX_OFFICIAL_IDS)
      this[Keys.OfficialIds] = cappedIds.joinToString("\n")
      this[Keys.OfficialLineages] = ledger.officialLineages.entries
        .filter { (key, _) -> key.isNotBlank() && '\n' !in key && '\t' !in key }
        .sortedByDescending { it.value.untilMillis }
        .take(NotificationLedger.MAX_OFFICIAL_IDS)
        .joinToString("\n") { (key, mark) ->
          listOf(key, mark.rank, mark.untilMillis, mark.notificationId ?: "-", mark.rankUntilMillis ?: "-", mark.shown ?: "-", mark.area ?: "-", mark.missedAtMillis ?: "-", mark.withdrawn ?: "-")
            .joinToString("\t")
        }
      this[Keys.OfficialUnverified] = ledger.officialAlertsUnverified
      set(Keys.SummaryDay, ledger.summaryEpochDay)
      set(Keys.SummaryBlockedAt, ledger.summaryBlockedAtMillis)
      set(Keys.CycleAt, ledger.lastCycleAtMillis)
      set(Keys.CycleNote, ledger.lastCycleNote)
      set(Keys.CyclePlaceKey, ledger.lastCyclePlaceKey)
      set(Keys.ArchivesPrunedAt, ledger.archivesPrunedAtMillis)
      set(Keys.OrdinarySentDay, ledger.ordinarySentEpochDay)
      this[Keys.OrdinarySentCount] = ledger.ordinarySentCount.coerceAtLeast(0)
      this[Keys.RainEpisodeActive] = ledger.rainEpisodeActive
      set(Keys.RainEpisodeClearSince, ledger.rainEpisodeClearSinceMillis)
      set(Keys.RainEpisodeEta, ledger.rainEpisodeEtaMillis)
      set(Keys.RainPlaceKey, ledger.rainPlaceKey)
      set(Keys.RainTrayPlaceKey, ledger.rainTrayPlaceKey)
      set(Keys.RainSeenAt, ledger.rainSeenAtMillis)
      this[Keys.RainElsewhere] = ledger.rainElsewhere.entries.joinToString("\n") { (key, rain) ->
        listOf(
          key, rain.onsetMillis ?: "-", rain.endMillis ?: "-", rain.episodeActive, rain.episodeClearSinceMillis ?: "-",
          rain.episodeEtaMillis ?: "-", rain.openAtMillis ?: "-", rain.seenAtMillis ?: "-", rain.endSaid,
          rain.kind?.name ?: "-", rain.onset?.encoded() ?: "-",
        ).joinToString("\t")
      }
      this[Keys.RoutineKeys] = ledger.routineNotifiedKeys
        .takeLast(NotificationLedger.MAX_ROUTINE_KEYS)
        .joinToString("\n")
      set(Keys.SnoozedUntil, ledger.snoozedUntilMillis)
      set(Keys.LastSummaryMaxTemp, ledger.lastSummaryMaxTempC?.takeIf { it.isFinite() })
      set(Keys.LastSummaryMaxTempDay, ledger.lastSummaryMaxTempDay)
      set(Keys.LastSummaryPlaceKey, ledger.lastSummaryPlaceKey?.take(120))
    }
  }

  private object Keys {
    val NowcastAt = longPreferencesKey("ledger_nowcast_at")
    val NowcastProbability = doublePreferencesKey("ledger_nowcast_probability")
    val NowcastActive = booleanPreferencesKey("ledger_nowcast_active")
    val NowcastShownWindow = stringPreferencesKey("ledger_nowcast_shown_window")
    val NowcastShownUntil = longPreferencesKey("ledger_nowcast_shown_until")
    val PrecipOnset = longPreferencesKey("ledger_precip_onset")
    val PrecipEnd = longPreferencesKey("ledger_precip_end")
    val RainOpenAt = longPreferencesKey("ledger_rain_open_at")
    val RainEndSaid = booleanPreferencesKey("ledger_rain_end_said")
    val RainKind = stringPreferencesKey("ledger_rain_kind")
    val RainOnset = stringPreferencesKey("ledger_rain_onset")
    val OfficialIds = stringPreferencesKey("ledger_official_ids")
    val OfficialLineages = stringPreferencesKey("ledger_official_lineages")
    val OfficialUnverified = booleanPreferencesKey("ledger_official_unverified")
    val SummaryBlockedAt = longPreferencesKey("ledger_summary_blocked_at")
    val SummaryDay = longPreferencesKey("ledger_summary_day")
    val CycleAt = longPreferencesKey("ledger_cycle_at")
    val CycleNote = stringPreferencesKey("ledger_cycle_note")
    val CyclePlaceKey = stringPreferencesKey("ledger_cycle_place")
    val ArchivesPrunedAt = longPreferencesKey("ledger_archives_pruned_at")
    val OrdinarySentDay = longPreferencesKey("ledger_ordinary_sent_day")
    val OrdinarySentCount = intPreferencesKey("ledger_ordinary_sent_count")
    val RainEpisodeActive = booleanPreferencesKey("ledger_rain_episode_active")
    val RainEpisodeClearSince = longPreferencesKey("ledger_rain_episode_clear_since")
    val RainEpisodeEta = longPreferencesKey("ledger_rain_episode_eta")
    val RainTrayPlaceKey = stringPreferencesKey("ledger_rain_tray_place")
    val RainPlaceKey = stringPreferencesKey("ledger_rain_place")
    val RainSeenAt = longPreferencesKey("ledger_rain_seen_at")
    val RainElsewhere = stringPreferencesKey("ledger_rain_elsewhere")
    val RoutineKeys = stringPreferencesKey("ledger_routine_keys")
    val SnoozedUntil = longPreferencesKey("ledger_snoozed_until")
    /** Di tutto il giorno. Le versioni prima salvavano sotto `ledger_last_summary_max_temp` quella delle ore rimaste. */
    val LastSummaryMaxTemp = doublePreferencesKey("ledger_last_summary_day_max_temp")
    val LastSummaryMaxTempDay = longPreferencesKey("ledger_last_summary_max_temp_day")
    val LastSummaryPlaceKey = stringPreferencesKey("ledger_last_summary_place")
  }
}
