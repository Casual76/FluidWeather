package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.WidgetStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appearanceStore: DataStore<Preferences> by preferencesDataStore(
  name = "appearance",
  corruptionHandler = syncCorruptionHandler,
)

private val HomeOrder = stringPreferencesKey("home_widget_order")

/** La persistenza delle scelte d'aspetto; il modello e la politica vivono in core-model. */
class AppearanceSettingsStore(
  private val context: Context,
  provisionalGate: StateFlow<Boolean>? = null,
) {

  private val rawSettings: Flow<AppearanceSettings> = context.appearanceStore.data.map(::decodeSettings)

  val settings: Flow<AppearanceSettings> = rawSettings.gatedByProvisional(provisionalGate)

  suspend fun current(): AppearanceSettings = rawSettings.first()

  suspend fun currentForSync(): AppearanceSettings = context.appearanceStore.readForSync { prefs ->
    decodeSettings(prefs).also { value ->
      prefs.checkSaved(Keys.ManualLevel, value.manualLevel.name)
      prefs.checkSaved(Keys.WidgetStyle, value.widgetStyle.name)
    }
  }

  suspend fun setAutoGlass(enabled: Boolean) {
    context.appearanceStore.edit { it[Keys.AutoGlass] = enabled }
  }

  /** Scegliere un livello e' anche dire che non lo si vuole automatico. */
  suspend fun setManualLevel(level: GlassLevel) {
    context.appearanceStore.edit {
      it[Keys.ManualLevel] = level.name
      it[Keys.AutoGlass] = false
    }
  }

  suspend fun setReduceOnPowerSave(enabled: Boolean) {
    context.appearanceStore.edit { it[Keys.ReduceOnPowerSave] = enabled }
  }

  suspend fun setGlassMotionLight(enabled: Boolean) {
    context.appearanceStore.edit { it[Keys.GlassMotionLight] = enabled }
  }

  suspend fun setWidgetStyle(style: WidgetStyle) {
    context.appearanceStore.edit { it[Keys.WidgetStyle] = style.name }
  }

  /** Scrive tutte le preferenze d'aspetto in una sola transazione (ripristino backup). */
  suspend fun replace(settings: AppearanceSettings) {
    context.appearanceStore.edit {
      it.remove(recoveredFromCorruption)
      write(SettingsWriter(it), settings)
    }
  }

  suspend fun recoverIfNeeded(settings: AppearanceSettings?, layout: List<String>?) {
    context.appearanceStore.recoverFileIfNeeded { prefs ->
      if (settings == null) return@recoverFileIfNeeded
      val writer = SettingsWriter(prefs, onlyMissing = true)
      write(writer, settings)
      layout?.let { writer[HomeOrder] = it.joinToString(",") }
    }
  }

  private fun write(writer: SettingsWriter, settings: AppearanceSettings) {
    writer[Keys.AutoGlass] = settings.autoGlass
    writer[Keys.ManualLevel] = settings.manualLevel.name
    writer[Keys.ReduceOnPowerSave] = settings.reduceOnPowerSave
    writer[Keys.GlassMotionLight] = settings.glassMotionLight
    writer[Keys.WidgetStyle] = settings.widgetStyle.name
  }

  /** Rollback CAS atomico per-campo in una sola transazione `DataStore.edit`. */
  suspend fun rollback(expected: AppearanceSettings, previous: AppearanceSettings) {
    context.appearanceStore.edit { prefs ->
      val current = decodeSettings(prefs)
      if (current.autoGlass == expected.autoGlass) prefs[Keys.AutoGlass] = previous.autoGlass
      if (current.manualLevel == expected.manualLevel) prefs[Keys.ManualLevel] = previous.manualLevel.name
      if (current.reduceOnPowerSave == expected.reduceOnPowerSave) {
        prefs[Keys.ReduceOnPowerSave] = previous.reduceOnPowerSave
      }
      if (current.glassMotionLight == expected.glassMotionLight) {
        prefs[Keys.GlassMotionLight] = previous.glassMotionLight
      }
      if (current.widgetStyle == expected.widgetStyle) prefs[Keys.WidgetStyle] = previous.widgetStyle.name
    }
  }

  /** Merge CAS atomico per-campo in una sola transazione `DataStore.edit` per la sincronizzazione. */
  suspend fun mergeSynced(
    captured: AppearanceSettings,
    remote: AppearanceSettings,
    baseline: AppearanceSettings?,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (AppearanceSettings, AppearanceSettings) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<AppearanceSettings> {
    var outcome: SyncMergeOutcome<AppearanceSettings>? = null
    context.appearanceStore.edit { prefs ->
      val live = decodeSettings(prefs)
      var hadConcurrent = false
      fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T?): T {
        if (liveVal != capVal) {
          hadConcurrent = true
          return liveVal
        }
        return if (replaceForeignLocal || baseVal == null || remVal != baseVal) remVal else liveVal
      }
      val merged = AppearanceSettings(
        autoGlass = pick(live.autoGlass, captured.autoGlass, remote.autoGlass, baseline?.autoGlass),
        manualLevel = pick(live.manualLevel, captured.manualLevel, remote.manualLevel, baseline?.manualLevel),
        reduceOnPowerSave = pick(live.reduceOnPowerSave, captured.reduceOnPowerSave, remote.reduceOnPowerSave, baseline?.reduceOnPowerSave),
        glassMotionLight = pick(live.glassMotionLight, captured.glassMotionLight, remote.glassMotionLight, baseline?.glassMotionLight),
        widgetStyle = pick(live.widgetStyle, captured.widgetStyle, remote.widgetStyle, baseline?.widgetStyle),
      )
      val changed = merged != live
      if (changed) {
        beforeCommit(live, merged)
        prefs[Keys.AutoGlass] = merged.autoGlass
        prefs[Keys.ManualLevel] = merged.manualLevel.name
        prefs[Keys.ReduceOnPowerSave] = merged.reduceOnPowerSave
        prefs[Keys.GlassMotionLight] = merged.glassMotionLight
        prefs[Keys.WidgetStyle] = merged.widgetStyle.name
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

  private fun decodeSettings(preferences: Preferences): AppearanceSettings = AppearanceSettings(
    autoGlass = preferences[Keys.AutoGlass] ?: true,
    manualLevel = preferences[Keys.ManualLevel]?.let { name ->
      runCatching { GlassLevel.valueOf(name) }.getOrNull()
    } ?: GlassLevel.FULL,
    reduceOnPowerSave = preferences[Keys.ReduceOnPowerSave] ?: true,
    glassMotionLight = preferences[Keys.GlassMotionLight] ?: false,
    widgetStyle = preferences[Keys.WidgetStyle]?.let { name ->
      runCatching { WidgetStyle.valueOf(name) }.getOrNull()
    } ?: WidgetStyle.SKY,
  )

  private object Keys {
    val AutoGlass = booleanPreferencesKey("glass_auto")
    val ManualLevel = stringPreferencesKey("glass_manual_level")
    val ReduceOnPowerSave = booleanPreferencesKey("glass_reduce_on_power_save")
    val GlassMotionLight = booleanPreferencesKey("glass_motion_light")
    val WidgetStyle = stringPreferencesKey("widget_style")
  }
}

/**
 * L'ordine della griglia della home, per id di widget. Una stringa CSV e non una tabella:
 * e' UNA preferenza, non un dataset — e un id sconosciuto (widget rimosso in un refactor)
 * si scarta in lettura senza migrazioni.
 */
class HomeLayoutStore(
  private val context: Context,
  provisionalGate: StateFlow<Boolean>? = null,
) {

  private fun decodeOrder(preferences: Preferences): List<String> =
    preferences[HomeOrder]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()

  private val rawOrder: Flow<List<String>> = context.appearanceStore.data.map(::decodeOrder)

  val order: Flow<List<String>> = rawOrder.gatedByProvisional(provisionalGate)

  suspend fun current(): List<String> = rawOrder.first()

  suspend fun currentForSync(): List<String> = context.appearanceStore.readForSync { prefs ->
    decodeOrder(prefs).also { prefs.checkSaved(HomeOrder, it.joinToString(",")) }
  }

  suspend fun setOrder(ids: List<String>) {
    context.appearanceStore.edit { it[HomeOrder] = ids.joinToString(",") }
  }

  /** Rollback CAS atomico dell'ordine griglia in una sola transazione `DataStore.edit`. */
  suspend fun rollback(expected: List<String>, previous: List<String>) {
    context.appearanceStore.edit { prefs ->
      val current = prefs[HomeOrder]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
      if (current == expected) {
        prefs[HomeOrder] = previous.joinToString(",")
      }
    }
  }

  /** Merge CAS atomico dell'ordine griglia in una sola transazione `DataStore.edit`. */
  suspend fun mergeSynced(
    captured: List<String>,
    remote: List<String>,
    baseline: List<String>?,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (List<String>, List<String>) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<List<String>> {
    var outcome: SyncMergeOutcome<List<String>>? = null
    context.appearanceStore.edit { prefs ->
      val live = prefs[HomeOrder]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
      val hadConcurrent = live != captured
      val merged = when {
        hadConcurrent -> live
        replaceForeignLocal || baseline == null || remote != baseline -> remote
        else -> live
      }
      val changed = merged != live
      if (changed) {
        beforeCommit(live, merged)
        prefs[HomeOrder] = merged.joinToString(",")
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
}
