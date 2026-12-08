package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.notificationStore: DataStore<Preferences> by preferencesDataStore(
  name = "notifications",
  // Corrotto = si riparte da vuoto. Senza, ogni lettura E ogni scrittura falliscono per
  // sempre, in silenzio (i chiamanti hanno tutti un runCatching), e l'unico rimedio resta
  // cancellare i dati dell'app.
  corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Le scelte sui canali; i default sono quelli di [NotificationChannelKind]. */
class NotificationSettingsStore(
  private val context: Context,
  provisionalGate: StateFlow<Boolean>? = null,
) {

  private val rawSettings: Flow<NotificationSettings> = context.notificationStore.data.map(::decodeSettings)

  val settings: Flow<NotificationSettings> = rawSettings.gatedByProvisional(provisionalGate)

  suspend fun current(): NotificationSettings = rawSettings.first()

  suspend fun setEnabled(kind: NotificationChannelKind, enabled: Boolean) {
    context.notificationStore.edit { it[Keys.of(kind)] = enabled }
  }

  suspend fun setSummaryTime(hour: Int, minute: Int) {
    context.notificationStore.edit {
      it[Keys.SummaryHour] = hour.coerceIn(0, 23)
      it[Keys.SummaryMinute] = minute.coerceIn(0, 59)
    }
  }

  /** Scrive tutte le preferenze dei canali in una sola transazione (ripristino backup). */
  suspend fun replace(settings: NotificationSettings) {
    context.notificationStore.edit {
      it[Keys.NowcastAlert] = settings.nowcastAlert
      it[Keys.Precipitation] = settings.precipitation
      it[Keys.OfficialAlerts] = settings.officialAlerts
      it[Keys.DailySummary] = settings.dailySummary
      it[Keys.SummaryHour] = settings.summaryHour.coerceIn(0, 23)
      it[Keys.SummaryMinute] = settings.summaryMinute.coerceIn(0, 59)
    }
  }

  /** Rollback CAS atomico per-campo in una sola transazione `DataStore.edit`. */
  suspend fun rollback(expected: NotificationSettings, previous: NotificationSettings) {
    val expHour = expected.summaryHour.coerceIn(0, 23)
    val expMin = expected.summaryMinute.coerceIn(0, 59)
    context.notificationStore.edit { prefs ->
      val current = decodeSettings(prefs)
      if (current.nowcastAlert == expected.nowcastAlert) prefs[Keys.NowcastAlert] = previous.nowcastAlert
      if (current.precipitation == expected.precipitation) prefs[Keys.Precipitation] = previous.precipitation
      if (current.officialAlerts == expected.officialAlerts) prefs[Keys.OfficialAlerts] = previous.officialAlerts
      if (current.dailySummary == expected.dailySummary) prefs[Keys.DailySummary] = previous.dailySummary
      if (current.summaryHour == expHour && current.summaryMinute == expMin) {
        prefs[Keys.SummaryHour] = previous.summaryHour.coerceIn(0, 23)
        prefs[Keys.SummaryMinute] = previous.summaryMinute.coerceIn(0, 59)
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
    context.notificationStore.edit { prefs ->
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
  )

  private object Keys {
    val NowcastAlert = booleanPreferencesKey("channel_nowcast_alert")
    val Precipitation = booleanPreferencesKey("channel_precipitation")
    val OfficialAlerts = booleanPreferencesKey("channel_official_alerts")
    val DailySummary = booleanPreferencesKey("channel_daily_summary")
    val SummaryHour = intPreferencesKey("summary_hour")
    val SummaryMinute = intPreferencesKey("summary_minute")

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
class NotificationLedgerStore(private val context: Context) {

  val ledger: Flow<NotificationLedger> = context.notificationStore.data.map { it.toLedger() }

  suspend fun current(): NotificationLedger = ledger.first()

  suspend fun update(transform: (NotificationLedger) -> NotificationLedger) {
    context.notificationStore.edit { preferences ->
      preferences.write(transform(preferences.toLedger()))
    }
  }

  private fun Preferences.toLedger() = NotificationLedger(
    nowcastAlertAtMillis = this[Keys.NowcastAt],
    nowcastAlertProbability = this[Keys.NowcastProbability],
    nowcastAlertActive = this[Keys.NowcastActive] ?: false,
    precipitationOnsetMillis = this[Keys.PrecipOnset],
    precipitationEndMillis = this[Keys.PrecipEnd],
    officialAlertIds = this[Keys.OfficialIds]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList(),
    summaryEpochDay = this[Keys.SummaryDay],
    lastCycleAtMillis = this[Keys.CycleAt],
    lastCycleNote = this[Keys.CycleNote],
  )

  private fun MutablePreferences.write(ledger: NotificationLedger) {
    fun <T> set(key: Preferences.Key<T>, value: T?) {
      if (value == null) remove(key) else this[key] = value
    }
    set(Keys.NowcastAt, ledger.nowcastAlertAtMillis)
    set(Keys.NowcastProbability, ledger.nowcastAlertProbability)
    this[Keys.NowcastActive] = ledger.nowcastAlertActive
    set(Keys.PrecipOnset, ledger.precipitationOnsetMillis)
    set(Keys.PrecipEnd, ledger.precipitationEndMillis)
    this[Keys.OfficialIds] = ledger.officialAlertIds
      .takeLast(NotificationLedger.MAX_OFFICIAL_IDS)
      .joinToString("\n")
    set(Keys.SummaryDay, ledger.summaryEpochDay)
    set(Keys.CycleAt, ledger.lastCycleAtMillis)
    set(Keys.CycleNote, ledger.lastCycleNote)
  }

  private object Keys {
    val NowcastAt = longPreferencesKey("ledger_nowcast_at")
    val NowcastProbability = doublePreferencesKey("ledger_nowcast_probability")
    val NowcastActive = booleanPreferencesKey("ledger_nowcast_active")
    val PrecipOnset = longPreferencesKey("ledger_precip_onset")
    val PrecipEnd = longPreferencesKey("ledger_precip_end")
    val OfficialIds = stringPreferencesKey("ledger_official_ids")
    val SummaryDay = longPreferencesKey("ledger_summary_day")
    val CycleAt = longPreferencesKey("ledger_cycle_at")
    val CycleNote = stringPreferencesKey("ledger_cycle_note")
  }
}
